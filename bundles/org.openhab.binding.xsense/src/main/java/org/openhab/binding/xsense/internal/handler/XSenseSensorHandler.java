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

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.openhab.binding.xsense.internal.api.dto.XSenseApiDto.Device;
import org.openhab.binding.xsense.internal.config.XSenseDeviceConfiguration;
import org.openhab.binding.xsense.internal.mqtt.XSenseLocalState;
import org.openhab.core.library.types.OnOffType;
import org.openhab.core.library.types.StringType;
import org.openhab.core.thing.Bridge;
import org.openhab.core.thing.Channel;
import org.openhab.core.thing.ChannelUID;
import org.openhab.core.thing.Thing;
import org.openhab.core.thing.ThingStatus;
import org.openhab.core.thing.ThingStatusDetail;
import org.openhab.core.thing.ThingStatusInfo;
import org.openhab.core.thing.binding.BaseThingHandler;
import org.openhab.core.types.Command;
import org.openhab.core.types.RefreshType;
import org.openhab.core.types.State;
import org.openhab.core.types.UnDefType;

/**
 * The {@link XSenseSensorHandler} represents a sensor attached to an X-Sense base station (smoke
 * or water leak detector). It maintains the thing status and properties from the cloud inventory.
 * A smoke detector is also updated from the local MQTT broker.
 *
 * @author Markus Michels - Initial contribution
 */
@NonNullByDefault
public class XSenseSensorHandler extends BaseThingHandler {

    // Written in initialize(), read via getDeviceSn() from the station handler's update path
    private volatile XSenseDeviceConfiguration config = new XSenseDeviceConfiguration();
    private final XSenseChannelState channelState = new XSenseChannelState();
    private final XSenseChannelLabeler labeler = new XSenseChannelLabeler();
    // Inventory, local state and bridge status arrive on different threads and all decide on the status
    private final Object statusLock = new Object();
    // Guarded by statusLock
    private XSenseLocalState localState = XSenseLocalState.UNKNOWN;
    // Guarded by statusLock. ONLINE according to the last inventory, null without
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
        Bridge bridge = getBridge();
        if (bridge != null && bridge.getStatus() == ThingStatus.OFFLINE) {
            updateStatusWithoutInventory(ThingStatusDetail.BRIDGE_OFFLINE, null);
        } else {
            synchronized (statusLock) {
                inventoryStatus = null;
                updateStatus(ThingStatus.UNKNOWN);
            }
            requestRefresh();
        }
        if (isSmokeDetector() && bridge != null && bridge.getHandler() instanceof XSenseStationHandler station) {
            station.updateLocalDetectors();
        }
    }

    @Override
    public void handleCommand(ChannelUID channelUID, Command command) {
        if (command instanceof RefreshType) {
            channelState.invalidate(channelUID.getId());
            requestRefresh();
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
            updateStatusWithoutInventory(ThingStatusDetail.BRIDGE_OFFLINE, null);
        }
    }

    public String getDeviceSn() {
        return config.deviceSn;
    }

    /**
     * Applies the current inventory data to this thing: status, properties and path channel. This
     * is the single state-application entry point for the sensor level, called by the station
     * handler after each inventory poll.
     *
     * @param device the device data, or null when the device is no longer attached to the station
     * @param stationPath the hierarchy path of the station this sensor belongs to
     */
    public void updateFromInventory(@Nullable Device device, XSensePath stationPath) {
        if (device == null) {
            updateStatusWithoutInventory(ThingStatusDetail.GONE, "@text/offline.device-not-found");
            return;
        }
        XSensePath path = stationPath.withDevice(config.deviceSn, device.deviceName);
        updateProperties(device, path);
        applyChannelLabels(device.deviceName);
        updateChannel(CHANNEL_PATH, new StringType(path.toJson()));
        updateInventoryStatus(ThingStatus.ONLINE);
    }

    boolean isSmokeDetector() {
        return THING_TYPE_SMOKE.equals(getThing().getThingTypeUID());
    }

    /**
     * Applies the state a smoke detector reports through the local MQTT broker. The alarm is published regardless of
     * the thing status, because the broker may be reachable while the cloud is not.
     */
    void updateLocalState(XSenseLocalState state) {
        synchronized (statusLock) {
            if (state.equals(XSenseLocalState.UNKNOWN) && localState.equals(XSenseLocalState.UNKNOWN)) {
                // Local MQTT is not used or has not reported anything yet
                return;
            }
            boolean onlineChanged = !Objects.equals(localState.online(), state.online());
            localState = state;
            Boolean alarm = state.smokeAlarm();
            updateChannel(CHANNEL_ALARM_SMOKE, alarm == null ? UnDefType.UNDEF : OnOffType.from(alarm));
            if (onlineChanged) {
                updateConnectionStatus();
            }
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
