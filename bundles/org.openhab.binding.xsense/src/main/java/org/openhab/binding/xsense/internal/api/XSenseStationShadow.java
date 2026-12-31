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
package org.openhab.binding.xsense.internal.api;

import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.openhab.binding.xsense.internal.api.dto.XSenseApiDto.Device;
import org.openhab.binding.xsense.internal.api.dto.XSenseDeviceState;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

/**
 * The {@link XSenseStationShadow} assigns the sensor states of a base station shadow to the sensors of the station.
 *
 * The records are located in the "devs" object of the reported state or directly in the reported state. Their key is
 * either the serial number or the id of the sensor.
 *
 * @author Andreas Rothstein - Initial contribution
 */
@NonNullByDefault
public class XSenseStationShadow {

    /** Named shadow the station reports the state of its sensors in. */
    public static final String SHADOW_NAME_MAIN_PAGE = "2nd_mainpage";

    private XSenseStationShadow() {
    }

    /**
     * Returns the reported states by sensor serial number. Sensors without a report are not contained.
     *
     * A key naming more than one sensor is ignored, because an alarm must not show up at the wrong sensor.
     */
    public static Map<String, XSenseDeviceState> deviceStates(JsonObject shadow, Collection<Device> devices) {
        Map<String, String> serialByKey = new HashMap<>();
        Set<String> ambiguousKeys = new HashSet<>();
        for (Device device : devices) {
            String serial = device.deviceSn;
            if (serial == null || serial.isBlank()) {
                continue;
            }
            Set<String> keys = new HashSet<>(List.of(serial));
            String id = device.deviceId;
            if (id != null && !id.isBlank()) {
                keys.add(id);
            }
            for (String key : keys) {
                if (serialByKey.containsKey(key)) {
                    ambiguousKeys.add(key);
                }
                serialByKey.put(key, serial);
            }
        }
        serialByKey.keySet().removeAll(ambiguousKeys);
        serialByKey.values().removeAll(ambiguousKeys);

        Map<String, XSenseDeviceState> states = new HashMap<>();
        JsonObject reported = child(child(shadow, "state"), "reported");
        collect(reported, serialByKey, states);
        collect(child(reported, "devs"), serialByKey, states);
        return states;
    }

    private static void collect(@Nullable JsonObject records, Map<String, String> serialByKey,
            Map<String, XSenseDeviceState> states) {
        if (records == null) {
            return;
        }
        for (Map.Entry<String, JsonElement> entry : records.entrySet()) {
            String serial = serialByKey.get(entry.getKey());
            if (serial != null && entry.getValue() instanceof JsonObject record) {
                states.merge(serial, XSenseDeviceState.of(record), XSenseDeviceState::merge);
            }
        }
    }

    private static @Nullable JsonObject child(@Nullable JsonObject parent, String name) {
        return parent != null && parent.get(name) instanceof JsonObject object ? object : null;
    }
}
