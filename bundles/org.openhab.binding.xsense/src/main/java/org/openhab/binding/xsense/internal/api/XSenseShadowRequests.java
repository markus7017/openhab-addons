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

import org.eclipse.jdt.annotation.NonNullByDefault;

/**
 * The {@link XSenseShadowRequests} provides the names by which the AWS IoT device shadows of a
 * base station are addressed.
 *
 * @author Markus Michels - Initial contribution
 */
@NonNullByDefault
public class XSenseShadowRequests {

    private XSenseShadowRequests() {
    }

    /**
     * Returns the shadow thing name of a station: device type prefix + serial number (e.g.
     * "SBS50" + station SN), as used in the shadow REST path and MQTT topics.
     */
    public static String stationThingName(String category, String stationSn) {
        return category + stationSn;
    }
}
