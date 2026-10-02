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

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.annotations.SerializedName;

/**
 * {@link ShellyVirtualComponentsJsonDTO} includes constants and structures used for the Shelly Virtual Components
 * (Boolean/Number/Text/Enum/Group) JSON mapping.
 *
 * @author Markus Michels - Initial contribution
 */
public class ShellyVirtualComponentsJsonDTO {
    public static final String SHELLYRPC_METHOD_GETCOMPONENTS = "Shelly.GetComponents";
    public static final String SHELLY2_VCOMP_GROUP = "group";
    public static final String SHELLY2_VCOMP_KEY_SEPARATOR = ":";
    public static final String SHELLY2_VCOMP_VALUE = "value";
    public static final String SHELLY2_VCOMP_INCLUDE_STATUS = "status";
    public static final String SHELLY2_VCOMP_INCLUDE_CONFIG = "config";
    public static final String SHELLY2_VCOMP_SET_SUFFIX = ".Set"; // <Type>.Set

    public static class ShellyVCGetComponentsParams {
        @SerializedName("dynamic_only")
        public Boolean dynamicOnly = true;
        public String[] include = { SHELLY2_VCOMP_INCLUDE_STATUS, SHELLY2_VCOMP_INCLUDE_CONFIG };
        public @Nullable Integer offset;
    }

    public static class ShellyVCGetComponentsResult {
        public @Nullable List<ShellyVCComponentEntry> components;
        public @Nullable Integer total;
    }

    public static class ShellyVCComponentEntry {
        public @Nullable String key; // e.g. "boolean:200"
        public @Nullable JsonObject status;
        public @Nullable JsonObject config;
    }

    public static class ShellyVCSetParams {
        public Integer id;
        public @Nullable Object value;
    }

    /**
     * Parsed from the component's config, type and value are filled from key and status.
     */
    public static class ShellyVCComponent {
        public transient String type = "";
        public int id;
        public transient volatile @Nullable JsonElement value; // type-dependent, group: array of member keys
        public @Nullable String name;
        public @Nullable Double min; // number
        public @Nullable Double max; // number
        @SerializedName("max_len")
        public @Nullable Integer maxLen; // text
        public @Nullable String[] options; // enum
    }
}
