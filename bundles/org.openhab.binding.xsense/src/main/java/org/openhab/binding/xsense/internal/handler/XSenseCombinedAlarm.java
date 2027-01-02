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

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.openhab.binding.xsense.internal.mqtt.XSenseLocalState;

/**
 * Combines the smoke or CO alarm of a detector as reported by the cloud and by the local MQTT broker.
 *
 * Each source can raise the alarm. While there is a current local value it decides on the all-clear, otherwise the
 * cloud value counts. All times are {@link System#nanoTime()} values. Not thread-safe.
 *
 * @author Markus Michels - Initial contribution
 */
@NonNullByDefault
class XSenseCombinedAlarm {

    private @Nullable Boolean cloudAlarm;
    private long cloudTime;
    // When the current cloud alarm was first seen, null after an all-clear of the cloud
    private @Nullable Long cloudAlarmSince;

    private XSenseLocalState local = XSenseLocalState.XSENSE_LOCAL_STATE_UNKNOWN;
    // The latest known local value, kept when it is no longer current
    private @Nullable Boolean lastLocalAlarm;
    private long lastLocalTime;

    /**
     * @param alarm the value reported by the cloud, null if there is none
     * @param time when the value was requested
     */
    void updateCloud(@Nullable Boolean alarm, long time) {
        cloudAlarm = alarm;
        cloudTime = time;
        if (Boolean.FALSE.equals(alarm)) {
            cloudAlarmSince = null;
        } else if (alarm != null && cloudAlarmSince == null) {
            cloudAlarmSince = time;
        }
    }

    void updateLocal(XSenseLocalState state) {
        local = state;
        Boolean alarm = state.alarm();
        if (alarm != null) {
            lastLocalAlarm = alarm;
            lastLocalTime = state.alarmTime();
        }
    }

    /**
     * Returns whether there is an alarm, or null without a reliable value.
     */
    @Nullable
    Boolean get() {
        Boolean cloud = cloudAlarm;
        Boolean localAlarm = local.alarm();
        if (localAlarm != null) {
            // An alarm the cloud keeps repeating since before the local all-clear is outdated
            Long since = cloudAlarmSince;
            return localAlarm || (Boolean.TRUE.equals(cloud) && since != null && since - lastLocalTime > 0);
        }
        if (cloud == null) {
            return null;
        }
        Boolean lastLocal = lastLocalAlarm;
        boolean outdated = lastLocal != null && !lastLocal.equals(cloud) && cloudTime - lastLocalTime < 0;
        boolean unreliableAllClear = !cloud && Boolean.FALSE.equals(local.online());
        return outdated || unreliableAllClear ? null : cloud;
    }
}
