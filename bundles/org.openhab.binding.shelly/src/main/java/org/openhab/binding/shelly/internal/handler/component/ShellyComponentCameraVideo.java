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

import static org.openhab.binding.shelly.internal.ShellyBindingConstants.*;
import static org.openhab.binding.shelly.internal.util.ShellyUtils.getStringType;

import java.util.LinkedHashMap;
import java.util.Map;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.openhab.binding.shelly.internal.api2.dto.ShellyCameraJsonDTO.Shelly2CameraConfig.Shelly2CameraVideo;
import org.openhab.binding.shelly.internal.handler.ShellyThingInterface;
import org.openhab.binding.shelly.internal.provider.ShellyChannelDefinitions;
import org.openhab.core.library.types.DecimalType;
import org.openhab.core.library.types.OnOffType;
import org.openhab.core.library.types.StringType;
import org.openhab.core.thing.Channel;
import org.openhab.core.types.Command;
import org.openhab.core.types.State;

/**
 * The {@link ShellyComponentCameraVideo} maps the image settings of the Shelly Camera to channels.
 *
 * @author Markus Michels - Initial contribution
 */
@NonNullByDefault
public class ShellyComponentCameraVideo {
    /**
     * Create the channels of the image settings the device reports and publish their values
     */
    public static boolean updateChannels(ShellyThingInterface thingHandler, Shelly2CameraVideo video) {
        Map<String, State> states = getStates(video);
        Map<String, Channel> channels = new LinkedHashMap<>();
        states.keySet().forEach(channel -> ShellyChannelDefinitions.addChannel(thingHandler.getThing(), channels, true,
                CHANNEL_GROUP_CAMERA, channel));
        boolean updated = thingHandler.updateThingChannels(Map.of(), channels);
        for (Map.Entry<String, State> state : states.entrySet()) {
            updated |= thingHandler.updateChannel(CHANNEL_GROUP_CAMERA, state.getKey(), state.getValue());
        }
        return updated;
    }

    /**
     * @return a partial config with only the setting addressed by the channel, the device validates the value;
     *         {@code null} if the channel isn't an image setting or doesn't support the command
     */
    public static @Nullable Shelly2CameraVideo buildConfig(String channel, Command command) {
        Shelly2CameraVideo video = new Shelly2CameraVideo();
        if (command instanceof DecimalType number) {
            switch (channel) {
                case CHANNEL_CAMERA_BRIGHTNESS -> video.brightness = number.intValue();
                case CHANNEL_CAMERA_CONTRAST -> video.contrast = number.intValue();
                case CHANNEL_CAMERA_SATURATION -> video.saturation = number.intValue();
                case CHANNEL_CAMERA_SHARPNESS -> video.sharpness = number.intValue();
                case CHANNEL_CAMERA_TINT -> video.tint = number.intValue();
                case CHANNEL_CAMERA_TEMPERATURE -> video.temperature = number.intValue();
                default -> {
                    return null;
                }
            }
            return video;
        }
        if (command instanceof OnOffType && CHANNEL_CAMERA_FLIP.equals(channel)) {
            video.flip = command == OnOffType.ON;
            return video;
        }
        if (command instanceof OnOffType && CHANNEL_CAMERA_MIRROR.equals(channel)) {
            video.mirror = command == OnOffType.ON;
            return video;
        }
        if (command instanceof StringType && CHANNEL_CAMERA_ANTI_FLICKER.equals(channel)) {
            video.antiflicker = command.toString();
            return video;
        }
        return null;
    }

    private static Map<String, State> getStates(Shelly2CameraVideo video) {
        Map<String, State> states = new LinkedHashMap<>();
        putNumber(states, CHANNEL_CAMERA_BRIGHTNESS, video.brightness);
        putNumber(states, CHANNEL_CAMERA_CONTRAST, video.contrast);
        putNumber(states, CHANNEL_CAMERA_SATURATION, video.saturation);
        putNumber(states, CHANNEL_CAMERA_SHARPNESS, video.sharpness);
        putNumber(states, CHANNEL_CAMERA_TINT, video.tint);
        putNumber(states, CHANNEL_CAMERA_TEMPERATURE, video.temperature);
        putSwitch(states, CHANNEL_CAMERA_FLIP, video.flip);
        putSwitch(states, CHANNEL_CAMERA_MIRROR, video.mirror);
        String antiFlicker = video.antiflicker;
        if (antiFlicker != null) {
            states.put(CHANNEL_CAMERA_ANTI_FLICKER, getStringType(antiFlicker));
        }
        return states;
    }

    private static void putNumber(Map<String, State> states, String channel, @Nullable Integer value) {
        if (value != null) {
            states.put(channel, new DecimalType(value));
        }
    }

    private static void putSwitch(Map<String, State> states, String channel, @Nullable Boolean value) {
        if (value != null) {
            states.put(channel, OnOffType.from(value));
        }
    }
}
