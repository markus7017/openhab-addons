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
package org.openhab.binding.xsense.internal.api.dto;

import java.util.List;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;

import com.google.gson.JsonElement;

/**
 * The {@link XSenseApiDto} defines the data transfer objects of the X-Sense cloud API.
 *
 * All fields are nullable boxed types, the API does not guarantee the presence of any field.
 *
 * @author Markus Michels - Initial contribution
 */
@NonNullByDefault
public class XSenseApiDto {

    /**
     * Common response envelope of the app API (POST https://api.x-sense-iot.com/app).
     */
    public static class ApiResponse {
        public @Nullable Integer reCode;
        public @Nullable String reMsg;
        public @Nullable String errCode;
        public @Nullable JsonElement reData;
    }

    /**
     * Response of bizCode 101001: Cognito client information (unauthenticated).
     */
    public static class ClientInfo {
        public @Nullable String clientId;
        public @Nullable String clientSecret;
        public @Nullable String cgtRegion;
        public @Nullable String userPoolId;
    }

    /**
     * Response of bizCode 101003: temporary AWS credentials for AWS IoT access (MQTT/shadows).
     */
    public static class AwsCredentials {
        public @Nullable String accessKeyId;
        public @Nullable String secretAccessKey;
        public @Nullable String sessionToken;
        public @Nullable String expiration;
    }

    /**
     * Element of the bizCode 102007 response: house registered in the X-Sense account.
     */
    public static class House {
        public @Nullable String houseId;
        public @Nullable String houseName;
        public @Nullable String houseRegion;
        public @Nullable String mqttRegion;
        public @Nullable String mqttServer;
        public @Nullable String loraBand;
        public @Nullable String createTime;
    }

    /**
     * Response of bizCode 103007: base stations of a house including their attached devices.
     */
    public static class StationList {
        public @Nullable List<Station> stations;
        public @Nullable List<String> stationSort;
    }

    /**
     * Base station (e.g. SBS50) as returned by bizCode 103007.
     */
    public static class Station {
        public @Nullable String stationId;
        public @Nullable String stationName;
        public @Nullable String stationSn;
        public @Nullable String category;
        public @Nullable String roomId;
        public @Nullable String safeMode;
        public @Nullable Integer onLine;
        public @Nullable List<Device> devices;
        public @Nullable List<String> deviceSort;
    }

    /**
     * Sensor attached to a base station as returned by bizCode 103007.
     */
    public static class Device {
        public @Nullable String deviceId;
        public @Nullable String deviceName;
        public @Nullable String deviceSn;
        public @Nullable String deviceType;
        public @Nullable String roomId;
        public @Nullable String roomName;
    }
}
