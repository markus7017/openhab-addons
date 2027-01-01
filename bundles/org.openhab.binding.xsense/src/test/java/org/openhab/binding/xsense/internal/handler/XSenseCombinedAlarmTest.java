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
package org.openhab.binding.xsense.internal.handler;

import static org.junit.jupiter.api.Assertions.*;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.junit.jupiter.api.Test;
import org.openhab.binding.xsense.internal.mqtt.XSenseLocalState;

/**
 * Tests which source decides on the smoke alarm in {@link XSenseCombinedAlarm}.
 *
 * @author Markus Michels - Initial contribution
 */
@NonNullByDefault
public class XSenseCombinedAlarmTest {

    private final XSenseCombinedAlarm alarm = new XSenseCombinedAlarm();

    private void local(@Nullable Boolean value, long time) {
        alarm.updateLocal(new XSenseLocalState(value != null ? true : null, value, time));
    }

    @Test
    public void onlyTheCloudCountsWithoutLocalMqtt() {
        assertNull(alarm.get());
        for (Boolean value : new @Nullable Boolean[] { true, false, null, true, null }) {
            alarm.updateCloud(value, 1);
            assertEquals(value, alarm.get());
        }
    }

    @Test
    public void localAlarmIsNotClearedByTheCloud() {
        alarm.updateCloud(false, 1);
        local(true, 2);
        assertEquals(true, alarm.get());
        alarm.updateCloud(false, 3);
        assertEquals(true, alarm.get());
        alarm.updateCloud(null, 4);
        assertEquals(true, alarm.get());
        local(false, 5);
        assertEquals(false, alarm.get());
    }

    @Test
    public void localAllClearEndsAnOlderCloudAlarm() {
        local(false, 1);
        alarm.updateCloud(true, 2);
        assertEquals(true, alarm.get(), "the cloud can raise the alarm too");

        local(false, 3);
        assertEquals(false, alarm.get());
        alarm.updateCloud(true, 4);
        assertEquals(false, alarm.get(), "repeated cloud alarm");
        alarm.updateCloud(null, 5);
        alarm.updateCloud(true, 6);
        assertEquals(false, alarm.get(), "repeated after a missing value");

        alarm.updateCloud(false, 7);
        alarm.updateCloud(true, 8);
        assertEquals(true, alarm.get(), "new cloud alarm");
    }

    @Test
    public void cloudCountsAgainWhenTheLocalValueIsLost() {
        alarm.updateCloud(false, 1);
        local(true, 2);
        local(null, 0);
        assertNull(alarm.get(), "the cloud value is older than the local alarm");
        alarm.updateCloud(false, 3);
        assertEquals(false, alarm.get());

        alarm.updateCloud(true, 4);
        local(false, 5);
        local(null, 0);
        assertNull(alarm.get(), "the cloud alarm is older than the local all-clear");
        alarm.updateCloud(true, 6);
        assertEquals(true, alarm.get());
    }

    @Test
    public void cloudAllClearIsNotReliableForADisconnectedDetector() {
        alarm.updateLocal(new XSenseLocalState(false, null, 0));
        alarm.updateCloud(false, 1);
        assertNull(alarm.get());
        alarm.updateCloud(true, 2);
        assertEquals(true, alarm.get());
    }

    @Test
    public void timesMayOverflow() {
        alarm.updateCloud(true, Long.MAX_VALUE);
        local(false, Long.MIN_VALUE);
        assertEquals(false, alarm.get());
    }
}
