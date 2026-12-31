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
package org.openhab.binding.xsense.internal.live;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import java.io.IOException;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.openhab.binding.xsense.internal.api.XSenseApiException;

import com.hivemq.client.mqtt.MqttWebSocketConfig;
import com.hivemq.client.mqtt.lifecycle.MqttClientConnectedContext;
import com.hivemq.client.mqtt.lifecycle.MqttClientDisconnectedContext;

/**
 * Tests the restart of the {@link XSenseLiveConnection} without a broker.
 *
 * @author Markus Michels - Initial contribution
 */
@NonNullByDefault
public class XSenseLiveConnectionTest {

    private final ScheduledExecutorService scheduler = mock(ScheduledExecutorService.class);
    private final ScheduledFuture<?> job = mock(ScheduledFuture.class);
    private final AtomicInteger signingAttempts = new AtomicInteger();
    private final XSenseLiveConnection connection = new XSenseLiveConnection("a1-ats.iot.eu-central-1.amazonaws.com",
            () -> {
                signingAttempts.incrementAndGet();
                throw new XSenseApiException("no credentials");
            }, (topic, payload) -> fail("no message expected"), scheduler);

    private Runnable scheduledRestart(long delaySec) {
        ArgumentCaptor<Runnable> restart = ArgumentCaptor.forClass(Runnable.class);
        verify(scheduler).schedule(restart.capture(), eq(delaySec), eq(TimeUnit.SECONDS));
        return restart.getValue();
    }

    @Test
    public void failedSigningIsRetriedWithIncreasingDelay() {
        doReturn(job).when(scheduler).schedule(any(Runnable.class), anyLong(), any());

        connection.start();
        connection.start();
        assertEquals(1, signingAttempts.get(), "a restart is already scheduled");

        scheduledRestart(5).run();
        assertEquals(2, signingAttempts.get());
        scheduledRestart(10);
    }

    @Test
    public void handshakeIsSignedWithHeadersInsteadOfTheQueryString() throws Exception {
        Map<String, String> headers = Map.of("Authorization", "signature");
        XSenseLiveConnection signed = new XSenseLiveConnection("host", () -> headers,
                (topic, payload) -> fail("no message expected"), scheduler);

        MqttWebSocketConfig webSocket = signed.transportConfig().getWebSocketConfig().orElseThrow();
        assertEquals("mqtt", webSocket.getServerPath());
        assertEquals("", webSocket.getQueryString());
        assertEquals(headers, webSocket.getHttpHeaders());
    }

    @Test
    public void closeCancelsTheScheduledRestart() {
        doReturn(job).when(scheduler).schedule(any(Runnable.class), anyLong(), any());
        connection.start();

        connection.close();
        verify(job).cancel(false);

        scheduledRestart(5).run();
        assertEquals(1, signingAttempts.get());
    }

    @Test
    public void delayGrowsWhenConnectionsAreClosedSoonAfterConnecting() {
        doReturn(job).when(scheduler).schedule(any(Runnable.class), anyLong(), any());
        MqttClientDisconnectedContext context = mock(MqttClientDisconnectedContext.class);
        when(context.getCause()).thenReturn(new IOException("closed by the server"));

        for (long delay : new long[] { 5, 10, 20 }) {
            connection.connected(mock(MqttClientConnectedContext.class));
            connection.disconnected(context);
            scheduledRestart(delay);
        }
    }

    @Test
    public void closeDoesNotWaitForSigning() throws Exception {
        CountDownLatch signing = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        XSenseLiveConnection slow = new XSenseLiveConnection("host", () -> {
            signing.countDown();
            try {
                release.await(10, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            return Map.of();
        }, (topic, payload) -> fail("no message expected"), scheduler);
        Thread starter = new Thread(slow::start);
        starter.setDaemon(true);
        starter.start();
        assertTrue(signing.await(10, TimeUnit.SECONDS));

        try {
            assertTimeoutPreemptively(Duration.ofSeconds(5), slow::close);
        } finally {
            release.countDown();
        }
        starter.join(10_000);
        assertFalse(starter.isAlive());
        verifyNoInteractions(scheduler);
    }
}
