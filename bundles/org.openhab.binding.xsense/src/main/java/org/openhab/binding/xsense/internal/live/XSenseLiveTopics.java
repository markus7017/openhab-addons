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

    // Excludes the topic separator and the wildcards
    private static final String NAME = "[A-Za-z0-9_-]+";
    private static final Pattern NAME_PATTERN = Pattern.compile(NAME);
    private static final Pattern SHADOW_UPDATE = Pattern
            .compile("\\$aws/things/(" + NAME + ")/shadow/name/(" + NAME + ")/update");
    private static final Pattern PRESENCE = Pattern.compile("\\$aws/events/presence/(" + NAME + ")/(" + NAME + ")");
    private static final Pattern EVENT = Pattern.compile("@xsense/events/(" + NAME + ")/(" + NAME + ")");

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
        if (NAME_PATTERN.matcher(houseId).matches()) {
            topics.add("@xsense/events/+/" + houseId);
            topics.add(shadowUpdates(houseId));
        }
        for (String thing : stationThings) {
            if (NAME_PATTERN.matcher(thing).matches()) {
                topics.add(shadowUpdates(thing));
                topics.add("$aws/events/presence/+/" + thing);
            }
        }
        return topics;
    }

    private static String shadowUpdates(String thing) {
        return "$aws/things/" + thing + "/shadow/name/+/update";
    }

    /**
     * Recognizes a received topic. The answers to shadow updates (accepted, documents, rejected) are not recognized.
     *
     * @return the topic, or null if it is not one of those subscribed
     */
    public static @Nullable Topic parse(String topic) {
        Matcher matcher = SHADOW_UPDATE.matcher(topic);
        if (matcher.matches()) {
            return new Topic(Kind.SHADOW_UPDATE, matcher.group(1), matcher.group(2));
        }
        matcher = PRESENCE.matcher(topic);
        if (matcher.matches()) {
            return new Topic(Kind.PRESENCE, matcher.group(2), matcher.group(1));
        }
        matcher = EVENT.matcher(topic);
        if (matcher.matches()) {
            return new Topic(Kind.EVENT, matcher.group(2), matcher.group(1));
        }
        return null;
    }
}
