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
package org.openhab.binding.xsense.internal.discovery;

import static org.openhab.binding.xsense.internal.XSenseBindingConstants.*;

import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.openhab.binding.xsense.internal.XSenseBindingConstants;
import org.openhab.binding.xsense.internal.api.dto.XSenseApiDto.Device;
import org.openhab.binding.xsense.internal.api.dto.XSenseApiDto.House;
import org.openhab.binding.xsense.internal.api.dto.XSenseApiDto.Station;
import org.openhab.binding.xsense.internal.api.dto.XSenseApiDto.StationList;
import org.openhab.binding.xsense.internal.handler.XSenseAccountHandler;
import org.openhab.binding.xsense.internal.handler.XSenseStationHandler;
import org.openhab.core.config.discovery.AbstractThingHandlerDiscoveryService;
import org.openhab.core.config.discovery.DiscoveryResultBuilder;
import org.openhab.core.thing.Thing;
import org.openhab.core.thing.ThingTypeUID;
import org.openhab.core.thing.ThingUID;
import org.openhab.core.thing.binding.ThingHandler;
import org.openhab.core.thing.binding.ThingHandlerService;
import org.osgi.service.component.annotations.Component;
import org.osgi.service.component.annotations.ServiceScope;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The {@link XSenseCloudDiscoveryService} discovers the base stations of the X-Sense account and
 * the sensors attached to already configured stations from the cloud inventory.
 *
 * @author Markus Michels - Initial contribution
 */
@Component(scope = ServiceScope.PROTOTYPE, service = ThingHandlerService.class)
@NonNullByDefault
public class XSenseCloudDiscoveryService extends AbstractThingHandlerDiscoveryService<XSenseAccountHandler>
        implements XSenseAccountHandler.CloudDataListener {

    private static final int SCAN_TIMEOUT_SEC = 30;
    private static final Set<ThingTypeUID> DISCOVERABLE_THING_TYPES = Set.of(THING_TYPE_STATION, THING_TYPE_SMOKE,
            THING_TYPE_CO, THING_TYPE_SMOKECO, THING_TYPE_HEAT, THING_TYPE_WATER, THING_TYPE_THERMOHYGRO);

    private final Logger logger = LoggerFactory.getLogger(XSenseCloudDiscoveryService.class);

    public XSenseCloudDiscoveryService() {
        super(XSenseAccountHandler.class, DISCOVERABLE_THING_TYPES, SCAN_TIMEOUT_SEC, true);
    }

    @Override
    public void initialize() {
        thingHandler.setCloudDataListener(this);
        super.initialize();
    }

    @Override
    public void dispose() {
        super.dispose();
        thingHandler.setCloudDataListener(null);
        removeOlderResults(Instant.now(), thingHandler.getThing().getUID());
    }

    @Override
    protected void startScan() {
        thingHandler.requestRefresh();
        publishResults();
    }

    @Override
    public void onCloudDataChanged() {
        publishResults();
    }

    private void publishResults() {
        ThingUID accountUID = thingHandler.getThing().getUID();
        Map<String, StationList> stationsByHouseId = thingHandler.getStationsByHouseId();
        for (House house : thingHandler.getHouses()) {
            String houseId = house.houseId;
            StationList stationList = houseId != null ? stationsByHouseId.get(houseId) : null;
            List<Station> stations = stationList != null ? stationList.stations : null;
            if (stations == null) {
                continue;
            }
            for (Station station : stations) {
                publishStation(accountUID, house, station);
            }
        }
    }

    private void publishStation(ThingUID accountUID, House house, Station station) {
        String stationSn = station.stationSn;
        if (stationSn == null) {
            return;
        }
        Map<String, Object> properties = new HashMap<>();
        properties.put(Thing.PROPERTY_SERIAL_NUMBER, stationSn);
        properties.put(CONFIG_STATION_SN, stationSn);
        String category = station.category;
        if (category != null) {
            properties.put(Thing.PROPERTY_MODEL_ID, category);
        }
        String houseId = house.houseId;
        if (houseId != null) {
            properties.put(PROPERTY_HOUSE_ID, houseId);
        }
        String houseName = house.houseName;
        if (houseName != null) {
            properties.put(PROPERTY_HOUSE_NAME, houseName);
        }

        ThingUID stationUID = new ThingUID(THING_TYPE_STATION, accountUID, stationSn);
        String stationName = station.stationName;
        String label = "X-Sense Base Station " + (stationName != null ? stationName : stationSn);
        thingDiscovered(DiscoveryResultBuilder.create(stationUID).withBridge(accountUID).withLabel(label)
                .withProperties(properties).withRepresentationProperty(Thing.PROPERTY_SERIAL_NUMBER).build());

        publishDevices(station, findStationThingUID(stationSn));
    }

    /**
     * Sensors are discovered below their station bridge, therefore results are only created once
     * the matching station thing has been added.
     */
    private void publishDevices(Station station, @Nullable ThingUID stationUID) {
        List<Device> devices = station.devices;
        if (stationUID == null || devices == null) {
            return;
        }
        for (Device device : devices) {
            String deviceSn = device.deviceSn;
            String deviceType = device.deviceType;
            if (deviceSn == null || deviceType == null) {
                continue;
            }
            ThingTypeUID thingTypeUID = XSenseBindingConstants.thingTypeForDeviceType(deviceType);
            if (thingTypeUID == null) {
                logger.debug("Unsupported X-Sense device model {} (SN {}), please report it to the binding developer",
                        deviceType, deviceSn);
                continue;
            }
            Map<String, Object> properties = new HashMap<>();
            properties.put(Thing.PROPERTY_SERIAL_NUMBER, deviceSn);
            properties.put(CONFIG_DEVICE_SN, deviceSn);
            properties.put(Thing.PROPERTY_MODEL_ID, deviceType);
            String roomName = device.roomName;
            if (roomName != null) {
                properties.put(PROPERTY_ROOM_NAME, roomName);
            }

            String deviceName = device.deviceName;
            String label = "X-Sense " + deviceType + " " + (deviceName != null ? deviceName : deviceSn);
            thingDiscovered(DiscoveryResultBuilder.create(new ThingUID(thingTypeUID, stationUID, deviceSn))
                    .withBridge(stationUID).withLabel(label).withProperties(properties)
                    .withRepresentationProperty(Thing.PROPERTY_SERIAL_NUMBER).build());
        }
    }

    private @Nullable ThingUID findStationThingUID(String stationSn) {
        for (Thing thing : thingHandler.getThing().getThings()) {
            ThingHandler handler = thing.getHandler();
            if (handler instanceof XSenseStationHandler stationHandler
                    && stationSn.equals(stationHandler.getStationSn())) {
                return thing.getUID();
            }
        }
        return null;
    }
}
