/*
 * Copyright (c) 2010-2026 Contributors to the openHAB project
 *
 * See the NOTICE file(s) distributed with this work for additional
 * information.
 *
 * This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License 2.0 which is available at
 * http://www.eclipse.org/legal/epl-2.0
 *
 * SPDX-License-Identifier: EPL-2.0
 */
package org.openhab.binding.xsense.internal.api.dto;

import java.util.Locale;
import java.util.function.BinaryOperator;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;

/**
 * Live state of a sensor as reported by its base station. A value is null when the station doesn't report it or
 * reports something unusable.
 *
 * The field names follow the python-xsense and Home Assistant X-Sense projects.
 *
 * @param online whether the sensor is connected to the base station
 * @param alarm whether the sensor reports an alarm
 * @param battery battery level from 0 to {@link #MAX_LEVEL}
 * @param signal RF signal strength from 0 to {@link #MAX_LEVEL}
 * @param coPpm carbon monoxide concentration in ppm
 * @param open whether a door or window is open
 * @param motion whether motion is detected
 * @param armed whether a keypad reports the security system as armed
 * @param temperature temperature in °C
 * @param humidity relative humidity in percent
 *
 * @author Andreas Rothstein - Initial contribution
 */
@NonNullByDefault
public record XSenseDeviceState(@Nullable Boolean online, @Nullable Boolean alarm, @Nullable Integer battery,
        @Nullable Integer signal, @Nullable Integer coPpm, @Nullable Boolean open, @Nullable Boolean motion,
        @Nullable Boolean armed, @Nullable Double temperature, @Nullable Double humidity) {

    public static final int MAX_LEVEL = 3;
    public static final XSenseDeviceState EMPTY = new XSenseDeviceState(null, null, null, null, null, null, null, null,
            null, null);
    private static final double MIN_TEMPERATURE = -50;
    private static final double MAX_TEMPERATURE = 100;
    private static final double MAX_HUMIDITY = 100;

    /**
     * Decodes the record of one sensor. The values are located in the record itself or in its nested status object.
     */
    public static XSenseDeviceState of(JsonObject record) {
        XSenseDeviceState state = decode(record);
        return record.get("status") instanceof JsonObject status ? state.merge(decode(status)) : state;
    }

    private static XSenseDeviceState decode(JsonObject values) {
        Boolean alarm = alarm(values.get("alarmStatus"));
        return new XSenseDeviceState(merge(flag(values.get("online")), flag(values.get("onLine")), Boolean::logicalAnd),
                alarm != null ? alarm : alarm(values.get("isAlarm")), number(values.get("batInfo"), MAX_LEVEL),
                number(values.get("rfLevel"), MAX_LEVEL), number(values.get("coPpm"), Integer.MAX_VALUE), open(values),
                flag(values.get("isMoved")), flag(values.get("isArmed")),
                // Thermo-hygrometers report compressed keys: b is the temperature, c the humidity
                decimal(values, "temperature", "b", MIN_TEMPERATURE, MAX_TEMPERATURE),
                decimal(values, "humidity", "c", 0, MAX_HUMIDITY));
    }

    /**
     * Combines two reports about the same sensor. If they contradict each other, the more critical value wins, so an
     * alarm is never hidden and a disconnected sensor is never shown as connected.
     */
    public XSenseDeviceState merge(XSenseDeviceState other) {
        return new XSenseDeviceState(merge(online, other.online, Boolean::logicalAnd),
                merge(alarm, other.alarm, Boolean::logicalOr), merge(battery, other.battery, Math::min),
                merge(signal, other.signal, Math::min), merge(coPpm, other.coPpm, Math::max),
                merge(open, other.open, Boolean::logicalOr), merge(motion, other.motion, Boolean::logicalOr),
                merge(armed, other.armed, Boolean::logicalOr), merge(temperature, other.temperature, (a, b) -> a),
                merge(humidity, other.humidity, (a, b) -> a));
    }

    /**
     * Applies a newer, possibly partial report: every value it contains replaces the current one.
     */
    public XSenseDeviceState update(XSenseDeviceState newer) {
        return new XSenseDeviceState(newer(online, newer.online), newer(alarm, newer.alarm),
                newer(battery, newer.battery), newer(signal, newer.signal), newer(coPpm, newer.coPpm),
                newer(open, newer.open), newer(motion, newer.motion), newer(armed, newer.armed),
                newer(temperature, newer.temperature), newer(humidity, newer.humidity));
    }

    private static <T> @Nullable T newer(@Nullable T current, @Nullable T newer) {
        return newer != null ? newer : current;
    }

    private static <T> @Nullable T merge(@Nullable T a, @Nullable T b, BinaryOperator<T> resolver) {
        if (a == null) {
            return b;
        }
        return b == null ? a : resolver.apply(a, b);
    }

    /**
     * The alarm status is a code: 0 means no alarm, any other code an alarm.
     */
    private static @Nullable Boolean alarm(@Nullable JsonElement value) {
        Integer code = number(value, Integer.MAX_VALUE);
        return code != null ? Boolean.valueOf(code > 0) : flag(value);
    }

    /**
     * The key of the open state depends on the model.
     */
    private static @Nullable Boolean open(JsonObject values) {
        for (String key : new String[] { "isOpen", "open", "door", "doorStatus", "a", "status" }) {
            Boolean open = flag(values.get(key));
            if (open != null) {
                return open;
            }
        }
        return null;
    }

    private static @Nullable Boolean flag(@Nullable JsonElement value) {
        if (!(value instanceof JsonPrimitive primitive)) {
            return null;
        }
        return switch (primitive.getAsString().trim().toLowerCase(Locale.ROOT)) {
            case "1", "true", "on", "open", "opened" -> true;
            case "0", "false", "off", "closed", "close", "shut" -> false;
            default -> null;
        };
    }

    /**
     * Returns the value of the first of the given keys that is a number within the range, otherwise null.
     */
    private static @Nullable Double decimal(JsonObject values, String key, String compressedKey, double minimum,
            double maximum) {
        JsonElement value = values.has(key) ? values.get(key) : values.get(compressedKey);
        if (!(value instanceof JsonPrimitive primitive)) {
            return null;
        }
        try {
            double number = Double.parseDouble(primitive.getAsString().trim());
            return number >= minimum && number <= maximum ? number : null;
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static @Nullable Integer number(@Nullable JsonElement value, int maximum) {
        if (!(value instanceof JsonPrimitive primitive)) {
            return null;
        }
        try {
            int number = Integer.parseInt(primitive.getAsString().trim());
            return number >= 0 && number <= maximum ? number : null;
        } catch (NumberFormatException e) {
            return null;
        }
    }
}
