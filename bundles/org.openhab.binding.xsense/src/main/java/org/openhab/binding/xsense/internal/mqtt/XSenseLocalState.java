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
package org.openhab.binding.xsense.internal.mqtt;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;

/**
 * State of a smoke or CO detector as published by its base station to the local MQTT broker. A value is null while it
 * is unknown.
 *
 * @param online whether the detector is connected to the base station
 * @param alarm whether the detector reports a smoke or CO alarm, depending on its kind
 * @param alarmTime when that report was received ({@link System#nanoTime()}), meaningless without a value
 * @param coPpm the carbon monoxide concentration in ppm, always null for a smoke detector
 * @param fault whether the detector reports a fault of its smoke or CO sensor, depending on its kind
 *
 * @author Markus Michels - Initial contribution
 */
@NonNullByDefault
public record XSenseLocalState(@Nullable Boolean online, @Nullable Boolean alarm, long alarmTime,
        @Nullable Double coPpm, @Nullable Boolean fault) {

    public static final XSenseLocalState XSENSE_LOCAL_STATE_UNKNOWN = new XSenseLocalState(null, null, 0, null, null);

    /**
     * Creates the state without a fault state.
     */
    public XSenseLocalState(@Nullable Boolean online, @Nullable Boolean alarm, long alarmTime, @Nullable Double coPpm) {
        this(online, alarm, alarmTime, coPpm, null);
    }

    /**
     * Creates the state without a CO level and a fault state.
     */
    public XSenseLocalState(@Nullable Boolean online, @Nullable Boolean alarm, long alarmTime) {
        this(online, alarm, alarmTime, null, null);
    }
}
