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

import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Supplier;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.eclipse.jetty.client.HttpClient;
import org.openhab.binding.xsense.internal.XSenseBindingConstants;
import org.openhab.binding.xsense.internal.api.XSenseApiClient;
import org.openhab.binding.xsense.internal.api.XSenseApiException;
import org.openhab.binding.xsense.internal.api.XSenseDtoUtil;
import org.openhab.binding.xsense.internal.api.XSenseSafeMode;
import org.openhab.binding.xsense.internal.api.XSenseShadowRequests;
import org.openhab.binding.xsense.internal.api.XSenseStationShadow;
import org.openhab.binding.xsense.internal.api.dto.XSenseApiDto.Device;
import org.openhab.binding.xsense.internal.api.dto.XSenseApiDto.House;
import org.openhab.binding.xsense.internal.api.dto.XSenseApiDto.Station;
import org.openhab.binding.xsense.internal.api.dto.XSenseApiDto.StationList;
import org.openhab.binding.xsense.internal.api.dto.XSenseDeviceState;
import org.openhab.binding.xsense.internal.config.XSenseAccountConfiguration;
import org.openhab.binding.xsense.internal.config.XSenseBindingConfiguration;
import org.openhab.binding.xsense.internal.discovery.XSenseCloudDiscoveryService;
import org.openhab.core.i18n.LocaleProvider;
import org.openhab.core.i18n.TranslationProvider;
import org.openhab.core.thing.Bridge;
import org.openhab.core.thing.ChannelUID;
import org.openhab.core.thing.Thing;
import org.openhab.core.thing.ThingStatus;
import org.openhab.core.thing.ThingStatusDetail;
import org.openhab.core.thing.binding.BaseBridgeHandler;
import org.openhab.core.thing.binding.ThingHandler;
import org.openhab.core.thing.binding.ThingHandlerService;
import org.openhab.core.types.Command;
import org.openhab.core.types.RefreshType;
import org.osgi.framework.Bundle;
import org.osgi.framework.FrameworkUtil;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.google.gson.JsonObject;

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
        /**
         * Called after a successful inventory refresh.
         *
         * @param scanRequested whether this refresh started after a not yet answered {@link #requestScan()}
         */
        void onCloudDataChanged(boolean scanRequested);
    }

    /**
     * Immutable snapshot of the cloud inventory so that houses and stations are always consistent.
     */
    public record Inventory(List<House> houses, Map<String, StationList> stationsByHouseId) {
        static final Inventory EMPTY = new Inventory(List.of(), Map.of());
    }

    private static final String DEFAULT_LABEL = "X-Sense Account";
    private static final long RETRY_DELAY_MIN_SEC = 30;
    private static final long RETRY_DELAY_MAX_SEC = 900;

    private final Logger logger = LoggerFactory.getLogger(XSenseAccountHandler.class);
    private final Bundle bundle = FrameworkUtil.getBundle(XSenseAccountHandler.class);
    private final HttpClient httpClient;
    private final Supplier<XSenseBindingConfiguration> bindingConfig;
    private final TranslationProvider i18nProvider;
    private final LocaleProvider localeProvider;

    // Replaced on every initialization, so a session of the previous credentials is never reused
    private volatile XSenseApiClient apiClient;
    private volatile XSenseAccountConfiguration config = new XSenseAccountConfiguration();
    // Serializes login and polling. Not the handler monitor, because core needs that one to apply a
    // configuration change and must not wait for a cloud request
    private final Object workLock = new Object();
    // Guarded by workLock
    private long retryDelay = RETRY_DELAY_MIN_SEC;

    private volatile boolean disposed;
    // Coalesces refresh requests, e.g. from many child things initializing at the same time
    private final AtomicBoolean refreshQueued = new AtomicBoolean();
    // Taken over by the next refresh that starts, so a refresh already running never answers a scan
    private final AtomicBoolean scanPending = new AtomicBoolean();
    private volatile @Nullable ScheduledFuture<?> pollJob;
    private volatile @Nullable ScheduledFuture<?> reconnectJob;
    private volatile @Nullable CloudDataListener cloudDataListener;

    // Latest inventory snapshot, replaced atomically after each poll
    private volatile Inventory inventory = Inventory.EMPTY;

    public XSenseAccountHandler(Bridge bridge, HttpClient httpClient,
            Supplier<XSenseBindingConfiguration> bindingConfig, TranslationProvider i18nProvider,
            LocaleProvider localeProvider) {
        super(bridge);
        this.httpClient = httpClient;
        apiClient = new XSenseApiClient(httpClient);
        this.bindingConfig = bindingConfig;
        this.i18nProvider = i18nProvider;
        this.localeProvider = localeProvider;
    }

    @Override
    public void initialize() {
        // Replaced before the disposed flag is reset, so a request still running for the previous
        // configuration is always recognized as outdated
        apiClient = new XSenseApiClient(httpClient);
        config = getConfigAs(XSenseAccountConfiguration.class);
        disposed = false;
        if (config.email.isBlank() || config.password.isBlank()) {
            updateStatus(ThingStatusDetail.CONFIGURATION_ERROR, "@text/offline.config-error-credentials");
            return;
        }
        updateStatus(ThingStatus.UNKNOWN);
        applyLabel();
        scheduler.execute(this::connect);
    }

    /**
     * Extends the default thing label to "X-Sense Account (&lt;account id&gt;)" so the account is
     * identifiable in the UI without exposing the email address. A label set by the user is kept.
     */
    private void applyLabel() {
        Locale locale = localeProvider.getLocale();
        String currentLabel = getThing().getLabel();
        if (currentLabel != null && !currentLabel.isBlank() && !currentLabel.equals(DEFAULT_LABEL) && !currentLabel
                .equals(i18nProvider.getText(bundle, "thing-type.xsense.account.label", DEFAULT_LABEL, locale))) {
            return;
        }
        String accountId = getAccountId();
        String defaultLabel = DEFAULT_LABEL + " (" + accountId + ")";
        String label = i18nProvider.getText(bundle, "account.label", defaultLabel, locale, accountId);
        if (label == null) {
            label = defaultLabel;
        }
        updateThing(editThing().withLabel(label).build());
    }

    @Override
    public void dispose() {
        // Not synchronized, so disposal does not wait for an in-flight cloud request; jobs scheduled
        // concurrently re-check the disposed flag after scheduling and cancel themselves.
        disposed = true;
        stopJob(pollJob, true);
        pollJob = null;
        stopJob(reconnectJob, true);
        reconnectJob = null;
    }

    @Override
    public void handleCommand(ChannelUID channelUID, Command command) {
        if (command instanceof RefreshType) {
            requestRefresh();
        }
    }

    @Override
    public Collection<Class<? extends ThingHandlerService>> getServices() {
        return List.of(XSenseCloudDiscoveryService.class);
    }

    public void setCloudDataListener(@Nullable CloudDataListener listener) {
        cloudDataListener = listener;
    }

    /**
     * Returns the houses and their stations (including attached devices) of the last successful poll.
     */
    public Inventory getInventory() {
        return inventory;
    }

    /**
     * Returns the id of this account used in path/unique ids and log prefixes: the account thing's
     * UID id segment (e.g. "a03c377df2"), not the email address, so neither the UI nor the log
     * expose the full account email.
     */
    public String getAccountId() {
        return thing.getUID().getId();
    }

    /**
     * Log line prefix ("xsense-&lt;id&gt;") so all messages for one account can be grepped together,
     * e.g. across the account, home and station handlers.
     */
    private String logId() {
        return "xsense-" + getAccountId();
    }

    /**
     * Triggers an inventory refresh in the background, e.g. on child initialization. The
     * {@link CloudDataListener} is notified when the refresh was successful.
     */
    public void requestRefresh() {
        if (refreshQueued.compareAndSet(false, true)) {
            scheduler.execute(this::poll);
        }
    }

    /**
     * Triggers an inventory refresh for a discovery scan. The request is answered by the first
     * refresh that starts afterwards and is dropped when that refresh fails.
     */
    public void requestScan() {
        scanPending.set(true);
        requestRefresh();
    }

    /**
     * Returns whether the handler has been disposed or initialized again since the client was used.
     */
    private boolean isOutdated(XSenseApiClient client) {
        return disposed || !client.equals(apiClient);
    }

    /**
     * Forces a new cloud login in the background (X-Sense Manager action), replacing a pending
     * backoff reconnect.
     */
    public void reconnect() {
        if (!disposed) {
            stopJob(reconnectJob, false);
            scheduler.execute(this::connect);
        }
    }

    /**
     * Requests a new safe mode (arm/disarm) for a base station by writing the appMode device
     * shadow through the AWS IoT REST API, the same request the X-Sense app issues. The new state
     * is not applied optimistically; it is confirmed by the next inventory poll.
     *
     * @param house the house the station belongs to (provides the AWS IoT region)
     * @param stationSn serial number of the station
     * @param mode the requested safe mode
     * @throws XSenseApiException if the house lacks the AWS IoT region or the request fails
     */
    public void setStationSafeMode(House house, String stationSn, XSenseSafeMode mode) throws XSenseApiException {
        String mqttRegion = house.mqttRegion;
        if (mqttRegion == null || mqttRegion.isBlank()) {
            throw new XSenseApiException("Home provides no AWS IoT region (mqttRegion)");
        }
        String thingName = XSenseShadowRequests.stationThingName(XSenseBindingConstants.STATION_TYPE_SBS50, stationSn);
        String body = XSenseShadowRequests.appModeDesiredState(mode, stationSn, apiClient.getUserId());
        apiClient.updateStationShadow(mqttRegion, thingName, XSenseShadowRequests.SHADOW_NAME_APP_MODE, body);
    }

    /**
     * Requests muting an active alarm on a device by writing its mute device shadow through the
     * AWS IoT REST API, the same request the X-Sense app issues. Like {@link #setStationSafeMode},
     * the mute request targets the parent station's AWS IoT thing (per-device mute has no separate
     * shadow thing) and is not applied optimistically.
     *
     * @param house the house the station belongs to (provides the AWS IoT region)
     * @param stationSn serial number of the parent station
     * @param deviceModel device type/model code of the device to mute (e.g. "XS01-M")
     * @param deviceSn serial number of the device to mute
     * @throws XSenseApiException if the house lacks the AWS IoT region or the request fails
     */
    public void muteDevice(House house, String stationSn, String deviceModel, String deviceSn)
            throws XSenseApiException {
        String mqttRegion = house.mqttRegion;
        if (mqttRegion == null || mqttRegion.isBlank()) {
            throw new XSenseApiException("Home provides no AWS IoT region (mqttRegion)");
        }
        String topic = XSenseShadowRequests.muteTopic(deviceModel);
        String body = XSenseShadowRequests.muteDesiredState(deviceModel, stationSn, deviceSn, apiClient.getUserId());
        if (topic == null || body == null) {
            throw new XSenseApiException("Device model " + deviceModel + " has no known mute mechanism");
        }
        String thingName = XSenseShadowRequests.stationThingName(XSenseBindingConstants.STATION_TYPE_SBS50, stationSn);
        apiClient.updateStationShadow(mqttRegion, thingName, topic, body);
    }

    /**
     * Performs the Cognito login and, on success, starts inventory polling. On failure, either
     * gives up (bad credentials) or schedules a reconnect with exponential backoff.
     */
    private void connect() {
        synchronized (workLock) {
            connectLocked();
        }
    }

    private void connectLocked() {
        XSenseApiClient client = apiClient;
        if (disposed) {
            return;
        }
        String logId = logId();
        try {
            logger.debug("{}: logging in", logId);
            // The retry delay is reset by the first successful poll, the cloud may still reject the new session
            client.login(config.email, config.password);
            if (isOutdated(client)) {
                return;
            }
            startPolling();
        } catch (XSenseApiException e) {
            logger.debug("{}: login failed: {}", logId, e.getMessage());
            if (isOutdated(client)) {
                return;
            }
            if (e.isAuthenticationFailure()) {
                updateStatus(ThingStatusDetail.CONFIGURATION_ERROR,
                        "@text/offline.config-error-login [\"" + statusArg(e) + "\"]");
                // No automatic retry: a new login only succeeds after a configuration change
                return;
            }
            updateStatus(ThingStatusDetail.COMMUNICATION_ERROR,
                    "@text/offline.communication-error [\"" + statusArg(e) + "\"]");
            scheduleReconnect();
        }
    }

    private void startPolling() {
        if (disposed) {
            return;
        }
        stopJob(pollJob, false);
        ScheduledFuture<?> job = scheduler.scheduleWithFixedDelay(this::poll, 0, effectiveRefreshInterval(),
                TimeUnit.SECONDS);
        pollJob = job;
        if (disposed) {
            stopJob(job, false);
        }
    }

    /**
     * Applies a changed default polling interval to the active polling. An interval configured for
     * the account takes precedence.
     */
    public void defaultRefreshIntervalChanged() {
        if (config.refreshInterval <= 0) {
            scheduler.execute(this::restartPolling);
        }
    }

    private void restartPolling() {
        synchronized (workLock) {
            // Without a job a login or reconnect is pending, which starts polling with the new interval
            if (pollJob != null) {
                startPolling();
            }
        }
    }

    /**
     * Returns the polling interval: the thing configuration when set, otherwise the binding
     * configuration default.
     */
    private long effectiveRefreshInterval() {
        int thingInterval = config.refreshInterval;
        if (thingInterval > 0) {
            return Math.max(XSenseBindingConfiguration.MIN_REFRESH_INTERVAL_SEC, thingInterval);
        }
        return bindingConfig.get().refreshInterval;
    }

    /**
     * Fetches the current house/station inventory, replaces the snapshot atomically and notifies
     * home handlers and the discovery service. On an authentication failure, stops polling and
     * schedules a reconnect; other failures leave polling running for the next attempt.
     */
    private void poll() {
        synchronized (workLock) {
            pollLocked();
        }
    }

    private void pollLocked() {
        refreshQueued.set(false);
        boolean scanRequested = scanPending.getAndSet(false);
        XSenseApiClient client = apiClient;
        if (disposed || !client.isLoggedIn()) {
            // Initial login still pending or session lost, connect()/reconnect handles this case
            return;
        }
        String logId = logId();
        try {
            List<House> newHouses = client.getHouses();
            logger.debug("{}: fetched {} house(s): {}", logId, newHouses.size(),
                    newHouses.stream().map(h -> h.houseId).toList());
            Map<String, StationList> newStations = new HashMap<>();
            for (House house : newHouses) {
                if (isOutdated(client)) {
                    return;
                }
                String houseId = house.houseId;
                if (houseId != null && !houseId.isBlank()) {
                    StationList stationList = client.getStations(houseId);
                    List<Station> stations = stationList.stations;
                    logger.debug("{}: house {}: fetched {} station(s): {}", logId, houseId,
                            stations != null ? stations.size() : 0,
                            stations != null ? stations.stream().map(s -> s.stationSn).toList() : List.of());
                    if (stations != null) {
                        for (Station station : stations) {
                            readDeviceStates(house, station);
                        }
                    }
                    newStations.put(houseId, stationList);
                }
            }
            if (isOutdated(client)) {
                return;
            }
            inventory = new Inventory(List.copyOf(newHouses), Map.copyOf(newStations));
            retryDelay = RETRY_DELAY_MIN_SEC;
            updateStatus(ThingStatus.ONLINE);
            notifyHomeHandlers();
            CloudDataListener listener = cloudDataListener;
            if (listener != null) {
                listener.onCloudDataChanged(scanRequested);
            }
        } catch (XSenseApiException e) {
            logger.debug("{}: inventory poll failed: {}", logId, e.getMessage());
            if (isOutdated(client)) {
                return;
            }
            if (e.isAuthenticationFailure()) {
                client.logout();
                stopJob(pollJob, false);
                pollJob = null;
                updateStatus(ThingStatusDetail.COMMUNICATION_ERROR,
                        "@text/offline.communication-error-session [\"" + statusArg(e) + "\"]");
                scheduleReconnect();
            } else {
                updateStatus(ThingStatusDetail.COMMUNICATION_ERROR,
                        "@text/offline.communication-error [\"" + statusArg(e) + "\"]");
            }
        }
    }

    /**
     * Reads the live states of the sensors attached to a station. If that fails, the inventory is still valid and only
     * the live states are missing, so only an expired session is passed on.
     */
    private void readDeviceStates(House house, Station station) throws XSenseApiException {
        String mqttRegion = house.mqttRegion;
        String stationSn = station.stationSn;
        List<Device> devices = station.devices;
        Integer onLine = station.onLine;
        if (mqttRegion == null || stationSn == null || devices == null || devices.isEmpty() || onLine == null
                || onLine != 1 || !XSenseBindingConstants.STATION_TYPE_SBS50.equals(station.category)) {
            return;
        }
        try {
            JsonObject shadow = apiClient.getStationShadow(mqttRegion,
                    XSenseShadowRequests.stationThingName(XSenseBindingConstants.STATION_TYPE_SBS50, stationSn),
                    XSenseStationShadow.SHADOW_NAME_MAIN_PAGE);
            Map<String, XSenseDeviceState> states = XSenseStationShadow.deviceStates(shadow, devices);
            for (Device device : devices) {
                device.state = states.get(device.deviceSn);
            }
            logger.debug("{}: station {}: {} of {} device(s) reported a state", logId(), stationSn, states.size(),
                    devices.size());
        } catch (XSenseApiException e) {
            if (e.isAuthenticationFailure()) {
                throw e;
            }
            logger.debug("{}: station {}: reading device states failed: {}", logId(), stationSn, e.getMessage());
        }
    }

    /**
     * Pushes the latest inventory snapshot to every home child handler, matched by houseId.
     */
    private void notifyHomeHandlers() {
        Inventory snapshot = inventory;
        boolean complete = snapshot.houses.stream().noneMatch(house -> XSenseDtoUtil.isMissingId(house.houseId));
        for (Thing thing : getThing().getThings()) {
            ThingHandler handler = thing.getHandler();
            if (handler instanceof XSenseHomeHandler homeHandler) {
                String houseId = homeHandler.getHouseId();
                House house = findHouse(snapshot.houses, houseId);
                if (house != null || complete) {
                    homeHandler.updateFromInventory(house, snapshot.stationsByHouseId.get(houseId), getAccountId());
                }
            }
        }
    }

    private static @Nullable House findHouse(List<House> houses, String houseId) {
        for (House house : houses) {
            if (houseId.equals(house.houseId)) {
                return house;
            }
        }
        return null;
    }

    /**
     * Schedules the next {@link #connect()} attempt with exponential backoff, doubling the delay
     * up to {@link #RETRY_DELAY_MAX_SEC} on every consecutive failure.
     */
    private void scheduleReconnect() {
        if (disposed) {
            return;
        }
        stopJob(reconnectJob, false);
        ScheduledFuture<?> job = scheduler.schedule(this::connect, retryDelay, TimeUnit.SECONDS);
        reconnectJob = job;
        if (disposed) {
            stopJob(job, false);
        }
        retryDelay = Math.min(retryDelay * 2, RETRY_DELAY_MAX_SEC);
    }

    /**
     * Returns the exception message for use as a status description argument.
     */
    private static String statusArg(XSenseApiException e) {
        String message = e.getMessage();
        return message != null ? XSenseDtoUtil.toTextArgument(message) : "";
    }

    /**
     * Cancels a job. The poll and reconnect jobs also cancel themselves when they schedule their
     * successor, they must not interrupt their own thread then.
     */
    private static void stopJob(@Nullable ScheduledFuture<?> job, boolean interrupt) {
        if (job != null) {
            job.cancel(interrupt);
        }
    }
}
