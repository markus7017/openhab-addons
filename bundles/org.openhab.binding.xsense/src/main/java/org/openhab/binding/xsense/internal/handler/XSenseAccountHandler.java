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

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.eclipse.jetty.client.HttpClient;
import org.openhab.binding.xsense.internal.api.XSenseApiClient;
import org.openhab.binding.xsense.internal.api.XSenseApiException;
import org.openhab.binding.xsense.internal.api.dto.XSenseApiDto.House;
import org.openhab.binding.xsense.internal.api.dto.XSenseApiDto.Station;
import org.openhab.binding.xsense.internal.api.dto.XSenseApiDto.StationList;
import org.openhab.binding.xsense.internal.config.XSenseAccountConfiguration;
import org.openhab.core.thing.Bridge;
import org.openhab.core.thing.ChannelUID;
import org.openhab.core.thing.Thing;
import org.openhab.core.thing.ThingStatus;
import org.openhab.core.thing.ThingStatusDetail;
import org.openhab.core.thing.binding.BaseBridgeHandler;
import org.openhab.core.thing.binding.ThingHandler;
import org.openhab.core.types.Command;
import org.openhab.core.types.RefreshType;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The {@link XSenseAccountHandler} manages the connection to the X-Sense cloud account: it owns the
 * API client, performs the login and polls the house/station/device inventory.
 *
 * @author Markus Michels - Initial contribution
 */
@NonNullByDefault
public class XSenseAccountHandler extends BaseBridgeHandler {

    /**
     * Listener notified after each successful inventory refresh (used by the discovery service).
     */
    public interface CloudDataListener {
        void onCloudDataChanged();
    }

    /**
     * Immutable snapshot of the cloud inventory so that houses and stations are always consistent.
     */
    private static class Inventory {
        static final Inventory EMPTY = new Inventory(List.of(), Map.of());

        final List<House> houses;
        final Map<String, StationList> stationsByHouseId;

        Inventory(List<House> houses, Map<String, StationList> stationsByHouseId) {
            this.houses = houses;
            this.stationsByHouseId = stationsByHouseId;
        }
    }

    private static final long RETRY_DELAY_MIN_SEC = 30;
    private static final long RETRY_DELAY_MAX_SEC = 900;

    private final Logger logger = LoggerFactory.getLogger(XSenseAccountHandler.class);
    private final XSenseApiClient apiClient;

    private volatile XSenseAccountConfiguration config = new XSenseAccountConfiguration();
    // Only accessed from the synchronized connect()/poll() methods
    private long retryDelay = RETRY_DELAY_MIN_SEC;

    // Written under the handler monitor, but read from dispose() and other threads
    private volatile boolean disposed;
    private volatile @Nullable ScheduledFuture<?> pollJob;
    private volatile @Nullable ScheduledFuture<?> reconnectJob;
    private volatile @Nullable CloudDataListener cloudDataListener;

    // Latest inventory snapshot, replaced atomically after each poll
    private volatile Inventory inventory = Inventory.EMPTY;

    public XSenseAccountHandler(Bridge bridge, HttpClient httpClient) {
        super(bridge);
        apiClient = new XSenseApiClient(httpClient);
    }

    @Override
    public void initialize() {
        disposed = false;
        config = getConfigAs(XSenseAccountConfiguration.class);
        if (config.email.isBlank() || config.password.isBlank()) {
            updateStatus(ThingStatus.OFFLINE, ThingStatusDetail.CONFIGURATION_ERROR,
                    "@text/offline.config-error-credentials");
            return;
        }
        updateStatus(ThingStatus.UNKNOWN);
        scheduler.execute(this::connect);
    }

    @Override
    public void dispose() {
        // Set first: a poll()/connect() still in flight must not schedule new jobs afterwards
        disposed = true;
        stopJob(pollJob);
        pollJob = null;
        stopJob(reconnectJob);
        reconnectJob = null;
    }

    @Override
    public void handleCommand(ChannelUID channelUID, Command command) {
        if (command instanceof RefreshType) {
            scheduler.execute(this::poll);
        }
    }

    public void setCloudDataListener(@Nullable CloudDataListener listener) {
        cloudDataListener = listener;
    }

    /**
     * Returns the houses of the last successful inventory poll.
     */
    public List<House> getHouses() {
        return inventory.houses;
    }

    /**
     * Returns the stations (including attached devices) of the last successful poll, keyed by house id.
     */
    public Map<String, StationList> getStationsByHouseId() {
        return inventory.stationsByHouseId;
    }

    /**
     * Triggers an immediate inventory refresh, e.g. on a discovery scan or child initialization.
     */
    public void requestRefresh() {
        scheduler.execute(this::poll);
    }

    private synchronized void connect() {
        if (disposed) {
            return;
        }
        try {
            apiClient.login(config.email, config.password);
            retryDelay = RETRY_DELAY_MIN_SEC;
            startPolling();
        } catch (XSenseApiException e) {
            if (e.isAuthenticationFailure()) {
                updateStatus(ThingStatus.OFFLINE, ThingStatusDetail.CONFIGURATION_ERROR,
                        "@text/offline.config-error-login [\"" + e.getMessage() + "\"]");
                // No automatic retry: a new login only succeeds after a configuration change
                return;
            }
            updateStatus(ThingStatus.OFFLINE, ThingStatusDetail.COMMUNICATION_ERROR,
                    "@text/offline.communication-error [\"" + e.getMessage() + "\"]");
            scheduleReconnect();
        }
    }

    private void startPolling() {
        if (disposed) {
            return;
        }
        stopJob(pollJob);
        pollJob = scheduler.scheduleWithFixedDelay(this::poll, 0, config.refreshInterval, TimeUnit.SECONDS);
    }

    private synchronized void poll() {
        if (disposed || !apiClient.isLoggedIn()) {
            // Initial login still pending or session lost, connect()/reconnect handles this case
            return;
        }
        try {
            List<House> newHouses = apiClient.getHouses();
            Map<String, StationList> newStations = new HashMap<>();
            for (House house : newHouses) {
                String houseId = house.houseId;
                if (houseId != null) {
                    newStations.put(houseId, apiClient.getStations(houseId));
                }
            }
            inventory = new Inventory(List.copyOf(newHouses), Map.copyOf(newStations));
            retryDelay = RETRY_DELAY_MIN_SEC;
            updateStatus(ThingStatus.ONLINE);
            notifyStationHandlers();
            CloudDataListener listener = cloudDataListener;
            if (listener != null) {
                listener.onCloudDataChanged();
            }
        } catch (XSenseApiException e) {
            logger.debug("Inventory poll failed: {}", e.getMessage());
            if (e.isAuthenticationFailure()) {
                stopJob(pollJob);
                pollJob = null;
                updateStatus(ThingStatus.OFFLINE, ThingStatusDetail.COMMUNICATION_ERROR,
                        "@text/offline.communication-error-session [\"" + e.getMessage() + "\"]");
                scheduleReconnect();
            } else {
                updateStatus(ThingStatus.OFFLINE, ThingStatusDetail.COMMUNICATION_ERROR,
                        "@text/offline.communication-error [\"" + e.getMessage() + "\"]");
            }
        }
    }

    private void notifyStationHandlers() {
        List<Station> allStations = new ArrayList<>();
        for (StationList stationList : inventory.stationsByHouseId.values()) {
            List<Station> stations = stationList.stations;
            if (stations != null) {
                allStations.addAll(stations);
            }
        }
        for (Thing thing : getThing().getThings()) {
            ThingHandler handler = thing.getHandler();
            if (handler instanceof XSenseStationHandler stationHandler) {
                stationHandler.updateFromCloud(findStation(allStations, stationHandler.getStationSn()));
            }
        }
    }

    private static @Nullable Station findStation(List<Station> stations, String stationSn) {
        for (Station station : stations) {
            if (stationSn.equals(station.stationSn)) {
                return station;
            }
        }
        return null;
    }

    private void scheduleReconnect() {
        if (disposed) {
            return;
        }
        stopJob(reconnectJob);
        reconnectJob = scheduler.schedule(this::connect, retryDelay, TimeUnit.SECONDS);
        retryDelay = Math.min(retryDelay * 2, RETRY_DELAY_MAX_SEC);
    }

    private static void stopJob(@Nullable ScheduledFuture<?> job) {
        if (job != null) {
            job.cancel(true);
        }
    }
}
