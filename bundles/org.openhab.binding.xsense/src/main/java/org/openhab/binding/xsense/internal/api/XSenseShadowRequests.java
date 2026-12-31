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

import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;

/**
 * The {@link XSenseShadowRequests} builds the AWS IoT device-shadow payloads the X-Sense app
 * writes to control a base station. The payloads mirror the app verbatim (field names, values and
 * the redundant source/userParam fields included), since the cloud side validates them.
 *
 * @author Markus Michels - Initial contribution
 */
@NonNullByDefault
public class XSenseShadowRequests {

    /**
     * An update of a named shadow of the station: {@code body} is the JSON document to write.
     */
    public record ShadowUpdate(String shadowName, String body) {
    }

    /** Named shadow the app writes arm/disarm (safeMode) requests to. */
    private static final String SHADOW_NAME_APP_MODE = "2nd_appmode";

    /**
     * Per-model mute request: {@code topic} is the named shadow written (the REST/MQTT "page"),
     * {@code shadow} is the JSON "shadow" field inside the desired state, {@code extra} carries the
     * remaining model-specific fields in the order of the app, {@code timestamp} whether the request carries the
     * time. Field names and values mirror the X-Sense app verbatim, since the cloud side validates them per model.
     */
    private record MuteDefinition(String topic, String shadow, Map<String, String> extra, boolean timestamp) {
        MuteDefinition(String topic, String shadow, Map<String, String> extra) {
            this(topic, shadow, extra, true);
        }
    }

    // The app sends muteType 1 instead of 0 only for a CO alarm above 210 ppm by the "0" standard, which the binding
    // does not know, so it always sends 0
    private static final MuteDefinition MUTE_SMOKE = new MuteDefinition("2nd_appmute", "appMute",
            orderedMap("muteType", "0"));
    private static final MuteDefinition MUTE_SECOND_GEN = new MuteDefinition("2nd_appmute", "app2ndMute",
            orderedMap("userParam", "source=1", "muteType", "0"));
    private static final MuteDefinition MUTE_XP0A = new MuteDefinition("2nd_appmute", "appXp0amrMute",
            orderedMap("userParam", "source=1", "muteType", "0"));
    private static final MuteDefinition MUTE_WATER = new MuteDefinition("2nd_appwater", "appWater",
            orderedMap("silenceTime", "", "setType", "0"));
    private static final MuteDefinition MUTE_LISTENER = new MuteDefinition("2nd_appmute", "appListener",
            orderedMap("muteType", "0"));
    private static final MuteDefinition MUTE_MAILBOX = new MuteDefinition("2nd_appmailmute", "appMailMute",
            orderedMap("muteType", "1"));
    private static final MuteDefinition MUTE_CO_SECOND_GEN = new MuteDefinition("2nd_appmute", "app2ndMute",
            orderedMap("muteType", "0"));

    // Device model code (Thing.PROPERTY_MODEL_ID) -> mute shadow request. Models without a mute
    // channel (door, motion, keypad, strobe, thermo-hygro) and models the app does not mute remotely
    // (SWS0A, XS0AD-MN without proximity check) are intentionally not listed here.
    private static final Map<String, MuteDefinition> MUTE_DEFINITIONS = Map.ofEntries( //
            Map.entry("XS01-M", MUTE_SMOKE), //
            Map.entry("XS0D-MR", MUTE_SMOKE), //
            Map.entry("XP02S-MR", MUTE_SMOKE), //
            Map.entry("SD11-MR", MUTE_SMOKE), //
            Map.entry("XS0B-MR", MUTE_SECOND_GEN), //
            Map.entry("XS0F-PMA", MUTE_SECOND_GEN), //
            Map.entry("XS0X-MN", MUTE_SECOND_GEN), //
            Map.entry("SD19-MN", MUTE_SECOND_GEN), //
            Map.entry("SK0Z-3S", MUTE_SECOND_GEN), //
            Map.entry("XP0H-MR", MUTE_SECOND_GEN), //
            Map.entry("XP0P-MR", MUTE_SECOND_GEN), //
            Map.entry("SC01-MN", MUTE_SECOND_GEN), //
            Map.entry("SC01-MR", MUTE_SECOND_GEN), //
            Map.entry("CB0Z-3S", MUTE_SECOND_GEN), //
            Map.entry("XP0A-MR", MUTE_XP0A), //
            Map.entry("CB0T-3B", MUTE_XP0A), //
            Map.entry("SC07-MR",
                    new MuteDefinition("2nd_appmute", "appSc07mrMute",
                            orderedMap("userParam", "source=1", "muteType", "0"))),
            Map.entry("XH02-M",
                    new MuteDefinition("2nd_appmute", "appXh02mMute",
                            orderedMap("userParam", "source=1", "muteType", "0"))),
            Map.entry("XC01-M", new MuteDefinition("2nd_appmute", "appCoMute", orderedMap("muteType", "0"))),
            Map.entry("XC0C-MR", MUTE_CO_SECOND_GEN), //
            // The app sends this request without the time
            Map.entry("XC0M-MR", new MuteDefinition("2nd_appmute", "app2ndMute", orderedMap("muteType", "0"), false)),
            Map.entry("SWS51", MUTE_WATER), //
            Map.entry("SWS54", MUTE_WATER), //
            Map.entry("SAL51", MUTE_LISTENER), //
            Map.entry("SAL100", MUTE_LISTENER), //
            Map.entry("SDA51", new MuteDefinition("2nd_driveway", "appDriveway", orderedMap("mute", "1"))),
            Map.entry("SMA51", MUTE_MAILBOX), //
            Map.entry("SMA11", MUTE_MAILBOX), //
            Map.entry("SMA0A", MUTE_MAILBOX));

    /**
     * Per-model self test request, written to the named shadow {@code 2nd_selftest_<deviceSn>}: {@code shadow} is the
     * JSON "shadow" field, {@code extra} the remaining model-specific fields. Values mirror the X-Sense app.
     */
    private record SelfTestDefinition(String shadow, Map<String, String> extra) {
    }

    private static final String SHADOW_NAME_SELF_TEST_PREFIX = "2nd_selftest_";
    private static final String SHADOW_NAME_TEMPERATURE_DATA = "2nd_apptempdata";
    private static final DateTimeFormatter REQUEST_TIME_FORMAT = DateTimeFormatter.ofPattern("yyyyMMddHHmmss")
            .withZone(ZoneOffset.UTC);
    private static final Map<String, String> SOURCE_APP = Map.of("userParam", "source=1");
    private static final SelfTestDefinition SELF_TEST_SECOND_GEN = new SelfTestDefinition("app2ndSelfTest", SOURCE_APP);
    private static final SelfTestDefinition SELF_TEST_LISTENER = new SelfTestDefinition("listenerSelfTest", Map.of());
    private static final SelfTestDefinition SELF_TEST_THERMO = new SelfTestDefinition("thSelfTest", Map.of());

    // Device model code (Thing.PROPERTY_MODEL_ID) -> self test request for devices attached to an SBS50
    private static final Map<String, SelfTestDefinition> SELF_TEST_DEFINITIONS = Map.ofEntries( //
            // Smoke edition 9 and later use app2ndSelfTest, the inventory does not report the edition
            Map.entry("XS01-M", new SelfTestDefinition("appSelfTest", SOURCE_APP)),
            Map.entry("XS0B-MR", SELF_TEST_SECOND_GEN), //
            Map.entry("XS0D-MR", SELF_TEST_SECOND_GEN), //
            Map.entry("XP0A-MR", SELF_TEST_SECOND_GEN), //
            Map.entry("SC07-MR", SELF_TEST_SECOND_GEN), //
            Map.entry("SKP0A", SELF_TEST_SECOND_GEN), //
            Map.entry("XC01-M", new SelfTestDefinition("appCoSelfTest", Map.of())),
            Map.entry("XH02-M", new SelfTestDefinition("appXh02mSelfTest", SOURCE_APP)),
            Map.entry("SWS51", new SelfTestDefinition("waterSelfTest", Map.of())),
            Map.entry("SWS0A", new SelfTestDefinition("waterSelfTest", SOURCE_APP)),
            Map.entry("SAL51", SELF_TEST_LISTENER), //
            Map.entry("SAL100", SELF_TEST_LISTENER), //
            Map.entry("STH51", SELF_TEST_THERMO), //
            Map.entry("STH0A", SELF_TEST_THERMO), //
            Map.entry("STH0B", SELF_TEST_THERMO), //
            Map.entry("XS0F-PMA", SELF_TEST_SECOND_GEN), //
            Map.entry("XS0X-MN", SELF_TEST_SECOND_GEN), //
            Map.entry("XS0AD-MN", SELF_TEST_SECOND_GEN), //
            Map.entry("XP02S-MR", SELF_TEST_SECOND_GEN), //
            Map.entry("SD11-MR", SELF_TEST_SECOND_GEN), //
            Map.entry("SD19-MN", SELF_TEST_SECOND_GEN), //
            Map.entry("SK0Z-3S", SELF_TEST_SECOND_GEN), //
            Map.entry("XC0C-MR", SELF_TEST_SECOND_GEN), //
            Map.entry("XC0M-MR", SELF_TEST_SECOND_GEN), //
            Map.entry("XP0H-MR", SELF_TEST_SECOND_GEN), //
            Map.entry("XP0P-MR", SELF_TEST_SECOND_GEN), //
            Map.entry("SC01-MN", SELF_TEST_SECOND_GEN), //
            Map.entry("SC01-MR", SELF_TEST_SECOND_GEN), //
            Map.entry("CB0T-3B", SELF_TEST_SECOND_GEN), //
            Map.entry("CB0Z-3S", SELF_TEST_SECOND_GEN));

    /**
     * Builds a map with deterministic (insertion-order) iteration, unlike {@code Map.of(...)} whose
     * iteration order is randomized per JVM run for 2+ entries. Needed here since the entries are
     * serialized directly into the JSON body.
     */
    private static Map<String, String> orderedMap(String... keysAndValues) {
        Map<String, String> map = new LinkedHashMap<>();
        for (int i = 0; i < keysAndValues.length; i += 2) {
            map.put(keysAndValues[i], keysAndValues[i + 1]);
        }
        return map;
    }

    // HTML escaping must stay off so "userParam":"source=1" is sent verbatim, not as =
    private static final Gson GSON = new GsonBuilder().disableHtmlEscaping().create();

    private XSenseShadowRequests() {
    }

    /**
     * Returns the shadow thing name of a station: device type prefix + serial number (e.g.
     * "SBS50" + station SN), as used in the shadow REST path and MQTT topics.
     */
    public static String stationThingName(String category, String stationSn) {
        return category + stationSn;
    }

    /**
     * Builds the request for the given safe mode, matching the app payload:
     * {@code {"state":{"desired":{"shadow":"appMode","safeMode":…,"stationSN":…,"source":"1",
     * "forceArm":"0","userId":…,"userParam":"source=1"}}}}.
     *
     * @param mode the requested safe mode
     * @param stationSn serial number of the station
     * @param userId the cloud user id (Cognito SRP user id) issuing the request
     */
    public static ShadowUpdate appMode(XSenseSafeMode mode, String stationSn, String userId) {
        return shadowUpdate(SHADOW_NAME_APP_MODE, orderedMap("shadow", "appMode", "safeMode", mode.getValue(),
                "stationSN", stationSn, "source", "1", "forceArm", "0", "userId", userId, "userParam", "source=1"));
    }

    /**
     * Returns whether the app can mute an alarm of the given device model.
     */
    public static boolean supportsMute(@Nullable String deviceModel) {
        return deviceModel != null && MUTE_DEFINITIONS.containsKey(deviceModel);
    }

    /**
     * Builds the mute request for the given device model, matching the app payload:
     * {@code {"state":{"desired":{"deviceSN":…,"shadow":…,"stationSN":…,"userId":…,"time":…,…model-specific}}}}.
     *
     * @param deviceModel device type/model code (e.g. "XS01-M")
     * @param stationSn serial number of the parent station
     * @param deviceSn serial number of the device to mute
     * @param userId the cloud user id (Cognito SRP user id) issuing the request
     * @param time time of the request
     * @return the request, or {@code null} if the model has no known mute mechanism (e.g. door/motion/keypad/strobe)
     */
    public static @Nullable ShadowUpdate mute(String deviceModel, String stationSn, String deviceSn, String userId,
            Instant time) {
        MuteDefinition definition = MUTE_DEFINITIONS.get(deviceModel);
        if (definition == null) {
            return null;
        }
        Map<String, String> desired = orderedMap("deviceSN", deviceSn, "shadow", definition.shadow(), "stationSN",
                stationSn, "userId", userId);
        if (definition.timestamp()) {
            desired.put("time", REQUEST_TIME_FORMAT.format(time));
        }
        desired.putAll(definition.extra());
        return shadowUpdate(definition.topic(), desired);
    }

    /**
     * Builds the self test request for the given device model, matching the app payload:
     * {@code {"state":{"desired":{"deviceSN":…,"shadow":…,"stationSN":…,"userId":…,"time":…,…model-specific}}}}.
     *
     * @param deviceModel device type/model code (e.g. "XS01-M")
     * @param stationSn serial number of the parent station
     * @param deviceSn serial number of the device to test
     * @param userId the cloud user id (Cognito SRP user id) issuing the request
     * @param time time of the request
     * @return the request, or {@code null} if the model has no known self test
     */
    public static @Nullable ShadowUpdate selfTest(String deviceModel, String stationSn, String deviceSn, String userId,
            Instant time) {
        SelfTestDefinition definition = SELF_TEST_DEFINITIONS.get(deviceModel);
        if (definition == null) {
            return null;
        }
        Map<String, String> desired = orderedMap("deviceSN", deviceSn, "shadow", definition.shadow(), "stationSN",
                stationSn, "userId", userId, "time", String.valueOf(time.toEpochMilli()));
        desired.putAll(definition.extra());
        return shadowUpdate(SHADOW_NAME_SELF_TEST_PREFIX + deviceSn, desired);
    }

    /**
     * Builds the request that makes the station report the values of its thermo-hygrometers for the given time, as
     * the X-Sense app does while it shows them.
     *
     * @param stationSn serial number of the station
     * @param deviceSns serial numbers of the thermo-hygrometers
     * @param userId the cloud user id (Cognito SRP user id) issuing the request
     * @param minutes how long the station reports
     * @param time time of the request
     */
    public static ShadowUpdate temperatureData(String stationSn, List<String> deviceSns, String userId, int minutes,
            Instant time) {
        Map<String, Object> desired = new LinkedHashMap<>();
        desired.put("shadow", "appTempData");
        desired.put("deviceSN", deviceSns);
        desired.put("source", "1");
        desired.put("report", "1");
        desired.put("reportDst", "1");
        desired.put("timeoutM", String.valueOf(minutes));
        desired.put("userId", userId);
        desired.put("time", REQUEST_TIME_FORMAT.format(time));
        desired.put("stationSN", stationSn);
        return shadowUpdate(SHADOW_NAME_TEMPERATURE_DATA, desired);
    }

    private static ShadowUpdate shadowUpdate(String shadowName, Map<String, ?> desired) {
        return new ShadowUpdate(shadowName, GSON.toJson(Map.of("state", Map.of("desired", desired))));
    }
}
