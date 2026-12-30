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
package org.openhab.binding.xsense.internal.config;

import java.util.Map;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;

/**
 * The {@link XSenseMqttConfiguration} contains the settings of the local MQTT broker, which are part of the binding
 * configuration.
 *
 * @param host host name or IP address, empty when local MQTT is not used
 * @param port port or 0 for the default port of the protocol
 * @param user user name, empty to connect without authentication
 * @param password password of the user
 * @param secure whether to connect using TLS
 *
 * @author Markus Michels - Initial contribution
 */
@NonNullByDefault
public record XSenseMqttConfiguration(String host, int port, String user, String password, boolean secure) {

    public static final XSenseMqttConfiguration DISABLED = new XSenseMqttConfiguration("", 0, "", "", false);

    private static final int MAX_PORT = 65535;

    /**
     * Reads the broker settings from the binding configuration. The values are strings when they come from a text file.
     */
    static XSenseMqttConfiguration fromConfig(Map<String, Object> properties) {
        return new XSenseMqttConfiguration(text(properties.get("mqttHost")).trim(), port(properties.get("mqttPort")),
                text(properties.get("mqttUser")).trim(), text(properties.get("mqttPassword")),
                Boolean.parseBoolean(text(properties.get("mqttSecure")).trim()));
    }

    public boolean isEnabled() {
        return !host.isEmpty();
    }

    private static String text(@Nullable Object value) {
        return value != null ? value.toString() : "";
    }

    private static int port(@Nullable Object value) {
        try {
            int port = value instanceof Number number ? number.intValue() : Integer.parseInt(text(value).trim());
            return port > 0 && port <= MAX_PORT ? port : 0;
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    /**
     * Omits the credentials, which the generated method would contain.
     */
    @Override
    public String toString() {
        return "XSenseMqttConfiguration[host=" + host + ", port=" + port + ", secure=" + secure + "]";
    }
}
