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

import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.BiConsumer;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.openhab.binding.xsense.internal.api.dto.XSenseApiDto.Device;
import org.openhab.binding.xsense.internal.api.dto.XSenseDeviceState;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;

/**
 * The {@link XSenseStationShadow} assigns the sensor states of a base station shadow to the sensors of the station.
 *
 * The records are located in the "devs" object of the reported state or directly in the reported state. Their key is
 * either the serial number or the id of the sensor.
 *
 * @author Andreas Rothstein - Initial contribution
 */
@NonNullByDefault
public class XSenseStationShadow {

    /** Named shadow the station reports the state of its sensors in. */
    public static final String XSENSE_SHADOW_NAME_MAIN_PAGE = "2nd_mainpage";

    /** Named shadow the station reports the result of a self test in. */
    public static final String XSENSE_SHADOW_NAME_SELF_TEST_REPORT = "2nd_selftestup";

    static final String XSENSE_SHADOW_KEY_DEVICE_SN = "deviceSN";
    static final String XSENSE_SHADOW_KEY_STATE = "state";
    private static final String XSENSE_SHADOW_KEY_REPORTED = "reported";
    private static final String XSENSE_SHADOW_KEY_DEVS = "devs";
    private static final String XSENSE_SHADOW_KEY_SELF_TEST = "selfTest";
    private static final Set<String> XSENSE_SHADOW_SELF_TEST_PASSED = Set.of("0", "success", "successful", "ok", "pass",
            "passed");
    private static final Set<String> XSENSE_SHADOW_SELF_TEST_FAILED = Set.of("1", "fail", "failed", "failure", "error");
    // Newer detectors report one flag per possible fault instead of a result
    private static final List<String> XSENSE_SHADOW_SELF_TEST_FAULT_KEYS = List.of("selfTestCoFault",
            "selfTestSmokeFault", "selfTestLowPower", "selfTestLifeEnd");
    private static final Set<String> XSENSE_SHADOW_FAULT_SET = Set.of("1", "true");
    private static final Set<String> XSENSE_SHADOW_FAULT_CLEAR = Set.of("0", "false");
    private static final String XSENSE_SHADOW_NO_TEXT = "";

    private static final Logger LOGGER = LoggerFactory.getLogger(XSenseStationShadow.class);

    private XSenseStationShadow() {
    }

    /**
     * Returns the reported states by sensor serial number. Sensors without a report are not contained.
     *
     * A key naming more than one sensor is ignored, because an alarm must not show up at the wrong sensor.
     */
    public static Map<String, XSenseDeviceState> deviceStates(JsonObject shadow, Collection<Device> devices) {
        Map<String, XSenseDeviceState> states = new HashMap<>();
        forEachRecord(shadow, devices,
                (serial, record) -> states.merge(serial, XSenseDeviceState.of(record), XSenseDeviceState::merge));
        return states;
    }

    /**
     * Returns the results of the self test report by sensor serial number, true if the test has been passed. Sensors
     * without a known result are not contained.
     */
    public static Map<String, Boolean> selfTestResults(JsonObject shadow, Collection<Device> devices) {
        Map<String, Boolean> results = new HashMap<>();
        BiConsumer<String, JsonObject> consumer = (serial, record) -> {
            Boolean passed = selfTestPassed(record);
            if (passed != null) {
                results.merge(serial, passed, Boolean::logicalAnd);
            } else {
                LOGGER.debug("Unknown self test report of {}: result {}, fields {}", serial,
                        record.get(XSENSE_SHADOW_KEY_SELF_TEST), record.keySet());
            }
        };
        forEachRecord(shadow, devices, consumer);
        // The report of a single sensor may also be located directly in the reported state
        JsonObject reported = child(child(shadow, XSENSE_SHADOW_KEY_STATE), XSENSE_SHADOW_KEY_REPORTED);
        if (reported != null && reported.get(XSENSE_SHADOW_KEY_DEVICE_SN) instanceof JsonPrimitive deviceSn) {
            String serial = serialByKey(devices).get(deviceSn.getAsString());
            if (serial != null) {
                consumer.accept(serial, reported);
            }
        }
        return results;
    }

    private static @Nullable Boolean selfTestPassed(JsonObject record) {
        String result = text(record, XSENSE_SHADOW_KEY_SELF_TEST);
        if (XSENSE_SHADOW_SELF_TEST_FAILED.contains(result)) {
            return false;
        }
        List<String> faults = XSENSE_SHADOW_SELF_TEST_FAULT_KEYS.stream().filter(record::has)
                .map(key -> text(record, key)).toList();
        if (faults.stream().anyMatch(XSENSE_SHADOW_FAULT_SET::contains)) {
            return false;
        }
        if (result.isEmpty() ? faults.isEmpty() : !XSENSE_SHADOW_SELF_TEST_PASSED.contains(result)) {
            return null;
        }
        return faults.stream().allMatch(XSENSE_SHADOW_FAULT_CLEAR::contains) ? true : null;
    }

    private static String text(JsonObject record, String key) {
        return record.get(key) instanceof JsonPrimitive value ? value.getAsString().trim().toLowerCase(Locale.ROOT)
                : XSENSE_SHADOW_NO_TEXT;
    }

    private static void forEachRecord(JsonObject shadow, Collection<Device> devices,
            BiConsumer<String, JsonObject> consumer) {
        Map<String, String> serialByKey = serialByKey(devices);
        JsonObject reported = child(child(shadow, XSENSE_SHADOW_KEY_STATE), XSENSE_SHADOW_KEY_REPORTED);
        collect(reported, serialByKey, consumer);
        collect(child(reported, XSENSE_SHADOW_KEY_DEVS), serialByKey, consumer);
    }

    private static Map<String, String> serialByKey(Collection<Device> devices) {
        Map<String, String> serialByKey = new HashMap<>();
        Set<String> ambiguousKeys = new HashSet<>();
        for (Device device : devices) {
            String serial = device.deviceSn;
            if (serial == null || serial.isBlank()) {
                continue;
            }
            Set<String> keys = new HashSet<>(List.of(serial));
            String id = device.deviceId;
            if (id != null && !id.isBlank()) {
                keys.add(id);
            }
            for (String key : keys) {
                if (serialByKey.containsKey(key)) {
                    ambiguousKeys.add(key);
                }
                serialByKey.put(key, serial);
            }
        }
        serialByKey.keySet().removeAll(ambiguousKeys);
        serialByKey.values().removeAll(ambiguousKeys);
        return serialByKey;
    }

    private static void collect(@Nullable JsonObject records, Map<String, String> serialByKey,
            BiConsumer<String, JsonObject> consumer) {
        if (records == null) {
            return;
        }
        for (Map.Entry<String, JsonElement> entry : records.entrySet()) {
            String serial = serialByKey.get(entry.getKey());
            if (serial != null && entry.getValue() instanceof JsonObject record) {
                consumer.accept(serial, record);
            }
        }
    }

    private static @Nullable JsonObject child(@Nullable JsonObject parent, String name) {
        return parent != null && parent.get(name) instanceof JsonObject object ? object : null;
    }
}
