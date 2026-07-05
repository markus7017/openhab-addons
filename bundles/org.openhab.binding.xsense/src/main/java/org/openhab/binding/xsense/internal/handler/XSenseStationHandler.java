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

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.openhab.binding.xsense.internal.api.dto.XSenseApiDto.Device;
import org.openhab.binding.xsense.internal.api.dto.XSenseApiDto.Station;
import org.openhab.binding.xsense.internal.config.XSenseStationConfiguration;
import org.openhab.core.thing.Bridge;
import org.openhab.core.thing.ChannelUID;
import org.openhab.core.thing.Thing;
import org.openhab.core.thing.ThingStatus;
import org.openhab.core.thing.ThingStatusDetail;
import org.openhab.core.thing.ThingStatusInfo;
import org.openhab.core.thing.binding.BaseBridgeHandler;
import org.openhab.core.thing.binding.ThingHandler;
import org.openhab.core.types.Command;
import org.openhab.core.types.RefreshType;

/**
 * The {@link XSenseStationHandler} represents an X-Sense base station (SBS50). It receives the
 * station state from the account handler's inventory polls and propagates the attached device
 * list to its sensor child handlers.
 *
 * @author Markus Michels - Initial contribution
 */
@NonNullByDefault
public class XSenseStationHandler extends BaseBridgeHandler {

    // Written in initialize(), read via getStationSn() from the account handler's poll thread
    private volatile XSenseStationConfiguration config = new XSenseStationConfiguration();

    public XSenseStationHandler(Bridge bridge) {
        super(bridge);
    }

    @Override
    public void initialize() {
        config = getConfigAs(XSenseStationConfiguration.class);
        if (config.stationSn.isBlank()) {
            updateStatus(ThingStatus.OFFLINE, ThingStatusDetail.CONFIGURATION_ERROR,
                    "@text/offline.config-error-station-sn");
            return;
        }
        updateStatus(ThingStatus.UNKNOWN);
        XSenseAccountHandler accountHandler = getAccountHandler();
        if (accountHandler != null) {
            accountHandler.requestRefresh();
        }
    }

    @Override
    public void handleCommand(ChannelUID channelUID, Command command) {
        if (command instanceof RefreshType) {
            XSenseAccountHandler accountHandler = getAccountHandler();
            if (accountHandler != null) {
                accountHandler.requestRefresh();
            }
        }
    }

    @Override
    public void bridgeStatusChanged(ThingStatusInfo bridgeStatusInfo) {
        if (bridgeStatusInfo.getStatus() == ThingStatus.ONLINE) {
            XSenseAccountHandler accountHandler = getAccountHandler();
            if (accountHandler != null) {
                accountHandler.requestRefresh();
            }
        } else {
            updateStatus(ThingStatus.OFFLINE, ThingStatusDetail.BRIDGE_OFFLINE);
        }
    }

    public String getStationSn() {
        return config.stationSn;
    }

    /**
     * Called by the account handler after each inventory poll with the matching station data or
     * null when the station is no longer part of the account.
     */
    public void updateFromCloud(@Nullable Station station) {
        if (station == null) {
            updateStatus(ThingStatus.OFFLINE, ThingStatusDetail.GONE, "@text/offline.station-not-found");
            return;
        }
        updateProperties(station);
        Integer onLine = station.onLine;
        if (onLine != null && onLine == 1) {
            updateStatus(ThingStatus.ONLINE);
        } else {
            updateStatus(ThingStatus.OFFLINE, ThingStatusDetail.COMMUNICATION_ERROR, "@text/offline.station-offline");
        }
        notifySensorHandlers(station.devices);
    }

    private void updateProperties(Station station) {
        Map<String, String> properties = new HashMap<>();
        String category = station.category;
        if (category != null) {
            properties.put(Thing.PROPERTY_MODEL_ID, category);
        }
        properties.put(Thing.PROPERTY_SERIAL_NUMBER, config.stationSn);
        properties.put(Thing.PROPERTY_VENDOR, "X-Sense");
        updateProperties(properties);
    }

    private void notifySensorHandlers(@Nullable List<Device> devices) {
        for (Thing thing : getThing().getThings()) {
            ThingHandler handler = thing.getHandler();
            if (handler instanceof XSenseSensorHandler sensorHandler) {
                sensorHandler.updateFromCloud(findDevice(devices, sensorHandler.getDeviceSn()));
            }
        }
    }

    private static @Nullable Device findDevice(@Nullable List<Device> devices, String deviceSn) {
        if (devices != null) {
            for (Device device : devices) {
                if (deviceSn.equals(device.deviceSn)) {
                    return device;
                }
            }
        }
        return null;
    }

    private @Nullable XSenseAccountHandler getAccountHandler() {
        Bridge bridge = getBridge();
        if (bridge != null && bridge.getHandler() instanceof XSenseAccountHandler accountHandler) {
            return accountHandler;
        }
        return null;
    }
}
