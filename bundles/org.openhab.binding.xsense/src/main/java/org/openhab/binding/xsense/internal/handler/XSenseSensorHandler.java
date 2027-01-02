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

import static org.openhab.binding.xsense.internal.XSenseBindingConstants.*;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;

import org.eclipse.jdt.annotation.NonNull;
import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.openhab.binding.xsense.internal.api.dto.XSenseApiDto.Device;
import org.openhab.binding.xsense.internal.api.dto.XSenseDeviceState;
import org.openhab.binding.xsense.internal.config.XSenseDeviceConfiguration;
import org.openhab.binding.xsense.internal.mqtt.XSenseLocalMqttClient.Kind;
import org.openhab.binding.xsense.internal.mqtt.XSenseLocalState;
import org.openhab.core.library.types.DecimalType;
import org.openhab.core.library.types.OnOffType;
import org.openhab.core.library.types.OpenClosedType;
import org.openhab.core.library.types.QuantityType;
import org.openhab.core.library.types.StringType;
import org.openhab.core.library.unit.SIUnits;
import org.openhab.core.library.unit.Units;
import org.openhab.core.thing.Bridge;
import org.openhab.core.thing.Channel;
import org.openhab.core.thing.ChannelUID;
import org.openhab.core.thing.Thing;
import org.openhab.core.thing.ThingStatus;
import org.openhab.core.thing.ThingStatusDetail;
import org.openhab.core.thing.ThingStatusInfo;
import org.openhab.core.thing.ThingTypeUID;
import org.openhab.core.thing.binding.BaseThingHandler;
import org.openhab.core.types.Command;
import org.openhab.core.types.RefreshType;
import org.openhab.core.types.State;
import org.openhab.core.types.UnDefType;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The {@link XSenseSensorHandler} represents a sensor attached to an X-Sense base station (smoke,
 * CO, heat, water leak or thermo-hygrometer). It maintains the thing status and properties from the
 * cloud inventory and the alarm and measurement channels from the live state reported by the station.
 * Smoke and CO detectors are also updated from the local MQTT broker.
 *
 * @author Markus Michels - Initial contribution
 * @author Andreas Rothstein - Live states
 */
@NonNullByDefault
public class XSenseSensorHandler extends BaseThingHandler {

    // The X-Sense app reports a low battery up to this level
    private static final int XSENSE_SENSOR_LOW_BATTERY_LEVEL = 1;

    // Channels updated from the live state; thing types not listed here have none
    private static final Map<ThingTypeUID, Map<String, Function<XSenseDeviceState, State>>> XSENSE_SENSOR_LIVE_CHANNELS = Map
            .ofEntries(
                    // The alarm and the CO level are combined with the local ones, see publishLocalChannels()
                    Map.entry(THING_TYPE_SMOKE, Map.of()), Map.entry(THING_TYPE_CO, Map.of()),
                    Map.entry(THING_TYPE_SMOKECO,
                            Map.of(CHANNEL_ALARM, XSenseSensorHandler::alarm, CHANNEL_CO_PPM,
                                    XSenseSensorHandler::coPpm)),
                    Map.entry(THING_TYPE_HEAT, Map.of(CHANNEL_ALARM_HEAT, XSenseSensorHandler::alarm)),
                    Map.entry(THING_TYPE_WATER, Map.of(CHANNEL_ALARM_WATER, XSenseSensorHandler::alarm)),
                    Map.entry(THING_TYPE_DOOR,
                            Map.of(CHANNEL_CONTACT,
                                    state -> toState(state.open(),
                                            open -> open ? OpenClosedType.OPEN : OpenClosedType.CLOSED))),
                    Map.entry(THING_TYPE_MOTION,
                            Map.of(CHANNEL_MOTION, state -> toState(state.motion(), OnOffType::from))),
                    Map.entry(THING_TYPE_LISTENER, Map.of(CHANNEL_ALARM, XSenseSensorHandler::alarm)),
                    Map.entry(THING_TYPE_DRIVEWAY, Map.of(CHANNEL_ALARM, XSenseSensorHandler::alarm)),
                    Map.entry(THING_TYPE_MAILBOX, Map.of(CHANNEL_ALARM, XSenseSensorHandler::alarm)),
                    Map.entry(THING_TYPE_KEYPAD,
                            Map.of(CHANNEL_ARMED, state -> toState(state.armed(), OnOffType::from))),
                    Map.entry(THING_TYPE_THERMOHYGRO, Map.of(CHANNEL_TEMPERATURE,
                            state -> toState(state.temperature(), value -> new QuantityType<>(value, SIUnits.CELSIUS)),
                            CHANNEL_HUMIDITY,
                            state -> toState(state.humidity(), value -> new QuantityType<>(value, Units.PERCENT)))));

    // Live channels common to all thing types in XSENSE_SENSOR_LIVE_CHANNELS
    private static final Map<String, Function<XSenseDeviceState, State>> XSENSE_SENSOR_DEVICE_CHANNELS = Map.of(
            CHANNEL_BATTERY,
            state -> toState(state.battery(),
                    level -> new DecimalType(Math.round(level * 100f / XSenseDeviceState.XSENSE_STATE_MAX_LEVEL))),
            CHANNEL_LOW_BATTERY,
            state -> toState(state.battery(), level -> OnOffType.from(level <= XSENSE_SENSOR_LOW_BATTERY_LEVEL)),
            CHANNEL_SIGNAL, state -> toState(state.signal(), DecimalType::new));

    private final Logger logger = LoggerFactory.getLogger(XSenseSensorHandler.class);

    // Written in initialize(), read via getDeviceSn() from the station handler's update path
    private volatile XSenseDeviceConfiguration config = new XSenseDeviceConfiguration();
    private final XSenseChannelState channelState = new XSenseChannelState();
    private final XSenseChannelLabeler labeler = new XSenseChannelLabeler();
    // Kept until the station reports the sensor as online again, not every report contains the online flag
    private volatile boolean disconnected;
    // Inventory, local state and bridge status arrive on different threads and all decide on the status
    private final Object statusLock = new Object();
    // Guarded by statusLock
    private XSenseLocalState localState = XSenseLocalState.XSENSE_LOCAL_STATE_UNKNOWN;
    // Guarded by statusLock
    private XSenseCombinedAlarm combinedAlarm = new XSenseCombinedAlarm();
    // Guarded by statusLock. The CO level of the last cloud report
    private @Nullable Integer cloudCoPpm;
    // Guarded by statusLock. ONLINE, UNKNOWN or OFFLINE (disconnected) according to the last inventory, null without
    private @Nullable ThingStatus inventoryStatus;

    public XSenseSensorHandler(Thing thing) {
        super(thing);
    }

    @Override
    public void initialize() {
        config = getConfigAs(XSenseDeviceConfiguration.class);
        if (config.deviceSn.isBlank()) {
            updateStatusWithoutInventory(ThingStatusDetail.CONFIGURATION_ERROR, "@text/offline.config-error-device-sn");
            return;
        }
        disconnected = false;
        synchronized (statusLock) {
            combinedAlarm = new XSenseCombinedAlarm();
            combinedAlarm.updateLocal(localState);
            cloudCoPpm = null;
        }
        Bridge bridge = getBridge();
        if (bridge != null && bridge.getStatus() == ThingStatus.OFFLINE) {
            clearLiveChannels();
            updateStatusWithoutInventory(ThingStatusDetail.BRIDGE_OFFLINE, null);
        } else {
            synchronized (statusLock) {
                inventoryStatus = null;
                updateStatus(ThingStatus.UNKNOWN);
            }
            requestRefresh();
        }
        if (getLocalKind() != null && bridge != null && bridge.getHandler() instanceof XSenseStationHandler station) {
            station.updateLocalDetectors();
        }
    }

    @Override
    public void handleCommand(ChannelUID channelUID, Command command) {
        if (command instanceof RefreshType) {
            channelState.invalidate(channelUID.getId());
            requestRefresh();
            return;
        }
        if (CHANNEL_MUTE.equals(channelUID.getId()) && command == OnOffType.ON) {
            scheduler.execute(this::sendMute);
            // Momentary action: there is no cloud readback state, so bounce the switch back to
            // OFF immediately rather than latching it on.
            updateState(channelUID, OnOffType.OFF);
        } else if (CHANNEL_SELF_TEST.equals(channelUID.getId()) && command == OnOffType.ON) {
            scheduler.execute(this::sendSelfTest);
            updateState(channelUID, OnOffType.OFF);
        }
    }

    private void sendSelfTest() {
        Bridge bridge = getBridge();
        if (bridge != null && bridge.getHandler() instanceof XSenseStationHandler stationHandler) {
            stationHandler.selfTestDevice(config.deviceSn, getThing().getProperties().get(Thing.PROPERTY_MODEL_ID));
        } else {
            logger.warn("xsense-{}: cannot start the self test, station not available", config.deviceSn);
        }
    }

    /**
     * Mutes an active alarm on this device via the station handler. A failure only logs a warning
     * so the thing stays usable.
     */
    private void sendMute() {
        Bridge bridge = getBridge();
        if (bridge != null && bridge.getHandler() instanceof XSenseStationHandler stationHandler) {
            stationHandler.muteDevice(config.deviceSn, getThing().getProperties().get(Thing.PROPERTY_MODEL_ID));
        } else {
            logger.warn("xsense-{}: cannot mute, station not available", config.deviceSn);
        }
    }

    /**
     * Requests an inventory refresh via the station handler. Called on initialization too, since
     * otherwise a newly added sensor thing would stay UNKNOWN until the next unrelated poll cycle
     * happens to fire.
     */
    private void requestRefresh() {
        Bridge bridge = getBridge();
        if (bridge != null && bridge.getHandler() instanceof XSenseStationHandler stationHandler) {
            stationHandler.requestRefresh();
        }
    }

    @Override
    public void bridgeStatusChanged(ThingStatusInfo bridgeStatusInfo) {
        if (bridgeStatusInfo.getStatus() == ThingStatus.ONLINE) {
            // Normally the inventory has already updated this thing, but not if it was incomplete
            if (getThing().getStatusInfo().getStatusDetail() == ThingStatusDetail.BRIDGE_OFFLINE) {
                updateStatus(ThingStatus.UNKNOWN);
                requestRefresh();
            }
        } else {
            clearLiveChannels();
            updateStatusWithoutInventory(ThingStatusDetail.BRIDGE_OFFLINE, null);
        }
    }

    /**
     * Publishes the result of a self test. An unchanged result is published too, so a rule notices every test.
     */
    void publishSelfTestResult(boolean passed) {
        if (getThing().getChannel(CHANNEL_SELF_TEST_RESULT) != null) {
            channelState.invalidate(CHANNEL_SELF_TEST_RESULT);
            updateChannel(CHANNEL_SELF_TEST_RESULT,
                    new StringType(passed ? XSENSE_SELF_TEST_PASSED : XSENSE_SELF_TEST_FAILED));
        }
    }

    public String getDeviceSn() {
        return config.deviceSn;
    }

    /**
     * Applies the current inventory data and live state to this thing: status, properties and
     * channels. This is the single state-application entry point for the sensor level, called by
     * the station handler after each inventory poll.
     *
     * @param device the device data, or null when the device is no longer attached to the station
     * @param stationPath the hierarchy path of the station this sensor belongs to
     */
    public void updateFromInventory(@Nullable Device device, XSensePath stationPath) {
        if (device == null) {
            clearLiveChannels();
            updateStatusWithoutInventory(ThingStatusDetail.GONE, "@text/offline.device-not-found");
            return;
        }
        XSensePath path = stationPath.withDevice(config.deviceSn, device.deviceName);
        updateProperties(device, path);
        applyChannelLabels(device.deviceName);
        updateChannel(CHANNEL_PATH, new StringType(path.toJson()));
        applyLiveState(device.state, device.stateTime);
    }

    /**
     * Updates the live channels and the status. Without a current report the channels are UNDEF, so
     * an outdated "no alarm" is never shown.
     */
    private void applyLiveState(@Nullable XSenseDeviceState state, long time) {
        Boolean online = state != null ? state.online() : null;
        if (online != null) {
            disconnected = !online;
        }
        // An alarm is never hidden because of an older disconnect report
        boolean offline = disconnected && !(online == null && state != null && Boolean.TRUE.equals(state.alarm()));
        boolean locallyOnline;
        synchronized (statusLock) {
            locallyOnline = Boolean.TRUE.equals(localState.online());
        }
        if (offline && !locallyOnline) {
            // The station keeps the last values of a disconnected sensor
            clearLiveChannels();
            updateInventoryStatus(ThingStatus.OFFLINE);
            return;
        }
        // A newer local report that the detector is connected makes the reported values current
        boolean hasLiveChannels = updateLiveChannels(state != null ? state : XSenseDeviceState.XSENSE_STATE_EMPTY,
                time);
        updateInventoryStatus(offline ? ThingStatus.OFFLINE
                : state != null || !hasLiveChannels ? ThingStatus.ONLINE : ThingStatus.UNKNOWN);
    }

    private void clearLiveChannels() {
        updateLiveChannels(XSenseDeviceState.XSENSE_STATE_EMPTY, 0);
    }

    /**
     * Updates the live channels of this thing type and returns whether it has any.
     */
    private boolean updateLiveChannels(XSenseDeviceState state, long time) {
        Map<String, Function<XSenseDeviceState, State>> channels = XSENSE_SENSOR_LIVE_CHANNELS
                .get(getThing().getThingTypeUID());
        if (channels == null) {
            return false;
        }
        if (getLocalKind() != null) {
            synchronized (statusLock) {
                combinedAlarm.updateCloud(state.alarm(), time);
                cloudCoPpm = state.coPpm();
                publishLocalChannels();
            }
        }
        channels.forEach((channelId, value) -> updateChannel(channelId, value.apply(state)));
        XSENSE_SENSOR_DEVICE_CHANNELS.forEach((channelId, value) -> updateChannel(channelId, value.apply(state)));
        return true;
    }

    /**
     * Converts a reported value, a missing one is UNDEF.
     */
    private static <@NonNull T> State toState(@Nullable T value, Function<T, State> converter) {
        return value == null ? UnDefType.UNDEF : converter.apply(value);
    }

    private static State alarm(XSenseDeviceState state) {
        return toState(state.alarm(), OnOffType::from);
    }

    private static State coPpm(XSenseDeviceState state) {
        return toState(state.coPpm(), XSenseSensorHandler::ppm);
    }

    private static State ppm(Number ppm) {
        return new QuantityType<>(ppm, Units.PARTS_PER_MILLION);
    }

    /**
     * Returns the kind of detector whose states the base station publishes to the local MQTT broker, or null if this
     * thing type has none.
     */
    @Nullable
    Kind getLocalKind() {
        ThingTypeUID thingType = getThing().getThingTypeUID();
        return THING_TYPE_SMOKE.equals(thingType) ? Kind.SMOKE : THING_TYPE_CO.equals(thingType) ? Kind.CO : null;
    }

    /**
     * Applies the state a detector reports through the local MQTT broker. The values are published regardless of the
     * thing status, because the broker may be reachable while the cloud is not.
     */
    void updateLocalState(XSenseLocalState state) {
        synchronized (statusLock) {
            if (state.equals(XSenseLocalState.XSENSE_LOCAL_STATE_UNKNOWN)
                    && localState.equals(XSenseLocalState.XSENSE_LOCAL_STATE_UNKNOWN)) {
                // Local MQTT is not used or has not reported anything yet
                return;
            }
            boolean onlineChanged = !Objects.equals(localState.online(), state.online());
            localState = state;
            combinedAlarm.updateLocal(state);
            publishLocalChannels();
            Kind kind = getLocalKind();
            String faultChannel = kind == Kind.CO ? CHANNEL_CO_FAULT : CHANNEL_SMOKE_FAULT;
            // Things created by an earlier version have no fault channel
            if (kind != null && getThing().getChannel(faultChannel) != null) {
                // Only reported locally, so the cloud does not affect it
                updateChannel(faultChannel, toState(state.fault(), OnOffType::from));
            }
            if (onlineChanged) {
                updateConnectionStatus();
            }
        }
    }

    /**
     * Publishes the channels that combine the cloud and the local values. A current local CO level takes precedence
     * over the one of the last cloud report. Called with statusLock held.
     */
    private void publishLocalChannels() {
        Kind kind = getLocalKind();
        if (kind == null) {
            return;
        }
        updateChannel(kind == Kind.CO ? CHANNEL_ALARM_CO : CHANNEL_ALARM_SMOKE,
                toState(combinedAlarm.get(), OnOffType::from));
        if (kind == Kind.CO) {
            Double localPpm = localState.coPpm();
            updateChannel(CHANNEL_CO_PPM,
                    localPpm != null ? ppm(localPpm) : toState(cloudCoPpm, XSenseSensorHandler::ppm));
        }
    }

    private void updateInventoryStatus(ThingStatus status) {
        synchronized (statusLock) {
            inventoryStatus = status;
            updateConnectionStatus();
        }
    }

    /**
     * Sets a status that takes precedence over the connection state until the next inventory.
     */
    private void updateStatusWithoutInventory(ThingStatusDetail detail, @Nullable String description) {
        synchronized (statusLock) {
            inventoryStatus = null;
            updateStatus(detail, description);
        }
    }

    // Called with statusLock held
    private void updateConnectionStatus() {
        ThingStatus status = inventoryStatus;
        if (status == null) {
            return;
        }
        // The local value is newer than the one of the last poll
        Boolean online = localState.online();
        if (online != null) {
            status = online ? ThingStatus.ONLINE : ThingStatus.OFFLINE;
        }
        if (status == ThingStatus.OFFLINE) {
            updateStatus(ThingStatusDetail.COMMUNICATION_ERROR, "@text/offline.device-offline");
        } else {
            updateStatus(status);
        }
    }

    private void applyChannelLabels(@Nullable String name) {
        List<Channel> channels = labeler.relabel(getThing(), name);
        if (channels != null) {
            updateThing(editThing().withChannels(channels).build());
        }
    }

    private void updateProperties(Device device, XSensePath path) {
        Map<String, String> properties = new HashMap<>();
        String deviceType = device.deviceType;
        if (deviceType != null) {
            properties.put(Thing.PROPERTY_MODEL_ID, deviceType);
        } else if (getThing().getProperties().containsKey(Thing.PROPERTY_MODEL_ID)) {
            updateProperty(Thing.PROPERTY_MODEL_ID, null);
        }
        String roomName = device.roomName;
        if (roomName != null) {
            properties.put(PROPERTY_ROOM_NAME, roomName);
        } else if (getThing().getProperties().containsKey(PROPERTY_ROOM_NAME)) {
            updateProperty(PROPERTY_ROOM_NAME, null);
        }
        properties.put(Thing.PROPERTY_SERIAL_NUMBER, config.deviceSn);
        properties.put(Thing.PROPERTY_VENDOR, "X-Sense");
        properties.put(PROPERTY_UNIQUE_ID, path.getUniqueId());
        updateProperties(properties);
    }

    private void updateChannel(String channelId, State state) {
        if (channelState.update(channelId, state)) {
            updateState(channelId, state);
        }
    }
}
