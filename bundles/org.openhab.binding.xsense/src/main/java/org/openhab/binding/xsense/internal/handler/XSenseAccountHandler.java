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

import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Queue;
import java.util.Set;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BiConsumer;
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
import org.openhab.binding.xsense.internal.api.XSenseShadowRequests.ShadowUpdate;
import org.openhab.binding.xsense.internal.api.XSenseStationShadow;
import org.openhab.binding.xsense.internal.api.dto.XSenseApiDto.Device;
import org.openhab.binding.xsense.internal.api.dto.XSenseApiDto.House;
import org.openhab.binding.xsense.internal.api.dto.XSenseApiDto.Station;
import org.openhab.binding.xsense.internal.api.dto.XSenseApiDto.StationList;
import org.openhab.binding.xsense.internal.api.dto.XSenseDeviceState;
import org.openhab.binding.xsense.internal.config.XSenseAccountConfiguration;
import org.openhab.binding.xsense.internal.config.XSenseBindingConfiguration;
import org.openhab.binding.xsense.internal.config.XSenseMqttConfiguration;
import org.openhab.binding.xsense.internal.discovery.XSenseCloudDiscoveryService;
import org.openhab.binding.xsense.internal.live.XSenseLiveConnection;
import org.openhab.binding.xsense.internal.live.XSenseLiveConnection.HeaderSupplier;
import org.openhab.binding.xsense.internal.live.XSenseLiveTopics;
import org.openhab.binding.xsense.internal.mqtt.XSenseLocalMqttClient;
import org.openhab.binding.xsense.internal.mqtt.XSenseLocalMqttClient.Detector;
import org.openhab.binding.xsense.internal.mqtt.XSenseLocalMqttClient.Kind;
import org.openhab.binding.xsense.internal.mqtt.XSenseLocalState;
import org.openhab.core.i18n.LocaleProvider;
import org.openhab.core.i18n.TranslationProvider;
import org.openhab.core.thing.Bridge;
import org.openhab.core.thing.ChannelUID;
import org.openhab.core.thing.Thing;
import org.openhab.core.thing.ThingStatus;
import org.openhab.core.thing.ThingStatusDetail;
import org.openhab.core.thing.ThingStatusInfo;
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
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;

/**
 * The {@link XSenseAccountHandler} manages the connection to the X-Sense cloud account: it owns the
 * API client, performs the login and polls the house/station/device inventory. If a broker is
 * configured, it also owns the client for the local MQTT output of the base stations.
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
    // Set while a refresh waits for workLock, so a burst of local messages doesn't occupy several threads
    private final AtomicBoolean descriptionRefreshQueued = new AtomicBoolean();
    // Coalesces refresh requests, e.g. from many child things initializing at the same time
    private final AtomicBoolean refreshQueued = new AtomicBoolean();
    // Taken over by the next refresh that starts, so a refresh already running never answers a scan
    private final AtomicBoolean scanPending = new AtomicBoolean();
    private volatile @Nullable ScheduledFuture<?> pollJob;
    private volatile @Nullable ScheduledFuture<?> reconnectJob;
    private volatile @Nullable CloudDataListener cloudDataListener;
    // Null without a configured broker. Replaced only while holding localClientLock
    private volatile @Nullable XSenseLocalMqttClient localClient;
    // Never held while waiting for workLock, so the local client doesn't depend on a cloud request
    private final Object localClientLock = new Object();
    // Guarded by localClientLock. A changed binding configuration may arrive before initialize() or after dispose()
    private boolean localClientAllowed;
    // Keeps the order of concurrent updates. Never held while waiting for workLock, so an alarm is not
    // delayed by a cloud request
    private final Object localStateLock = new Object();

    // Latest inventory snapshot, replaced atomically after each poll
    private volatile Inventory inventory = Inventory.EMPTY;
    // Live connection per house id
    private final Map<String, XSenseLiveConnection> liveConnections = new HashMap<>();
    private final Object liveLock = new Object();
    // Messages of the live connections in the order of receipt, applied by a single task, because applying them may
    // have to wait for a poll
    private final Queue<LiveMessage> liveMessages = new ConcurrentLinkedQueue<>();
    private final AtomicBoolean liveMessagesQueued = new AtomicBoolean();

    private record LiveMessage(String houseId, String topic, String payload, long receivedAt) {
    }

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
            // The client was closed by dispose(), so its last states are no longer valid
            updateLocalStates();
            return;
        }
        updateStatus(ThingStatus.UNKNOWN);
        applyLabel();
        synchronized (localClientLock) {
            localClientAllowed = true;
        }
        restartLocalClient();
        scheduler.execute(this::connect);
    }

    /**
     * Applies changed broker settings of the binding configuration. The cloud session is not affected.
     */
    public void localMqttConfigurationChanged() {
        scheduler.execute(this::restartLocalClient);
    }

    /**
     * Replaces the client for the local broker by one with the current settings, or only closes it if no broker is
     * configured or this handler is not active.
     */
    private void restartLocalClient() {
        synchronized (localClientLock) {
            closeLocalClient();
            XSenseMqttConfiguration mqttConfig = bindingConfig.get().mqtt;
            if (localClientAllowed && mqttConfig.isEnabled()) {
                XSenseLocalMqttClient client = createLocalClient(mqttConfig, config.requestLocalReports,
                        this::localStateChanged);
                localClient = client;
                client.start();
            }
        }
        updateLocalDetectors();
        localStateChanged();
    }

    private void closeLocalClient() {
        XSenseLocalMqttClient client = localClient;
        localClient = null;
        if (client != null) {
            client.close();
        }
    }

    XSenseLocalMqttClient createLocalClient(XSenseMqttConfiguration mqttConfig, boolean requestReports,
            Runnable listener) {
        return new XSenseLocalMqttClient(mqttConfig, requestReports, scheduler, listener);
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
        synchronized (localClientLock) {
            localClientAllowed = false;
            closeLocalClient();
        }
        // Sensor handlers stay initialized when the account is disabled and must not keep their local values
        synchronized (localStateLock) {
            forEachLocalDetector(
                    (sensor, detector) -> sensor.updateLocalState(XSenseLocalState.XSENSE_LOCAL_STATE_UNKNOWN));
        }
        closeLiveConnections();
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
        XSenseApiClient client = apiClient;
        writeShadow(client, house, stationSn, XSenseShadowRequests.appMode(mode, stationSn, client.getUserId()));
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
        XSenseApiClient client = apiClient;
        ShadowUpdate update = XSenseShadowRequests.mute(deviceModel, stationSn, deviceSn, client.getUserId(),
                Instant.now());
        if (update == null) {
            throw new XSenseApiException("Device model " + deviceModel + " has no known mute mechanism");
        }
        writeShadow(client, house, stationSn, update);
    }

    /**
     * Mutes the active alarms of every device of a home that the app can mute, also of devices without a thing. A
     * failure only logs a warning and the other devices are still muted.
     *
     * @param houseId id of the home
     */
    public void muteAll(String houseId) {
        Inventory snapshot = inventory;
        House house = snapshot.houses.stream().filter(candidate -> houseId.equals(candidate.houseId)).findFirst()
                .orElse(null);
        StationList stationList = snapshot.stationsByHouseId.get(houseId);
        List<Station> stations = stationList != null ? stationList.stations : null;
        if (house == null || stations == null) {
            logger.warn("{}: cannot mute all alarms of home {}, the inventory is not available", logId(), houseId);
            return;
        }
        for (Station station : stations) {
            List<Device> devices = station.devices;
            if (!(station.stationSn instanceof String stationSn)
                    || !XSenseBindingConstants.STATION_TYPE_SBS50.equals(station.category) || devices == null) {
                continue;
            }
            for (Device device : devices) {
                if (device.deviceSn instanceof String deviceSn && device.deviceType instanceof String deviceType
                        && XSenseShadowRequests.supportsMute(deviceType)) {
                    try {
                        muteDevice(house, stationSn, deviceType, deviceSn);
                    } catch (XSenseApiException e) {
                        logger.warn("{}: muting {} failed: {}", logId(), deviceSn, e.getMessage());
                    }
                }
            }
        }
    }

    /**
     * Starts the self test of a device, which sounds its alarm briefly, by writing its self test shadow on the parent
     * station's AWS IoT thing like the X-Sense app.
     *
     * @param house the house the station belongs to (provides the AWS IoT region)
     * @param stationSn serial number of the parent station
     * @param deviceModel device type/model code of the device to test (e.g. "XS01-M")
     * @param deviceSn serial number of the device to test
     * @throws XSenseApiException if the model has no known self test, the house lacks the AWS IoT region or the request
     *             fails
     */
    public void selfTestDevice(House house, String stationSn, String deviceModel, String deviceSn)
            throws XSenseApiException {
        XSenseApiClient client = apiClient;
        ShadowUpdate update = XSenseShadowRequests.selfTest(deviceModel, stationSn, deviceSn, client.getUserId(),
                Instant.now());
        if (update == null) {
            throw new XSenseApiException("Device model " + deviceModel + " has no known self test");
        }
        writeShadow(client, house, stationSn, update);
    }

    /**
     * Writes a shadow with the client the request was built with, so a request never combines two sessions.
     */
    private void writeShadow(XSenseApiClient client, House house, String stationSn, ShadowUpdate update)
            throws XSenseApiException {
        String mqttRegion = house.mqttRegion;
        if (mqttRegion == null || mqttRegion.isBlank()) {
            throw new XSenseApiException("Home provides no AWS IoT region (mqttRegion)");
        }
        if (isOutdated(client)) {
            throw new XSenseApiException("The account was reinitialized");
        }
        client.updateStationShadow(mqttRegion,
                XSenseShadowRequests.stationThingName(XSenseBindingConstants.STATION_TYPE_SBS50, stationSn),
                update.shadowName(), update.body());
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
                            readDeviceStates(client, house, station);
                        }
                    }
                    newStations.put(houseId, stationList);
                }
            }
            if (isOutdated(client)) {
                return;
            }
            inventory = new Inventory(List.copyOf(newHouses), Map.copyOf(newStations));
            updateLiveConnections();
            retryDelay = RETRY_DELAY_MIN_SEC;
            updateStatus(ThingStatus.ONLINE, onlineDescription());
            notifyHomeHandlers();
            updateLocalDetectors();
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
    private void readDeviceStates(XSenseApiClient client, House house, Station station) throws XSenseApiException {
        String mqttRegion = house.mqttRegion;
        String stationSn = station.stationSn;
        List<Device> devices = station.devices;
        Integer onLine = station.onLine;
        if (mqttRegion == null || stationSn == null || devices == null || devices.isEmpty() || onLine == null
                || onLine != 1 || !XSenseBindingConstants.STATION_TYPE_SBS50.equals(station.category)) {
            return;
        }
        requestTemperatureData(client, house, stationSn, devices);
        try {
            // Before the request, so a local report received meanwhile counts as the newer one
            long stateTime = System.nanoTime();
            JsonObject shadow = client.getStationShadow(mqttRegion,
                    XSenseShadowRequests.stationThingName(XSenseBindingConstants.STATION_TYPE_SBS50, stationSn),
                    XSenseStationShadow.XSENSE_SHADOW_NAME_MAIN_PAGE);
            Map<String, XSenseDeviceState> states = XSenseStationShadow.deviceStates(shadow, devices);
            for (Device device : devices) {
                device.state = states.get(device.deviceSn);
                device.stateTime = stateTime;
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
     * Asks the station to report the values of its thermo-hygrometers until the next poll; they only report while
     * requested. A failure only costs these values, so only an expired session is passed on.
     */
    private void requestTemperatureData(XSenseApiClient client, House house, String stationSn, List<Device> devices)
            throws XSenseApiException {
        List<String> thermoHygrometers = new ArrayList<>();
        for (Device device : devices) {
            if (device.deviceSn instanceof String deviceSn && device.deviceType instanceof String type
                    && XSenseBindingConstants.THING_TYPE_THERMOHYGRO
                            .equals(XSenseBindingConstants.thingTypeForDeviceType(type))) {
                thermoHygrometers.add(deviceSn);
            }
        }
        if (thermoHygrometers.isEmpty()) {
            return;
        }
        int minutes = (int) Math.ceil(effectiveRefreshInterval() / 60.0) + 1;
        try {
            writeShadow(client, house, stationSn, XSenseShadowRequests.temperatureData(stationSn, thermoHygrometers,
                    client.getUserId(), minutes, Instant.now()));
        } catch (XSenseApiException e) {
            if (e.isAuthenticationFailure()) {
                throw e;
            }
            logger.debug("{}: station {}: requesting temperature data failed: {}", logId(), stationSn, e.getMessage());
        }
    }

    /**
     * Opens a live connection for every home with an AWS IoT endpoint, subscribes it to the current base stations and
     * closes the connections of homes that are gone. Called after every successful poll, which also retries a
     * connection that could not be signed.
     */
    private void updateLiveConnections() {
        Inventory snapshot = inventory;
        List<XSenseLiveConnection> current;
        synchronized (liveLock) {
            Set<String> active = new HashSet<>();
            if (config.liveUpdates && !disposed) {
                for (House house : snapshot.houses) {
                    String houseId = house.houseId;
                    String host = house.mqttServer;
                    String region = house.mqttRegion;
                    StationList stationList = houseId != null ? snapshot.stationsByHouseId.get(houseId) : null;
                    if (houseId == null || host == null || host.isBlank() || region == null || region.isBlank()) {
                        continue;
                    }
                    List<String> stationThings = new ArrayList<>();
                    List<Station> stations = stationList != null ? stationList.stations : null;
                    for (Station station : stations != null ? stations : List.<Station> of()) {
                        if (station.stationSn instanceof String stationSn
                                && XSenseBindingConstants.STATION_TYPE_SBS50.equals(station.category)) {
                            stationThings.add(XSenseShadowRequests
                                    .stationThingName(XSenseBindingConstants.STATION_TYPE_SBS50, stationSn));
                        }
                    }
                    XSenseLiveConnection connection = liveConnections.get(houseId);
                    if (connection != null && !connection.getHost().equals(host)) {
                        connection.close();
                        connection = null;
                    }
                    if (connection == null) {
                        connection = createLiveConnection(host, () -> apiClient.liveConnectionHeaders(region, host),
                                (topic, payload) -> liveMessageReceived(houseId, topic, payload), this::requestRefresh);
                        liveConnections.put(houseId, connection);
                    }
                    connection.setTopics(XSenseLiveTopics.forHouse(houseId, stationThings));
                    active.add(houseId);
                }
            }
            liveConnections.entrySet().removeIf(entry -> {
                if (active.contains(entry.getKey())) {
                    return false;
                }
                entry.getValue().close();
                return true;
            });
            current = List.copyOf(liveConnections.values());
        }
        // Outside liveLock, because signing the handshake may need a cloud request and dispose() must not wait for it
        current.forEach(XSenseLiveConnection::start);
    }

    private void closeLiveConnections() {
        synchronized (liveLock) {
            liveConnections.values().forEach(XSenseLiveConnection::close);
            liveConnections.clear();
        }
        liveMessages.clear();
    }

    XSenseLiveConnection createLiveConnection(String host, HeaderSupplier headers,
            XSenseLiveConnection.Listener listener, Runnable subscribedListener) {
        return new XSenseLiveConnection(host, headers, listener, subscribedListener, scheduler);
    }

    private void liveMessageReceived(String houseId, String topic, String payload) {
        liveMessages.add(new LiveMessage(houseId, topic, payload, System.nanoTime()));
        if (liveMessagesQueued.compareAndSet(false, true)) {
            scheduler.execute(this::applyLiveMessages);
        }
    }

    private void applyLiveMessages() {
        synchronized (workLock) {
            liveMessagesQueued.set(false);
            LiveMessage message;
            while (!disposed && (message = liveMessages.poll()) != null) {
                applyLiveMessage(message);
            }
        }
    }

    /**
     * Applies a message of the live connection of a home to the inventory and passes it to the things: the sensor
     * states of a station shadow update, the presence of a base station, or an event of the home. A shadow update
     * only contains the changed values, so they are applied on top of the known ones.
     */
    private void applyLiveMessage(LiveMessage message) {
        XSenseLiveTopics.Topic parsed = XSenseLiveTopics.parse(message.topic);
        if (parsed == null) {
            return;
        }
        switch (parsed.kind()) {
            case EVENT -> triggerHomeEvent(message.houseId, message.payload);
            case PRESENCE -> applyPresence(findStation(message.houseId, parsed.target()), parsed.detail());
            case SHADOW_UPDATE ->
                applyShadowUpdate(findStation(message.houseId, parsed.target()), parsed.detail(), message);
        }
    }

    /**
     * The sensor states known before a base station went offline may be outdated when it is back, so they are dropped
     * and read again.
     */
    private void applyPresence(@Nullable Station station, String presence) {
        if (station == null) {
            return;
        }
        logger.debug("{}: station {} {} (live)", logId(), station.stationSn, presence);
        boolean connected = XSenseLiveTopics.XSENSE_TOPIC_PRESENCE_CONNECTED.equals(presence);
        station.onLine = connected ? 1 : 0;
        if (connected) {
            requestRefresh();
        } else if (station.devices instanceof List<Device> devices) {
            devices.forEach(device -> device.state = null);
        }
        notifyLiveChange();
    }

    /**
     * Passes a live change to the things. While the last poll failed, the other states are outdated and the things are
     * offline, so a new poll is requested instead.
     */
    private void notifyLiveChange() {
        if (getThing().getStatus() == ThingStatus.ONLINE) {
            notifyHomeHandlers();
        } else {
            requestRefresh();
        }
    }

    private void applyShadowUpdate(@Nullable Station station, String shadowName, LiveMessage message) {
        List<Device> devices = station != null ? station.devices : null;
        if (devices == null) {
            return;
        }
        JsonObject shadow;
        try {
            shadow = JsonParser.parseString(message.payload) instanceof JsonObject object ? object : null;
        } catch (JsonParseException e) {
            shadow = null;
        }
        if (shadow == null) {
            logger.debug("{}: ignoring an unusable live shadow update", logId());
            return;
        }
        if (XSenseStationShadow.XSENSE_SHADOW_NAME_SELF_TEST_REPORT.equals(shadowName)) {
            // Not part of the device state, which is replaced with every poll
            XSenseStationShadow.selfTestResults(shadow, devices)
                    .forEach((serial, passed) -> publishSelfTestResult(message.houseId, serial, passed));
            return;
        }
        Map<String, XSenseDeviceState> states = XSenseStationShadow.deviceStates(shadow, devices);
        if (states.isEmpty()) {
            return;
        }
        for (Device device : devices) {
            XSenseDeviceState update = states.get(device.deviceSn);
            if (update != null) {
                XSenseDeviceState current = device.state;
                device.state = current != null ? current.update(update) : update;
                // The time belongs to the alarm value, an update without one doesn't make it newer
                if (update.alarm() != null) {
                    device.stateTime = message.receivedAt;
                }
            }
        }
        logger.debug("{}: {} device state(s) updated (live)", logId(), states.size());
        notifyLiveChange();
    }

    private @Nullable Station findStation(String houseId, String thingName) {
        StationList stationList = inventory.stationsByHouseId.get(houseId);
        List<Station> stations = stationList != null ? stationList.stations : null;
        if (stations != null) {
            for (Station station : stations) {
                if (station.stationSn instanceof String stationSn && thingName.equals(
                        XSenseShadowRequests.stationThingName(XSenseBindingConstants.STATION_TYPE_SBS50, stationSn))) {
                    return station;
                }
            }
        }
        return null;
    }

    private void publishSelfTestResult(String houseId, String deviceSn, boolean passed) {
        logger.debug("{}: self test of {} {} (live)", logId(), deviceSn, passed ? "passed" : "failed");
        for (Thing thing : getThing().getThings()) {
            if (thing.getHandler() instanceof XSenseHomeHandler home && houseId.equals(home.getHouseId())) {
                home.publishSelfTestResult(deviceSn, passed);
            }
        }
    }

    private void triggerHomeEvent(String houseId, String payload) {
        for (Thing thing : getThing().getThings()) {
            if (thing.getHandler() instanceof XSenseHomeHandler home && houseId.equals(home.getHouseId())) {
                home.triggerEvent(payload);
            }
        }
    }

    /**
     * Pushes the latest inventory snapshot to every home child handler, matched by houseId.
     */
    private void notifyHomeHandlers() {
        Inventory snapshot = inventory;
        XSenseBridgeHandler.updateChildren(getThing().getThings(), XSenseHomeHandler.class, snapshot.houses,
                house -> house.houseId, XSenseHomeHandler::getHouseId,
                (handler, house) -> handler.updateFromInventory(house,
                        house == null ? null : snapshot.stationsByHouseId.get(house.houseId), getAccountId()));
    }

    private void localStateChanged() {
        updateLocalStates();
        if (isOnlineDescriptionOutdated() && descriptionRefreshQueued.compareAndSet(false, true)) {
            scheduler.execute(this::refreshOnlineDescription);
        }
    }

    /**
     * Passes the local states to all sensor handlers. Independent of the cloud, so alarms are still
     * reported while the cloud is not reachable.
     */
    private void updateLocalStates() {
        synchronized (localStateLock) {
            XSenseLocalMqttClient client = localClient;
            if (disposed) {
                return;
            }
            forEachLocalDetector((sensor, detector) -> sensor.updateLocalState(
                    client == null ? XSenseLocalState.XSENSE_LOCAL_STATE_UNKNOWN : client.getState(detector)));
        }
    }

    /**
     * Subscribes to the smoke and CO detectors that exist as things. Based on their configuration instead of the
     * inventory, so alarms are also received when openHAB starts while the cloud is not reachable.
     */
    void updateLocalDetectors() {
        synchronized (localClientLock) {
            XSenseLocalMqttClient client = localClient;
            if (client == null) {
                return;
            }
            Set<Detector> detectors = new HashSet<>();
            forEachLocalDetector((sensor, detector) -> detectors.add(detector));
            client.setDetectors(detectors);
        }
        updateLocalStates();
    }

    private void forEachLocalDetector(BiConsumer<XSenseSensorHandler, Detector> action) {
        for (XSenseHomeHandler home : childHandlers(getThing(), XSenseHomeHandler.class)) {
            for (XSenseStationHandler station : childHandlers(home.getThing(), XSenseStationHandler.class)) {
                for (XSenseSensorHandler sensor : childHandlers(station.getThing(), XSenseSensorHandler.class)) {
                    Kind kind = sensor.getLocalKind();
                    if (kind != null) {
                        action.accept(sensor, new Detector(station.getStationSn(), sensor.getDeviceSn(), kind));
                    }
                }
            }
        }
    }

    private static <H extends ThingHandler> List<H> childHandlers(Bridge bridge, Class<H> handlerType) {
        return bridge.getThings().stream().map(Thing::getHandler).filter(handlerType::isInstance).map(handlerType::cast)
                .toList();
    }

    /**
     * Returns the hint that the broker is not connected. The account stays online then, because the
     * cloud still provides the inventory.
     */
    private @Nullable String onlineDescription() {
        XSenseLocalMqttClient client = localClient;
        return client == null || client.isConnected() ? null : "@text/online.mqtt-disconnected";
    }

    private boolean isOnlineDescriptionOutdated() {
        ThingStatusInfo status = getThing().getStatusInfo();
        return status.getStatus() == ThingStatus.ONLINE
                && !Objects.equals(status.getDescription(), onlineDescription());
    }

    private void refreshOnlineDescription() {
        synchronized (workLock) {
            descriptionRefreshQueued.set(false);
            if (!disposed && isOnlineDescriptionOutdated()) {
                updateStatus(ThingStatus.ONLINE, onlineDescription());
            }
        }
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
