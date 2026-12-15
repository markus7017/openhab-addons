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

import static org.hamcrest.CoreMatchers.is;
import static org.hamcrest.CoreMatchers.not;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.openhab.binding.shelly.internal.ShellyBindingConstants.*;
import static org.openhab.binding.shelly.internal.ShellyDevices.THING_TYPE_SHELLYPLUSCAMERA;

import java.util.Map;
import java.util.Set;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.openhab.binding.shelly.internal.api.ShellyApiException;
import org.openhab.binding.shelly.internal.api.ShellyApiInterface;
import org.openhab.binding.shelly.internal.api2.Shelly2ApiRpc;
import org.openhab.binding.shelly.internal.api2.dto.ShellyStreamerJsonDTO.Shelly2StreamerAnswer;
import org.openhab.binding.shelly.internal.handler.ShellyThingInterface;
import org.openhab.binding.shelly.internal.provider.ShellyChannelDefinitions;
import org.openhab.binding.shelly.internal.provider.ShellyTranslationProvider;
import org.openhab.core.library.types.StringType;
import org.openhab.core.thing.Thing;
import org.openhab.core.thing.ThingUID;

/**
 * @author Markus Michels - Initial contribution
 */
@NonNullByDefault
@SuppressWarnings({ "null", "unchecked" })
public class ShellyComponentCameraStreamTest {

    @BeforeAll
    static void initChannelDefinitions() {
        ShellyTranslationProvider messages = mock(ShellyTranslationProvider.class);
        when(messages.get(anyString(), any(Object[].class))).thenAnswer(i -> i.getArgument(0));
        new ShellyChannelDefinitions(messages);
    }

    @Test
    void tokensAreRandomAndUrlSafe() {
        String token = ShellyComponentCameraStream.newToken();

        assertThat(token.matches("[A-Za-z0-9_-]{32}"), is(true));
        assertThat(ShellyComponentCameraStream.newToken(), is(not(token)));
    }

    @Test
    void matchesComparesWholeToken() {
        assertThat(ShellyComponentCameraStream.matches("abc", "abc"), is(true));
        assertThat(ShellyComponentCameraStream.matches("abc", "ab"), is(false));
        assertThat(ShellyComponentCameraStream.matches("abc", ""), is(false));
    }

    @Test
    void updateChannelsPublishesUrls() {
        Thing thing = mock(Thing.class);
        when(thing.getUID()).thenReturn(new ThingUID(THING_TYPE_SHELLYPLUSCAMERA, "test"));
        ShellyThingInterface handler = mock(ShellyThingInterface.class);
        when(handler.getThing()).thenReturn(thing);

        ShellyComponentCameraStream.updateChannels(handler, "tok");

        verify(handler).updateThingChannels(eq(Map.of()), argThat(
                channels -> channels.keySet().containsAll(Set.of("camera#webrtcUrlMain", "camera#webrtcUrlSub"))));

        verify(handler).updateChannel(CHANNEL_GROUP_CAMERA, CHANNEL_CAMERA_WEBRTC_MAIN,
                new StringType("/shelly/camera/tok/0"));
        verify(handler).updateChannel(CHANNEL_GROUP_CAMERA, CHANNEL_CAMERA_WEBRTC_SUB,
                new StringType("/shelly/camera/tok/1"));
    }

    @Test
    void emptyAnswerIsAnError() throws Exception {
        Shelly2ApiRpc api = mock(Shelly2ApiRpc.class);
        when(api.apiRequest(anyString(), any(), eq(Shelly2StreamerAnswer.class)))
                .thenReturn(new Shelly2StreamerAnswer());
        ShellyThingInterface handler = mock(ShellyThingInterface.class);
        when(handler.getApi()).thenReturn(api);

        assertThrows(ShellyApiException.class, () -> ShellyComponentCameraStream.getAnswer(handler, 0, "v=0"));
    }

    @Test
    void gen1ApiIsRejected() {
        ShellyThingInterface handler = mock(ShellyThingInterface.class);
        when(handler.getApi()).thenReturn(mock(ShellyApiInterface.class));

        assertThrows(ShellyApiException.class, () -> ShellyComponentCameraStream.getAnswer(handler, 0, "v=0"));
    }
}
