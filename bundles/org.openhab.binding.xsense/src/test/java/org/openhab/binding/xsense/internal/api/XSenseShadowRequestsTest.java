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

    @ParameterizedTest
    @CsvSource(quoteCharacter = '`', value = { //
            "XS01-M,2nd_appmute,appMute,``", //
            "XC01-M,2nd_appmute,appCoMute,`,\"muteType\":\"1\"`",
            "SC07-MR,2nd_appmute,appSc07mrMute,`,\"muteType\":\"1\"`",
            "XP0A-MR,2nd_appmute,appXp0amrMute,`,\"muteType\":\"1\",\"userParam\":\"source=1\"`",
            "XH02-M,2nd_appmute,appXh02mMute,`,\"muteType\":\"1\",\"userParam\":\"source=1\"`",
            "SWS51,2nd_appwater,appWater,`,\"silenceTime\":\"\",\"setType\":\"0\"`",
            "SAL51,2nd_appmute,appListener,`,\"muteType\":\"1\"`", "SDA51,2nd_driveway,appDriveway,`,\"mute\":\"1\"`",
            "SMA51,2nd_appmailmute,appMailMute,`,\"muteType\":\"1\"`",
            "SC01-MR,2nd_appmute,app2ndMute,`,\"muteType\":\"0\",\"userParam\":\"source=1\"`",
            "CB0T-3B,2nd_appmute,appXp0amrMute,`,\"muteType\":\"0\",\"userParam\":\"source=1\"`",
            "SD11-MR,2nd_appmute,appMute,`,\"muteType\":\"0\"`",
            "XC0M-MR,2nd_appmute,app2ndMute,`,\"muteType\":\"0\"`" })
    public void muteMatchesAppPayloadVerbatim(String model, String shadowName, String shadow, String extra) {
        assertEquals(
                new ShadowUpdate(shadowName,
                        "{\"state\":{\"desired\":{\"deviceSN\":\"87654321\",\"shadow\":\"" + shadow
                                + "\",\"stationSN\":\"12345678\",\"userId\":\"user-abc\"" + extra + "}}}"),
                XSenseShadowRequests.mute(model, "12345678", "87654321", "user-abc"));
    }

    @Test
    public void muteIsNullForUnsupportedModel() {
        assertNull(XSenseShadowRequests.mute("SDS0A", "12345678", "87654321", "user-abc"));
        // The app mutes it only after a proximity check
        assertNull(XSenseShadowRequests.mute("XS0AD-MN", "12345678", "87654321", "user-abc"));
    }
}
