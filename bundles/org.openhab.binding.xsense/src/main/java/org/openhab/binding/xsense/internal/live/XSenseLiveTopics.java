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
package org.openhab.binding.xsense.internal.live;

import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;

/**
 * The {@link XSenseLiveTopics} builds the AWS IoT topics a home is subscribed to and recognizes the received ones.
 *
 * @author Markus Michels - Initial contribution
 */
@NonNullByDefault
public final class XSenseLiveTopics {

    /**
     * What a received topic is about.
     */
    public enum Kind {
        /** A named shadow of a thing was updated, {@code detail} is the shadow name. */
        SHADOW_UPDATE,
        /** A thing connected or disconnected, {@code detail} is "connected" or "disconnected". */
        PRESENCE,
        /** An event of a home, {@code detail} is the event type. */
        EVENT
    }

    /**
     * @param target the thing name, or the house id for an event
     */
    public record Topic(Kind kind, String target, String detail) {
    }

    /** Presence detail of a thing that connected. */
    public static final String XSENSE_TOPIC_PRESENCE_CONNECTED = "connected";

    // Excludes the topic separator and the wildcards
    private static final String XSENSE_TOPIC_NAME = "[A-Za-z0-9_-]+";
    private static final String XSENSE_TOPIC_SEPARATOR = "/";
    private static final String XSENSE_TOPIC_WILDCARD = "+";
    private static final String XSENSE_TOPIC_THINGS_PREFIX = "$aws/things/";
    private static final String XSENSE_TOPIC_SHADOW_NAME = "/shadow/name/";
    private static final String XSENSE_TOPIC_UPDATE_SUFFIX = "/update";
    private static final String XSENSE_TOPIC_PRESENCE_PREFIX = "$aws/events/presence/";
    private static final String XSENSE_TOPIC_EVENTS_PREFIX = "@xsense/events/";
    private static final String XSENSE_TOPIC_NAME_GROUP = "(" + XSENSE_TOPIC_NAME + ")";
    private static final Pattern XSENSE_TOPIC_NAME_PATTERN = Pattern.compile(XSENSE_TOPIC_NAME);
    private static final Pattern XSENSE_TOPIC_SHADOW_UPDATE = Pattern.compile(Pattern.quote(XSENSE_TOPIC_THINGS_PREFIX)
            + XSENSE_TOPIC_NAME_GROUP + Pattern.quote(XSENSE_TOPIC_SHADOW_NAME) + XSENSE_TOPIC_NAME_GROUP
            + Pattern.quote(XSENSE_TOPIC_UPDATE_SUFFIX));
    private static final Pattern XSENSE_TOPIC_PRESENCE = Pattern.compile(Pattern.quote(XSENSE_TOPIC_PRESENCE_PREFIX)
            + XSENSE_TOPIC_NAME_GROUP + XSENSE_TOPIC_SEPARATOR + XSENSE_TOPIC_NAME_GROUP);
    private static final Pattern XSENSE_TOPIC_EVENT = Pattern.compile(Pattern.quote(XSENSE_TOPIC_EVENTS_PREFIX)
            + XSENSE_TOPIC_NAME_GROUP + XSENSE_TOPIC_SEPARATOR + XSENSE_TOPIC_NAME_GROUP);

    private XSenseLiveTopics() {
    }

    /**
     * Returns the topics of a home: its events and shadows, and the shadows and presence of its base stations. Names
     * that could act as a wildcard or separator are left out.
     *
     * @param houseId id of the home
     * @param stationThings shadow thing names of the base stations, e.g. "SBS50" + serial number
     */
    public static Set<String> forHouse(String houseId, Collection<String> stationThings) {
        Set<String> topics = new LinkedHashSet<>();
        if (XSENSE_TOPIC_NAME_PATTERN.matcher(houseId).matches()) {
            topics.add(XSENSE_TOPIC_EVENTS_PREFIX + XSENSE_TOPIC_WILDCARD + XSENSE_TOPIC_SEPARATOR + houseId);
            topics.add(shadowUpdates(houseId));
        }
        for (String thing : stationThings) {
            if (XSENSE_TOPIC_NAME_PATTERN.matcher(thing).matches()) {
                topics.add(shadowUpdates(thing));
                topics.add(XSENSE_TOPIC_PRESENCE_PREFIX + XSENSE_TOPIC_WILDCARD + XSENSE_TOPIC_SEPARATOR + thing);
            }
        }
        return topics;
    }

    private static String shadowUpdates(String thing) {
        return XSENSE_TOPIC_THINGS_PREFIX + thing + XSENSE_TOPIC_SHADOW_NAME + XSENSE_TOPIC_WILDCARD
                + XSENSE_TOPIC_UPDATE_SUFFIX;
    }

    /**
     * Recognizes a received topic. The answers to shadow updates (accepted, documents, rejected) are not recognized.
     *
     * @return the topic, or null if it is not one of those subscribed
     */
    public static @Nullable Topic parse(String topic) {
        Matcher matcher = XSENSE_TOPIC_SHADOW_UPDATE.matcher(topic);
        if (matcher.matches()) {
            return new Topic(Kind.SHADOW_UPDATE, matcher.group(1), matcher.group(2));
        }
        matcher = XSENSE_TOPIC_PRESENCE.matcher(topic);
        if (matcher.matches()) {
            return new Topic(Kind.PRESENCE, matcher.group(2), matcher.group(1));
        }
        matcher = XSENSE_TOPIC_EVENT.matcher(topic);
        if (matcher.matches()) {
            return new Topic(Kind.EVENT, matcher.group(2), matcher.group(1));
        }
        return null;
    }
}
