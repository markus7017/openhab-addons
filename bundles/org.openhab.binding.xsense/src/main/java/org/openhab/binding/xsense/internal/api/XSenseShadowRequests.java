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

import static org.openhab.binding.xsense.internal.api.XSenseStationShadow.XSENSE_SHADOW_KEY_DEVICE_SN;
import static org.openhab.binding.xsense.internal.api.XSenseStationShadow.XSENSE_SHADOW_KEY_STATE;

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
    private static final String XSENSE_REQUEST_SHADOW_NAME_APP_MODE = "2nd_appmode";
    private static final String XSENSE_REQUEST_SHADOW_NAME_APP_MUTE = "2nd_appmute";
    private static final String XSENSE_REQUEST_KEY_DESIRED = "desired";
    private static final String XSENSE_REQUEST_KEY_SHADOW = "shadow";
    private static final String XSENSE_REQUEST_KEY_STATION_SN = "stationSN";
    private static final String XSENSE_REQUEST_KEY_USER_ID = "userId";
    private static final String XSENSE_REQUEST_KEY_USER_PARAM = "userParam";
    private static final String XSENSE_REQUEST_KEY_TIME = "time";
    private static final String XSENSE_REQUEST_KEY_SOURCE = "source";
    private static final String XSENSE_REQUEST_KEY_SAFE_MODE = "safeMode";
    private static final String XSENSE_REQUEST_KEY_FORCE_ARM = "forceArm";
    private static final String XSENSE_REQUEST_KEY_MUTE_TYPE = "muteType";
    private static final String XSENSE_REQUEST_KEY_REPORT = "report";
    private static final String XSENSE_REQUEST_KEY_REPORT_DST = "reportDst";
    private static final String XSENSE_REQUEST_KEY_TIMEOUT = "timeoutM";
    private static final String XSENSE_REQUEST_FIELD_APP_MODE = "appMode";
    private static final String XSENSE_REQUEST_FIELD_TEMPERATURE_DATA = "appTempData";
    private static final String XSENSE_REQUEST_SOURCE_APP = "1";
    private static final String XSENSE_REQUEST_USER_PARAM_SOURCE_APP = "source=1";
    private static final String XSENSE_REQUEST_FORCE_ARM_OFF = "0";
    private static final String XSENSE_REQUEST_MUTE_TYPE_DEFAULT = "0";
    private static final String XSENSE_REQUEST_MUTE_TYPE_MAILBOX = "1";
    private static final String XSENSE_REQUEST_FLAG_ON = "1";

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
    private static final MuteDefinition XSENSE_REQUEST_MUTE_SMOKE = new MuteDefinition(
            XSENSE_REQUEST_SHADOW_NAME_APP_MUTE, "appMute",
            orderedMap(XSENSE_REQUEST_KEY_MUTE_TYPE, XSENSE_REQUEST_MUTE_TYPE_DEFAULT));
    private static final MuteDefinition XSENSE_REQUEST_MUTE_SECOND_GEN = new MuteDefinition(
            XSENSE_REQUEST_SHADOW_NAME_APP_MUTE, "app2ndMute",
            orderedMap(XSENSE_REQUEST_KEY_USER_PARAM, XSENSE_REQUEST_USER_PARAM_SOURCE_APP,
                    XSENSE_REQUEST_KEY_MUTE_TYPE, XSENSE_REQUEST_MUTE_TYPE_DEFAULT));
    private static final MuteDefinition XSENSE_REQUEST_MUTE_XP0A = new MuteDefinition(
            XSENSE_REQUEST_SHADOW_NAME_APP_MUTE, "appXp0amrMute",
            orderedMap(XSENSE_REQUEST_KEY_USER_PARAM, XSENSE_REQUEST_USER_PARAM_SOURCE_APP,
                    XSENSE_REQUEST_KEY_MUTE_TYPE, XSENSE_REQUEST_MUTE_TYPE_DEFAULT));
    private static final MuteDefinition XSENSE_REQUEST_MUTE_WATER = new MuteDefinition("2nd_appwater", "appWater",
            orderedMap("silenceTime", "", "setType", "0"));
    private static final MuteDefinition XSENSE_REQUEST_MUTE_LISTENER = new MuteDefinition(
            XSENSE_REQUEST_SHADOW_NAME_APP_MUTE, "appListener",
            orderedMap(XSENSE_REQUEST_KEY_MUTE_TYPE, XSENSE_REQUEST_MUTE_TYPE_DEFAULT));
    private static final MuteDefinition XSENSE_REQUEST_MUTE_MAILBOX = new MuteDefinition("2nd_appmailmute",
            "appMailMute", orderedMap(XSENSE_REQUEST_KEY_MUTE_TYPE, XSENSE_REQUEST_MUTE_TYPE_MAILBOX));
    private static final MuteDefinition XSENSE_REQUEST_MUTE_CO_SECOND_GEN = new MuteDefinition(
            XSENSE_REQUEST_SHADOW_NAME_APP_MUTE, "app2ndMute",
            orderedMap(XSENSE_REQUEST_KEY_MUTE_TYPE, XSENSE_REQUEST_MUTE_TYPE_DEFAULT));

    // Device model code (Thing.PROPERTY_MODEL_ID) -> mute shadow request. Models without a mute
    // channel (door, motion, keypad, strobe, thermo-hygro) and models the app does not mute remotely
    // (SWS0A, XS0AD-MN without proximity check) are intentionally not listed here.
    private static final Map<String, MuteDefinition> XSENSE_REQUEST_MUTE_DEFINITIONS = Map.ofEntries( //
            Map.entry("XS01-M", XSENSE_REQUEST_MUTE_SMOKE), //
            Map.entry("XS0D-MR", XSENSE_REQUEST_MUTE_SMOKE), //
            Map.entry("XP02S-MR", XSENSE_REQUEST_MUTE_SMOKE), //
            Map.entry("SD11-MR", XSENSE_REQUEST_MUTE_SMOKE), //
            Map.entry("XS0B-MR", XSENSE_REQUEST_MUTE_SECOND_GEN), //
            Map.entry("XS0F-PMA", XSENSE_REQUEST_MUTE_SECOND_GEN), //
            Map.entry("XS0X-MN", XSENSE_REQUEST_MUTE_SECOND_GEN), //
            Map.entry("SD19-MN", XSENSE_REQUEST_MUTE_SECOND_GEN), //
            Map.entry("SK0Z-3S", XSENSE_REQUEST_MUTE_SECOND_GEN), //
            Map.entry("XP0H-MR", XSENSE_REQUEST_MUTE_SECOND_GEN), //
            Map.entry("XP0P-MR", XSENSE_REQUEST_MUTE_SECOND_GEN), //
            Map.entry("SC01-MN", XSENSE_REQUEST_MUTE_SECOND_GEN), //
            Map.entry("SC01-MR", XSENSE_REQUEST_MUTE_SECOND_GEN), //
            Map.entry("CB0Z-3S", XSENSE_REQUEST_MUTE_SECOND_GEN), //
            Map.entry("XP0A-MR", XSENSE_REQUEST_MUTE_XP0A), //
            Map.entry("CB0T-3B", XSENSE_REQUEST_MUTE_XP0A), //
            Map.entry("SC07-MR",
                    new MuteDefinition(XSENSE_REQUEST_SHADOW_NAME_APP_MUTE, "appSc07mrMute",
                            orderedMap(XSENSE_REQUEST_KEY_USER_PARAM, XSENSE_REQUEST_USER_PARAM_SOURCE_APP,
                                    XSENSE_REQUEST_KEY_MUTE_TYPE, XSENSE_REQUEST_MUTE_TYPE_DEFAULT))),
            Map.entry("XH02-M",
                    new MuteDefinition(XSENSE_REQUEST_SHADOW_NAME_APP_MUTE, "appXh02mMute",
                            orderedMap(XSENSE_REQUEST_KEY_USER_PARAM, XSENSE_REQUEST_USER_PARAM_SOURCE_APP,
                                    XSENSE_REQUEST_KEY_MUTE_TYPE, XSENSE_REQUEST_MUTE_TYPE_DEFAULT))),
            Map.entry("XC01-M",
                    new MuteDefinition(XSENSE_REQUEST_SHADOW_NAME_APP_MUTE, "appCoMute",
                            orderedMap(XSENSE_REQUEST_KEY_MUTE_TYPE, XSENSE_REQUEST_MUTE_TYPE_DEFAULT))),
            Map.entry("XC0C-MR", XSENSE_REQUEST_MUTE_CO_SECOND_GEN), //
            // The app sends this request without the time
            Map.entry("XC0M-MR",
                    new MuteDefinition(XSENSE_REQUEST_SHADOW_NAME_APP_MUTE, "app2ndMute",
                            orderedMap(XSENSE_REQUEST_KEY_MUTE_TYPE, XSENSE_REQUEST_MUTE_TYPE_DEFAULT), false)),
            Map.entry("SWS51", XSENSE_REQUEST_MUTE_WATER), //
            Map.entry("SWS54", XSENSE_REQUEST_MUTE_WATER), //
            Map.entry("SAL51", XSENSE_REQUEST_MUTE_LISTENER), //
            Map.entry("SAL100", XSENSE_REQUEST_MUTE_LISTENER), //
            Map.entry("SDA51",
                    new MuteDefinition("2nd_driveway", "appDriveway", orderedMap("mute", XSENSE_REQUEST_FLAG_ON))),
            Map.entry("SMA51", XSENSE_REQUEST_MUTE_MAILBOX), //
            Map.entry("SMA11", XSENSE_REQUEST_MUTE_MAILBOX), //
            Map.entry("SMA0A", XSENSE_REQUEST_MUTE_MAILBOX));

    /**
     * Per-model self test request, written to the named shadow {@code 2nd_selftest_<deviceSn>}: {@code shadow} is the
     * JSON "shadow" field, {@code extra} the remaining model-specific fields. Values mirror the X-Sense app.
     */
    private record SelfTestDefinition(String shadow, Map<String, String> extra) {
    }

    private static final String XSENSE_REQUEST_SHADOW_NAME_SELF_TEST_PREFIX = "2nd_selftest_";
    private static final String XSENSE_REQUEST_SHADOW_NAME_TEMPERATURE_DATA = "2nd_apptempdata";
    private static final DateTimeFormatter XSENSE_REQUEST_TIME_FORMAT = DateTimeFormatter.ofPattern("yyyyMMddHHmmss")
            .withZone(ZoneOffset.UTC);
    private static final Map<String, String> XSENSE_REQUEST_EXTRA_SOURCE_APP = Map.of(XSENSE_REQUEST_KEY_USER_PARAM,
            XSENSE_REQUEST_USER_PARAM_SOURCE_APP);
    private static final SelfTestDefinition XSENSE_REQUEST_SELF_TEST_SECOND_GEN = new SelfTestDefinition(
            "app2ndSelfTest", XSENSE_REQUEST_EXTRA_SOURCE_APP);
    private static final SelfTestDefinition XSENSE_REQUEST_SELF_TEST_LISTENER = new SelfTestDefinition(
            "listenerSelfTest", Map.of());
    private static final SelfTestDefinition XSENSE_REQUEST_SELF_TEST_THERMO = new SelfTestDefinition("thSelfTest",
            Map.of());

    // Device model code (Thing.PROPERTY_MODEL_ID) -> self test request for devices attached to an SBS50
    private static final Map<String, SelfTestDefinition> XSENSE_REQUEST_SELF_TEST_DEFINITIONS = Map.ofEntries( //
            // Smoke edition 9 and later use app2ndSelfTest, the inventory does not report the edition
            Map.entry("XS01-M", new SelfTestDefinition("appSelfTest", XSENSE_REQUEST_EXTRA_SOURCE_APP)),
            Map.entry("XS0B-MR", XSENSE_REQUEST_SELF_TEST_SECOND_GEN), //
            Map.entry("XS0D-MR", XSENSE_REQUEST_SELF_TEST_SECOND_GEN), //
            Map.entry("XP0A-MR", XSENSE_REQUEST_SELF_TEST_SECOND_GEN), //
            Map.entry("SC07-MR", XSENSE_REQUEST_SELF_TEST_SECOND_GEN), //
            Map.entry("SKP0A", XSENSE_REQUEST_SELF_TEST_SECOND_GEN), //
            Map.entry("XC01-M", new SelfTestDefinition("appCoSelfTest", Map.of())),
            Map.entry("XH02-M", new SelfTestDefinition("appXh02mSelfTest", XSENSE_REQUEST_EXTRA_SOURCE_APP)),
            Map.entry("SWS51", new SelfTestDefinition("waterSelfTest", Map.of())),
            Map.entry("SWS0A", new SelfTestDefinition("waterSelfTest", XSENSE_REQUEST_EXTRA_SOURCE_APP)),
            Map.entry("SAL51", XSENSE_REQUEST_SELF_TEST_LISTENER), //
            Map.entry("SAL100", XSENSE_REQUEST_SELF_TEST_LISTENER), //
            Map.entry("STH51", XSENSE_REQUEST_SELF_TEST_THERMO), //
            Map.entry("STH0A", XSENSE_REQUEST_SELF_TEST_THERMO), //
            Map.entry("STH0B", XSENSE_REQUEST_SELF_TEST_THERMO), //
            Map.entry("XS0F-PMA", XSENSE_REQUEST_SELF_TEST_SECOND_GEN), //
            Map.entry("XS0X-MN", XSENSE_REQUEST_SELF_TEST_SECOND_GEN), //
            Map.entry("XS0AD-MN", XSENSE_REQUEST_SELF_TEST_SECOND_GEN), //
            Map.entry("XP02S-MR", XSENSE_REQUEST_SELF_TEST_SECOND_GEN), //
            Map.entry("SD11-MR", XSENSE_REQUEST_SELF_TEST_SECOND_GEN), //
            Map.entry("SD19-MN", XSENSE_REQUEST_SELF_TEST_SECOND_GEN), //
            Map.entry("SK0Z-3S", XSENSE_REQUEST_SELF_TEST_SECOND_GEN), //
            Map.entry("XC0C-MR", XSENSE_REQUEST_SELF_TEST_SECOND_GEN), //
            Map.entry("XC0M-MR", XSENSE_REQUEST_SELF_TEST_SECOND_GEN), //
            Map.entry("XP0H-MR", XSENSE_REQUEST_SELF_TEST_SECOND_GEN), //
            Map.entry("XP0P-MR", XSENSE_REQUEST_SELF_TEST_SECOND_GEN), //
            Map.entry("SC01-MN", XSENSE_REQUEST_SELF_TEST_SECOND_GEN), //
            Map.entry("SC01-MR", XSENSE_REQUEST_SELF_TEST_SECOND_GEN), //
            Map.entry("CB0T-3B", XSENSE_REQUEST_SELF_TEST_SECOND_GEN), //
            Map.entry("CB0Z-3S", XSENSE_REQUEST_SELF_TEST_SECOND_GEN));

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
    private static final Gson XSENSE_REQUEST_GSON = new GsonBuilder().disableHtmlEscaping().create();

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
        return shadowUpdate(XSENSE_REQUEST_SHADOW_NAME_APP_MODE,
                orderedMap(XSENSE_REQUEST_KEY_SHADOW, XSENSE_REQUEST_FIELD_APP_MODE, XSENSE_REQUEST_KEY_SAFE_MODE,
                        mode.getValue(), XSENSE_REQUEST_KEY_STATION_SN, stationSn, XSENSE_REQUEST_KEY_SOURCE,
                        XSENSE_REQUEST_SOURCE_APP, XSENSE_REQUEST_KEY_FORCE_ARM, XSENSE_REQUEST_FORCE_ARM_OFF,
                        XSENSE_REQUEST_KEY_USER_ID, userId, XSENSE_REQUEST_KEY_USER_PARAM,
                        XSENSE_REQUEST_USER_PARAM_SOURCE_APP));
    }

    /**
     * Returns whether the app can mute an alarm of the given device model.
     */
    public static boolean supportsMute(@Nullable String deviceModel) {
        return deviceModel != null && XSENSE_REQUEST_MUTE_DEFINITIONS.containsKey(deviceModel);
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
        MuteDefinition definition = XSENSE_REQUEST_MUTE_DEFINITIONS.get(deviceModel);
        if (definition == null) {
            return null;
        }
        Map<String, String> desired = orderedMap(XSENSE_SHADOW_KEY_DEVICE_SN, deviceSn, XSENSE_REQUEST_KEY_SHADOW,
                definition.shadow(), XSENSE_REQUEST_KEY_STATION_SN, stationSn, XSENSE_REQUEST_KEY_USER_ID, userId);
        if (definition.timestamp()) {
            desired.put(XSENSE_REQUEST_KEY_TIME, XSENSE_REQUEST_TIME_FORMAT.format(time));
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
        SelfTestDefinition definition = XSENSE_REQUEST_SELF_TEST_DEFINITIONS.get(deviceModel);
        if (definition == null) {
            return null;
        }
        Map<String, String> desired = orderedMap(XSENSE_SHADOW_KEY_DEVICE_SN, deviceSn, XSENSE_REQUEST_KEY_SHADOW,
                definition.shadow(), XSENSE_REQUEST_KEY_STATION_SN, stationSn, XSENSE_REQUEST_KEY_USER_ID, userId,
                XSENSE_REQUEST_KEY_TIME, String.valueOf(time.toEpochMilli()));
        desired.putAll(definition.extra());
        return shadowUpdate(XSENSE_REQUEST_SHADOW_NAME_SELF_TEST_PREFIX + deviceSn, desired);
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
        desired.put(XSENSE_REQUEST_KEY_SHADOW, XSENSE_REQUEST_FIELD_TEMPERATURE_DATA);
        desired.put(XSENSE_SHADOW_KEY_DEVICE_SN, deviceSns);
        desired.put(XSENSE_REQUEST_KEY_SOURCE, XSENSE_REQUEST_SOURCE_APP);
        desired.put(XSENSE_REQUEST_KEY_REPORT, XSENSE_REQUEST_FLAG_ON);
        desired.put(XSENSE_REQUEST_KEY_REPORT_DST, XSENSE_REQUEST_FLAG_ON);
        desired.put(XSENSE_REQUEST_KEY_TIMEOUT, String.valueOf(minutes));
        desired.put(XSENSE_REQUEST_KEY_USER_ID, userId);
        desired.put(XSENSE_REQUEST_KEY_TIME, XSENSE_REQUEST_TIME_FORMAT.format(time));
        desired.put(XSENSE_REQUEST_KEY_STATION_SN, stationSn);
        return shadowUpdate(XSENSE_REQUEST_SHADOW_NAME_TEMPERATURE_DATA, desired);
    }

    private static ShadowUpdate shadowUpdate(String shadowName, Map<String, ?> desired) {
        return new ShadowUpdate(shadowName, XSENSE_REQUEST_GSON
                .toJson(Map.of(XSENSE_SHADOW_KEY_STATE, Map.of(XSENSE_REQUEST_KEY_DESIRED, desired))));
    }
}
