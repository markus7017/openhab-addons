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
import java.util.Queue;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicBoolean;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.openhab.binding.xsense.internal.XSenseBindingConstants;
import org.openhab.binding.xsense.internal.api.XSenseApiException;
import org.openhab.binding.xsense.internal.api.XSenseSafeMode;
import org.openhab.binding.xsense.internal.api.dto.XSenseApiDto.Device;
import org.openhab.binding.xsense.internal.api.dto.XSenseApiDto.House;
import org.openhab.binding.xsense.internal.api.dto.XSenseApiDto.Station;
import org.openhab.binding.xsense.internal.config.XSenseStationConfiguration;
import org.openhab.core.library.types.StringType;
import org.openhab.core.thing.Bridge;
import org.openhab.core.thing.ChannelUID;
import org.openhab.core.thing.Thing;
import org.openhab.core.thing.ThingStatus;
import org.openhab.core.thing.ThingStatusDetail;
import org.openhab.core.thing.binding.ThingHandler;
import org.openhab.core.types.Command;
import org.openhab.core.types.RefreshType;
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
public class XSenseStationHandler extends XSenseBridgeHandler {

    private final Logger logger = LoggerFactory.getLogger(XSenseStationHandler.class);
    // Commands waiting to be sent one after the other
    private final Queue<Runnable> commands = new ConcurrentLinkedQueue<>();
    private final AtomicBoolean sendingCommands = new AtomicBoolean();

    // Written in initialize(), read via getStationSn() from the home handler's update path
    private volatile XSenseStationConfiguration config = new XSenseStationConfiguration();

    public XSenseStationHandler(Bridge bridge) {
        super(bridge);
    }

    @Override
    protected @Nullable String readConfiguration() {
        config = getConfigAs(XSenseStationConfiguration.class);
        return config.stationSn.isBlank() ? "@text/offline.config-error-station-sn" : null;
    }

    @Override
    public void handleCommand(ChannelUID channelUID, Command command) {
        super.handleCommand(channelUID, command);
        if (command instanceof RefreshType) {
            return;
        }
        if (CHANNEL_SAFE_MODE.equals(channelUID.getId())) {
            XSenseSafeMode mode = XSenseSafeMode.fromCommand(command.toString());
            if (mode == null) {
                logger.warn("xsense-{}: unsupported safeMode command {}, use Disarmed, Home or Away", config.stationSn,
                        command);
                return;
            }
            sendSafeMode(mode);
        }
    }

    /**
     * A request to the cloud that needs the account and the house of this station.
     */
    private interface CloudCommand {
        void send(XSenseAccountHandler accountHandler, House house) throws XSenseApiException;
    }

    /**
     * Sends a command to the cloud in the order the commands were received, so the last one requested is the last one
     * applied. Channels are not updated optimistically and a failure only logs a warning so the thing stays usable.
     */
    private void sendCommand(String action, CloudCommand command) {
        commands.add(() -> sendNow(action, command));
        if (sendingCommands.compareAndSet(false, true)) {
            scheduler.execute(this::sendQueuedCommands);
        }
    }

    private void sendQueuedCommands() {
        do {
            Runnable command;
            while ((command = commands.poll()) != null) {
                command.run();
            }
            sendingCommands.set(false);
            // A command added after the queue was found empty, but before the flag was reset, is sent here
        } while (!commands.isEmpty() && sendingCommands.compareAndSet(false, true));
    }

    private void sendNow(String action, CloudCommand command) {
        XSenseHomeHandler homeHandler = getBridge() instanceof Bridge bridge
                && bridge.getHandler() instanceof XSenseHomeHandler handler ? handler : null;
        XSenseAccountHandler accountHandler = homeHandler != null ? homeHandler.getAccountHandler() : null;
        House house = homeHandler != null ? homeHandler.getHouse() : null;
        if (accountHandler == null || house == null) {
            logger.warn("xsense-{}: {} failed: account or home data not available", config.stationSn, action);
            return;
        }
        try {
            command.send(accountHandler, house);
        } catch (XSenseApiException e) {
            logger.warn("xsense-{}: {} failed: {}", config.stationSn, action, e.getMessage());
        }
    }

    /**
     * Requests the safe mode; the new state is confirmed by the follow-up inventory refresh.
     */
    private void sendSafeMode(XSenseSafeMode mode) {
        sendCommand("setting safeMode " + mode.getValue(), (accountHandler, house) -> {
            accountHandler.setStationSafeMode(house, config.stationSn, mode);
            requestRefresh();
        });
    }

    /**
     * Mutes an active alarm on one device attached to this station.
     *
     * @param deviceSn serial number of the device to mute
     * @param deviceModel device type/model code of the device, or null if not (yet) known
     */
    void muteDevice(String deviceSn, @Nullable String deviceModel) {
        if (deviceModel == null) {
            logger.warn("xsense-{}: cannot mute {}, device model not known", config.stationSn, deviceSn);
            return;
        }
        sendCommand("muting " + deviceSn,
                (accountHandler, house) -> accountHandler.muteDevice(house, config.stationSn, deviceModel, deviceSn));
    }

    /**
     * Starts the self test of one device attached to this station.
     *
     * @param deviceSn serial number of the device to test
     * @param deviceModel device type/model code of the device, or null if not (yet) known
     */
    void selfTestDevice(String deviceSn, @Nullable String deviceModel) {
        if (deviceModel == null) {
            logger.warn("xsense-{}: cannot start the self test of {}, device model not known", config.stationSn,
                    deviceSn);
            return;
        }
        sendCommand("self test of " + deviceSn, (accountHandler, house) -> accountHandler.selfTestDevice(house,
                config.stationSn, deviceModel, deviceSn));
    }

    void publishSelfTestResult(String deviceSn, boolean passed) {
        for (Thing thing : getThing().getThings()) {
            if (thing.getHandler() instanceof XSenseSensorHandler sensor && deviceSn.equals(sensor.getDeviceSn())) {
                sensor.publishSelfTestResult(passed);
            }
        }
    }

    public String getStationSn() {
        return config.stationSn;
    }

    @Override
    public void initialize() {
        super.initialize();
        updateLocalDetectors();
    }

    /**
     * Applies the serial number of this station or of a detector attached to it to the local MQTT subscriptions.
     */
    void updateLocalDetectors() {
        if (getBridge() instanceof Bridge bridge && bridge.getHandler() instanceof XSenseHomeHandler homeHandler) {
            XSenseAccountHandler accountHandler = homeHandler.getAccountHandler();
            if (accountHandler != null) {
                accountHandler.updateLocalDetectors();
            }
        }
    }

    /**
     * Requests an inventory refresh via the home handler.
     */
    @Override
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
        updateChildren(getThing().getThings(), XSenseSensorHandler.class, devices, device -> device.deviceSn,
                XSenseSensorHandler::getDeviceSn, (handler, device) -> handler.updateFromInventory(device, path));
    }
}
