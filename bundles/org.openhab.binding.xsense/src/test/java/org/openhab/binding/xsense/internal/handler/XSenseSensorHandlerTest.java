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

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;
import static org.openhab.binding.xsense.internal.XSenseBindingConstants.*;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.junit.jupiter.api.Test;
import org.openhab.binding.xsense.internal.api.dto.XSenseApiDto.Device;
import org.openhab.binding.xsense.internal.api.dto.XSenseApiDto.Station;
import org.openhab.binding.xsense.internal.api.dto.XSenseDeviceState;
import org.openhab.binding.xsense.internal.mqtt.XSenseLocalState;
import org.openhab.core.config.core.Configuration;
import org.openhab.core.library.types.DecimalType;
import org.openhab.core.library.types.OnOffType;
import org.openhab.core.library.types.OpenClosedType;
import org.openhab.core.library.types.QuantityType;
import org.openhab.core.thing.Bridge;
import org.openhab.core.thing.ChannelUID;
import org.openhab.core.thing.Thing;
import org.openhab.core.thing.ThingStatus;
import org.openhab.core.thing.ThingStatusDetail;
import org.openhab.core.thing.ThingStatusInfo;
import org.openhab.core.thing.ThingTypeUID;
import org.openhab.core.thing.ThingUID;
import org.openhab.core.thing.binding.ThingHandlerCallback;
import org.openhab.core.thing.binding.builder.BridgeBuilder;
import org.openhab.core.thing.binding.builder.ChannelBuilder;
import org.openhab.core.thing.binding.builder.ThingBuilder;
import org.openhab.core.thing.binding.builder.ThingStatusInfoBuilder;
import org.openhab.core.types.State;
import org.openhab.core.types.UnDefType;

/**
 * Tests the live states of the {@link XSenseSensorHandler}.
 *
 * @author Andreas Rothstein - Initial contribution
 */
@NonNullByDefault
public class XSenseSensorHandlerTest {

    private static final XSensePath PATH = XSensePath.account("a1").withHome("h1", "Home").withStation("st1", "Hall");
    private static final XSenseDeviceState QUIET = new XSenseDeviceState(true, false, 3, 2, 0, false, false, null, null,
            null);
    private static final XSenseDeviceState ALARM = new XSenseDeviceState(true, true, 1, 0, 80, true, true, true, 21.5,
            48.0);
    private static final XSenseDeviceState DISCONNECTED = new XSenseDeviceState(false, false, 3, 2, 0, false, false,
            null, null, null);

    private final ThingHandlerCallback callback = mock(ThingHandlerCallback.class);
    private final Map<String, State> states = new HashMap<>();

    private XSenseSensorHandler handler(ThingTypeUID thingType, String... channelIds) {
        ThingUID uid = new ThingUID(thingType, "test");
        Thing thing = ThingBuilder
                .create(thingType, uid).withChannels(Stream.of(channelIds)
                        .map(id -> ChannelBuilder.create(new ChannelUID(uid, id)).build()).toList())
                .withConfiguration(new Configuration(Map.of("deviceSn", "sn1"))).build();
        doAnswer(invocation -> {
            thing.setStatusInfo(invocation.getArgument(1));
            return null;
        }).when(callback).statusUpdated(any(), any());
        doAnswer(invocation -> {
            ChannelUID channelUID = invocation.getArgument(0);
            return states.put(channelUID.getId(), invocation.getArgument(1));
        }).when(callback).stateUpdated(any(), any());
        XSenseSensorHandler handler = new XSenseSensorHandler(thing);
        handler.setCallback(callback);
        handler.initialize();
        return handler;
    }

    private static Device device(@Nullable XSenseDeviceState state) {
        Device device = new Device();
        device.deviceSn = "sn1";
        device.state = state;
        return device;
    }

    private void assertStatus(XSenseSensorHandler handler, ThingStatus status, ThingStatusDetail detail) {
        ThingStatusInfo info = handler.getThing().getStatusInfo();
        assertEquals(status, info.getStatus());
        assertEquals(detail, info.getStatusDetail());
    }

    private void assertLiveStates(Map<String, State> expected) {
        Map<String, State> live = new HashMap<>(states);
        live.remove(CHANNEL_PATH);
        assertEquals(expected, live);
    }

    @Test
    public void smokeAlarmIsPublishedAndCleared() {
        XSenseSensorHandler handler = handler(THING_TYPE_SMOKE);

        handler.updateFromInventory(device(ALARM), PATH);
        assertLiveStates(Map.of(CHANNEL_ALARM_SMOKE, OnOffType.ON, CHANNEL_BATTERY, new DecimalType(33),
                CHANNEL_LOW_BATTERY, OnOffType.ON, CHANNEL_SIGNAL, DecimalType.ZERO));
        assertStatus(handler, ThingStatus.ONLINE, ThingStatusDetail.NONE);

        handler.updateFromInventory(device(QUIET), PATH);
        assertLiveStates(Map.of(CHANNEL_ALARM_SMOKE, OnOffType.OFF, CHANNEL_BATTERY, new DecimalType(100),
                CHANNEL_LOW_BATTERY, OnOffType.OFF, CHANNEL_SIGNAL, new DecimalType(2)));
    }

    @Test
    public void everySensorTypePublishesItsOwnChannels() {
        Map<ThingTypeUID, Map<String, State>> expected = Map.ofEntries(
                Map.entry(THING_TYPE_CO,
                        Map.of(CHANNEL_ALARM_CO, OnOffType.ON, CHANNEL_CO_PPM, QuantityType.valueOf("80 ppm"))),
                Map.entry(THING_TYPE_SMOKECO,
                        Map.of(CHANNEL_ALARM, OnOffType.ON, CHANNEL_CO_PPM, QuantityType.valueOf("80 ppm"))),
                Map.entry(THING_TYPE_HEAT, Map.of(CHANNEL_ALARM_HEAT, OnOffType.ON)),
                Map.entry(THING_TYPE_WATER, Map.of(CHANNEL_ALARM_WATER, OnOffType.ON)),
                Map.entry(THING_TYPE_DOOR, Map.of(CHANNEL_CONTACT, OpenClosedType.OPEN)),
                Map.entry(THING_TYPE_MOTION, Map.of(CHANNEL_MOTION, OnOffType.ON)),
                Map.entry(THING_TYPE_LISTENER, Map.of(CHANNEL_ALARM, OnOffType.ON)),
                Map.entry(THING_TYPE_DRIVEWAY, Map.of(CHANNEL_ALARM, OnOffType.ON)),
                Map.entry(THING_TYPE_MAILBOX, Map.of(CHANNEL_ALARM, OnOffType.ON)),
                Map.entry(THING_TYPE_KEYPAD, Map.of(CHANNEL_ARMED, OnOffType.ON)),
                Map.entry(THING_TYPE_THERMOHYGRO, Map.of(CHANNEL_TEMPERATURE, QuantityType.valueOf("21.5 °C"),
                        CHANNEL_HUMIDITY, QuantityType.valueOf("48 %"))));
        expected.forEach((thingType, channels) -> {
            states.clear();
            handler(thingType).updateFromInventory(device(ALARM), PATH);

            Map<String, State> all = new HashMap<>(channels);
            all.put(CHANNEL_BATTERY, new DecimalType(33));
            all.put(CHANNEL_LOW_BATTERY, OnOffType.ON);
            all.put(CHANNEL_SIGNAL, DecimalType.ZERO);
            assertLiveStates(all);
        });
    }

    private void assertUndefined() {
        assertLiveStates(Map.of(CHANNEL_ALARM_SMOKE, UnDefType.UNDEF, CHANNEL_BATTERY, UnDefType.UNDEF,
                CHANNEL_LOW_BATTERY, UnDefType.UNDEF, CHANNEL_SIGNAL, UnDefType.UNDEF));
    }

    @Test
    public void missingReportMakesTheStatesUndefined() {
        XSenseSensorHandler handler = handler(THING_TYPE_SMOKE);
        handler.updateFromInventory(device(QUIET), PATH);

        handler.updateFromInventory(device(null), PATH);

        assertUndefined();
        assertStatus(handler, ThingStatus.UNKNOWN, ThingStatusDetail.NONE);
    }

    @Test
    public void alarmWithoutOnlineFlagIsShownAfterADisconnectReport() {
        XSenseSensorHandler handler = handler(THING_TYPE_SMOKE);
        handler.updateFromInventory(device(DISCONNECTED), PATH);

        handler.updateFromInventory(device(new XSenseDeviceState(null, true, 3, 2, null, null, null, null, null, null)),
                PATH);

        assertEquals(OnOffType.ON, states.get(CHANNEL_ALARM_SMOKE));
    }

    @Test
    public void localOnlineReportOverridesAnOlderCloudDisconnect() {
        XSenseSensorHandler handler = handler(THING_TYPE_SMOKE);
        handler.updateFromInventory(device(DISCONNECTED), PATH);
        handler.updateLocalState(new XSenseLocalState(true, false, 1));

        Device device = device(new XSenseDeviceState(null, false, 3, 2, null, null, null, null, null, null));
        device.stateTime = 2;
        handler.updateFromInventory(device, PATH);

        assertEquals(OnOffType.OFF, states.get(CHANNEL_ALARM_SMOKE));
        assertEquals(new DecimalType(100), states.get(CHANNEL_BATTERY));
        assertStatus(handler, ThingStatus.ONLINE, ThingStatusDetail.NONE);
    }

    @Test
    public void disconnectedSensorStaysOfflineUntilItIsReportedOnline() {
        XSenseSensorHandler handler = handler(THING_TYPE_SMOKE);
        handler.updateFromInventory(device(QUIET), PATH);
        XSenseDeviceState withoutOnlineFlag = new XSenseDeviceState(null, false, 3, 2, null, null, null, null, null,
                null);

        for (XSenseDeviceState state : List.of(DISCONNECTED, withoutOnlineFlag)) {
            handler.updateFromInventory(device(state), PATH);
            assertUndefined();
            assertStatus(handler, ThingStatus.OFFLINE, ThingStatusDetail.COMMUNICATION_ERROR);
        }

        handler.updateFromInventory(device(QUIET), PATH);
        assertEquals(OnOffType.OFF, states.get(CHANNEL_ALARM_SMOKE));
        assertStatus(handler, ThingStatus.ONLINE, ThingStatusDetail.NONE);
    }

    @Test
    public void removedSensorAndOfflineBridgeMakeTheStatesUndefined() {
        XSenseSensorHandler handler = handler(THING_TYPE_SMOKE);
        handler.updateFromInventory(device(QUIET), PATH);
        handler.updateFromInventory(null, PATH);
        assertUndefined();
        assertStatus(handler, ThingStatus.OFFLINE, ThingStatusDetail.GONE);

        handler.updateFromInventory(device(QUIET), PATH);
        handler.bridgeStatusChanged(ThingStatusInfoBuilder.create(ThingStatus.OFFLINE).build());
        assertUndefined();
        assertStatus(handler, ThingStatus.OFFLINE, ThingStatusDetail.BRIDGE_OFFLINE);
    }

    @Test
    public void localCoStateIsUsedWithoutTheCloud() {
        XSenseSensorHandler handler = handler(THING_TYPE_CO, CHANNEL_CO_FAULT);
        handler.updateFromInventory(device(QUIET), PATH);
        handler.updateLocalState(new XSenseLocalState(true, false, 1, 4.0));
        assertEquals(OnOffType.OFF, states.get(CHANNEL_ALARM_CO));
        assertEquals(QuantityType.valueOf("4 ppm"), states.get(CHANNEL_CO_PPM));

        handler.bridgeStatusChanged(ThingStatusInfoBuilder.create(ThingStatus.OFFLINE).build());
        assertLiveStates(Map.of(CHANNEL_ALARM_CO, OnOffType.OFF, CHANNEL_CO_PPM, QuantityType.valueOf("4 ppm"),
                CHANNEL_CO_FAULT, UnDefType.UNDEF, CHANNEL_BATTERY, UnDefType.UNDEF, CHANNEL_LOW_BATTERY,
                UnDefType.UNDEF, CHANNEL_SIGNAL, UnDefType.UNDEF));

        handler.updateLocalState(new XSenseLocalState(true, true, 2, 95.0));
        assertEquals(OnOffType.ON, states.get(CHANNEL_ALARM_CO));
        assertEquals(QuantityType.valueOf("95 ppm"), states.get(CHANNEL_CO_PPM));

        handler.updateLocalState(XSenseLocalState.XSENSE_LOCAL_STATE_UNKNOWN);
        assertEquals(UnDefType.UNDEF, states.get(CHANNEL_ALARM_CO));
        assertEquals(UnDefType.UNDEF, states.get(CHANNEL_CO_PPM));
    }

    @Test
    public void localFaultIsPublishedRegardlessOfTheCloud() {
        XSenseSensorHandler smoke = handler(THING_TYPE_SMOKE, CHANNEL_SMOKE_FAULT);
        smoke.updateFromInventory(device(QUIET), PATH);
        assertNull(states.get(CHANNEL_SMOKE_FAULT), "only reported locally");

        smoke.updateLocalState(new XSenseLocalState(true, false, 1, null, true));
        assertEquals(OnOffType.ON, states.get(CHANNEL_SMOKE_FAULT));
        smoke.bridgeStatusChanged(ThingStatusInfoBuilder.create(ThingStatus.OFFLINE).build());
        assertEquals(OnOffType.ON, states.get(CHANNEL_SMOKE_FAULT));

        smoke.updateLocalState(new XSenseLocalState(true, false, 1, null, false));
        assertEquals(OnOffType.OFF, states.get(CHANNEL_SMOKE_FAULT));
        smoke.updateLocalState(XSenseLocalState.XSENSE_LOCAL_STATE_UNKNOWN);
        assertEquals(UnDefType.UNDEF, states.get(CHANNEL_SMOKE_FAULT));
        assertNull(states.get(CHANNEL_CO_FAULT));

        handler(THING_TYPE_CO, CHANNEL_CO_FAULT).updateLocalState(new XSenseLocalState(true, false, 1, 0.0, true));
        assertEquals(OnOffType.ON, states.get(CHANNEL_CO_FAULT));
    }

    @Test
    public void faultIsNotPublishedWithoutItsChannel() {
        XSenseSensorHandler smoke = handler(THING_TYPE_SMOKE);

        smoke.updateLocalState(new XSenseLocalState(true, true, 1, null, true));
        assertEquals(OnOffType.ON, states.get(CHANNEL_ALARM_SMOKE));
        assertFalse(states.containsKey(CHANNEL_SMOKE_FAULT));
    }

    @Test
    public void cloudCoLevelIsUsedWithoutALocalOne() {
        XSenseSensorHandler handler = handler(THING_TYPE_CO);
        handler.updateLocalState(new XSenseLocalState(true, false, 1, 4.0));

        handler.updateLocalState(new XSenseLocalState(true, false, 1, null));
        handler.updateFromInventory(device(ALARM), PATH);

        assertEquals(QuantityType.valueOf("80 ppm"), states.get(CHANNEL_CO_PPM));
    }

    @Test
    public void sensorWithoutLiveChannelsFollowsTheInventory() {
        XSenseSensorHandler handler = handler(THING_TYPE_STROBE);

        handler.updateFromInventory(device(null), PATH);

        assertLiveStates(Map.of());
        assertStatus(handler, ThingStatus.ONLINE, ThingStatusDetail.NONE);
    }

    @Test
    public void sensorInitializedBelowAnOfflineStationIsOffline() {
        XSenseSensorHandler sensorHandler = handler(THING_TYPE_SMOKE);
        sensorHandler.getThing().setHandler(sensorHandler);
        Bridge bridge = spy(BridgeBuilder.create(THING_TYPE_STATION, "st1")
                .withConfiguration(new Configuration(Map.of("stationSn", "st1"))).build());
        doReturn(List.of(sensorHandler.getThing())).when(bridge).getThings();
        XSenseStationHandler stationHandler = new XSenseStationHandler(bridge);
        stationHandler.setCallback(mock(ThingHandlerCallback.class));
        stationHandler.initialize();

        Station station = new Station();
        station.onLine = 0;
        stationHandler.updateFromInventory(station, XSensePath.account("a1").withHome("h1", "Home"));

        assertUndefined();
        assertStatus(sensorHandler, ThingStatus.OFFLINE, ThingStatusDetail.BRIDGE_OFFLINE);
    }
}
