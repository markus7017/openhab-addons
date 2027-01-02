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
package org.openhab.binding.xsense.internal.mqtt;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.Stream;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.InOrder;
import org.openhab.binding.xsense.internal.config.XSenseMqttConfiguration;
import org.openhab.binding.xsense.internal.mqtt.XSenseLocalMqttClient.Detector;
import org.openhab.binding.xsense.internal.mqtt.XSenseLocalMqttClient.Kind;
import org.openhab.core.io.transport.mqtt.MqttBrokerConnection;
import org.openhab.core.io.transport.mqtt.MqttConnectionState;

/**
 * Tests the {@link XSenseLocalMqttClient} with the topics and payloads an SBS50 publishes, without a broker.
 *
 * @author Markus Michels - Initial contribution
 */
@NonNullByDefault
public class XSenseLocalMqttClientTest {

    private static final String STATION = "0A1B2C3D";
    private static final String DETECTOR = "00000003";
    private static final String NODE = "homeassistant/binary_sensor/SBS500A1B2C3D_00000003/SBS500A1B2C3D_00000003_";
    private static final String ONLINE_TOPIC = NODE + "online/state";
    private static final String ALARM_TOPIC = NODE + "smokealarm/state";
    private static final String FAULT_TOPIC = NODE + "smokefault/state";
    private static final String AVAILABILITY_TOPIC = "xsense/sbs50/SBS500A1B2C3D/availability";
    private static final String CO_DETECTOR = "00000007";
    private static final String CO_NODE = "SBS500A1B2C3D_00000007";
    private static final String CO_ONLINE_TOPIC = "homeassistant/binary_sensor/" + CO_NODE + "/" + CO_NODE
            + "_online/state";
    private static final String CO_ALARM_TOPIC = "homeassistant/binary_sensor/" + CO_NODE + "/" + CO_NODE
            + "_coalarm/state";
    private static final String CO_FAULT_TOPIC = "homeassistant/binary_sensor/" + CO_NODE + "/" + CO_NODE
            + "_cofault/state";
    private static final String CO_PPM_TOPIC = "homeassistant/sensor/" + CO_NODE + "/" + CO_NODE + "_co_ppm/state";

    private static final XSenseLocalState ALARM = new XSenseLocalState(true, true, 0);
    private static final XSenseLocalState NO_ALARM = new XSenseLocalState(true, false, 0);

    private final MqttBrokerConnection connection = mock(MqttBrokerConnection.class);
    private final ScheduledExecutorService scheduler = mock(ScheduledExecutorService.class);
    private final ScheduledFuture<?> expiryJob = mock(ScheduledFuture.class);
    private final Runnable listener = mock(Runnable.class);
    private final AtomicLong time = new AtomicLong();
    private @Nullable XSenseLocalMqttClient createdClient;

    @BeforeEach
    public void setUp() {
        doReturn(expiryJob).when(scheduler).scheduleWithFixedDelay(any(), anyLong(), anyLong(), any());
        createdClient = new XSenseLocalMqttClient(connection, false, scheduler, listener, time::get);
    }

    private XSenseLocalMqttClient client() {
        XSenseLocalMqttClient client = createdClient;
        assertNotNull(client);
        return client;
    }

    private void connectWithDetector() {
        client().start();
        client().setDetectors(detectors(STATION, DETECTOR));
        connectionState(MqttConnectionState.CONNECTED);
    }

    private void connectionState(MqttConnectionState state) {
        when(connection.connectionState()).thenReturn(state);
        client().connectionStateChanged(state, null);
    }

    private void receive(String topic, String payload) {
        client().processMessage(topic, payload.getBytes(StandardCharsets.UTF_8));
    }

    private void receiveStatus(String topic, String status) {
        receive(topic, "{\n\t\"status\":\t\"" + status + "\"\n}");
    }

    /** Receives the retained reports and their repetition by the base station. */
    private void receiveAll(String online, String alarm) {
        receiveOnce(online, alarm);
        time.addAndGet(TimeUnit.SECONDS.toNanos(XSenseLocalMqttClient.XSENSE_MQTT_RETAINED_DELIVERY_SEC));
        receiveOnce(online, alarm);
    }

    private void receiveOnce(String online, String alarm) {
        receive(AVAILABILITY_TOPIC, "online");
        receiveStatus(ONLINE_TOPIC, online);
        receiveStatus(ALARM_TOPIC, alarm);
    }

    private XSenseLocalState state() {
        // Without the time, which has its own test
        XSenseLocalState state = client().getState(new Detector(STATION, DETECTOR, Kind.SMOKE));
        return new XSenseLocalState(state.online(), state.alarm(), 0);
    }

    private static List<Detector> detectors(String stationSn, String... deviceSns) {
        return Stream.of(deviceSns).map(deviceSn -> new Detector(stationSn, deviceSn, Kind.SMOKE)).toList();
    }

    @Test
    public void timeOfTheAlarmReportIsUpdatedByRepeatedReports() {
        connectWithDetector();
        receiveAll("Online", "Cleared");
        long repeated = time.addAndGet(5);
        receiveStatus(ALARM_TOPIC, "Cleared");
        time.addAndGet(2);
        receiveStatus(ONLINE_TOPIC, "Online");

        assertEquals(new XSenseLocalState(true, false, repeated),
                client().getState(new Detector(STATION, DETECTOR, Kind.SMOKE)));
    }

    @Test
    public void alarmIsRaisedAndCleared() {
        connectWithDetector();
        assertEquals(XSenseLocalState.XSENSE_LOCAL_STATE_UNKNOWN, state());

        receiveAll("Online", "Cleared");
        assertEquals(NO_ALARM, state());

        clearInvocations(listener);
        receiveStatus(ALARM_TOPIC, "Detected");
        assertEquals(ALARM, state());
        verify(listener).run();

        receiveStatus(ALARM_TOPIC, "Cleared");
        assertEquals(NO_ALARM, state());
    }

    @Test
    public void noAlarmRequiresAConnectedDetector() {
        connectWithDetector();
        receiveStatus(ALARM_TOPIC, "Detected");
        receiveStatus(ALARM_TOPIC, "Cleared");
        assertEquals(XSenseLocalState.XSENSE_LOCAL_STATE_UNKNOWN, state());

        receiveStatus(ONLINE_TOPIC, "Offline");
        receiveStatus(ONLINE_TOPIC, "Online");
        assertEquals(XSenseLocalState.XSENSE_LOCAL_STATE_UNKNOWN, state());

        receive(AVAILABILITY_TOPIC, "online");
        assertEquals(NO_ALARM, state());

        receiveStatus(ONLINE_TOPIC, "Offline");
        assertEquals(new XSenseLocalState(false, null, 0), state());
    }

    @Test
    public void alarmIsKeptWhenTheDetectorIsLost() {
        connectWithDetector();
        receiveAll("Offline", "Detected");

        assertEquals(new XSenseLocalState(false, true, 0), state());
    }

    @Test
    public void stateIsUnknownWhileTheStationIsOffline() {
        connectWithDetector();
        receiveAll("Online", "Detected");

        receive(AVAILABILITY_TOPIC, "offline");
        assertEquals(XSenseLocalState.XSENSE_LOCAL_STATE_UNKNOWN, state());

        receive(AVAILABILITY_TOPIC, "online");
        assertEquals(new XSenseLocalState(null, true, 0), state());
    }

    @Test
    public void retainedReportsOnlyRaiseTheAlarm() {
        connectWithDetector();
        receiveOnce("Online", "Cleared");
        assertEquals(XSenseLocalState.XSENSE_LOCAL_STATE_UNKNOWN, state());
        // Overlapping subscriptions of the transport deliver a retained message twice
        receiveOnce("Online", "Cleared");
        assertEquals(XSenseLocalState.XSENSE_LOCAL_STATE_UNKNOWN, state());

        receiveAll("Online", "Cleared");
        assertEquals(NO_ALARM, state());

        connectionState(MqttConnectionState.DISCONNECTED);
        connectionState(MqttConnectionState.CONNECTED);
        receiveOnce("Online", "Detected");
        assertEquals(new XSenseLocalState(null, true, 0), state());
        receiveStatus(ONLINE_TOPIC, "Offline");
        receiveOnce("Online", "Cleared");
        assertEquals(NO_ALARM, state(), "a changed report is a live one");
    }

    @Test
    public void allClearFromBeforeAnOutageOfTheStationIsNotUsed() {
        client().setDetectors(Stream
                .concat(detectors(STATION, DETECTOR).stream(), detectors("0A1B2C3E", DETECTOR).stream()).toList());
        connectionState(MqttConnectionState.CONNECTED);
        receiveAll("Online", "Cleared");
        receive("xsense/sbs50/SBS500A1B2C3E/availability", "offline");
        assertEquals(NO_ALARM, state(), "other station");

        receive(AVAILABILITY_TOPIC, "offline");
        receive(AVAILABILITY_TOPIC, "online");
        assertEquals(XSenseLocalState.XSENSE_LOCAL_STATE_UNKNOWN, state());

        receiveAll("Online", "Cleared");
        assertEquals(NO_ALARM, state());
    }

    @Test
    public void alarmIsReportedWhenTheBrokerRejectsAnotherSubscription() {
        client().start();
        client().setDetectors(detectors(STATION, DETECTOR));
        // The transport doesn't call the observer then
        when(connection.connectionState()).thenReturn(MqttConnectionState.CONNECTED);

        receiveStatus(ALARM_TOPIC, "Detected");
        assertTrue(client().isConnected());
        assertEquals(new XSenseLocalState(null, true, 0), state());
    }

    @ParameterizedTest
    @ValueSource(strings = { "", "Cleared", "null", "[]", "{", "{\"status\":null}", "{\"status\":{}}",
            "{\"status\":\"cleared?\"}", "{\"state\":\"Cleared\"}" })
    public void unusablePayloadMakesTheAlarmUnknown(String payload) {
        connectWithDetector();
        receiveAll("Online", "Cleared");

        receive(ALARM_TOPIC, payload);
        assertEquals(new XSenseLocalState(true, null, 0), state());
    }

    @Test
    public void oversizedPayloadIsNotParsed() {
        connectWithDetector();
        receiveAll("Online", "Cleared");

        receive(ALARM_TOPIC,
                "{\"status\":\"Cleared\"}" + " ".repeat(XSenseLocalMqttClient.XSENSE_MQTT_MAX_PAYLOAD_BYTES));
        assertEquals(new XSenseLocalState(true, null, 0), state());
    }

    @Test
    public void reportsExpire() {
        connectWithDetector();
        receiveAll("Online", "Cleared");

        time.addAndGet(TimeUnit.MINUTES.toNanos(XSenseLocalMqttClient.XSENSE_MQTT_REPORT_VALIDITY_MIN) - 1);
        assertEquals(NO_ALARM, state());
        time.incrementAndGet();
        assertEquals(XSenseLocalState.XSENSE_LOCAL_STATE_UNKNOWN, state());

        receiveAll("Online", "Detected");
        assertEquals(ALARM, state());
    }

    @Test
    public void stateIsUnknownUntilTheBrokerSendsItAgain() {
        connectWithDetector();
        receiveAll("Online", "Cleared");

        connectionState(MqttConnectionState.DISCONNECTED);
        assertFalse(client().isConnected());
        assertEquals(XSenseLocalState.XSENSE_LOCAL_STATE_UNKNOWN, state());

        connectionState(MqttConnectionState.CONNECTED);
        assertEquals(XSenseLocalState.XSENSE_LOCAL_STATE_UNKNOWN, state());
        receiveAll("Online", "Detected");
        assertTrue(client().isConnected());
        assertEquals(ALARM, state());
    }

    @Test
    public void subscriptionsFollowTheDetectors() {
        client().setDetectors(detectors(STATION, DETECTOR));
        client().setDetectors(detectors(STATION, DETECTOR));
        verify(connection).subscribe(AVAILABILITY_TOPIC, client());
        verify(connection).subscribe(ONLINE_TOPIC, client());
        verify(connection).subscribe(ALARM_TOPIC, client());
        verify(connection).subscribe(FAULT_TOPIC, client());
        verifyNoMoreInteractions(connection);

        client().setDetectors(detectors(STATION, "00000004"));
        verify(connection).unsubscribe(ONLINE_TOPIC, client());
        verify(connection).unsubscribe(ALARM_TOPIC, client());
        verify(connection).unsubscribe(FAULT_TOPIC, client());
        verify(connection, never()).unsubscribe(AVAILABILITY_TOPIC, client());

        connectionState(MqttConnectionState.CONNECTED);
        receiveAll("Online", "Detected");
        assertEquals(XSenseLocalState.XSENSE_LOCAL_STATE_UNKNOWN, state());
    }

    @Test
    public void unusableSerialNumbersAreNotSubscribed() {
        client().setDetectors(detectors(STATION, "#", "a/b", "+", ""));
        client().setDetectors(detectors("0A/#", DETECTOR));

        verifyNoInteractions(connection);
    }

    @Test
    public void nothingIsReportedAfterClose() {
        connectWithDetector();
        receiveAll("Online", "Detected");
        clearInvocations(listener, connection);

        client().close();
        InOrder order = inOrder(connection);
        order.verify(connection).removeConnectionObserver(client());
        order.verify(connection).stop();
        verify(expiryJob).cancel(false);

        receiveStatus(ALARM_TOPIC, "Cleared");
        client().setDetectors(detectors(STATION, "00000004"));
        verifyNoInteractions(listener);
        verify(connection, never()).subscribe(any(), any());
        assertFalse(client().isConnected());
        assertEquals(XSenseLocalState.XSENSE_LOCAL_STATE_UNKNOWN, state());
    }

    @ParameterizedTest
    @EnumSource(names = { "CONNECTED", "DISCONNECTED" })
    public void closeDuringAConnectionAttemptStopsTheConnectionAfterIt(MqttConnectionState result) {
        client().start();
        client().setDetectors(detectors(STATION, DETECTOR));
        connectionState(MqttConnectionState.CONNECTING);
        clearInvocations(listener);

        client().close();
        verify(connection, never()).stop();
        // Otherwise the transport doesn't report the connection if the broker rejects a subscription
        verify(connection).unsubscribe(ALARM_TOPIC, client());

        connectionState(result);
        InOrder order = inOrder(connection);
        order.verify(connection).removeConnectionObserver(client());
        order.verify(connection).stop();
        verifyNoInteractions(listener);
    }

    @Test
    public void closeStopsTheConnectionWhenTheAttemptEndsMeanwhile() {
        client().start();
        client().setDetectors(detectors(STATION, DETECTOR));
        connectionState(MqttConnectionState.CONNECTING);
        // The transport ended the attempt with the topics still registered, and a rejected subscription prevents the
        // call
        doAnswer(invocation -> {
            when(connection.connectionState()).thenReturn(MqttConnectionState.CONNECTED);
            return null;
        }).when(connection).unsubscribe(any(), any());

        client().close();
        verify(connection).stop();

        client().connectionStateChanged(MqttConnectionState.CONNECTED, null);
        verify(connection, times(1)).stop();
    }

    private void connectWithCoDetector() {
        client().start();
        client().setDetectors(List.of(new Detector(STATION, CO_DETECTOR, Kind.CO)));
        connectionState(MqttConnectionState.CONNECTED);
    }

    /** Receives the reports of the CO detector, retained ones and optionally their repetition by the base station. */
    private void receiveCo(String online, String alarm, String ppm, boolean repeated) {
        for (int i = 0; i < (repeated ? 2 : 1); i++) {
            if (i > 0) {
                time.addAndGet(TimeUnit.SECONDS.toNanos(XSenseLocalMqttClient.XSENSE_MQTT_RETAINED_DELIVERY_SEC));
            }
            receive(AVAILABILITY_TOPIC, "online");
            receiveStatus(CO_ONLINE_TOPIC, online);
            receiveStatus(CO_ALARM_TOPIC, alarm);
            receive(CO_PPM_TOPIC, ppm);
        }
    }

    private XSenseLocalState coState() {
        XSenseLocalState state = client().getState(new Detector(STATION, CO_DETECTOR, Kind.CO));
        return new XSenseLocalState(state.online(), state.alarm(), 0, state.coPpm());
    }

    @Test
    public void coAlarmAndLevelAreReported() {
        connectWithCoDetector();
        assertEquals(XSenseLocalState.XSENSE_LOCAL_STATE_UNKNOWN, coState());

        receiveCo("Online", "Cleared", "0", true);
        assertEquals(new XSenseLocalState(true, false, 0, 0.0), coState());

        receiveStatus(CO_ALARM_TOPIC, "Detected");
        receive(CO_PPM_TOPIC, "85");
        assertEquals(new XSenseLocalState(true, true, 0, 85.0), coState());

        receive(CO_PPM_TOPIC, "12.5\n");
        assertEquals(new XSenseLocalState(true, true, 0, 12.5), coState());
    }

    @Test
    public void retainedCoLevelIsNotUsed() {
        connectWithCoDetector();
        receiveCo("Online", "Detected", "120", false);

        assertEquals(new XSenseLocalState(null, true, 0, null), coState());
    }

    @Test
    public void coLevelRequiresAConnectedDetector() {
        connectWithCoDetector();
        receiveCo("Online", "Cleared", "3", true);

        receiveStatus(CO_ONLINE_TOPIC, "Offline");
        assertEquals(new XSenseLocalState(false, null, 0, null), coState());
    }

    @Test
    public void coLevelIsUnknownAfterAnOutageOfTheStation() {
        connectWithCoDetector();
        receiveCo("Online", "Cleared", "3", true);

        receive(AVAILABILITY_TOPIC, "offline");
        receive(AVAILABILITY_TOPIC, "online");
        assertEquals(XSenseLocalState.XSENSE_LOCAL_STATE_UNKNOWN, coState());
    }

    @ParameterizedTest
    @ValueSource(strings = { "", "ppm", "-1", "NaN", "Infinity", "{\"value\":3}", "unavailable" })
    public void unusableCoLevelIsUnknown(String payload) {
        connectWithCoDetector();
        receiveCo("Online", "Cleared", "3", true);

        receive(CO_PPM_TOPIC, payload);
        assertEquals(new XSenseLocalState(true, false, 0, null), coState());
    }

    @Test
    public void coDetectorSubscribesToItsOwnTopics() {
        client().setDetectors(List.of(new Detector(STATION, CO_DETECTOR, Kind.CO)));

        verify(connection).subscribe(AVAILABILITY_TOPIC, client());
        verify(connection).subscribe(CO_ONLINE_TOPIC, client());
        verify(connection).subscribe(CO_ALARM_TOPIC, client());
        verify(connection).subscribe(CO_FAULT_TOPIC, client());
        verify(connection).subscribe(CO_PPM_TOPIC, client());
        verifyNoMoreInteractions(connection);
    }

    @Test
    public void smokeDetectorHasNoCoLevel() {
        connectWithDetector();
        receiveAll("Online", "Cleared");

        assertNull(client().getState(new Detector(STATION, DETECTOR, Kind.SMOKE)).coPpm());
    }

    private final CompletableFuture<Boolean> request = new CompletableFuture<>();
    private final CompletableFuture<Boolean> nextRequest = new CompletableFuture<>();

    private void requestReports() {
        when(connection.publish(anyString(), any(), anyInt(), anyBoolean())).thenReturn(request, nextRequest);
        createdClient = new XSenseLocalMqttClient(connection, true, scheduler, listener, time::get);
    }

    private void confirmRequest(CompletableFuture<Boolean> confirmation) {
        confirmation.complete(true);
        time.addAndGet(TimeUnit.SECONDS.toNanos(XSenseLocalMqttClient.XSENSE_MQTT_REQUEST_GRACE_SEC));
    }

    private void verifyReportRequests(int count) {
        verify(connection, times(count)).publish(XSenseLocalMqttClient.XSENSE_MQTT_REPORT_REQUEST_TOPIC,
                XSenseLocalMqttClient.XSENSE_MQTT_REPORT_REQUEST_PAYLOAD.getBytes(StandardCharsets.UTF_8), 1, false);
    }

    @Test
    public void reportsAreRequestedAfterEveryConnect() {
        requestReports();
        connectWithDetector();
        verifyReportRequests(1);

        connectionState(MqttConnectionState.DISCONNECTED);
        connectionState(MqttConnectionState.CONNECTING);
        verifyReportRequests(1);
        connectionState(MqttConnectionState.CONNECTED);
        verifyReportRequests(2);
    }

    @Test
    public void reportsAreNotRequestedIfSwitchedOff() {
        connectWithDetector();

        verify(connection, never()).publish(any(), any(), anyInt(), anyBoolean());
    }

    @Test
    public void repeatedReportsAfterTheRequestAreLive() {
        requestReports();
        connectWithDetector();
        receiveOnce("Online", "Cleared");
        assertEquals(XSenseLocalState.XSENSE_LOCAL_STATE_UNKNOWN, state(), "retained");

        confirmRequest(request);
        receiveOnce("Online", "Cleared");
        assertEquals(NO_ALARM, state());
    }

    @Test
    public void firstReportsAfterTheRequestAreLive() {
        requestReports();
        connectWithDetector();
        confirmRequest(request);

        receiveOnce("Online", "Cleared");
        assertEquals(NO_ALARM, state());
    }

    @Test
    public void retainedReportsDeliveredAfterTheConfirmationAreNotLive() {
        requestReports();
        connectWithDetector();
        // The confirmation overtakes the retained reports that are still queued in the transport
        request.complete(true);
        receiveOnce("Online", "Cleared");
        assertEquals(XSenseLocalState.XSENSE_LOCAL_STATE_UNKNOWN, state(), "retained");
        time.addAndGet(TimeUnit.SECONDS.toNanos(XSenseLocalMqttClient.XSENSE_MQTT_REQUEST_GRACE_SEC) - 1);
        receiveOnce("Online", "Cleared");
        assertEquals(XSenseLocalState.XSENSE_LOCAL_STATE_UNKNOWN, state(), "within the grace period");

        time.addAndGet(1);
        receiveOnce("Online", "Cleared");
        assertEquals(NO_ALARM, state());
    }

    @Test
    public void requestIsNotTrustedAfterAnOutageOfTheStation() {
        requestReports();
        connectWithDetector();
        confirmRequest(request);
        receiveOnce("Online", "Cleared");
        assertEquals(NO_ALARM, state());

        receive(AVAILABILITY_TOPIC, "offline");
        receiveOnce("Online", "Cleared");
        assertEquals(XSenseLocalState.XSENSE_LOCAL_STATE_UNKNOWN, state());

        time.addAndGet(TimeUnit.SECONDS.toNanos(XSenseLocalMqttClient.XSENSE_MQTT_RETAINED_DELIVERY_SEC));
        receiveOnce("Online", "Cleared");
        assertEquals(NO_ALARM, state(), "repeated by the base station");
    }

    @Test
    public void retainedReportsOfDetectorsAddedAfterConnectingAreNotLive() {
        requestReports();
        connectWithDetector();
        client().setDetectors(detectors(STATION, DETECTOR, "00000004"));
        client().setDetectors(detectors(STATION, "00000004"));
        client().setDetectors(detectors(STATION, DETECTOR, "00000004"));
        confirmRequest(request);

        receiveOnce("Online", "Cleared");
        assertEquals(XSenseLocalState.XSENSE_LOCAL_STATE_UNKNOWN, state());
    }

    @Test
    public void requestOfAnEarlierConnectionIsIgnored() {
        requestReports();
        connectWithDetector();
        connectionState(MqttConnectionState.DISCONNECTED);
        connectionState(MqttConnectionState.CONNECTED);

        confirmRequest(request);
        receiveOnce("Online", "Cleared");
        receiveOnce("Online", "Cleared");
        assertEquals(XSenseLocalState.XSENSE_LOCAL_STATE_UNKNOWN, state());

        confirmRequest(nextRequest);
        receiveOnce("Online", "Cleared");
        assertEquals(NO_ALARM, state());
    }

    @Test
    public void failedRequestKeepsTheRulesForRetainedReports() {
        requestReports();
        connectWithDetector();
        request.completeExceptionally(new IllegalStateException("not connected"));

        receiveOnce("Online", "Cleared");
        receiveOnce("Online", "Cleared");
        assertEquals(XSenseLocalState.XSENSE_LOCAL_STATE_UNKNOWN, state());
    }

    private @Nullable Boolean fault() {
        return client().getState(new Detector(STATION, DETECTOR, Kind.SMOKE)).fault();
    }

    @Test
    public void smokeFaultIsReportedAndCleared() {
        connectWithDetector();
        receiveAll("Online", "Cleared");
        assertNull(fault());

        receiveStatus(FAULT_TOPIC, "Fault");
        assertEquals(true, fault());
        receiveStatus(FAULT_TOPIC, "Normal");
        assertEquals(false, fault());
    }

    @Test
    public void retainedFaultIsUsedButRetainedNormalIsNot() {
        connectWithDetector();
        receiveOnce("Online", "Cleared");
        receiveStatus(FAULT_TOPIC, "Normal");
        assertNull(fault());

        connectionState(MqttConnectionState.DISCONNECTED);
        connectionState(MqttConnectionState.CONNECTED);
        receiveOnce("Online", "Cleared");
        receiveStatus(FAULT_TOPIC, "Fault");
        assertEquals(true, fault());
    }

    @Test
    public void normalRequiresAConnectedDetectorAndStation() {
        connectWithDetector();
        receiveAll("Online", "Cleared");
        receiveStatus(FAULT_TOPIC, "Fault");
        receiveStatus(FAULT_TOPIC, "Normal");

        receiveStatus(ONLINE_TOPIC, "Offline");
        assertNull(fault());
        receiveStatus(FAULT_TOPIC, "Fault");
        assertEquals(true, fault(), "a fault is kept");

        receive(AVAILABILITY_TOPIC, "offline");
        assertNull(fault());
    }

    @ParameterizedTest
    @ValueSource(strings = { "", "Normal", "{\"status\":\"Detected\"}", "{\"status\":\"fault\"}", "{\"status\":1}" })
    public void unusableFaultPayloadIsUnknown(String payload) {
        connectWithDetector();
        receiveAll("Online", "Cleared");
        receiveStatus(FAULT_TOPIC, "Fault");

        receive(FAULT_TOPIC, payload);
        assertNull(fault());
    }

    @Test
    public void faultExpires() {
        connectWithDetector();
        receiveAll("Online", "Cleared");
        receiveStatus(FAULT_TOPIC, "Fault");

        time.addAndGet(TimeUnit.MINUTES.toNanos(XSenseLocalMqttClient.XSENSE_MQTT_REPORT_VALIDITY_MIN));
        assertNull(fault());
    }

    @Test
    public void coFaultIsReported() {
        connectWithCoDetector();
        receiveCo("Online", "Cleared", "0", true);
        receiveStatus(CO_FAULT_TOPIC, "Fault");
        receiveStatus(FAULT_TOPIC, "Normal");

        XSenseLocalState state = client().getState(new Detector(STATION, CO_DETECTOR, Kind.CO));
        assertEquals(new XSenseLocalState(true, false, 0, 0.0, true),
                new XSenseLocalState(state.online(), state.alarm(), 0, state.coPpm(), state.fault()));
    }

    @Test
    public void connectionUsesTheBrokerConfiguration() {
        MqttBrokerConnection plain = XSenseLocalMqttClient
                .createConnection(new XSenseMqttConfiguration("broker", 0, "", "", false), scheduler);
        assertEquals("broker", plain.getHost());
        assertEquals(1883, plain.getPort());
        assertNull(plain.getUser());

        MqttBrokerConnection secure = XSenseLocalMqttClient
                .createConnection(new XSenseMqttConfiguration("broker", 0, "openhab", "secret", true), scheduler);
        assertTrue(secure.isSecure());
        assertEquals(8883, secure.getPort());
        assertTrue(secure.isHostnameValidated());
        assertEquals(0, secure.getTrustManagers().length, "certificates are not verified");
        assertEquals("openhab", secure.getUser());
        assertEquals("secret", secure.getPassword());

        assertEquals(8884, XSenseLocalMqttClient
                .createConnection(new XSenseMqttConfiguration("broker", 8884, "", "", true), scheduler).getPort());
    }

    @Test
    public void connectionsToTheSameBrokerUseDifferentClientIds() {
        XSenseMqttConfiguration config = new XSenseMqttConfiguration("broker", 0, "", "", false);

        assertNotEquals(XSenseLocalMqttClient.createConnection(config, scheduler).getClientId(),
                XSenseLocalMqttClient.createConnection(config, scheduler).getClientId());
    }
}
