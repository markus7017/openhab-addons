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
import static org.openhab.binding.shelly.internal.api2.dto.ShellyStreamerJsonDTO.SHELLYRPC_METHOD_STREAMER_GETANSWER;
import static org.openhab.binding.shelly.internal.util.ShellyUtils.*;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.openhab.binding.shelly.internal.api.ShellyApiException;
import org.openhab.binding.shelly.internal.api2.Shelly2ApiRpc;
import org.openhab.binding.shelly.internal.api2.dto.ShellyStreamerJsonDTO.Shelly2StreamerAnswer;
import org.openhab.binding.shelly.internal.api2.dto.ShellyStreamerJsonDTO.Shelly2StreamerGetAnswerParams;
import org.openhab.binding.shelly.internal.handler.ShellyThingInterface;
import org.openhab.binding.shelly.internal.provider.ShellyChannelDefinitions;
import org.openhab.core.thing.Channel;

/**
 * The {@link ShellyComponentCameraStream} implements the Shelly Camera live view: the WebRTC URL channels and the
 * SDP exchange with the device's Streamer component for the camera stream servlet.
 *
 * @author Markus Michels - Initial contribution
 */
@NonNullByDefault
public class ShellyComponentCameraStream {
    public static final int SHELLY_CAM_STREAM_MAIN = 0;
    public static final int SHELLY_CAM_STREAM_SUB = 1;

    private static final SecureRandom SHELLY_CAM_RANDOM = new SecureRandom();
    private static final Base64.Encoder SHELLY_CAM_BASE64 = Base64.getUrlEncoder().withoutPadding();

    /**
     * The URL token stands in for authentication: the servlet is reachable without an openHAB login, like the Main UI
     * video widget that calls it, so it must not be guessable from the Thing UID.
     */
    public static String newToken() {
        byte[] bytes = new byte[24];
        SHELLY_CAM_RANDOM.nextBytes(bytes);
        return SHELLY_CAM_BASE64.encodeToString(bytes);
    }

    public static boolean matches(String token, String requested) {
        return MessageDigest.isEqual(token.getBytes(StandardCharsets.UTF_8),
                requested.getBytes(StandardCharsets.UTF_8));
    }

    public static String getUrl(String token, int stream) {
        return SHELLY_CAMERA_STREAM_URI + "/" + token + "/" + stream;
    }

    /**
     * Create the WebRTC URL channels and publish the URLs, which change with every Thing initialization
     */
    public static boolean updateChannels(ShellyThingInterface thingHandler, String token) {
        Map<String, Channel> channels = new LinkedHashMap<>();
        ShellyChannelDefinitions.addChannel(thingHandler.getThing(), channels, true, CHANNEL_GROUP_CAMERA,
                CHANNEL_CAMERA_WEBRTC_MAIN);
        ShellyChannelDefinitions.addChannel(thingHandler.getThing(), channels, true, CHANNEL_GROUP_CAMERA,
                CHANNEL_CAMERA_WEBRTC_SUB);
        boolean updated = thingHandler.updateThingChannels(Map.of(), channels);
        updated |= thingHandler.updateChannel(CHANNEL_GROUP_CAMERA, CHANNEL_CAMERA_WEBRTC_MAIN,
                getStringType(getUrl(token, SHELLY_CAM_STREAM_MAIN)));
        updated |= thingHandler.updateChannel(CHANNEL_GROUP_CAMERA, CHANNEL_CAMERA_WEBRTC_SUB,
                getStringType(getUrl(token, SHELLY_CAM_STREAM_SUB)));
        return updated;
    }

    /**
     * Pass the browser's SDP offer to the device, which answers with its SDP including all ICE candidates
     */
    public static String getAnswer(ShellyThingInterface thingHandler, int stream, String offer)
            throws ShellyApiException {
        if (!(thingHandler.getApi() instanceof Shelly2ApiRpc api)) {
            throw new ShellyApiException("WebRTC is only supported by Gen2+ devices");
        }
        Shelly2StreamerGetAnswerParams params = new Shelly2StreamerGetAnswerParams();
        params.sdp = offer;
        params.iceServers = List.of();
        params.streamId = stream;
        Shelly2StreamerAnswer answer = api.apiRequest(SHELLYRPC_METHOD_STREAMER_GETANSWER, params,
                Shelly2StreamerAnswer.class);
        String sdp = answer.sdp;
        if (sdp == null || sdp.isEmpty()) {
            throw new ShellyApiException("Device returned no SDP answer");
        }
        return sdp;
    }
}
