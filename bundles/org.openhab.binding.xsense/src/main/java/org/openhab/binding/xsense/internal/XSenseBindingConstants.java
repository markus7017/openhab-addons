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
package org.openhab.binding.xsense.internal;

import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.openhab.core.thing.ThingTypeUID;

/**
 * The {@link XSenseBindingConstants} class defines common constants, which are
 * used across the whole binding.
 *
 * @author Markus Michels - Initial contribution
 */
@NonNullByDefault
public class XSenseBindingConstants {

    public static final String BINDING_ID = "xsense";

    // Bridge Thing Type UIDs
    public static final ThingTypeUID THING_TYPE_ACCOUNT = new ThingTypeUID(BINDING_ID, "account");
    public static final ThingTypeUID THING_TYPE_HOME = new ThingTypeUID(BINDING_ID, "home");
    public static final ThingTypeUID THING_TYPE_STATION = new ThingTypeUID(BINDING_ID, "station");

    // Sensor Thing Type UIDs
    public static final ThingTypeUID THING_TYPE_SMOKE = new ThingTypeUID(BINDING_ID, "smoke");
    public static final ThingTypeUID THING_TYPE_CO = new ThingTypeUID(BINDING_ID, "co");
    public static final ThingTypeUID THING_TYPE_SMOKECO = new ThingTypeUID(BINDING_ID, "smokeco");
    public static final ThingTypeUID THING_TYPE_HEAT = new ThingTypeUID(BINDING_ID, "heat");
    public static final ThingTypeUID THING_TYPE_WATER = new ThingTypeUID(BINDING_ID, "water");
    public static final ThingTypeUID THING_TYPE_THERMOHYGRO = new ThingTypeUID(BINDING_ID, "thermohygro");

    // Security-accessory Thing Type UIDs
    public static final ThingTypeUID THING_TYPE_LISTENER = new ThingTypeUID(BINDING_ID, "listener");
    public static final ThingTypeUID THING_TYPE_DRIVEWAY = new ThingTypeUID(BINDING_ID, "driveway");
    public static final ThingTypeUID THING_TYPE_MAILBOX = new ThingTypeUID(BINDING_ID, "mailbox");
    public static final ThingTypeUID THING_TYPE_DOOR = new ThingTypeUID(BINDING_ID, "door");
    public static final ThingTypeUID THING_TYPE_MOTION = new ThingTypeUID(BINDING_ID, "motion");
    public static final ThingTypeUID THING_TYPE_STROBE = new ThingTypeUID(BINDING_ID, "strobe");
    public static final ThingTypeUID THING_TYPE_KEYPAD = new ThingTypeUID(BINDING_ID, "keypad");

    public static final Set<ThingTypeUID> SENSOR_THING_TYPES = Set.of(THING_TYPE_SMOKE, THING_TYPE_CO,
            THING_TYPE_SMOKECO, THING_TYPE_HEAT, THING_TYPE_WATER, THING_TYPE_THERMOHYGRO, THING_TYPE_LISTENER,
            THING_TYPE_DRIVEWAY, THING_TYPE_MAILBOX, THING_TYPE_DOOR, THING_TYPE_MOTION, THING_TYPE_STROBE,
            THING_TYPE_KEYPAD);

    public static final Set<ThingTypeUID> SUPPORTED_THING_TYPES = Stream
            .concat(Stream.of(THING_TYPE_ACCOUNT, THING_TYPE_HOME, THING_TYPE_STATION), SENSOR_THING_TYPES.stream())
            .collect(Collectors.toUnmodifiableSet());

    /**
     * Maps the X-Sense device type (model code as reported by the cloud API) to the thing type.
     * Models not listed here are reported by the discovery service as unsupported.
     */
    private static final Map<String, ThingTypeUID> DEVICE_TYPE_TO_THING_TYPE = Map.ofEntries(
            Map.entry("XS01-M", THING_TYPE_SMOKE), //
            Map.entry("XS0B-MR", THING_TYPE_SMOKE), //
            Map.entry("XS0F-PMA", THING_TYPE_SMOKE), //
            Map.entry("XS0X-MN", THING_TYPE_SMOKE), //
            Map.entry("XS0AD-MN", THING_TYPE_SMOKE), //
            Map.entry("XP02S-MR", THING_TYPE_SMOKE), //
            Map.entry("SD11-MR", THING_TYPE_SMOKE), //
            Map.entry("SD19-MN", THING_TYPE_SMOKE), //
            Map.entry("SK0Z-3S", THING_TYPE_SMOKE), //
            Map.entry("XS0D-MR", THING_TYPE_SMOKE), //
            Map.entry("XC0C-MR", THING_TYPE_CO), //
            Map.entry("XC0M-MR", THING_TYPE_CO), //
            Map.entry("XC01-M", THING_TYPE_CO), //
            Map.entry("SC07-MR", THING_TYPE_SMOKECO), //
            Map.entry("XP0H-MR", THING_TYPE_SMOKECO), //
            Map.entry("XP0P-MR", THING_TYPE_SMOKECO), //
            Map.entry("SC01-MN", THING_TYPE_SMOKECO), //
            Map.entry("SC01-MR", THING_TYPE_SMOKECO), //
            Map.entry("CB0T-3B", THING_TYPE_SMOKECO), //
            Map.entry("CB0Z-3S", THING_TYPE_SMOKECO), //
            Map.entry("XP0A-MR", THING_TYPE_SMOKECO), //
            Map.entry("XH02-M", THING_TYPE_HEAT), //
            Map.entry("SWS51", THING_TYPE_WATER), //
            Map.entry("SWS54", THING_TYPE_WATER), //
            Map.entry("SWS0A", THING_TYPE_WATER), //
            Map.entry("STH51", THING_TYPE_THERMOHYGRO), //
            Map.entry("STH0A", THING_TYPE_THERMOHYGRO), //
            Map.entry("STH0B", THING_TYPE_THERMOHYGRO), //
            Map.entry("SAL51", THING_TYPE_LISTENER), //
            Map.entry("SAL100", THING_TYPE_LISTENER), //
            Map.entry("SDA51", THING_TYPE_DRIVEWAY), //
            Map.entry("SMA51", THING_TYPE_MAILBOX), //
            Map.entry("SMA0A", THING_TYPE_MAILBOX), //
            Map.entry("SMA11", THING_TYPE_MAILBOX), //
            Map.entry("SDS0A", THING_TYPE_DOOR), //
            Map.entry("SES01", THING_TYPE_DOOR), //
            Map.entry("SMS0A", THING_TYPE_MOTION), //
            Map.entry("SSL51", THING_TYPE_STROBE), //
            Map.entry("SKP01", THING_TYPE_KEYPAD), //
            Map.entry("SKP0A", THING_TYPE_KEYPAD));

    // Device type of the SBS50 base station as reported in the station "category" field
    public static final String STATION_TYPE_SBS50 = "SBS50";

    // Thing configuration parameters
    public static final String CONFIG_DEVICE_SN = "deviceSn";
    public static final String CONFIG_HOUSE_ID = "houseId";
    public static final String CONFIG_STATION_SN = "stationSn";

    // Thing properties
    public static final String PROPERTY_HOUSE_ID = "houseId";
    public static final String PROPERTY_HOUSE_NAME = "houseName";
    public static final String PROPERTY_ROOM_NAME = "roomName";
    public static final String PROPERTY_UNIQUE_ID = "uniqueId";

    // Channels
    public static final String CHANNEL_PATH = "info#path";
    public static final String CHANNEL_BATTERY = "device#battery";
    public static final String CHANNEL_LOW_BATTERY = "device#lowBattery";
    public static final String CHANNEL_SIGNAL = "device#signal";
    public static final String CHANNEL_ALARM = "alarm#alarm";
    public static final String CHANNEL_ALARM_SMOKE = "alarm#smoke";
    public static final String CHANNEL_ALARM_CO = "alarm#co";
    public static final String CHANNEL_SMOKE_FAULT = "alarm#smokeFault";
    public static final String CHANNEL_CO_FAULT = "alarm#coFault";
    public static final String CHANNEL_ALARM_HEAT = "alarm#heat";
    public static final String CHANNEL_ALARM_WATER = "alarm#water";
    public static final String CHANNEL_CO_PPM = "alarm#coPpm";
    public static final String CHANNEL_CONTACT = "sensor#contact";
    public static final String CHANNEL_MOTION = "sensor#motion";
    public static final String CHANNEL_ARMED = "sensor#armed";
    public static final String CHANNEL_TEMPERATURE = "sensor#temperature";
    public static final String CHANNEL_HUMIDITY = "sensor#humidity";
    public static final String CHANNEL_MUTE = "control#mute";
    public static final String CHANNEL_MUTE_ALL = "control#muteAll";
    public static final String CHANNEL_SELF_TEST = "control#selfTest";
    public static final String CHANNEL_SELF_TEST_RESULT = "control#selfTestResult";
    public static final String XSENSE_SELF_TEST_PASSED = "PASSED";
    public static final String XSENSE_SELF_TEST_FAILED = "FAILED";
    public static final String CHANNEL_EVENT = "events#event";
    public static final String CHANNEL_SAFE_MODE = "security#safeMode";

    /**
     * Returns the thing type for an X-Sense model code or null for unsupported models.
     */
    public static @Nullable ThingTypeUID thingTypeForDeviceType(String deviceType) {
        return DEVICE_TYPE_TO_THING_TYPE.get(deviceType);
    }
}
