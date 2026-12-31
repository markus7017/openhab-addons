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

import static org.junit.jupiter.api.Assertions.*;
import static org.openhab.binding.xsense.internal.XSenseBindingConstants.*;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.openhab.core.thing.ThingTypeUID;

/**
 * Tests for {@link XSenseBindingConstants}.
 *
 * @author Markus Michels - Initial contribution
 */
@NonNullByDefault
public class XSenseBindingConstantsTest {

    @ParameterizedTest
    @CsvSource({ "XS01-M,smoke", "XS0B-MR,smoke", "XS0D-MR,smoke", "XC01-M,co", "SC07-MR,smokeco", "XP0A-MR,smokeco",
            "XH02-M,heat", "SWS51,water", "SWS54,water", "SWS0A,water", "STH51,thermohygro", "STH0A,thermohygro",
            "STH0B,thermohygro", "SAL51,listener", "SAL100,listener", "SDA51,driveway", "SMA51,mailbox",
            "SMA11,mailbox", "SDS0A,door", "SES01,door", "SMS0A,motion", "SSL51,strobe", "SKP0A,keypad",
            "XS0F-PMA,smoke", "SD19-MN,smoke", "XC0M-MR,co", "SC01-MR,smokeco", "CB0Z-3S,smokeco", "SMA0A,mailbox",
            "SKP01,keypad" })
    public void deviceTypesMapToSensorThingTypes(String deviceType, String thingTypeId) {
        ThingTypeUID thingTypeUID = new ThingTypeUID(BINDING_ID, thingTypeId);
        assertEquals(thingTypeUID, thingTypeForDeviceType(deviceType));
        assertTrue(SENSOR_THING_TYPES.contains(thingTypeUID));
    }

    @Test
    public void unsupportedDeviceTypeReturnsNull() {
        assertNull(thingTypeForDeviceType(STATION_TYPE_SBS50));
        assertNull(thingTypeForDeviceType("XS01"));
        // Wi-Fi model, reaches the cloud without a base station
        assertNull(thingTypeForDeviceType("CB0T-4B"));
        assertNull(thingTypeForDeviceType(""));
    }

    @Test
    public void supportedThingTypesContainAllSensorAndBridgeTypes() {
        assertTrue(SUPPORTED_THING_TYPES.containsAll(SENSOR_THING_TYPES));
        assertTrue(SUPPORTED_THING_TYPES.contains(THING_TYPE_ACCOUNT));
        assertTrue(SUPPORTED_THING_TYPES.contains(THING_TYPE_HOME));
        assertTrue(SUPPORTED_THING_TYPES.contains(THING_TYPE_STATION));
        assertEquals(SENSOR_THING_TYPES.size() + 3, SUPPORTED_THING_TYPES.size());
    }
}
