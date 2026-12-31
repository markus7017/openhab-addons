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

import static org.junit.jupiter.api.Assertions.*;

import java.util.List;
import java.util.Set;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.openhab.binding.xsense.internal.live.XSenseLiveTopics.Kind;
import org.openhab.binding.xsense.internal.live.XSenseLiveTopics.Topic;

/**
 * Tests the {@link XSenseLiveTopics} with the topics the X-Sense app subscribes to.
 *
 * @author Markus Michels - Initial contribution
 */
@NonNullByDefault
public class XSenseLiveTopicsTest {

    @Test
    public void homeAndStationTopicsAreSubscribed() {
        assertEquals(
                Set.of("@xsense/events/+/h1", "$aws/things/h1/shadow/name/+/update",
                        "$aws/things/SBS50st1/shadow/name/+/update", "$aws/events/presence/+/SBS50st1"),
                XSenseLiveTopics.forHouse("h1", List.of("SBS50st1")));
    }

    @Test
    public void namesThatActAsWildcardsAreLeftOut() {
        assertEquals(Set.of(), XSenseLiveTopics.forHouse("#", List.of("SBS50+", "SBS50/x")));
    }

    @Test
    public void receivedTopicsAreRecognized() {
        assertEquals(new Topic(Kind.SHADOW_UPDATE, "SBS50st1", "2nd_mainpage"),
                XSenseLiveTopics.parse("$aws/things/SBS50st1/shadow/name/2nd_mainpage/update"));
        assertEquals(new Topic(Kind.PRESENCE, "SBS50st1", "disconnected"),
                XSenseLiveTopics.parse("$aws/events/presence/disconnected/SBS50st1"));
        assertEquals(new Topic(Kind.EVENT, "h1", "alarm"), XSenseLiveTopics.parse("@xsense/events/alarm/h1"));
    }

    @ParameterizedTest
    @ValueSource(strings = { "$aws/things/SBS50st1/shadow/name/2nd_mainpage/update/accepted",
            "$aws/things/SBS50st1/shadow/name/2nd_mainpage/update/documents", "other/topic", "" })
    public void otherTopicsAreNotRecognized(String topic) {
        assertNull(XSenseLiveTopics.parse(topic));
    }
}
