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

import java.time.Instant;
import java.util.List;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.openhab.binding.xsense.internal.api.XSenseShadowRequests.ShadowUpdate;

/**
 * Tests for {@link XSenseShadowRequests}.
 *
 * @author Markus Michels - Initial contribution
 */
@NonNullByDefault
public class XSenseShadowRequestsTest {

    @Test
    public void appModeMatchesAppPayloadVerbatim() {
        assertEquals(
                new ShadowUpdate("2nd_appmode", "{\"state\":{\"desired\":{\"shadow\":\"appMode\",\"safeMode\":\"Away\","
                        + "\"stationSN\":\"12345678\",\"source\":\"1\",\"forceArm\":\"0\",\"userId\":\"user-abc\","
                        + "\"userParam\":\"source=1\"}}}"),
                XSenseShadowRequests.appMode(XSenseSafeMode.AWAY, "12345678", "user-abc"));
    }

    private static final String MUTE_TIME = ",\"time\":\"20260101123000\"";

    @ParameterizedTest
    @CsvSource(quoteCharacter = '`', value = { //
            "XS01-M,2nd_appmute,appMute,`,\"muteType\":\"0\"`", //
            "XS0B-MR,2nd_appmute,app2ndMute,`,\"userParam\":\"source=1\",\"muteType\":\"0\"`",
            "XC01-M,2nd_appmute,appCoMute,`,\"muteType\":\"0\"`",
            "SC07-MR,2nd_appmute,appSc07mrMute,`,\"userParam\":\"source=1\",\"muteType\":\"0\"`",
            "XP0A-MR,2nd_appmute,appXp0amrMute,`,\"userParam\":\"source=1\",\"muteType\":\"0\"`",
            "XH02-M,2nd_appmute,appXh02mMute,`,\"userParam\":\"source=1\",\"muteType\":\"0\"`",
            "SWS51,2nd_appwater,appWater,`,\"silenceTime\":\"\",\"setType\":\"0\"`",
            "SAL51,2nd_appmute,appListener,`,\"muteType\":\"0\"`", "SDA51,2nd_driveway,appDriveway,`,\"mute\":\"1\"`",
            "SMA51,2nd_appmailmute,appMailMute,`,\"muteType\":\"1\"`",
            "SC01-MR,2nd_appmute,app2ndMute,`,\"userParam\":\"source=1\",\"muteType\":\"0\"`",
            "CB0T-3B,2nd_appmute,appXp0amrMute,`,\"userParam\":\"source=1\",\"muteType\":\"0\"`",
            "SD11-MR,2nd_appmute,appMute,`,\"muteType\":\"0\"`",
            "XC0C-MR,2nd_appmute,app2ndMute,`,\"muteType\":\"0\"`" })
    public void muteMatchesAppPayloadVerbatim(String model, String shadowName, String shadow, String extra) {
        assertEquals(
                new ShadowUpdate(shadowName,
                        "{\"state\":{\"desired\":{\"deviceSN\":\"87654321\",\"shadow\":\"" + shadow
                                + "\",\"stationSN\":\"12345678\",\"userId\":\"user-abc\"" + MUTE_TIME + extra + "}}}"),
                XSenseShadowRequests.mute(model, "12345678", "87654321", "user-abc",
                        Instant.parse("2026-01-01T12:30:00Z")));
    }

    @Test
    public void muteOfXc0mMrHasNoTime() {
        assertEquals(new ShadowUpdate("2nd_appmute",
                "{\"state\":{\"desired\":{\"deviceSN\":\"87654321\",\"shadow\":\"app2ndMute\",\"stationSN\":\"12345678\","
                        + "\"userId\":\"user-abc\",\"muteType\":\"0\"}}}"),
                XSenseShadowRequests.mute("XC0M-MR", "12345678", "87654321", "user-abc", Instant.EPOCH));
    }

    @ParameterizedTest
    @CsvSource(quoteCharacter = '`', value = { //
            "XS01-M,appSelfTest,`,\"userParam\":\"source=1\"`", //
            "XS0B-MR,app2ndSelfTest,`,\"userParam\":\"source=1\"`", //
            "SKP0A,app2ndSelfTest,`,\"userParam\":\"source=1\"`", //
            "XC01-M,appCoSelfTest,``", //
            "XH02-M,appXh02mSelfTest,`,\"userParam\":\"source=1\"`", //
            "SWS51,waterSelfTest,``", //
            "SWS0A,waterSelfTest,`,\"userParam\":\"source=1\"`", //
            "SAL51,listenerSelfTest,``", //
            "STH51,thSelfTest,``", //
            "XC0M-MR,app2ndSelfTest,`,\"userParam\":\"source=1\"`" })
    public void selfTestMatchesAppPayloadVerbatim(String model, String shadow, String extra) {
        assertEquals(
                new ShadowUpdate("2nd_selftest_87654321",
                        "{\"state\":{\"desired\":{\"deviceSN\":\"87654321\",\"shadow\":\"" + shadow
                                + "\",\"stationSN\":\"12345678\",\"userId\":\"user-abc\",\"time\":\"1767225600000\""
                                + extra + "}}}"),
                XSenseShadowRequests.selfTest(model, "12345678", "87654321", "user-abc",
                        Instant.parse("2026-01-01T00:00:00Z")));
    }

    @Test
    public void temperatureDataMatchesAppPayloadVerbatim() {
        assertEquals(
                new ShadowUpdate("2nd_apptempdata",
                        "{\"state\":{\"desired\":{\"shadow\":\"appTempData\",\"deviceSN\":[\"00000001\",\"00000002\"],"
                                + "\"source\":\"1\",\"report\":\"1\",\"reportDst\":\"1\",\"timeoutM\":\"6\","
                                + "\"userId\":\"user-abc\",\"time\":\"20260101123000\",\"stationSN\":\"12345678\"}}}"),
                XSenseShadowRequests.temperatureData("12345678", List.of("00000001", "00000002"), "user-abc", 6,
                        Instant.parse("2026-01-01T12:30:00Z")));
    }

    @Test
    public void selfTestIsNullForUnsupportedModel() {
        assertNull(XSenseShadowRequests.selfTest("SDA51", "12345678", "87654321", "user-abc", Instant.EPOCH));
    }

    @Test
    public void muteIsNullForUnsupportedModel() {
        assertNull(XSenseShadowRequests.mute("SDS0A", "12345678", "87654321", "user-abc", Instant.EPOCH));
        // The app mutes it only after a proximity check
        assertNull(XSenseShadowRequests.mute("XS0AD-MN", "12345678", "87654321", "user-abc", Instant.EPOCH));
    }
}
