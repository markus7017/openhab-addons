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

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.openhab.binding.xsense.internal.api.CloudResponses.*;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.eclipse.jetty.client.ContentResponse;
import org.eclipse.jetty.client.HttpClient;
import org.eclipse.jetty.client.Request;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.mockito.MockedStatic;
import org.openhab.binding.xsense.internal.XSenseBindingConstants;
import org.openhab.binding.xsense.internal.api.dto.XSenseApiDto.Device;
import org.openhab.binding.xsense.internal.api.dto.XSenseApiDto.Station;
import org.openhab.binding.xsense.internal.api.dto.XSenseDeviceState;
import org.openhab.binding.xsense.internal.config.XSenseBindingConfiguration;
import org.openhab.binding.xsense.internal.config.XSenseMqttConfiguration;
import org.openhab.binding.xsense.internal.live.XSenseLiveConnection;
import org.openhab.binding.xsense.internal.live.XSenseLiveConnection.HeaderSupplier;
import org.openhab.binding.xsense.internal.mqtt.XSenseLocalMqttClient;
import org.openhab.binding.xsense.internal.mqtt.XSenseLocalMqttClient.Detector;
import org.openhab.binding.xsense.internal.mqtt.XSenseLocalMqttClient.Kind;
import org.openhab.binding.xsense.internal.mqtt.XSenseLocalState;
import org.openhab.core.common.ThreadPoolManager;
import org.openhab.core.config.core.Configuration;
import org.openhab.core.i18n.LocaleProvider;
import org.openhab.core.i18n.TranslationProvider;
import org.openhab.core.thing.Bridge;
import org.openhab.core.thing.Thing;
import org.openhab.core.thing.ThingStatus;
import org.openhab.core.thing.ThingStatusDetail;
import org.openhab.core.thing.ThingStatusInfo;
import org.openhab.core.thing.binding.ThingHandler;
import org.openhab.core.thing.binding.ThingHandlerCallback;
import org.openhab.core.thing.binding.builder.BridgeBuilder;

/**
 * Tests that the {@link XSenseAccountHandler} recovers from malformed cloud responses, using scripted HTTP responses.
 *
 * @author Andreas Rothstein - Initial contribution
 */
@NonNullByDefault
public class XSenseAccountHandlerTest {

    private static final long TIMEOUT_MS = 10000;
    private static final String SESSION_REJECTED = "{\"reCode\":500,\"errCode\":\"10000008\",\"reMsg\":\"rejected\"}";

    private final HttpClient httpClient = mock(HttpClient.class);
    private final Request request = mock(Request.class, RETURNS_SELF);
    private final ThingHandlerCallback callback = mock(ThingHandlerCallback.class);
    private final List<ThingStatusInfo> statuses = new CopyOnWriteArrayList<>();
    private final XSenseBindingConfiguration bindingConfig = new XSenseBindingConfiguration();
    private final Bridge bridge = BridgeBuilder.create(XSenseBindingConstants.THING_TYPE_ACCOUNT, "test")
            .withConfiguration(new Configuration(Map.of("email", "user@example.com", "password", "pw"))).build();
    private final XSenseAccountHandler handler = new XSenseAccountHandler(bridge, httpClient, () -> bindingConfig,
            mock(TranslationProvider.class), mock(LocaleProvider.class));

    private final ContentResponse clientInfo = response(CLIENT_INFO_OK);
    private final ContentResponse challenge = response(CHALLENGE_OK);
    private final ContentResponse tokens = response(authenticationResult("token", "refresh", "3600"));
    private final ScheduledExecutorService scheduler = mock(ScheduledExecutorService.class);
    private final ScheduledFuture<?> job = mock(ScheduledFuture.class);

    @BeforeEach
    public void setUp() {
        doReturn(job).when(scheduler).scheduleWithFixedDelay(any(), anyLong(), anyLong(), any());
        bindingConfig.refreshInterval = 1;
        when(httpClient.newRequest(anyString())).thenReturn(request);
        doAnswer(invocation -> statuses.add(invocation.getArgument(1))).when(callback).statusUpdated(any(), any());
        handler.setCallback(callback);
    }

    @AfterEach
    public void tearDown() {
        handler.dispose();
    }

    private static ContentResponse response(String content) {
        ContentResponse response = mock(ContentResponse.class);
        when(response.getStatus()).thenReturn(200);
        when(response.getContentAsString()).thenReturn(content);
        return response;
    }

    private boolean reached(ThingStatus status, ThingStatusDetail detail) {
        return statuses.stream().anyMatch(info -> info.getStatus() == status && info.getStatusDetail() == detail);
    }

    private void assertReached(ThingStatus status, ThingStatusDetail detail) throws InterruptedException {
        long deadline = System.currentTimeMillis() + TIMEOUT_MS;
        while (!reached(status, detail) && System.currentTimeMillis() < deadline) {
            Thread.sleep(20);
        }
        assertTrue(reached(status, detail), statuses.toString());
    }

    @Test
    public void malformedChallengeIsACommunicationErrorNotAConfigurationError() throws Exception {
        ContentResponse broken = response(CHALLENGE_OK.replace(SRP_B, "not-hex"));
        when(request.send()).thenReturn(clientInfo, broken);

        handler.initialize();

        assertReached(ThingStatus.OFFLINE, ThingStatusDetail.COMMUNICATION_ERROR);
        assertFalse(reached(ThingStatus.OFFLINE, ThingStatusDetail.CONFIGURATION_ERROR));
    }

    @Test
    public void houseWithoutIdKeepsTheStateOfAMissingHome() throws Exception {
        XSenseHomeHandler homeHandler = mock(XSenseHomeHandler.class);
        when(homeHandler.getHouseId()).thenReturn("h1");
        when(homeHandler.getThing()).thenReturn(mock(Bridge.class));
        Thing home = mock(Thing.class);
        when(home.getHandler()).thenReturn(homeHandler);
        // A user label, because the default label would be extended and the spy replaced by a new thing
        Bridge account = spy(BridgeBuilder.create(XSenseBindingConstants.THING_TYPE_ACCOUNT, "test")
                .withLabel("My Alarm System").withConfiguration(bridge.getConfiguration()).build());
        doReturn(List.of(home)).when(account).getThings();
        XSenseAccountHandler accountHandler = new XSenseAccountHandler(account, httpClient, () -> bindingConfig,
                mock(TranslationProvider.class), mock(LocaleProvider.class));
        accountHandler.setCallback(callback);
        CountDownLatch incompletePolled = new CountDownLatch(1);
        accountHandler.setCloudDataListener(scanRequested -> {
            if (incompletePolled.getCount() > 0) {
                verify(homeHandler, never()).updateFromInventory(any(), any(), any());
                incompletePolled.countDown();
            }
        });
        ContentResponse incomplete = response(apiResponse("[{\"houseId\":\" \"}]"));
        ContentResponse empty = response(apiResponse("[]"));
        when(request.send()).thenReturn(clientInfo, challenge, tokens, incomplete, empty);

        try {
            accountHandler.initialize();

            assertTrue(incompletePolled.await(TIMEOUT_MS, TimeUnit.MILLISECONDS));
            verify(homeHandler, timeout(TIMEOUT_MS).atLeastOnce()).updateFromInventory(isNull(), any(), any());
        } finally {
            accountHandler.dispose();
        }
    }

    @Test
    public void pollingContinuesAfterAnUnexpectedInventory() throws Exception {
        ContentResponse unexpected = response(apiResponse("[null]"));
        ContentResponse valid = response(apiResponse("[]"));
        when(request.send()).thenReturn(clientInfo, challenge, tokens, unexpected, valid);

        handler.initialize();

        assertReached(ThingStatus.OFFLINE, ThingStatusDetail.COMMUNICATION_ERROR);
        assertReached(ThingStatus.ONLINE, ThingStatusDetail.NONE);
    }

    private void initializeWithStation(ContentResponse... shadowResponses) throws Exception {
        initializeWithStation(
                "[{\"deviceSn\":\"sn1\",\"deviceId\":\"id1\"},{\"deviceSn\":\"sn2\",\"deviceId\":\"id2\"}]",
                shadowResponses);
    }

    private void initializeWithStation(String devices, ContentResponse... shadowResponses) throws Exception {
        bindingConfig.refreshInterval = 3600;
        ContentResponse clientInfo = response(CLIENT_INFO_OK);
        ContentResponse challenge = response(CHALLENGE_OK);
        ContentResponse tokens = response(authenticationResult("token", "refresh", "3600"));
        ContentResponse houses = response(apiResponse("[{\"houseId\":\"h1\",\"mqttRegion\":\"eu-central-1\"}]"));
        ContentResponse stations = response(
                apiResponse("{\"stations\":[{\"stationSn\":\"st1\",\"category\":\"SBS50\",\"onLine\":1,\"devices\":"
                        + devices + "}]}"));
        when(request.send()).thenReturn(clientInfo, challenge, tokens, houses, stations).thenReturn(shadowResponses[0],
                Arrays.copyOfRange(shadowResponses, 1, shadowResponses.length));

        handler.initialize();
    }

    private List<Device> devices() {
        List<Station> stations = Objects.requireNonNull(handler.getInventory().stationsByHouseId().get("h1")).stations;
        return Objects.requireNonNull(Objects.requireNonNull(stations).get(0).devices);
    }

    @Test
    public void liveStatesAreAddedToTheInventory() throws Exception {
        initializeWithStation(response(AWS_CREDENTIALS_OK), response("""
                {"state":{"reported":{"devs":{"sn1":{"online":"1","status":{"alarmStatus":"1"}}}}}}
                """));

        assertReached(ThingStatus.ONLINE, ThingStatusDetail.NONE);
        verify(httpClient).newRequest("https://eu-central-1.x-sense-iot.com/things/SBS50st1/shadow?name=2nd_mainpage");
        assertEquals(new XSenseDeviceState(true, true, null, null, null, null, null, null, null, null),
                devices().get(0).state);
        assertNull(devices().get(1).state);
    }

    @Test
    public void thermoHygrometersAreAskedToReportBeforeTheStatesAreRead() throws Exception {
        initializeWithStation(
                "[{\"deviceSn\":\"th1\",\"deviceType\":\"STH51\"},{\"deviceSn\":\"sn1\",\"deviceType\":\"XS01-M\"}]",
                response(AWS_CREDENTIALS_OK), response("{}"), response("""
                        {"state":{"reported":{"devs":{"th1":{"b":"21.5","c":"48"}}}}}
                        """));

        assertReached(ThingStatus.ONLINE, ThingStatusDetail.NONE);
        InOrder order = inOrder(httpClient);
        order.verify(httpClient)
                .newRequest("https://eu-central-1.x-sense-iot.com/things/SBS50st1/shadow?name=2nd_apptempdata");
        order.verify(httpClient)
                .newRequest("https://eu-central-1.x-sense-iot.com/things/SBS50st1/shadow?name=2nd_mainpage");
        XSenseDeviceState state = devices().get(0).state;
        assertNotNull(state);
        assertEquals(21.5, state.temperature());
    }

    @Test
    public void muteAllMutesEveryDeviceOfTheHomeThatCanBeMuted() throws Exception {
        initializeWithStation(
                "[{\"deviceSn\":\"sn1\",\"deviceType\":\"XS01-M\"},{\"deviceSn\":\"sn2\",\"deviceType\":\"SWS0A\"},"
                        + "{\"deviceSn\":\"sn3\",\"deviceType\":\"XC01-M\"}]",
                response(AWS_CREDENTIALS_OK), response("{}"));
        assertReached(ThingStatus.ONLINE, ThingStatusDetail.NONE);

        handler.muteAll("h1");

        verify(httpClient, times(2))
                .newRequest("https://eu-central-1.x-sense-iot.com/things/SBS50st1/shadow?name=2nd_appmute");
    }

    @Test
    public void unreadableLiveStatesKeepTheAccountOnline() throws Exception {
        initializeWithStation(response(AWS_CREDENTIALS_OK), response("no json"));

        assertReached(ThingStatus.ONLINE, ThingStatusDetail.NONE);
        assertNull(devices().get(0).state);
        assertFalse(reached(ThingStatus.OFFLINE, ThingStatusDetail.COMMUNICATION_ERROR));
    }

    @Test
    public void expiredSessionWhileReadingLiveStatesTriggersReconnect() throws Exception {
        initializeWithStation(response("{\"reCode\":500,\"errCode\":\"10000020\",\"reMsg\":\"x\"}"));

        assertReached(ThingStatus.OFFLINE, ThingStatusDetail.COMMUNICATION_ERROR);
        assertFalse(reached(ThingStatus.ONLINE, ThingStatusDetail.NONE));
    }

    @Test
    public void defaultLabelIsExtendedButAUserLabelIsKept() {
        assertEquals("X-Sense Account (test)", labelAfterInitialize("X-Sense Account"));
        assertEquals("My Alarm System", labelAfterInitialize("My Alarm System"));
    }

    private @Nullable String labelAfterInitialize(String label) {
        Bridge labeled = BridgeBuilder.create(XSenseBindingConstants.THING_TYPE_ACCOUNT, "test").withLabel(label)
                .withConfiguration(bridge.getConfiguration()).build();
        XSenseAccountHandler labeledHandler = createHandler(labeled, mock(ScheduledExecutorService.class));
        labeledHandler.setCallback(callback);
        labeledHandler.initialize();
        return labeledHandler.getThing().getLabel();
    }

    @Test
    public void reconnectDelayGrowsWhileTheInventoryIsRejected() throws Exception {
        ContentResponse rejected = response(SESSION_REJECTED);
        ContentResponse valid = response(apiResponse("[]"));
        when(request.send()).thenReturn(clientInfo, challenge, tokens, rejected, //
                clientInfo, challenge, tokens, rejected, //
                clientInfo, challenge, tokens, valid, rejected);
        doReturn(job).when(scheduler).schedule(any(Runnable.class), anyLong(), any());
        XSenseAccountHandler scheduledHandler = scheduledHandler();

        scheduledHandler.initialize();
        Runnable connect = executedTask(1);

        connect.run();
        Runnable poll = pollTask();
        poll.run();
        verify(scheduler).schedule(any(Runnable.class), eq(30L), any());
        // The rejected session must not be used again before the reconnect
        poll.run();
        verify(request, times(4)).send();

        connect.run();
        poll.run();
        verify(scheduler).schedule(any(Runnable.class), eq(60L), any());

        connect.run();
        poll.run();
        assertTrue(reached(ThingStatus.ONLINE, ThingStatusDetail.NONE));
        poll.run();
        verify(scheduler, times(2)).schedule(any(Runnable.class), eq(30L), any());
        // The jobs cancel themselves here and must not interrupt their own thread
        verify(job, never()).cancel(true);
    }

    @Test
    public void scanIsAnsweredOnlyByARefreshStartedAfterwards() throws Exception {
        ContentResponse valid = response(apiResponse("[]"));
        XSenseAccountHandler scheduledHandler = scheduledHandler();
        List<Boolean> scans = new ArrayList<>();
        scheduledHandler.setCloudDataListener(scans::add);
        when(request.send()).thenReturn(clientInfo, challenge, tokens).thenAnswer(invocation -> {
            scheduledHandler.requestScan();
            return valid;
        }).thenReturn(valid);
        scheduledHandler.initialize();
        executedTask(1).run();
        Runnable poll = pollTask();

        poll.run();
        assertEquals(List.of(false), scans);

        executedTask(2).run();
        poll.run();
        assertEquals(List.of(false, true, false), scans);
    }

    @Test
    public void scanIsDroppedWhenItsRefreshFails() throws Exception {
        ContentResponse unexpected = response(apiResponse("[null]"));
        ContentResponse valid = response(apiResponse("[]"));
        when(request.send()).thenReturn(clientInfo, challenge, tokens, unexpected, valid);
        XSenseAccountHandler scheduledHandler = scheduledHandler();
        List<Boolean> scans = new ArrayList<>();
        scheduledHandler.setCloudDataListener(scans::add);
        scheduledHandler.initialize();
        Runnable connect = executedTask(1);

        // Not logged in yet
        scheduledHandler.requestScan();
        Runnable refresh = executedTask(2);
        refresh.run();
        connect.run();

        scheduledHandler.requestScan();
        refresh.run();
        assertEquals(List.of(), scans);

        refresh.run();
        assertEquals(List.of(false), scans);
    }

    @Test
    public void inventoryOfThePreviousConfigurationIsIgnored() throws Exception {
        ContentResponse valid = response(apiResponse("[]"));
        XSenseAccountHandler scheduledHandler = scheduledHandler();
        List<Boolean> scans = new ArrayList<>();
        scheduledHandler.setCloudDataListener(scans::add);
        when(request.send()).thenReturn(clientInfo, challenge, tokens).thenAnswer(invocation -> {
            scheduledHandler.dispose();
            scheduledHandler.initialize();
            return valid;
        });
        scheduledHandler.initialize();
        executedTask(1).run();
        Runnable poll = pollTask();

        poll.run();

        assertEquals(List.of(), scans);
        assertFalse(reached(ThingStatus.ONLINE, ThingStatusDetail.NONE));
    }

    @Test
    public void configurationUpdateDoesNotWaitForACloudRequest() throws Exception {
        CountDownLatch requestStarted = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        when(request.send()).thenAnswer(invocation -> {
            requestStarted.countDown();
            release.await(2 * TIMEOUT_MS, TimeUnit.MILLISECONDS);
            return clientInfo;
        });
        XSenseAccountHandler scheduledHandler = scheduledHandler();
        scheduledHandler.initialize();
        Runnable connect = executedTask(1);
        Thread worker = new Thread(connect);
        worker.setDaemon(true);
        worker.start();

        try {
            assertTrue(requestStarted.await(TIMEOUT_MS, TimeUnit.MILLISECONDS));
            assertTimeoutPreemptively(Duration.ofMillis(TIMEOUT_MS),
                    () -> scheduledHandler.handleConfigurationUpdate(Map.of("password", "changed")));
            assertEquals("changed", scheduledHandler.getThing().getConfiguration().get("password"));
        } finally {
            release.countDown();
            worker.join(TIMEOUT_MS);
        }
    }

    @Test
    public void changedDefaultIntervalIsAppliedToActivePolling() throws Exception {
        when(request.send()).thenReturn(clientInfo, challenge, tokens);
        XSenseAccountHandler scheduledHandler = scheduledHandler();
        bindingConfig.refreshInterval = 300;

        scheduledHandler.initialize();
        Runnable connect = executedTask(1);
        scheduledHandler.defaultRefreshIntervalChanged();
        Runnable restart = executedTask(2);

        restart.run();
        verify(scheduler, never()).scheduleWithFixedDelay(any(), anyLong(), anyLong(), any());

        connect.run();
        verify(scheduler).scheduleWithFixedDelay(any(), anyLong(), eq(300L), any());

        bindingConfig.refreshInterval = 60;
        restart.run();
        verify(scheduler).scheduleWithFixedDelay(any(), anyLong(), eq(60L), any());
    }

    @Test
    public void changedDefaultIntervalKeepsTheIntervalOfTheAccount() {
        Bridge configured = BridgeBuilder.create(XSenseBindingConstants.THING_TYPE_ACCOUNT, "test").withConfiguration(
                new Configuration(Map.of("email", "user@example.com", "password", "pw", "refreshInterval", 120)))
                .build();
        XSenseAccountHandler scheduledHandler = createHandler(configured, scheduler);
        scheduledHandler.setCallback(callback);
        scheduledHandler.initialize();

        scheduledHandler.defaultRefreshIntervalChanged();

        verify(scheduler).execute(any());
    }

    private final XSenseSensorHandler sensor = mock(XSenseSensorHandler.class);
    private final List<XSenseLocalMqttClient> localClients = new ArrayList<>();
    private final List<XSenseMqttConfiguration> brokers = new ArrayList<>();
    private final List<Runnable> localListeners = new ArrayList<>();
    private final List<Boolean> reportRequests = new ArrayList<>();

    /** Creates the account with one smoke detector, whose things exist before the first cloud request. */
    private XSenseAccountHandler accountWithDetector(String id, String stationSn, XSenseSensorHandler sensor) {
        when(sensor.getLocalKind()).thenReturn(Kind.SMOKE);
        when(sensor.getDeviceSn()).thenReturn("D1");
        Bridge stationThing = bridgeOf(sensor);
        XSenseStationHandler station = mock(XSenseStationHandler.class);
        when(station.getStationSn()).thenReturn(stationSn);
        when(station.getThing()).thenReturn(stationThing);
        Bridge homeThing = bridgeOf(station);
        XSenseHomeHandler home = mock(XSenseHomeHandler.class);
        when(home.getHouseId()).thenReturn("h1");
        when(home.getThing()).thenReturn(homeThing);
        Bridge account = spy(BridgeBuilder.create(XSenseBindingConstants.THING_TYPE_ACCOUNT, id)
                .withLabel("My Alarm System").withConfiguration(bridge.getConfiguration()).build());
        List<Thing> homes = bridgeOf(home).getThings();
        doReturn(homes).when(account).getThings();
        doAnswer(invocation -> {
            Thing thing = invocation.getArgument(0);
            thing.setStatusInfo(invocation.getArgument(1));
            return null;
        }).when(callback).statusUpdated(any(), any());
        XSenseAccountHandler accountHandler = createHandler(account, scheduler);
        accountHandler.setCallback(callback);
        return accountHandler;
    }

    private final List<XSenseLiveConnection> liveConnections = new ArrayList<>();
    private final List<XSenseLiveConnection.Listener> liveListeners = new ArrayList<>();
    private final List<Runnable> liveSubscribedListeners = new ArrayList<>();
    private static final String SHADOW_TOPIC = "$aws/things/SBS50st1/shadow/name/2nd_mainpage/update";

    /** Logs in and polls once an account whose home has an AWS IoT endpoint and one base station. */
    private XSenseAccountHandler accountWithLiveUpdates(boolean liveUpdates) throws Exception {
        XSenseAccountHandler accountHandler = accountWithDetector("live", "st1", sensor);
        accountHandler.getThing().getConfiguration().put("liveUpdates", liveUpdates);
        ContentResponse houses = response(apiResponse(
                "[{\"houseId\":\"h1\",\"mqttRegion\":\"eu-central-1\",\"mqttServer\":\"a1-ats.iot.eu-central-1.amazonaws.com\"}]"));
        ContentResponse stations = response(apiResponse("""
                {"stations":[{"stationSn":"st1","category":"SBS50","onLine":1,"devices":[{"deviceSn":"sn1"}]}]}
                """));
        ContentResponse shadow = response("""
                {"state":{"reported":{"devs":{"sn1":{"online":"1","batInfo":"3","status":{"alarmStatus":"1"}}}}}}
                """);
        ContentResponse credentials = response(AWS_CREDENTIALS_OK);
        when(request.send()).thenReturn(clientInfo, challenge, tokens, houses, stations, credentials, shadow);
        accountHandler.initialize();
        executedTask(1).run();
        pollTask().run();
        return accountHandler;
    }

    private static Station station(XSenseAccountHandler accountHandler) {
        List<Station> stations = Objects
                .requireNonNull(accountHandler.getInventory().stationsByHouseId().get("h1")).stations;
        return Objects.requireNonNull(stations).get(0);
    }

    private static @Nullable XSenseDeviceState state(XSenseAccountHandler accountHandler) {
        return Objects.requireNonNull(station(accountHandler).devices).get(0).state;
    }

    /** Receives a message through the live connection and runs the task that applies it. */
    private void receiveLive(String topic, String payload) {
        clearInvocations(scheduler);
        liveListeners.get(0).messageReceived(topic, payload);
        executedTask(1).run();
    }

    private static String alarmUpdate(int alarmStatus) {
        return "{\"state\":{\"reported\":{\"devs\":{\"sn1\":{\"status\":{\"alarmStatus\":\"" + alarmStatus + "\"}}}}}}";
    }

    private static XSenseHomeHandler home(XSenseAccountHandler accountHandler) {
        return (XSenseHomeHandler) Objects.requireNonNull(accountHandler.getThing().getThings().get(0).getHandler());
    }

    @Test
    public void liveConnectionSubscribesTheHomeAndItsStations() throws Exception {
        XSenseAccountHandler accountHandler = accountWithLiveUpdates(true);

        assertEquals(1, liveConnections.size());
        XSenseLiveConnection connection = liveConnections.get(0);
        verify(connection).setTopics(Set.of("@xsense/events/+/h1", "$aws/things/h1/shadow/name/+/update",
                "$aws/things/SBS50st1/shadow/name/+/update", "$aws/events/presence/+/SBS50st1"));
        verify(connection).start();

        accountHandler.dispose();
        verify(connection).close();
    }

    @Test
    public void subscribedLiveConnectionRequestsASingleRefresh() throws Exception {
        XSenseAccountHandler accountHandler = accountWithLiveUpdates(true);
        ContentResponse houses = response(apiResponse(
                "[{\"houseId\":\"h1\",\"mqttRegion\":\"eu-central-1\",\"mqttServer\":\"a1-ats.iot.eu-central-1.amazonaws.com\"}]"));
        ContentResponse stations = response(apiResponse("""
                {"stations":[{"stationSn":"st1","category":"SBS50","onLine":1,"devices":[{"deviceSn":"sn1"}]}]}
                """));
        ContentResponse shadow = response("""
                {"state":{"reported":{"devs":{"sn1":{"online":"1","status":{"alarmStatus":"0"}}}}}}
                """);
        doReturn(houses, stations, shadow).when(request).send();
        clearInvocations(scheduler);

        liveSubscribedListeners.get(0).run();
        liveSubscribedListeners.get(0).run();
        executedTask(1).run();

        assertEquals(false, Objects.requireNonNull(state(accountHandler)).alarm());
        assertEquals(1, liveConnections.size());
        verify(scheduler).execute(any());
    }

    @Test
    public void liveShadowUpdatesChangeOnlyTheReportedValues() throws Exception {
        XSenseAccountHandler accountHandler = accountWithLiveUpdates(true);
        assertEquals(new XSenseDeviceState(true, true, 3, null, null, null, null, null, null, null),
                state(accountHandler));

        receiveLive(SHADOW_TOPIC, """
                {"state":{"reported":{"devs":{"sn1":{"status":{"alarmStatus":"0"}}}}}}
                """);

        assertEquals(new XSenseDeviceState(true, false, 3, null, null, null, null, null, null, null),
                state(accountHandler));
    }

    @Test
    public void liveUpdateWithoutAlarmKeepsTheTimeOfTheAlarmValue() throws Exception {
        XSenseAccountHandler accountHandler = accountWithLiveUpdates(true);
        long stateTime = Objects.requireNonNull(station(accountHandler).devices).get(0).stateTime;

        receiveLive(SHADOW_TOPIC, """
                {"state":{"reported":{"devs":{"sn1":{"batInfo":"2"}}}}}
                """);

        assertEquals(new XSenseDeviceState(true, true, 2, null, null, null, null, null, null, null),
                state(accountHandler));
        assertEquals(stateTime, Objects.requireNonNull(station(accountHandler).devices).get(0).stateTime);
    }

    @Test
    public void liveSelfTestReportIsPassedOnWithoutChangingTheDeviceState() throws Exception {
        XSenseAccountHandler accountHandler = accountWithLiveUpdates(true);
        XSenseHomeHandler home = home(accountHandler);
        XSenseDeviceState state = state(accountHandler);

        receiveLive("$aws/things/SBS50st1/shadow/name/2nd_selftestup/update", """
                {"state":{"reported":{"sn1":{"deviceSN":"sn1","selfTest":"0","alarmStatus":"0"}}}}
                """);

        verify(home).publishSelfTestResult("sn1", true);
        assertEquals(state, state(accountHandler));
    }

    @Test
    public void unknownLiveMessagesAreIgnored() throws Exception {
        XSenseAccountHandler accountHandler = accountWithLiveUpdates(true);

        receiveLive(SHADOW_TOPIC + "/accepted", """
                {"state":{"reported":{"devs":{"sn1":{"status":{"alarmStatus":"0"}}}}}}
                """);
        receiveLive(SHADOW_TOPIC, "no json");
        XSenseDeviceState state = state(accountHandler);
        assertNotNull(state);
        assertEquals(true, state.alarm());
    }

    @Test
    public void livePresenceSetsTheStationOnlineState() throws Exception {
        XSenseAccountHandler accountHandler = accountWithLiveUpdates(true);

        receiveLive("$aws/events/presence/disconnected/SBS50st1", "{}");
        assertEquals(0, station(accountHandler).onLine);
        assertNull(state(accountHandler), "the state may be outdated when the station is back");

        receiveLive("$aws/events/presence/connected/SBS50st1", "{}");
        assertEquals(1, station(accountHandler).onLine);
        assertNull(state(accountHandler));
        // The task applying the message and the refresh that reads the states again
        verify(scheduler, times(2)).execute(any());
    }

    @Test
    public void liveMessagesAreAppliedInOrderByASingleTask() throws Exception {
        XSenseAccountHandler accountHandler = accountWithLiveUpdates(true);
        clearInvocations(scheduler);

        liveListeners.get(0).messageReceived(SHADOW_TOPIC, alarmUpdate(0));
        long received = System.nanoTime();
        liveListeners.get(0).messageReceived(SHADOW_TOPIC, alarmUpdate(1));
        liveListeners.get(0).messageReceived(SHADOW_TOPIC, alarmUpdate(0));
        long lastReceived = System.nanoTime();
        executedTask(1).run();

        assertEquals(false, Objects.requireNonNull(state(accountHandler)).alarm());
        long stateTime = Objects.requireNonNull(station(accountHandler).devices).get(0).stateTime;
        assertTrue(stateTime - received >= 0 && lastReceived - stateTime >= 0, "the time of receipt counts");

        liveListeners.get(0).messageReceived(SHADOW_TOPIC, alarmUpdate(1));
        executedTask(2).run();
        assertEquals(true, Objects.requireNonNull(state(accountHandler)).alarm());
    }

    @Test
    public void liveMessagesRequestARefreshWhileTheAccountIsOffline() throws Exception {
        XSenseAccountHandler accountHandler = accountWithLiveUpdates(true);
        XSenseHomeHandler home = home(accountHandler);
        ContentResponse invalid = response("{}");
        doReturn(invalid).when(request).send();
        pollTask().run();
        assertEquals(ThingStatus.OFFLINE, accountHandler.getThing().getStatus());
        clearInvocations(home);

        receiveLive(SHADOW_TOPIC, alarmUpdate(0));

        verify(home, never()).updateFromInventory(any(), any(), any());
        verify(scheduler, times(2)).execute(any());
    }

    @Test
    public void disposeDropsPendingLiveMessages() throws Exception {
        XSenseAccountHandler accountHandler = accountWithLiveUpdates(true);
        clearInvocations(scheduler);
        liveListeners.get(0).messageReceived(SHADOW_TOPIC, alarmUpdate(0));

        accountHandler.dispose();
        executedTask(1).run();

        assertEquals(true, Objects.requireNonNull(state(accountHandler)).alarm());
    }

    @Test
    public void liveEventsTriggerTheHomeChannel() throws Exception {
        XSenseAccountHandler accountHandler = accountWithLiveUpdates(true);
        XSenseHomeHandler home = home(accountHandler);

        receiveLive("@xsense/events/alarm/h1", "{\"type\":\"alarm\"}");

        verify(home).triggerEvent("{\"type\":\"alarm\"}");
    }

    @Test
    public void noLiveConnectionWhenDisabled() throws Exception {
        accountWithLiveUpdates(false);

        assertEquals(List.of(), liveConnections);
    }

    private static XSenseMqttConfiguration broker(String host) {
        return new XSenseMqttConfiguration(host, 0, "", "", false);
    }

    @Test
    public void localStatesReachTheSensorsWithoutAffectingTheAccount() throws Exception {
        bindingConfig.mqtt = broker("broker");
        XSenseAccountHandler accountHandler = accountWithDetector("test", "SN1", sensor);
        Thing account = accountHandler.getThing();
        ContentResponse houses = response(apiResponse("[{\"houseId\":\"h1\"}]"));
        ContentResponse stations = response(apiResponse("{\"stations\":[]}"));
        when(request.send()).thenReturn(clientInfo, challenge, tokens, houses, stations)
                .thenThrow(new TimeoutException());

        accountHandler.initialize();
        XSenseLocalMqttClient client = localClients.get(0);
        verify(client).start();
        // Before the first cloud request
        verify(client).setDetectors(Set.of(new Detector("SN1", "D1", Kind.SMOKE)));
        XSenseLocalState alarm = new XSenseLocalState(true, true, 0);
        when(client.getState(new Detector("SN1", "D1", Kind.SMOKE))).thenReturn(alarm);
        Runnable stateChanged = localListeners.get(0);
        stateChanged.run();
        verify(sensor).updateLocalState(alarm);

        executedTask(1).run();
        Runnable poll = pollTask();
        poll.run();
        assertEquals(ThingStatus.ONLINE, account.getStatus());
        assertEquals("@text/online.mqtt-disconnected", account.getStatusInfo().getDescription());

        when(client.isConnected()).thenReturn(true);
        stateChanged.run();
        stateChanged.run();
        executedTask(2).run();
        assertEquals(ThingStatus.ONLINE, account.getStatus());
        assertNull(account.getStatusInfo().getDescription());

        when(client.isConnected()).thenReturn(false);
        stateChanged.run();
        executedTask(3).run();
        assertEquals("@text/online.mqtt-disconnected", account.getStatusInfo().getDescription());

        poll.run();
        assertEquals(ThingStatus.OFFLINE, account.getStatus());
        clearInvocations(sensor);
        stateChanged.run();
        verify(sensor).updateLocalState(alarm);
        assertEquals(ThingStatus.OFFLINE, account.getStatus());

        clearInvocations(sensor);
        accountHandler.dispose();
        verify(client).close();
        verify(sensor).updateLocalState(XSenseLocalState.XSENSE_LOCAL_STATE_UNKNOWN);
        clearInvocations(sensor);
        stateChanged.run();
        verify(sensor, never()).updateLocalState(any());
    }

    @Test
    public void accountsUseTheSameBrokerWithTheirOwnClientAndDetectors() {
        bindingConfig.mqtt = broker("broker");
        XSenseAccountHandler first = accountWithDetector("a1", "SN1", sensor);
        XSenseAccountHandler second = accountWithDetector("a2", "SN2", mock(XSenseSensorHandler.class));

        first.initialize();
        second.initialize();
        assertEquals(List.of(broker("broker"), broker("broker")), brokers);
        assertEquals(List.of(false, false), reportRequests, "reports are not requested by default");
        verify(localClients.get(0)).setDetectors(Set.of(new Detector("SN1", "D1", Kind.SMOKE)));
        verify(localClients.get(1)).setDetectors(Set.of(new Detector("SN2", "D1", Kind.SMOKE)));

        first.dispose();
        verify(localClients.get(0)).close();
        verify(localClients.get(1), never()).close();
    }

    @Test
    public void reportRequestCanBeSwitchedOn() {
        bindingConfig.mqtt = broker("broker");
        XSenseAccountHandler accountHandler = accountWithDetector("test", "SN1", sensor);
        accountHandler.getThing().getConfiguration().put("requestLocalReports", true);

        accountHandler.initialize();
        assertEquals(List.of(true), reportRequests);
    }

    @Test
    public void noBrokerMeansNoConnection() {
        XSenseAccountHandler accountHandler = accountWithDetector("test", "SN1", sensor);

        accountHandler.initialize();
        accountHandler.updateLocalDetectors();

        assertEquals(List.of(), localClients);
        verify(sensor, never())
                .updateLocalState(argThat(state -> !XSenseLocalState.XSENSE_LOCAL_STATE_UNKNOWN.equals(state)));
    }

    @Test
    public void changedBrokerReplacesTheConnectionOfAnActiveAccount() {
        XSenseAccountHandler accountHandler = accountWithDetector("test", "SN1", sensor);
        bindingConfig.mqtt = broker("first");
        accountHandler.localMqttConfigurationChanged();
        Runnable restart = executedTask(1);
        restart.run();
        assertEquals(List.of(), localClients, "not initialized yet");

        accountHandler.initialize();
        bindingConfig.mqtt = broker("second");
        restart.run();
        assertEquals(List.of(broker("first"), broker("second")), brokers);
        InOrder order = inOrder(localClients.get(0), localClients.get(1));
        order.verify(localClients.get(0)).close();
        order.verify(localClients.get(1)).start();
        order.verify(localClients.get(1)).setDetectors(Set.of(new Detector("SN1", "D1", Kind.SMOKE)));

        bindingConfig.mqtt = XSenseMqttConfiguration.XSENSE_MQTT_CONFIG_DISABLED;
        clearInvocations(sensor);
        restart.run();
        verify(localClients.get(1)).close();
        verify(sensor).updateLocalState(XSenseLocalState.XSENSE_LOCAL_STATE_UNKNOWN);

        bindingConfig.mqtt = broker("third");
        accountHandler.dispose();
        restart.run();
        assertEquals(2, localClients.size());
    }

    private static Bridge bridgeOf(ThingHandler child) {
        Thing thing = mock(Thing.class);
        when(thing.getHandler()).thenReturn(child);
        Bridge parent = mock(Bridge.class);
        when(parent.getThings()).thenReturn(List.of(thing));
        return parent;
    }

    private XSenseAccountHandler scheduledHandler() {
        XSenseAccountHandler scheduledHandler = createHandler(bridge, scheduler);
        scheduledHandler.setCallback(callback);
        return scheduledHandler;
    }

    /** Returns the latest of the given number of tasks handed to the scheduler. */
    private Runnable executedTask(int count) {
        ArgumentCaptor<Runnable> task = ArgumentCaptor.forClass(Runnable.class);
        verify(scheduler, times(count)).execute(task.capture());
        return task.getValue();
    }

    private Runnable pollTask() {
        ArgumentCaptor<Runnable> poll = ArgumentCaptor.forClass(Runnable.class);
        verify(scheduler).scheduleWithFixedDelay(poll.capture(), anyLong(), anyLong(), any());
        return poll.getValue();
    }

    private XSenseAccountHandler createHandler(Bridge bridge, ScheduledExecutorService scheduler) {
        try (MockedStatic<ThreadPoolManager> pools = mockStatic(ThreadPoolManager.class)) {
            pools.when(() -> ThreadPoolManager.getScheduledPool(anyString())).thenReturn(scheduler);
            return new XSenseAccountHandler(bridge, httpClient, () -> bindingConfig, mock(TranslationProvider.class),
                    mock(LocaleProvider.class)) {
                @Override
                XSenseLocalMqttClient createLocalClient(XSenseMqttConfiguration mqttConfig, boolean requestReports,
                        Runnable listener) {
                    XSenseLocalMqttClient client = mock(XSenseLocalMqttClient.class);
                    when(client.getState(any())).thenReturn(XSenseLocalState.XSENSE_LOCAL_STATE_UNKNOWN);
                    brokers.add(mqttConfig);
                    reportRequests.add(requestReports);
                    localListeners.add(listener);
                    localClients.add(client);
                    return client;
                }

                @Override
                XSenseLiveConnection createLiveConnection(String host, HeaderSupplier headers,
                        XSenseLiveConnection.Listener listener, Runnable subscribedListener) {
                    XSenseLiveConnection connection = mock(XSenseLiveConnection.class);
                    when(connection.getHost()).thenReturn(host);
                    liveConnections.add(connection);
                    liveListeners.add(listener);
                    liveSubscribedListeners.add(subscribedListener);
                    return connection;
                }
            };
        }
    }
}
