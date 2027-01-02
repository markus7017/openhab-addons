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

import static org.junit.jupiter.api.Assertions.*;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import com.google.gson.JsonParser;

/**
 * Tests for {@link XSenseDeviceState}.
 *
 * @author Andreas Rothstein - Initial contribution
 */
@NonNullByDefault
public class XSenseDeviceStateTest {

    private static XSenseDeviceState state(String json) {
        return XSenseDeviceState.of(JsonParser.parseString(json).getAsJsonObject());
    }

    @Test
    public void valuesAreReadFromTheRecordAndItsStatusObject() {
        assertEquals(new XSenseDeviceState(true, false, 3, 2, 12, null, null, null, null, null), state("""
                {"online":"1","batInfo":"3","rfLevel":2,"status":{"alarmStatus":"0","coPpm":"12"}}
                """));
    }

    @Test
    public void updateReplacesOnlyTheReportedValues() {
        XSenseDeviceState current = new XSenseDeviceState(true, true, 3, 2, 80, null, null, null, 21.5, null);
        XSenseDeviceState update = new XSenseDeviceState(null, false, null, 1, null, null, null, null, null, 50.0);

        assertEquals(new XSenseDeviceState(true, false, 3, 1, 80, null, null, null, 21.5, 50.0),
                current.update(update));
    }

    @Test
    public void thermoHygrometersReportTemperatureAndHumidity() {
        assertEquals(new XSenseDeviceState(null, null, 3, null, null, null, null, null, 21.5, 48.0), state("""
                {"batInfo":"3","b":"21.5","c":"48"}
                """));
        assertEquals(new XSenseDeviceState(null, null, null, null, null, null, null, null, -3.2, null), state("""
                {"temperature":-3.2,"humidity":"101"}
                """));
    }

    @Test
    public void securityAccessoriesReportTheirAlarmAndArmedState() {
        assertEquals(new XSenseDeviceState(null, true, 2, 1, null, null, null, null, null, null), state("""
                {"isAlarm":"1","batInfo":"2","rfLevel":"1"}
                """));
        assertEquals(new XSenseDeviceState(null, null, null, null, null, null, null, true, null, null), state("""
                {"isArmed":"1"}
                """));
    }

    @ParameterizedTest
    @CsvSource({ "0,false", "1,true", "3,true", "'\"0\"',false", "'\"1\"',true", "false,false", "true,true" })
    public void anyAlarmCodeExceptZeroIsAnAlarm(String code, boolean alarm) {
        assertEquals(alarm, state("{\"alarmStatus\":" + code + "}").alarm());
        assertEquals(alarm, state("{\"isAlarm\":" + code + "}").alarm());
    }

    @ParameterizedTest
    @CsvSource({ "0,false", "1,true", "'\"off\"',false", "'\"on\"',true", "false,false", "true,true" })
    public void onlineFlagIsReadInAllSpellings(String value, boolean online) {
        assertEquals(online, state("{\"online\":" + value + "}").online());
        assertEquals(online, state("{\"onLine\":" + value + "}").online());
        assertEquals(online, state("{\"status\":{\"onLine\":" + value + "}}").online());
    }

    @ParameterizedTest
    @ValueSource(strings = { "{\"isOpen\":\"1\"}", "{\"a\":\"1\"}", "{\"status\":\"open\"}",
            "{\"status\":{\"doorStatus\":1}}" })
    public void openStateIsReadFromAllKnownKeys(String json) {
        assertEquals(true, state(json).open());
    }

    @Test
    public void motionIsRead() {
        assertEquals(true, state("{\"isMoved\":\"1\"}").motion());
        assertEquals(false, state("{\"status\":{\"isMoved\":0}}").motion());
    }

    @ParameterizedTest
    @ValueSource(strings = { "{}", "{\"alarmStatus\":null,\"online\":{},\"batInfo\":[]}",
            "{\"alarmStatus\":\"\",\"online\":\"x\",\"batInfo\":\"x\",\"rfLevel\":\"x\",\"coPpm\":\"x\"}",
            "{\"alarmStatus\":-1,\"online\":2,\"batInfo\":4,\"rfLevel\":-1,\"coPpm\":-1}",
            "{\"alarmStatus\":1.5,\"batInfo\":2.5,\"coPpm\":99999999999}" })
    public void unusableValuesAreIgnored(String json) {
        assertEquals(XSenseDeviceState.XSENSE_STATE_EMPTY, state(json));
    }

    @Test
    public void mergeCompletesMissingValues() {
        XSenseDeviceState a = new XSenseDeviceState(true, null, 3, null, 5, null, false, null, null, null);
        XSenseDeviceState b = new XSenseDeviceState(null, false, 3, 1, null, true, null, false, null, null);
        XSenseDeviceState merged = new XSenseDeviceState(true, false, 3, 1, 5, true, false, false, null, null);
        assertEquals(merged, a.merge(b));
        assertEquals(merged, b.merge(a));
    }

    @Test
    public void mergeKeepsTheMoreCriticalValue() {
        XSenseDeviceState a = new XSenseDeviceState(true, true, 3, 1, 0, false, true, true, null, null);
        XSenseDeviceState b = new XSenseDeviceState(false, false, 1, 2, 80, true, false, false, null, null);
        XSenseDeviceState merged = new XSenseDeviceState(false, true, 1, 1, 80, true, true, true, null, null);
        assertEquals(merged, a.merge(b));
        assertEquals(merged, b.merge(a));
    }
}
