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

import static org.junit.jupiter.api.Assertions.*;

import java.util.List;
import java.util.Map;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.openhab.binding.xsense.internal.api.dto.XSenseApiDto.Device;
import org.openhab.binding.xsense.internal.api.dto.XSenseDeviceState;

import com.google.gson.JsonParser;

/**
 * Tests for {@link XSenseStationShadow}, all identifiers are made up.
 *
 * @author Andreas Rothstein - Initial contribution
 */
@NonNullByDefault
public class XSenseStationShadowTest {

    private static final XSenseDeviceState ALARM = new XSenseDeviceState(null, true, null, null, null, null, null, null,
            null, null);
    private static final XSenseDeviceState NO_ALARM = new XSenseDeviceState(null, false, null, null, null, null, null,
            null, null, null);
    private static final List<Device> DEVICES = List.of(device("sn1", "id1"), device("sn2", "id2"));

    private static Device device(String serial, String id) {
        Device device = new Device();
        device.deviceSn = serial;
        device.deviceId = id;
        return device;
    }

    private static Map<String, XSenseDeviceState> states(String reported, List<Device> devices) {
        return XSenseStationShadow.deviceStates(
                JsonParser.parseString("{\"state\":{\"reported\":" + reported + "}}").getAsJsonObject(), devices);
    }

    @ParameterizedTest
    @ValueSource(strings = { //
            "{\"devs\":{\"sn1\":{\"alarmStatus\":0},\"sn2\":{\"alarmStatus\":1}}}", //
            "{\"devs\":{\"id1\":{\"alarmStatus\":0},\"id2\":{\"alarmStatus\":1}}}", //
            "{\"sn1\":{\"alarmStatus\":0},\"sn2\":{\"alarmStatus\":1}}", //
            "{\"id1\":{\"alarmStatus\":0},\"devs\":{\"sn2\":{\"alarmStatus\":1}}}" })
    public void recordsAreAssignedBySerialNumberOrId(String reported) {
        assertEquals(Map.of("sn1", NO_ALARM, "sn2", ALARM), states(reported, DEVICES));
    }

    @Test
    public void recordsOfTheSameSensorAreMerged() {
        assertEquals(Map.of("sn1", ALARM), states("""
                {"id1":{"alarmStatus":1},"devs":{"sn1":{"alarmStatus":0}}}
                """, DEVICES));
    }

    @Test
    public void stationValuesAndUnknownSensorsAreIgnored() {
        assertEquals(Map.of(), states("""
                {"online":1,"alarmStatus":1,"wifi":{"alarmStatus":1},"devs":{"sn3":{"alarmStatus":1},"sn1":"x"}}
                """, DEVICES));
    }

    @Test
    public void keyNamingTwoSensorsIsIgnored() {
        assertEquals(Map.of("sn2", NO_ALARM), states("""
                {"sn1":{"alarmStatus":1},"sn2":{"alarmStatus":0}}
                """, List.of(device("sn1", "id1"), device("sn2", "sn1"))));
        assertEquals(Map.of("sn2", NO_ALARM), states("""
                {"sn1":{"alarmStatus":1},"idA":{"alarmStatus":1},"sn2":{"alarmStatus":0}}
                """, List.of(device("sn1", "idA"), device("sn1", "idB"), device("sn2", "id2"))));
    }

    private static Map<String, Boolean> selfTestResults(String reported) {
        return XSenseStationShadow.selfTestResults(
                JsonParser.parseString("{\"state\":{\"reported\":" + reported + "}}").getAsJsonObject(), DEVICES);
    }

    @ParameterizedTest
    @ValueSource(strings = { "{\"id1\":{\"deviceSN\":\"sn1\",\"selfTest\":\"0\"}}",
            "{\"devs\":{\"sn1\":{\"selfTest\":\"successful\"}}}", "{\"deviceSN\":\"sn1\",\"selfTest\":0}",
            "{\"sn1\":{\"selfTestCoFault\":\"0\",\"selfTestSmokeFault\":\"0\"}}" })
    public void passedSelfTestIsRecognized(String reported) {
        assertEquals(Map.of("sn1", true), selfTestResults(reported));
    }

    @ParameterizedTest
    @ValueSource(strings = { "{\"sn1\":{\"selfTest\":\"1\"}}", "{\"sn1\":{\"selfTest\":\"Failed\"}}",
            "{\"sn1\":{\"selfTestCoFault\":\"0\",\"selfTestSmokeFault\":\"1\"}}",
            "{\"sn1\":{\"selfTest\":\"0\",\"selfTestLowPower\":true}}" })
    public void failedSelfTestIsRecognized(String reported) {
        assertEquals(Map.of("sn1", false), selfTestResults(reported));
    }

    @ParameterizedTest
    @ValueSource(strings = { "{\"sn1\":{\"selfTest\":\"7\"}}", "{\"sn1\":{\"selfTest\":null}}",
            "{\"sn1\":{\"selfTest\":{}}}", "{\"sn1\":{\"time\":\"20260711120000\"}}",
            "{\"sn1\":{\"selfTestSmokeFault\":\"unknown\"}}", "{\"sn3\":{\"selfTest\":\"0\"}}",
            "{\"deviceSN\":\"sn3\",\"selfTest\":\"0\"}" })
    public void unknownSelfTestResultIsNotReported(String reported) {
        assertEquals(Map.of(), selfTestResults(reported));
    }

    @ParameterizedTest
    @ValueSource(strings = { "{}", "{\"state\":null}", "{\"state\":[]}", "{\"state\":{\"reported\":null}}",
            "{\"state\":{\"reported\":{\"devs\":[]}}}",
            "{\"state\":{\"desired\":{\"devs\":{\"sn1\":{\"alarmStatus\":1}}}}}" })
    public void shadowWithoutReportedStateHasNoDeviceStates(String shadow) {
        assertEquals(Map.of(),
                XSenseStationShadow.deviceStates(JsonParser.parseString(shadow).getAsJsonObject(), DEVICES));
    }
}
