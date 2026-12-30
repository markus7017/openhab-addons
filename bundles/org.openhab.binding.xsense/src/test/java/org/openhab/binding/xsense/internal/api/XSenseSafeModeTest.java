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

import java.util.Locale;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;

/**
 * Tests for {@link XSenseSafeMode}.
 *
 * @author Markus Michels - Initial contribution
 */
@NonNullByDefault
public class XSenseSafeModeTest {

    @ParameterizedTest
    @CsvSource({ "Disarmed,DISARMED", "disarm,DISARMED", "off,DISARMED", "0,DISARMED", "HOME,HOME", "' home ',HOME",
            "away,AWAY", "vacation,", "'',", "," })
    public void fromCloudToleratesCasingAndSynonyms(@Nullable String value, @Nullable XSenseSafeMode mode) {
        assertEquals(mode, XSenseSafeMode.fromCloud(value));
    }

    @ParameterizedTest
    @CsvSource({ "Disarmed,DISARMED", "HOME,HOME", "' home ',HOME", "away,AWAY", "ON,", "armed,", "''," })
    public void fromCommandAcceptsOnlyChannelValues(String command, @Nullable XSenseSafeMode mode) {
        assertEquals(mode, XSenseSafeMode.fromCommand(command));
    }

    @ParameterizedTest
    @EnumSource
    public void valuesRoundTrip(XSenseSafeMode mode) {
        assertEquals(mode, XSenseSafeMode.fromCloud(mode.getValue()));
        assertEquals(mode, XSenseSafeMode.fromCommand(mode.getValue()));
        assertEquals(mode, XSenseSafeMode.fromCommand(mode.getValue().toUpperCase(Locale.ROOT)));
    }
}
