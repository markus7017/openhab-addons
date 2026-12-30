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

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.openhab.binding.xsense.internal.api.dto.XSenseApiDto.Device;
import org.openhab.binding.xsense.internal.api.dto.XSenseDeviceState;
import org.openhab.binding.xsense.internal.config.XSenseDeviceConfiguration;
import org.openhab.core.library.types.DecimalType;
import org.openhab.core.library.types.OnOffType;
import org.openhab.core.library.types.OpenClosedType;
import org.openhab.core.library.types.QuantityType;
import org.openhab.core.library.types.StringType;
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
 *
 * @author Markus Michels - Initial contribution
 * @author Andreas Rothstein - Live states
 */
@NonNullByDefault
public class XSenseSensorHandler extends BaseThingHandler {

    // The X-Sense app reports a low battery up to this level
    private static final int LOW_BATTERY_LEVEL = 1;

    private final Logger logger = LoggerFactory.getLogger(XSenseSensorHandler.class);

    // Written in initialize(), read via getDeviceSn() from the station handler's update path
    private volatile XSenseDeviceConfiguration config = new XSenseDeviceConfiguration();
    private final XSenseChannelState channelState = new XSenseChannelState();
    private final XSenseChannelLabeler labeler = new XSenseChannelLabeler();
    // Kept until the station reports the sensor as online again, not every report contains the online flag
    private volatile boolean disconnected;

    public XSenseSensorHandler(Thing thing) {
        super(thing);
    }

    @Override
    public void initialize() {
        config = getConfigAs(XSenseDeviceConfiguration.class);
        if (config.deviceSn.isBlank()) {
            updateStatus(ThingStatusDetail.CONFIGURATION_ERROR, "@text/offline.config-error-device-sn");
            return;
        }
        disconnected = false;
        Bridge bridge = getBridge();
        if (bridge != null && bridge.getStatus() == ThingStatus.OFFLINE) {
            updateLiveChannels(XSenseDeviceState.EMPTY);
            updateStatus(ThingStatusDetail.BRIDGE_OFFLINE);
            return;
        }
        updateStatus(ThingStatus.UNKNOWN);
        requestRefresh();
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
     * Mutes this device if it has a mute channel, used by the home-level mute-all cascade. Devices
     * without a control#mute channel (door, motion, keypad, thermo-hygro) are silently skipped.
     */
    void muteIfSupported() {
        if (getThing().getChannel(CHANNEL_MUTE) != null) {
            sendMute();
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
            updateLiveChannels(XSenseDeviceState.EMPTY);
            updateStatus(ThingStatusDetail.BRIDGE_OFFLINE);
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
            updateLiveChannels(XSenseDeviceState.EMPTY);
            updateStatus(ThingStatusDetail.GONE, "@text/offline.device-not-found");
            return;
        }
        XSensePath path = stationPath.withDevice(config.deviceSn, device.deviceName);
        updateProperties(device, path);
        applyChannelLabels(device.deviceName);
        updateChannel(CHANNEL_PATH, new StringType(path.toJson()));
        applyLiveState(device.state);
    }

    /**
     * Updates the live channels and the status. Without a current report the channels are UNDEF, so
     * an outdated "no alarm" is never shown.
     */
    private void applyLiveState(@Nullable XSenseDeviceState state) {
        Boolean online = state != null ? state.online() : null;
        if (online != null) {
            disconnected = !online;
        }
        if (disconnected) {
            // The station keeps the last values of a disconnected sensor
            updateLiveChannels(XSenseDeviceState.EMPTY);
            updateStatus(ThingStatusDetail.COMMUNICATION_ERROR, "@text/offline.device-offline");
            return;
        }
        boolean hasLiveChannels = updateLiveChannels(state != null ? state : XSenseDeviceState.EMPTY);
        updateStatus(state != null || !hasLiveChannels ? ThingStatus.ONLINE : ThingStatus.UNKNOWN);
    }

    /**
     * Updates the live channels of this thing type and returns whether it has any.
     */
    private boolean updateLiveChannels(XSenseDeviceState state) {
        Map<String, State> channels = liveChannels(getThing().getThingTypeUID(), state);
        channels.forEach(this::updateChannel);
        return !channels.isEmpty();
    }

    private static Map<String, State> liveChannels(ThingTypeUID thingTypeUID, XSenseDeviceState state) {
        Map<String, State> channels = new HashMap<>();
        if (THING_TYPE_SMOKE.equals(thingTypeUID)) {
            channels.put(CHANNEL_ALARM_SMOKE, onOff(state.alarm()));
        } else if (THING_TYPE_CO.equals(thingTypeUID)) {
            channels.put(CHANNEL_ALARM_CO, onOff(state.alarm()));
            channels.put(CHANNEL_CO_PPM, ppm(state.coPpm()));
        } else if (THING_TYPE_SMOKECO.equals(thingTypeUID)) {
            channels.put(CHANNEL_ALARM, onOff(state.alarm()));
            channels.put(CHANNEL_CO_PPM, ppm(state.coPpm()));
        } else if (THING_TYPE_HEAT.equals(thingTypeUID)) {
            channels.put(CHANNEL_ALARM_HEAT, onOff(state.alarm()));
        } else if (THING_TYPE_WATER.equals(thingTypeUID)) {
            channels.put(CHANNEL_ALARM_WATER, onOff(state.alarm()));
        } else if (THING_TYPE_DOOR.equals(thingTypeUID)) {
            Boolean open = state.open();
            channels.put(CHANNEL_CONTACT,
                    open == null ? UnDefType.UNDEF : open ? OpenClosedType.OPEN : OpenClosedType.CLOSED);
        } else if (THING_TYPE_MOTION.equals(thingTypeUID)) {
            channels.put(CHANNEL_MOTION, onOff(state.motion()));
        } else {
            return channels;
        }
        Integer battery = state.battery();
        Integer signal = state.signal();
        channels.put(CHANNEL_BATTERY, battery == null ? UnDefType.UNDEF
                : new DecimalType(Math.round(battery * 100f / XSenseDeviceState.MAX_LEVEL)));
        channels.put(CHANNEL_LOW_BATTERY,
                battery == null ? UnDefType.UNDEF : OnOffType.from(battery <= LOW_BATTERY_LEVEL));
        channels.put(CHANNEL_SIGNAL, signal == null ? UnDefType.UNDEF : new DecimalType(signal));
        return channels;
    }

    private static State onOff(@Nullable Boolean value) {
        return value == null ? UnDefType.UNDEF : OnOffType.from(value);
    }

    private static State ppm(@Nullable Integer value) {
        return value == null ? UnDefType.UNDEF : new QuantityType<>(value, Units.PARTS_PER_MILLION);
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
