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
import org.openhab.binding.xsense.internal.api.XSenseDtoUtil;
import org.openhab.binding.xsense.internal.api.dto.XSenseApiDto.Device;
import org.openhab.binding.xsense.internal.api.dto.XSenseApiDto.House;
import org.openhab.binding.xsense.internal.api.dto.XSenseApiDto.Station;
import org.openhab.binding.xsense.internal.api.dto.XSenseApiDto.StationList;
import org.openhab.binding.xsense.internal.handler.XSenseAccountHandler;
import org.openhab.binding.xsense.internal.handler.XSenseHomeHandler;
import org.openhab.binding.xsense.internal.handler.XSenseStationHandler;
import org.openhab.core.config.discovery.AbstractThingHandlerDiscoveryService;
import org.openhab.core.config.discovery.DiscoveryResultBuilder;
import org.openhab.core.thing.Bridge;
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
 * The {@link XSenseCloudDiscoveryService} discovers the full account tree from the cloud
 * inventory: homes below the account, base stations below already configured homes and sensors
 * below already configured stations. Discovery therefore progresses level by level as the user
 * approves the parent things; each poll re-publishes all levels whose parent exists.
 *
 * @author Markus Michels - Initial contribution
 */
@Component(scope = ServiceScope.PROTOTYPE, service = ThingHandlerService.class)
@NonNullByDefault
public class XSenseCloudDiscoveryService extends AbstractThingHandlerDiscoveryService<XSenseAccountHandler> {

    private static final int SCAN_TIMEOUT_SEC = 30;
    private static final Set<ThingTypeUID> DISCOVERABLE_THING_TYPES = Set.of(THING_TYPE_HOME, THING_TYPE_STATION,
            THING_TYPE_SMOKE, THING_TYPE_CO, THING_TYPE_SMOKECO, THING_TYPE_HEAT, THING_TYPE_WATER,
            THING_TYPE_THERMOHYGRO, THING_TYPE_LISTENER, THING_TYPE_DRIVEWAY, THING_TYPE_MAILBOX, THING_TYPE_DOOR,
            THING_TYPE_MOTION, THING_TYPE_STROBE, THING_TYPE_KEYPAD);

    private final Logger logger = LoggerFactory.getLogger(XSenseCloudDiscoveryService.class);

    public XSenseCloudDiscoveryService() {
        super(XSenseAccountHandler.class, DISCOVERABLE_THING_TYPES, SCAN_TIMEOUT_SEC, true);
    }

    @Override
    public void initialize() {
        // Registered as a lambda (not "this") so this @Component class doesn't itself implement
        // CloudDataListener - openHAB core's BaseThingHandlerFactory would otherwise try to
        // register this ThingHandlerService as an OSGi service under that unrelated interface too
        // (getAllInterfaces() walks all interfaces, not just ThingHandlerService subtypes),
        // which fails at registration time (nested-interface canonical name mismatch).
        thingHandler.setCloudDataListener(this::publishResults);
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

    /**
     * Publishes discovery results for every level whose parent thing already exists: homes are
     * always published below the account, stations only below an already added home, sensors only
     * below an already added station (see {@link #publishDevices}).
     */
    private void publishResults() {
        ThingUID accountUID = thingHandler.getThing().getUID();
        Map<String, StationList> stationsByHouseId = thingHandler.getStationsByHouseId();
        for (House house : thingHandler.getHouses()) {
            String houseId = house.houseId;
            if (houseId == null) {
                continue;
            }
            publishHome(accountUID, houseId, house);
            ThingUID homeUID = findChildThingUID(thingHandler.getThing().getThings(), houseId);
            if (homeUID == null) {
                // Home thing not added yet, stations follow once the user has approved it
                continue;
            }
            StationList stationList = stationsByHouseId.get(houseId);
            List<Station> stations = stationList != null ? stationList.stations : null;
            if (stations != null) {
                for (Station station : stations) {
                    publishStation(homeUID, house, station);
                }
            }
        }
    }

    /**
     * Publishes a home discovery result below the account. Homes have no prerequisite and are
     * therefore always published once they appear in the account's house list.
     */
    private void publishHome(ThingUID accountUID, String houseId, House house) {
        Map<String, Object> properties = new HashMap<>();
        properties.put(CONFIG_HOUSE_ID, houseId);
        String houseName = house.houseName;
        if (houseName != null) {
            properties.put(PROPERTY_HOUSE_NAME, houseName);
        }

        ThingUID homeUID = new ThingUID(THING_TYPE_HOME, accountUID, houseId);
        String label = "X-Sense Home " + XSenseDtoUtil.orDefault(houseName, houseId);
        thingDiscovered(DiscoveryResultBuilder.create(homeUID).withBridge(accountUID).withLabel(label)
                .withProperties(properties).withRepresentationProperty(CONFIG_HOUSE_ID).build());
    }

    /**
     * Publishes a station discovery result below the given (already existing) home thing, then
     * attempts to publish its devices in case the station itself has already been added too.
     */
    private void publishStation(ThingUID homeUID, House house, Station station) {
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
        String houseName = house.houseName;
        if (houseName != null) {
            properties.put(PROPERTY_HOUSE_NAME, houseName);
        }

        ThingUID stationUID = new ThingUID(THING_TYPE_STATION, homeUID, stationSn);
        String stationName = station.stationName;
        String label = "X-Sense Base Station " + XSenseDtoUtil.orDefault(stationName, stationSn);
        thingDiscovered(DiscoveryResultBuilder.create(stationUID).withBridge(homeUID).withLabel(label)
                .withProperties(properties).withRepresentationProperty(Thing.PROPERTY_SERIAL_NUMBER).build());

        publishDevices(station, findStationThingUID(homeUID, stationSn));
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
            String label = "X-Sense " + deviceType + " " + XSenseDtoUtil.orDefault(deviceName, deviceSn);
            thingDiscovered(DiscoveryResultBuilder.create(new ThingUID(thingTypeUID, stationUID, deviceSn))
                    .withBridge(stationUID).withLabel(label).withProperties(properties)
                    .withRepresentationProperty(Thing.PROPERTY_SERIAL_NUMBER).build());
        }
    }

    /**
     * Finds the thing UID of the home thing with the given houseId among the account's children.
     */
    private static @Nullable ThingUID findChildThingUID(List<Thing> things, String houseId) {
        for (Thing thing : things) {
            ThingHandler handler = thing.getHandler();
            if (handler instanceof XSenseHomeHandler homeHandler && houseId.equals(homeHandler.getHouseId())) {
                return thing.getUID();
            }
        }
        return null;
    }

    /**
     * Finds the thing UID of the station thing with the given serial number among the children of
     * the home identified by homeUID.
     */
    private @Nullable ThingUID findStationThingUID(ThingUID homeUID, String stationSn) {
        for (Thing homeThing : thingHandler.getThing().getThings()) {
            if (!homeThing.getUID().equals(homeUID) || !(homeThing instanceof Bridge bridge)) {
                continue;
            }
            for (Thing thing : bridge.getThings()) {
                ThingHandler handler = thing.getHandler();
                if (handler instanceof XSenseStationHandler stationHandler
                        && stationSn.equals(stationHandler.getStationSn())) {
                    return thing.getUID();
                }
            }
        }
        return null;
    }
}
