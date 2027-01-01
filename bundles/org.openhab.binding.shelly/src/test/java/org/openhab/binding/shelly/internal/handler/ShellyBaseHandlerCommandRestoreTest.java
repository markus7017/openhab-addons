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
package org.openhab.binding.shelly.internal.handler;

import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.openhab.binding.shelly.internal.ShellyBindingConstants.*;
import static org.openhab.binding.shelly.internal.ShellyDevices.THING_TYPE_SHELLYPLUS1PM;
import static org.openhab.binding.shelly.internal.util.ShellyUtils.mkChannelId;

import java.lang.reflect.Field;
import java.util.concurrent.atomic.AtomicInteger;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jetty.http.HttpStatus;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.openhab.binding.shelly.internal.api.ShellyApiException;
import org.openhab.binding.shelly.internal.api.ShellyApiInterface;
import org.openhab.binding.shelly.internal.api.ShellyApiResult;
import org.openhab.binding.shelly.internal.api.ShellyDeviceProfile;
import org.openhab.binding.shelly.internal.provider.ShellyTranslationProvider;
import org.openhab.binding.shelly.internal.util.ShellyChannelCache;
import org.openhab.core.library.types.OnOffType;
import org.openhab.core.library.types.PercentType;
import org.openhab.core.library.types.QuantityType;
import org.openhab.core.library.unit.Units;
import org.openhab.core.thing.ChannelUID;
import org.openhab.core.thing.Thing;
import org.openhab.core.thing.ThingStatus;
import org.openhab.core.thing.ThingStatusDetail;
import org.openhab.core.thing.ThingStatusInfo;
import org.openhab.core.thing.ThingUID;
import org.slf4j.LoggerFactory;

import com.google.gson.JsonSyntaxException;

/**
 * Tests that a failed command restores the previous channel state although the channel cache already holds it.
 *
 * @author Markus Michels - Initial contribution
 */
@NonNullByDefault({})
@SuppressWarnings("null")
class ShellyBaseHandlerCommandRestoreTest {
    private static final String SHELLY_HANDLER_RELAY_OUTPUT = mkChannelId(CHANNEL_GROUP_RELAY_CONTROL, CHANNEL_OUTPUT);
    private static final ThingUID SHELLY_HANDLER_THING_UID = new ThingUID(THING_TYPE_SHELLYPLUS1PM, "test");
    private static final ChannelUID SHELLY_HANDLER_CHANNEL_UID = new ChannelUID(SHELLY_HANDLER_THING_UID,
            SHELLY_HANDLER_RELAY_OUTPUT);
    private static final String SHELLY_HANDLER_BRIGHTNESS_VALUE = mkChannelId(CHANNEL_GROUP_LIGHT_CONTROL,
            CHANNEL_BRIGHTNESS + "$Value");

    private final ShellyThingInterface publisher = mock(ShellyThingInterface.class);
    private ShellyBaseHandler handler;
    private ShellyChannelCache cache;

    @BeforeEach
    void setUp() throws Exception {
        when(publisher.getThingName()).thenReturn("test");
        cache = new ShellyChannelCache(publisher);
        cache.enable();

        ShellyDeviceProfile profile = new ShellyDeviceProfile(THING_TYPE_SHELLYPLUS1PM);
        profile.initialized = true;
        Thing thing = mock(Thing.class);
        when(thing.getThingTypeUID()).thenReturn(THING_TYPE_SHELLYPLUS1PM);
        when(thing.getStatus()).thenReturn(ThingStatus.ONLINE);
        when(thing.getStatusInfo()).thenReturn(new ThingStatusInfo(ThingStatus.ONLINE, ThingStatusDetail.NONE, null));

        handler = mock(ShellyBaseHandler.class, CALLS_REAL_METHODS);
        setField("api", mock(ShellyApiInterface.class));
        setField("logger", LoggerFactory.getLogger(ShellyBaseHandler.class));
        setField("messages", mock(ShellyTranslationProvider.class));
        setField("thing", thing);
        setField("thingName", "test");
        setField("cache", cache);
        setField("vibrationFilter", new AtomicInteger());
        handler.profile = profile;
        doReturn(profile).when(handler).getProfile(anyBoolean());
    }

    @Test
    void failedCommandRepublishesUnchangedState() throws Exception {
        cache.updateChannel(SHELLY_HANDLER_RELAY_OUTPUT, OnOffType.OFF);
        clearInvocations(publisher);
        doThrow(throttled()).when(handler).handleDeviceCommand(any(), any());

        handler.handleCommand(SHELLY_HANDLER_CHANNEL_UID, OnOffType.ON);

        verify(publisher).publishState(SHELLY_HANDLER_RELAY_OUTPUT, OnOffType.OFF);
    }

    @Test
    void failedDimmerCommandRestoresBrightness() throws Exception {
        QuantityType<?> brightness = new QuantityType<>(40, Units.PERCENT);
        cache.updateChannel(SHELLY_HANDLER_BRIGHTNESS_VALUE, brightness);
        clearInvocations(publisher);
        doThrow(throttled()).when(handler).handleDeviceCommand(any(), any());

        handler.handleCommand(
                new ChannelUID(SHELLY_HANDLER_THING_UID, mkChannelId(CHANNEL_GROUP_LIGHT_CONTROL, CHANNEL_BRIGHTNESS)),
                new PercentType(80));

        verify(publisher).publishState(SHELLY_HANDLER_BRIGHTNESS_VALUE, brightness);
    }

    @ParameterizedTest
    @ValueSource(ints = { HttpStatus.UNAUTHORIZED_401, HttpStatus.BAD_REQUEST_400,
            HttpStatus.INTERNAL_SERVER_ERROR_500 })
    void commandRejectedByDeviceRestoresState(int httpCode) throws Exception {
        cache.updateChannel(SHELLY_HANDLER_RELAY_OUTPUT, OnOffType.OFF);
        clearInvocations(publisher);
        doNothing().when(handler).setThingOfflineAndDisconnect(any(), any(), any());
        doThrow(new ShellyApiException(ShellyApiResult.builder().httpCode(httpCode).build())).when(handler)
                .handleDeviceCommand(any(), any());

        handler.handleCommand(SHELLY_HANDLER_CHANNEL_UID, OnOffType.ON);

        verify(publisher).publishState(SHELLY_HANDLER_RELAY_OUTPUT, OnOffType.OFF);
    }

    @Test
    void commandWithInvalidResponseRestoresState() throws Exception {
        cache.updateChannel(SHELLY_HANDLER_RELAY_OUTPUT, OnOffType.OFF);
        clearInvocations(publisher);
        doNothing().when(handler).setThingOfflineAndDisconnect(any(), any(), any());
        doThrow(new ShellyApiException(ShellyApiResult.builder().build(), new JsonSyntaxException("invalid")))
                .when(handler).handleDeviceCommand(any(), any());

        handler.handleCommand(SHELLY_HANDLER_CHANNEL_UID, OnOffType.ON);

        verify(publisher).publishState(SHELLY_HANDLER_RELAY_OUTPUT, OnOffType.OFF);
    }

    @Test
    void failedCommandWithoutKnownStatePublishesNothing() throws Exception {
        doThrow(throttled()).when(handler).handleDeviceCommand(any(), any());

        handler.handleCommand(SHELLY_HANDLER_CHANNEL_UID, OnOffType.ON);

        verify(publisher, never()).publishState(any(), any());
    }

    private static ShellyApiException throttled() {
        return new ShellyApiException(ShellyApiResult.builder().httpCode(HttpStatus.TOO_MANY_REQUESTS_429).build());
    }

    private void setField(String fieldName, Object value) throws Exception {
        for (Class<?> c = handler.getClass(); c != null; c = c.getSuperclass()) {
            try {
                Field f = c.getDeclaredField(fieldName);
                f.setAccessible(true);
                f.set(handler, value);
                return;
            } catch (NoSuchFieldException e) {
                continue;
            }
        }
        throw new NoSuchFieldException(fieldName);
    }
}
