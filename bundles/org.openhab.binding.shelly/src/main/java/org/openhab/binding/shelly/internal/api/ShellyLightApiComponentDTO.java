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
package org.openhab.binding.shelly.internal.api;

import org.eclipse.jdt.annotation.NonNullByDefault;

/**
 * The {@link ShellyLightApiComponentDTO} defines the {@code settings.lights[i].apiComponent} tag values used to
 * identify which light API component family (RGB, RGBW, CCT or plain Light) a {@code ShellySettingsRgbwLight} entry
 * belongs to. Shared by Gen1 (api1) and Gen2+ (api2) code, since the tagged field itself lives on the generic
 * {@code ShellySettingsRgbwLight} DTO.
 *
 * @author Markus Michels - Initial contribution
 */
@NonNullByDefault
public class ShellyLightApiComponentDTO {
    private ShellyLightApiComponentDTO() {
    }

    public static final String API_COMPONENT_RGB = "rgb";
    public static final String API_COMPONENT_RGBW = "rgbw";
    public static final String API_COMPONENT_CCT = "cct";
    public static final String API_COMPONENT_LIGHT = "light";

    /**
     * True when tag identifies an RGB/RGBW color component, as opposed to a CCT/Light one.
     */
    public static boolean isColorComponent(String apiComponent) {
        return API_COMPONENT_RGB.equals(apiComponent) || API_COMPONENT_RGBW.equals(apiComponent);
    }

    public static boolean isRgbComponent(String apiComponent) {
        return API_COMPONENT_RGB.equals(apiComponent);
    }

    public static boolean isRgbwComponent(String apiComponent) {
        return API_COMPONENT_RGBW.equals(apiComponent);
    }

    public static boolean isCctComponent(String apiComponent) {
        return API_COMPONENT_CCT.equals(apiComponent);
    }

    public static boolean isLightComponent(String apiComponent) {
        return API_COMPONENT_LIGHT.equals(apiComponent);
    }
}
