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
 * State of a smoke detector as published by its base station to the local MQTT broker. A value is null while it is
 * unknown.
 *
 * @param online whether the detector is connected to the base station
 * @param smokeAlarm whether the detector reports a smoke alarm
 * @param smokeAlarmTime when that report was received ({@link System#nanoTime()}), meaningless without a value
 *
 * @author Markus Michels - Initial contribution
 */
@NonNullByDefault
public record XSenseLocalState(@Nullable Boolean online, @Nullable Boolean smokeAlarm, long smokeAlarmTime) {

    public static final XSenseLocalState UNKNOWN = new XSenseLocalState(null, null, 0);
}
