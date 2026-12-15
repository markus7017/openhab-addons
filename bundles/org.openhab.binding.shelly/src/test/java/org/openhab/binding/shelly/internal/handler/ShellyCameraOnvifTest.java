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
package org.openhab.binding.shelly.internal.handler;

import static org.hamcrest.CoreMatchers.is;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.openhab.binding.shelly.internal.ShellyBindingConstants.*;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.junit.jupiter.api.Test;
import org.openhab.binding.shelly.internal.api2.dto.ShellyCameraJsonDTO.Shelly2CameraConfig;
import org.openhab.core.library.types.OnOffType;

import com.google.gson.Gson;
import com.google.gson.JsonParser;

/**
 * @author Markus Michels - Initial contribution
 */
@NonNullByDefault({})
@SuppressWarnings("null")
public class ShellyCameraOnvifTest {
    private final Gson gson = new Gson();

    private Shelly2CameraConfig config(boolean onvif) {
        return gson.fromJson("{\"rtsp\":{\"enable\":true},\"onvif\":{\"enable\":" + onvif + ",\"user\":\"nvr\"}}",
                Shelly2CameraConfig.class);
    }

    @Test
    void rtspCantBeDisabledWhileOnvifIsEnabled() {
        assertThat(ShellyCameraHandler.isRtspLocked(CHANNEL_CAMERA_RTSP, OnOffType.OFF, config(true)), is(true));
    }

    @Test
    void rtspCanBeDisabledWithoutOnvif() {
        assertThat(ShellyCameraHandler.isRtspLocked(CHANNEL_CAMERA_RTSP, OnOffType.OFF, config(false)), is(false));
        assertThat(ShellyCameraHandler.isRtspLocked(CHANNEL_CAMERA_RTSP, OnOffType.OFF,
                gson.fromJson("{\"rtsp\":{\"enable\":true}}", Shelly2CameraConfig.class)), is(false));
        assertThat(ShellyCameraHandler.isRtspLocked(CHANNEL_CAMERA_RTSP, OnOffType.OFF, null), is(false));
    }

    @Test
    void enablingOnvifAlsoEnablesRtsp() {
        assertThat(gson.toJsonTree(ShellyCameraHandler.buildConfig(CHANNEL_CAMERA_ONVIF, OnOffType.ON, config(false))),
                is(JsonParser.parseString("{\"rtsp\":{\"enable\":true},\"onvif\":{\"enable\":true}}")));
    }

    @Test
    void disablingOnvifKeepsRtsp() {
        assertThat(gson.toJsonTree(ShellyCameraHandler.buildConfig(CHANNEL_CAMERA_ONVIF, OnOffType.OFF, config(true))),
                is(JsonParser.parseString("{\"onvif\":{\"enable\":false}}")));
    }

    @Test
    void onlyRtspOffIsLocked() {
        assertThat(ShellyCameraHandler.isRtspLocked(CHANNEL_CAMERA_RTSP, OnOffType.ON, config(true)), is(false));
        assertThat(ShellyCameraHandler.isRtspLocked(CHANNEL_CAMERA_IR_LEDS, OnOffType.OFF, config(true)), is(false));
    }
}
