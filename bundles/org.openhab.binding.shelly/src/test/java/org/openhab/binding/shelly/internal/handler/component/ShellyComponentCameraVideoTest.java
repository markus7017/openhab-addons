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
package org.openhab.binding.shelly.internal.handler.component;

import static org.hamcrest.CoreMatchers.is;
import static org.hamcrest.CoreMatchers.nullValue;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.openhab.binding.shelly.internal.ShellyBindingConstants.*;
import static org.openhab.binding.shelly.internal.ShellyDevices.THING_TYPE_SHELLYPLUSCAMERA;

import java.util.Objects;
import java.util.Set;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.openhab.binding.shelly.internal.api2.dto.ShellyCameraJsonDTO.Shelly2CameraConfig.Shelly2CameraVideo;
import org.openhab.binding.shelly.internal.handler.ShellyThingInterface;
import org.openhab.binding.shelly.internal.provider.ShellyChannelDefinitions;
import org.openhab.binding.shelly.internal.provider.ShellyTranslationProvider;
import org.openhab.core.library.types.DecimalType;
import org.openhab.core.library.types.IncreaseDecreaseType;
import org.openhab.core.library.types.OnOffType;
import org.openhab.core.library.types.StringType;
import org.openhab.core.thing.Thing;
import org.openhab.core.thing.ThingUID;

import com.google.gson.Gson;

/**
 * @author Markus Michels - Initial contribution
 */
@NonNullByDefault({})
@SuppressWarnings("null")
public class ShellyComponentCameraVideoTest {
    private final Gson gson = new Gson();

    @BeforeAll
    static void initChannelDefinitions() {
        ShellyTranslationProvider messages = mock(ShellyTranslationProvider.class);
        when(messages.get(anyString(), any(Object[].class))).thenAnswer(i -> i.getArgument(0));
        new ShellyChannelDefinitions(messages);
    }

    @ParameterizedTest
    @CsvSource({ "imageBrightness,brightness", "imageContrast,contrast", "imageSaturation,saturation",
            "imageSharpness,sharpness", "imageTint,tint", "imageTemperature,temperature" })
    void numberCommandSetsOnlyItsSetting(String channel, String field) {
        assertThat(gson.toJson(ShellyComponentCameraVideo.buildConfig(channel, new DecimalType(42))),
                is("{\"" + field + "\":42}"));
    }

    @Test
    void switchAndStringCommandsSetOnlyTheirSetting() {
        assertThat(gson.toJson(ShellyComponentCameraVideo.buildConfig(CHANNEL_CAMERA_FLIP, OnOffType.ON)),
                is("{\"flip\":true}"));
        assertThat(gson.toJson(ShellyComponentCameraVideo.buildConfig(CHANNEL_CAMERA_MIRROR, OnOffType.OFF)),
                is("{\"mirror\":false}"));
        assertThat(
                gson.toJson(
                        ShellyComponentCameraVideo.buildConfig(CHANNEL_CAMERA_ANTI_FLICKER, new StringType("60Hz"))),
                is("{\"antiflicker\":\"60Hz\"}"));
    }

    @Test
    void unsupportedChannelOrCommandIsRejected() {
        assertThat(ShellyComponentCameraVideo.buildConfig(CHANNEL_CAMERA_BRIGHTNESS, IncreaseDecreaseType.INCREASE),
                is(nullValue()));
        assertThat(ShellyComponentCameraVideo.buildConfig(CHANNEL_CAMERA_BRIGHTNESS, OnOffType.ON), is(nullValue()));
        assertThat(ShellyComponentCameraVideo.buildConfig(CHANNEL_CAMERA_FLIP, new DecimalType(1)), is(nullValue()));
        assertThat(ShellyComponentCameraVideo.buildConfig(CHANNEL_CAMERA_STREAMER, new StringType("x")),
                is(nullValue()));
    }

    @Test
    void onlyReportedSettingsGetAChannel() {
        Thing thing = mock(Thing.class);
        when(thing.getUID()).thenReturn(new ThingUID(THING_TYPE_SHELLYPLUSCAMERA, "test"));
        ShellyThingInterface handler = mock(ShellyThingInterface.class);
        when(handler.getThing()).thenReturn(thing);

        Shelly2CameraVideo video = Objects.requireNonNull(gson.fromJson(
                "{\"tint\":-20,\"flip\":true,\"antiflicker\":\"50Hz\",\"new_setting\":1}", Shelly2CameraVideo.class));
        ShellyComponentCameraVideo.updateChannels(handler, video);

        verify(handler).updateThingChannels(anyMap(), argThat(channels -> channels.keySet()
                .equals(Set.of("camera#imageTint", "camera#imageFlip", "camera#antiFlicker"))));
        verify(handler).updateChannel(CHANNEL_GROUP_CAMERA, CHANNEL_CAMERA_TINT, new DecimalType(-20));
        verify(handler).updateChannel(CHANNEL_GROUP_CAMERA, CHANNEL_CAMERA_FLIP, OnOffType.ON);
        verify(handler).updateChannel(CHANNEL_GROUP_CAMERA, CHANNEL_CAMERA_ANTI_FLICKER, new StringType("50Hz"));
        verify(handler, times(3)).updateChannel(anyString(), anyString(), any());
    }
}
