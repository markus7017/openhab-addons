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
package org.openhab.binding.xsense.internal.handler;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;
import static org.openhab.binding.xsense.internal.XSenseBindingConstants.*;

import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.openhab.binding.xsense.internal.api.XSenseApiException;
import org.openhab.binding.xsense.internal.api.XSenseSafeMode;
import org.openhab.binding.xsense.internal.api.dto.XSenseApiDto.House;
import org.openhab.core.config.core.Configuration;
import org.openhab.core.library.types.OnOffType;
import org.openhab.core.library.types.StringType;
import org.openhab.core.thing.Bridge;
import org.openhab.core.thing.ChannelUID;
import org.openhab.core.thing.Thing;
import org.openhab.core.thing.ThingTypeUID;
import org.openhab.core.thing.ThingUID;
import org.openhab.core.thing.binding.BridgeHandler;
import org.openhab.core.thing.binding.ThingHandlerCallback;
import org.openhab.core.thing.binding.builder.BridgeBuilder;
import org.openhab.core.thing.binding.builder.ChannelBuilder;
import org.openhab.core.thing.binding.builder.ThingBuilder;

/**
 * Tests the arm/disarm, mute and self test commands from the channel to the account handler.
 *
 * @author Markus Michels - Initial contribution
 */
@NonNullByDefault
public class XSenseCommandTest {

    private static final int TIMEOUT_MS = 10_000;
    private static final ThingUID HOME_UID = new ThingUID(BINDING_ID, "home", "h1");
    private static final ThingUID STATION_UID = new ThingUID(BINDING_ID, "station", "SN1");
    private static final ChannelUID SAFE_MODE = new ChannelUID(STATION_UID, CHANNEL_SAFE_MODE);

    private final House house = new House();
    private final XSenseAccountHandler accountHandler = mock(XSenseAccountHandler.class);
    private final XSenseHomeHandler homeHandler = mock(XSenseHomeHandler.class);
    private final Bridge station = spy(BridgeBuilder.create(THING_TYPE_STATION, STATION_UID).withBridge(HOME_UID)
            .withConfiguration(new Configuration(Map.of(CONFIG_STATION_SN, "SN1"))).build());
    private final XSenseStationHandler stationHandler = new XSenseStationHandler(station);

    @BeforeEach
    public void setUp() {
        when(homeHandler.getAccountHandler()).thenReturn(accountHandler);
        when(homeHandler.getHouse()).thenReturn(house);
        stationHandler.setCallback(callback(homeHandler));
        stationHandler.initialize();
        clearInvocations(homeHandler);
    }

    private static ThingHandlerCallback callback(BridgeHandler bridgeHandler) {
        Bridge bridge = mock(Bridge.class);
        when(bridge.getHandler()).thenReturn(bridgeHandler);
        ThingHandlerCallback callback = mock(ThingHandlerCallback.class);
        when(callback.getBridge(any())).thenReturn(bridge);
        return callback;
    }

    private XSenseSensorHandler sensorHandler(ThingTypeUID thingType, String deviceSn, String model, String channel,
            ThingHandlerCallback callback) {
        ThingUID uid = new ThingUID(thingType, deviceSn);
        Thing thing = ThingBuilder.create(thingType, uid).withBridge(STATION_UID)
                .withConfiguration(new Configuration(Map.of(CONFIG_DEVICE_SN, deviceSn)))
                .withProperties(Map.of(Thing.PROPERTY_MODEL_ID, model))
                .withChannel(ChannelBuilder.create(new ChannelUID(uid, channel)).build()).build();
        XSenseSensorHandler handler = new XSenseSensorHandler(thing);
        handler.setCallback(callback);
        handler.initialize();
        return handler;
    }

    @Test
    public void safeModeIsSentAndConfirmedByARefresh() throws Exception {
        stationHandler.handleCommand(SAFE_MODE, new StringType("away"));

        verify(homeHandler, timeout(TIMEOUT_MS)).requestRefresh();
        verify(accountHandler).setStationSafeMode(house, "SN1", XSenseSafeMode.AWAY);
    }

    @Test
    public void stationAcceptsCommandsAfterAFailedOne() throws Exception {
        doThrow(new XSenseApiException("rejected")).when(accountHandler).setStationSafeMode(house, "SN1",
                XSenseSafeMode.AWAY);
        stationHandler.handleCommand(SAFE_MODE, new StringType("Away"));
        verify(accountHandler, timeout(TIMEOUT_MS)).setStationSafeMode(house, "SN1", XSenseSafeMode.AWAY);

        stationHandler.handleCommand(SAFE_MODE, new StringType("Home"));

        // Only the accepted command is followed by a refresh
        verify(homeHandler, timeout(TIMEOUT_MS)).requestRefresh();
        verify(accountHandler).setStationSafeMode(house, "SN1", XSenseSafeMode.HOME);
    }

    @Test
    public void safeModeCommandsAreSentInTheOrderReceived() throws Exception {
        CountDownLatch release = new CountDownLatch(1);
        doAnswer(invocation -> release.await(TIMEOUT_MS, TimeUnit.MILLISECONDS)).when(accountHandler)
                .setStationSafeMode(house, "SN1", XSenseSafeMode.DISARMED);

        stationHandler.handleCommand(SAFE_MODE, new StringType("Disarmed"));
        stationHandler.handleCommand(SAFE_MODE, new StringType("Away"));
        verify(accountHandler, timeout(TIMEOUT_MS)).setStationSafeMode(house, "SN1", XSenseSafeMode.DISARMED);
        verify(accountHandler, never()).setStationSafeMode(house, "SN1", XSenseSafeMode.AWAY);
        release.countDown();

        verify(accountHandler, timeout(TIMEOUT_MS)).setStationSafeMode(house, "SN1", XSenseSafeMode.AWAY);
    }

    @Test
    public void nothingIsSentWithoutHomeDataOrDeviceModel() throws Exception {
        stationHandler.muteDevice("D1", null);
        when(homeHandler.getHouse()).thenReturn(null);
        stationHandler.muteDevice("D1", "XS01-M");

        verify(accountHandler, never()).muteDevice(any(), any(), any(), any());
    }

    @Test
    public void muteIsSentAndTheSwitchReturnsToOff() throws Exception {
        ThingHandlerCallback callback = callback(stationHandler);
        XSenseSensorHandler sensor = sensorHandler(THING_TYPE_SMOKE, "D1", "XS01-M", CHANNEL_MUTE, callback);
        ChannelUID mute = new ChannelUID(sensor.getThing().getUID(), CHANNEL_MUTE);

        sensor.handleCommand(mute, OnOffType.ON);

        verify(callback).stateUpdated(mute, OnOffType.OFF);
        verify(accountHandler, timeout(TIMEOUT_MS)).muteDevice(house, "SN1", "XS01-M", "D1");
    }

    @Test
    public void selfTestIsSentAndTheSwitchReturnsToOff() throws Exception {
        ThingHandlerCallback callback = callback(stationHandler);
        XSenseSensorHandler sensor = sensorHandler(THING_TYPE_SMOKE, "D1", "XS01-M", CHANNEL_SELF_TEST, callback);
        ChannelUID selfTest = new ChannelUID(sensor.getThing().getUID(), CHANNEL_SELF_TEST);

        sensor.handleCommand(selfTest, OnOffType.ON);

        verify(callback).stateUpdated(selfTest, OnOffType.OFF);
        verify(accountHandler, timeout(TIMEOUT_MS)).selfTestDevice(house, "SN1", "XS01-M", "D1");
    }

    @Test
    public void muteAllIsSentForTheHomeAndTheSwitchReturnsToOff() throws Exception {
        Bridge home = BridgeBuilder.create(THING_TYPE_HOME, HOME_UID)
                .withBridge(new ThingUID(BINDING_ID, "account", "a1"))
                .withConfiguration(new Configuration(Map.of(CONFIG_HOUSE_ID, "h1"))).build();
        XSenseHomeHandler handler = new XSenseHomeHandler(home);
        ThingHandlerCallback callback = callback(accountHandler);
        handler.setCallback(callback);
        handler.initialize();
        ChannelUID muteAll = new ChannelUID(HOME_UID, CHANNEL_MUTE_ALL);

        handler.handleCommand(muteAll, OnOffType.ON);

        verify(callback).stateUpdated(muteAll, OnOffType.OFF);
        verify(accountHandler, timeout(TIMEOUT_MS)).muteAll("h1");
    }
}
