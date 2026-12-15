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
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;
import static org.openhab.binding.shelly.internal.ShellyDevices.THING_TYPE_SHELLYPLUSCAMERA;

import java.util.Map;
import java.util.Objects;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.openhab.binding.shelly.internal.api2.dto.ShellyCameraJsonDTO.Shelly2CameraConfig;
import org.openhab.binding.shelly.internal.api2.dto.ShellyCameraJsonDTO.Shelly2CameraStatus;
import org.openhab.binding.shelly.internal.provider.ShellyChannelDefinitions;
import org.openhab.binding.shelly.internal.provider.ShellyTranslationProvider;
import org.openhab.core.library.types.StringType;
import org.openhab.core.thing.Thing;
import org.openhab.core.thing.ThingUID;
import org.openhab.core.types.UnDefType;

import com.google.gson.Gson;

/**
 * @author Markus Michels - Initial contribution
 */
@NonNullByDefault({})
@SuppressWarnings("null")
public class ShellyCameraVisionStateTest {
    private static final String SHELLY_CAM_STATUS_JSON = """
            {"id":0,"arm":true,"privacy":false,"streamer":"running","vision":{"state":"night"},"motion":false}
            """;

    private final Gson gson = new Gson();

    private Shelly2CameraStatus status(String json) {
        return Objects.requireNonNull(gson.fromJson(json, Shelly2CameraStatus.class));
    }

    @BeforeAll
    static void initChannelDefinitions() {
        ShellyTranslationProvider messages = mock(ShellyTranslationProvider.class);
        when(messages.get(anyString(), any(Object[].class))).thenAnswer(i -> i.getArgument(0));
        new ShellyChannelDefinitions(messages);
    }

    @Test
    void visionStateReportsAppliedMode() {
        Shelly2CameraStatus status = status(SHELLY_CAM_STATUS_JSON);

        assertThat(ShellyCameraHandler.getVisionState(status), is(new StringType("night")));
    }

    @Test
    void visionStateIsUndefWhileStreamerIsDown() {
        Shelly2CameraStatus status = status(SHELLY_CAM_STATUS_JSON);
        Shelly2CameraStatus delta = new Shelly2CameraStatus();
        delta.privacy = true;
        delta.streamer = "stopping";

        Shelly2CameraStatus merged = ShellyCameraHandler.mergeStatus(status, delta);

        assertThat(ShellyCameraHandler.getVisionState(merged), is(UnDefType.UNDEF));
    }

    @Test
    void visionStateIsUndefInPrivacyMode() {
        Shelly2CameraStatus status = status(SHELLY_CAM_STATUS_JSON);
        status.privacy = true;

        assertThat(ShellyCameraHandler.getVisionState(status), is(UnDefType.UNDEF));
    }

    @Test
    void restartedStreamerDoesNotReportOldVisionState() {
        Shelly2CameraStatus status = status(SHELLY_CAM_STATUS_JSON);

        Shelly2CameraStatus merged = ShellyCameraHandler.mergeStatus(status, status("{\"streamer\":\"stopped\"}"));
        merged = ShellyCameraHandler.mergeStatus(merged, status("{\"streamer\":\"running\"}"));

        assertThat(ShellyCameraHandler.getVisionState(merged), is(UnDefType.UNDEF));
    }

    @Test
    void unrelatedDeltaKeepsVisionState() {
        Shelly2CameraStatus status = status(SHELLY_CAM_STATUS_JSON);

        Shelly2CameraStatus merged = ShellyCameraHandler.mergeStatus(status, status("{\"motion\":true}"));

        assertThat(ShellyCameraHandler.getVisionState(merged), is(new StringType("night")));
    }

    @Test
    void polledStatusWithoutVisionClearsVisionState() {
        Shelly2CameraStatus status = status(SHELLY_CAM_STATUS_JSON);

        Shelly2CameraStatus merged = ShellyCameraHandler.mergeFullStatus(status, status("{\"streamer\":\"running\"}"));

        assertThat(ShellyCameraHandler.getVisionState(merged), is(UnDefType.UNDEF));
    }

    @Test
    void visionStateIsUndefWithoutReport() {
        Shelly2CameraStatus status = status(SHELLY_CAM_STATUS_JSON);
        status.vision = null;

        assertThat(ShellyCameraHandler.getVisionState(status), is(UnDefType.UNDEF));
    }

    @Test
    void mergeStatusUpdatesVisionState() {
        Shelly2CameraStatus status = status(SHELLY_CAM_STATUS_JSON);
        Shelly2CameraStatus delta = status("{\"vision\":{\"state\":\"day\"}}");

        Shelly2CameraStatus merged = ShellyCameraHandler.mergeStatus(status, delta);

        assertThat(ShellyCameraHandler.getVisionState(merged), is(new StringType("day")));
        assertThat(merged.arm, is(true));
    }

    @Test
    void visionStateChannelOnlyForModelsWithNightVision() {
        Thing thing = mock(Thing.class);
        when(thing.getUID()).thenReturn(new ThingUID(THING_TYPE_SHELLYPLUSCAMERA, "test"));
        Shelly2CameraStatus status = status(SHELLY_CAM_STATUS_JSON);
        Shelly2CameraConfig camera = gson.fromJson("{\"night_vision\":{\"mode\":\"auto\"}}", Shelly2CameraConfig.class);
        Shelly2CameraConfig windowCamera = gson.fromJson("{\"rtsp\":{\"enable\":false}}", Shelly2CameraConfig.class);

        assertThat(ShellyChannelDefinitions.createCameraChannels(thing, camera, status, Map.of())
                .containsKey("camera#visionState"), is(true));
        assertThat(ShellyChannelDefinitions.createCameraChannels(thing, windowCamera, status, Map.of())
                .containsKey("camera#visionState"), is(false));
        assertThat(ShellyChannelDefinitions.createCameraChannels(thing, camera, null, Map.of())
                .containsKey("camera#visionState"), is(false));
    }
}
