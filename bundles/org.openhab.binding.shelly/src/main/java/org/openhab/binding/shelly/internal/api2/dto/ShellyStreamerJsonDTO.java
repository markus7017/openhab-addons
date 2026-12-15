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
package org.openhab.binding.shelly.internal.api2.dto;

import java.util.List;

import org.eclipse.jdt.annotation.Nullable;

import com.google.gson.annotations.SerializedName;

/**
 * {@link ShellyStreamerJsonDTO} includes the structures used for the Streamer component's (Shelly Camera WebRTC
 * signaling) JSON mapping.
 *
 * @author Markus Michels - Initial contribution
 */
public class ShellyStreamerJsonDTO {
    public static final String SHELLYRPC_METHOD_STREAMER_GETANSWER = "Streamer.GetAnswer";

    public static class Shelly2StreamerGetAnswerParams {
        public @Nullable String sdp; // client offer, non-trickle: all ICE candidates included
        @SerializedName("ice_servers")
        public @Nullable List<String> iceServers; // empty: device gathers host candidates only
        @SerializedName("stream_id")
        public @Nullable Integer streamId;
    }

    public static class Shelly2StreamerAnswer {
        @SerializedName("session_id")
        public @Nullable String sessionId;
        public @Nullable String sdp;
    }
}
