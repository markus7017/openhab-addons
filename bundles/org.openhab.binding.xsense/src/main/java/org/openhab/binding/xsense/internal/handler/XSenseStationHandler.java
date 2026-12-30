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

import static org.openhab.binding.xsense.internal.XSenseBindingConstants.CHANNEL_PATH;
import static org.openhab.binding.xsense.internal.XSenseBindingConstants.CHANNEL_SAFE_MODE;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.openhab.binding.xsense.internal.XSenseBindingConstants;
import org.openhab.binding.xsense.internal.api.XSenseApiException;
import org.openhab.binding.xsense.internal.api.XSenseDtoUtil;
import org.openhab.binding.xsense.internal.api.XSenseSafeMode;
import org.openhab.binding.xsense.internal.api.dto.XSenseApiDto.Device;
import org.openhab.binding.xsense.internal.api.dto.XSenseApiDto.House;
import org.openhab.binding.xsense.internal.api.dto.XSenseApiDto.Station;
import org.openhab.binding.xsense.internal.config.XSenseStationConfiguration;
import org.openhab.core.library.types.StringType;
import org.openhab.core.thing.Bridge;
import org.openhab.core.thing.Channel;
import org.openhab.core.thing.ChannelUID;
import org.openhab.core.thing.Thing;
import org.openhab.core.thing.ThingStatus;
import org.openhab.core.thing.ThingStatusDetail;
import org.openhab.core.thing.ThingStatusInfo;
import org.openhab.core.thing.binding.BaseBridgeHandler;
import org.openhab.core.thing.binding.ThingHandler;
import org.openhab.core.types.Command;
import org.openhab.core.types.RefreshType;
import org.openhab.core.types.State;
import org.openhab.core.types.UnDefType;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The {@link XSenseStationHandler} represents an X-Sense base station (SBS50). It receives the
 * station state from the home handler and propagates the attached device list to its sensor
 * child handlers.
 *
 * @author Markus Michels - Initial contribution
 */
@NonNullByDefault
public class XSenseStationHandler extends BaseBridgeHandler {

    private final Logger logger = LoggerFactory.getLogger(XSenseStationHandler.class);

    // Written in initialize(), read via getStationSn() from the home handler's update path
    private volatile XSenseStationConfiguration config = new XSenseStationConfiguration();
    private final XSenseChannelState channelState = new XSenseChannelState();
    private final XSenseChannelLabeler labeler = new XSenseChannelLabeler();

    public XSenseStationHandler(Bridge bridge) {
        super(bridge);
    }

    @Override
    public void initialize() {
        config = getConfigAs(XSenseStationConfiguration.class);
        if (config.stationSn.isBlank()) {
            updateStatus(ThingStatusDetail.CONFIGURATION_ERROR, "@text/offline.config-error-station-sn");
            return;
        }
        Bridge bridge = getBridge();
        if (bridge != null && bridge.getStatus() == ThingStatus.OFFLINE) {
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
        if (CHANNEL_SAFE_MODE.equals(channelUID.getId())) {
            XSenseSafeMode mode = XSenseSafeMode.fromCommand(command.toString());
            if (mode == null) {
                logger.warn("xsense-{}: unsupported safeMode command {}, use Disarmed, Home or Away", config.stationSn,
                        command);
                return;
            }
            scheduler.execute(() -> sendSafeMode(mode));
        }
    }

    /**
     * Sends the safe mode change to the cloud. The channel is not updated optimistically: the new
     * state is confirmed by the follow-up inventory refresh, and a failure only logs a warning so
     * the thing stays usable.
     */
    private void sendSafeMode(XSenseSafeMode mode) {
        XSenseHomeHandler homeHandler = homeHandler();
        XSenseAccountHandler accountHandler = homeHandler != null ? homeHandler.getAccountHandler() : null;
        House house = homeHandler != null ? homeHandler.getHouse() : null;
        if (accountHandler == null || house == null) {
            logger.warn("xsense-{}: cannot set safeMode {}, account or home data not available", config.stationSn,
                    mode.getValue());
            return;
        }
        try {
            accountHandler.setStationSafeMode(house, config.stationSn, mode);
            requestRefresh();
        } catch (XSenseApiException e) {
            logger.warn("xsense-{}: setting safeMode {} failed: {}", config.stationSn, mode.getValue(), e.getMessage());
        }
    }

    /**
     * Mutes an active alarm on one device attached to this station. The channel is not updated
     * optimistically and a failure only logs a warning so the thing stays usable, mirroring
     * {@link #sendSafeMode}.
     *
     * @param deviceSn serial number of the device to mute
     * @param deviceModel device type/model code of the device, or null if not (yet) known
     */
    void muteDevice(String deviceSn, @Nullable String deviceModel) {
        if (deviceModel == null) {
            logger.warn("xsense-{}: cannot mute {}, device model not known", config.stationSn, deviceSn);
            return;
        }
        XSenseHomeHandler homeHandler = homeHandler();
        XSenseAccountHandler accountHandler = homeHandler != null ? homeHandler.getAccountHandler() : null;
        House house = homeHandler != null ? homeHandler.getHouse() : null;
        if (accountHandler == null || house == null) {
            logger.warn("xsense-{}: cannot mute {}, account or home data not available", config.stationSn, deviceSn);
            return;
        }
        try {
            accountHandler.muteDevice(house, config.stationSn, deviceModel, deviceSn);
        } catch (XSenseApiException e) {
            logger.warn("xsense-{}: muting {} failed: {}", config.stationSn, deviceSn, e.getMessage());
        }
    }

    /**
     * Cascades a mute-all request to every mute-capable device attached to this station.
     */
    void muteAllDevices() {
        for (Thing thing : getThing().getThings()) {
            ThingHandler handler = thing.getHandler();
            if (handler instanceof XSenseSensorHandler sensorHandler) {
                sensorHandler.muteIfSupported();
            }
        }
    }

    private @Nullable XSenseHomeHandler homeHandler() {
        Bridge bridge = getBridge();
        return bridge != null && bridge.getHandler() instanceof XSenseHomeHandler handler ? handler : null;
    }

    @Override
    public void bridgeStatusChanged(ThingStatusInfo bridgeStatusInfo) {
        if (bridgeStatusInfo.getStatus() == ThingStatus.ONLINE) {
            // An incomplete inventory doesn't update this thing, so the outdated status is cleared here
            if (getThing().getStatusInfo().getStatusDetail() == ThingStatusDetail.BRIDGE_OFFLINE) {
                updateStatus(ThingStatus.UNKNOWN);
            }
            requestRefresh();
        } else {
            updateStatus(ThingStatusDetail.BRIDGE_OFFLINE);
        }
    }

    public String getStationSn() {
        return config.stationSn;
    }

    /**
     * Requests an inventory refresh via the home handler.
     */
    public void requestRefresh() {
        Bridge bridge = getBridge();
        if (bridge != null && bridge.getHandler() instanceof XSenseHomeHandler homeHandler) {
            homeHandler.requestRefresh();
        }
    }

    /**
     * Applies the current inventory data to this thing: status, properties, path channel and
     * propagation to child sensor handlers. This is the single state-application entry point for
     * the station level, called by the home handler after each inventory poll.
     *
     * @param station the station data, or null when the station is no longer part of the home
     * @param homePath the hierarchy path of the home this station belongs to
     */
    public void updateFromInventory(@Nullable Station station, XSensePath homePath) {
        if (station == null) {
            updateStatus(ThingStatusDetail.GONE, "@text/offline.station-not-found");
            return;
        }
        XSensePath path = homePath.withStation(config.stationSn, station.stationName);
        updateProperties(station, path);
        applyChannelLabels(station.stationName);
        updateChannel(CHANNEL_PATH, new StringType(path.toJson()));
        updateSafeModeChannel(station.safeMode);
        Integer onLine = station.onLine;
        if (onLine != null && onLine == 1) {
            updateStatus(ThingStatus.ONLINE);
            notifySensorHandlers(station.devices, path);
        } else {
            // The sensors follow with BRIDGE_OFFLINE; their inventory data is stale while the
            // station is disconnected, so they must not be set ONLINE again below.
            updateStatus(ThingStatusDetail.COMMUNICATION_ERROR, "@text/offline.station-offline");
            // Sensors initialized while the station was already offline didn't get a status change
            for (Thing thing : getThing().getThings()) {
                ThingHandler handler = thing.getHandler();
                if (handler instanceof XSenseSensorHandler sensorHandler) {
                    sensorHandler.bridgeStatusChanged(getThing().getStatusInfo());
                }
            }
        }
    }

    /**
     * Publishes the safe mode reported by the cloud; an unknown value maps to UNDEF and is
     * debug-logged so it can be reported instead of being silently misinterpreted.
     */
    private void updateSafeModeChannel(@Nullable String safeMode) {
        XSenseSafeMode mode = XSenseSafeMode.fromCloud(safeMode);
        if (mode == null && safeMode != null) {
            logger.debug("xsense-{}: unknown safeMode value {}, please report it to the binding developer",
                    config.stationSn, safeMode);
        }
        updateChannel(CHANNEL_SAFE_MODE, mode != null ? new StringType(mode.getValue()) : UnDefType.UNDEF);
    }

    private void updateProperties(Station station, XSensePath path) {
        Map<String, String> properties = new HashMap<>();
        String category = station.category;
        if (category != null) {
            properties.put(Thing.PROPERTY_MODEL_ID, category);
        } else if (getThing().getProperties().containsKey(Thing.PROPERTY_MODEL_ID)) {
            updateProperty(Thing.PROPERTY_MODEL_ID, null);
        }
        properties.put(Thing.PROPERTY_SERIAL_NUMBER, config.stationSn);
        properties.put(Thing.PROPERTY_VENDOR, "X-Sense");
        properties.put(XSenseBindingConstants.PROPERTY_UNIQUE_ID, path.getUniqueId());
        updateProperties(properties);
    }

    private void notifySensorHandlers(@Nullable List<Device> devices, XSensePath path) {
        if (devices == null) {
            // An incomplete response is no proof that the sensors have been removed
            logger.debug("Station {}: the inventory contains no device list, keeping the sensor states",
                    config.stationSn);
            return;
        }
        boolean complete = devices.stream().noneMatch(device -> XSenseDtoUtil.isMissingId(device.deviceSn));
        for (Thing thing : getThing().getThings()) {
            ThingHandler handler = thing.getHandler();
            if (handler instanceof XSenseSensorHandler sensorHandler) {
                Device device = findDevice(devices, sensorHandler.getDeviceSn());
                if (device != null || complete) {
                    sensorHandler.updateFromInventory(device, path);
                }
            }
        }
    }

    private static @Nullable Device findDevice(List<Device> devices, String deviceSn) {
        for (Device device : devices) {
            if (deviceSn.equals(device.deviceSn)) {
                return device;
            }
        }
        return null;
    }

    private void applyChannelLabels(@Nullable String name) {
        List<Channel> channels = labeler.relabel(getThing(), name);
        if (channels != null) {
            updateThing(editThing().withChannels(channels).build());
        }
    }

    private void updateChannel(String channelId, State state) {
        if (channelState.update(channelId, state)) {
            updateState(channelId, state);
        }
    }
}
