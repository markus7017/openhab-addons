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

import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.openhab.binding.xsense.internal.api.XSenseApiClient;
import org.openhab.binding.xsense.internal.api.XSenseApiException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.hivemq.client.mqtt.MqttClient;
import com.hivemq.client.mqtt.MqttClientState;
import com.hivemq.client.mqtt.MqttClientTransportConfig;
import com.hivemq.client.mqtt.MqttGlobalPublishFilter;
import com.hivemq.client.mqtt.MqttWebSocketConfig;
import com.hivemq.client.mqtt.datatypes.MqttQos;
import com.hivemq.client.mqtt.lifecycle.MqttClientConnectedContext;
import com.hivemq.client.mqtt.lifecycle.MqttClientDisconnectedContext;
import com.hivemq.client.mqtt.mqtt3.Mqtt3AsyncClient;
import com.hivemq.client.mqtt.mqtt3.message.auth.Mqtt3SimpleAuth;
import com.hivemq.client.mqtt.mqtt3.message.publish.Mqtt3Publish;
import com.hivemq.client.mqtt.mqtt3.message.subscribe.suback.Mqtt3SubAck;

/**
 * The {@link XSenseLiveConnection} receives the shadow updates, presence changes and events of one home from the AWS
 * IoT endpoint of the X-Sense cloud, through MQTT over a WebSocket.
 *
 * The WebSocket handshake is signed with HTTP headers. The presigned URL of the X-Sense app can't be used, because the
 * MQTT client encodes the percent signs of the query string again, which the cloud rejects with HTTP 403.
 *
 * The core MQTT transport can't be used, because it doesn't support additional headers. The signature is only valid for
 * a few minutes and creating it may need a cloud request, so after a disconnect a new client with a fresh signature is
 * started from the scheduler instead of reconnecting the old one.
 *
 * @author Markus Michels - Initial contribution
 */
@NonNullByDefault
public class XSenseLiveConnection {

    /**
     * Supplies the HTTP headers of a freshly signed WebSocket handshake.
     */
    @FunctionalInterface
    public interface HeaderSupplier {
        Map<String, String> get() throws XSenseApiException;
    }

    /**
     * Receives the messages, called on a thread of the MQTT client.
     */
    @FunctionalInterface
    public interface Listener {
        void messageReceived(String topic, String payload);
    }

    // The user name the X-Sense app connects with, the password stays empty
    private static final String XSENSE_LIVE_USER_NAME = "?SDK=iOS&Version=2.26.5";
    private static final int XSENSE_LIVE_PORT = 443;
    private static final int XSENSE_LIVE_KEEP_ALIVE_SEC = 60;
    private static final int XSENSE_LIVE_MAX_PAYLOAD_BYTES = 64 * 1024;
    private static final long XSENSE_LIVE_RECONNECT_DELAY_MIN_SEC = 5;
    private static final long XSENSE_LIVE_RECONNECT_DELAY_MAX_SEC = 300;
    // AWS IoT accepts a connection and closes it again when a subscription isn't permitted, so only a connection that
    // lasted this long counts as successful
    private static final long XSENSE_LIVE_STABLE_CONNECTION_SEC = 60;

    private final Logger logger = LoggerFactory.getLogger(XSenseLiveConnection.class);
    private final String host;
    private final HeaderSupplier headers;
    private final Listener listener;
    private final Runnable subscribedListener;
    private final ScheduledExecutorService scheduler;
    private final Object lock = new Object();

    // Guarded by lock
    private @Nullable Mqtt3AsyncClient client;
    // Guarded by lock
    private Set<String> topics = Set.of();
    // Guarded by lock, set while the handshake is signed
    private boolean starting;
    // Guarded by lock, null while not connected
    private @Nullable Long connectedSince;
    // Guarded by lock, failed connections since the last stable one
    private int failures;
    // Guarded by lock
    private @Nullable ScheduledFuture<?> restartJob;
    private volatile boolean closed;

    /**
     * @param subscribedListener called after every connect, once the cloud has accepted the subscriptions of all
     *            topics: changes before that were not received. Called on a thread of the MQTT client.
     */
    public XSenseLiveConnection(String host, HeaderSupplier headers, Listener listener, Runnable subscribedListener,
            ScheduledExecutorService scheduler) {
        this.host = host;
        this.headers = headers;
        this.listener = listener;
        this.subscribedListener = subscribedListener;
        this.scheduler = scheduler;
    }

    public String getHost() {
        return host;
    }

    /**
     * Connects unless a client exists or a new attempt is scheduled already. If the handshake can't be signed, the
     * attempt is repeated later. The caller may have to wait for a cloud request, {@link #close()} doesn't.
     */
    public void start() {
        synchronized (lock) {
            if (closed || starting || client != null || restartJob != null) {
                return;
            }
            starting = true;
        }
        MqttClientTransportConfig transport = null;
        try {
            transport = transportConfig();
        } catch (XSenseApiException e) {
            logger.debug("Live updates from {}: cannot sign the connection: {}", host, e.getMessage());
        } finally {
            connect(transport);
        }
    }

    private void connect(@Nullable MqttClientTransportConfig transport) {
        synchronized (lock) {
            starting = false;
            if (closed) {
                return;
            }
            if (transport == null) {
                scheduleRestart();
                return;
            }
            Mqtt3AsyncClient newClient = createClient(transport);
            newClient.publishes(MqttGlobalPublishFilter.SUBSCRIBED, this::publishReceived);
            client = newClient;
            newClient.connectWith().cleanSession(true).keepAlive(XSENSE_LIVE_KEEP_ALIVE_SEC).send();
        }
    }

    Mqtt3AsyncClient createClient(MqttClientTransportConfig transport) {
        Mqtt3SimpleAuth auth = Mqtt3SimpleAuth.builder().username(XSENSE_LIVE_USER_NAME).build();
        return MqttClient.builder().useMqttVersion3().identifier(UUID.randomUUID().toString())
                .transportConfig(transport).simpleAuth(auth).addConnectedListener(this::connected)
                .addDisconnectedListener(this::disconnected).buildAsync();
    }

    MqttClientTransportConfig transportConfig() throws XSenseApiException {
        MqttWebSocketConfig webSocket = MqttWebSocketConfig.builder()
                .serverPath(XSenseApiClient.XSENSE_API_LIVE_PATH.substring(1)).httpHeaders(headers.get()).build();
        return MqttClientTransportConfig.builder().serverHost(host).serverPort(XSENSE_LIVE_PORT).sslWithDefaultConfig()
                .webSocketConfig(webSocket).build();
    }

    void connected(MqttClientConnectedContext context) {
        Mqtt3AsyncClient current;
        CompletableFuture<?>[] subscriptions;
        synchronized (lock) {
            connectedSince = System.nanoTime();
            current = client;
            if (current == null || closed) {
                return;
            }
            logger.debug("Live updates from {}: connected, subscribing {} topic(s)", host, topics.size());
            subscriptions = topics.stream().map(topic -> subscribe(current, topic))
                    .toArray(CompletableFuture<?>[]::new);
        }
        // Not run if a subscription is refused, so a connection that is closed for that reason has no effect
        CompletableFuture.allOf(subscriptions).thenRun(() -> subscribed(current));
    }

    private void subscribed(Mqtt3AsyncClient subscribedClient) {
        synchronized (lock) {
            if (closed || !subscribedClient.equals(client)) {
                return;
            }
        }
        subscribedListener.run();
    }

    /**
     * Called on a thread of the MQTT client, also when a connection attempt fails. The client is not reconnected.
     */
    void disconnected(MqttClientDisconnectedContext context) {
        synchronized (lock) {
            if (closed) {
                return;
            }
            logger.debug("Live updates from {}: disconnected: {}", host, context.getCause().getMessage());
            client = null;
            Long since = connectedSince;
            connectedSince = null;
            if (since != null
                    && System.nanoTime() - since >= TimeUnit.SECONDS.toNanos(XSENSE_LIVE_STABLE_CONNECTION_SEC)) {
                failures = 0;
            }
            scheduleRestart();
        }
    }

    // Called with lock held
    private void scheduleRestart() {
        long delay = Math.min(XSENSE_LIVE_RECONNECT_DELAY_MAX_SEC,
                XSENSE_LIVE_RECONNECT_DELAY_MIN_SEC << Math.min(failures, 6));
        failures++;
        restartJob = scheduler.schedule(() -> {
            synchronized (lock) {
                restartJob = null;
            }
            start();
        }, delay, TimeUnit.SECONDS);
    }

    /**
     * Sets the topics to receive. They are subscribed again after every connect.
     */
    public void setTopics(Set<String> newTopics) {
        synchronized (lock) {
            Set<String> added = new HashSet<>(newTopics);
            added.removeAll(topics);
            Set<String> removed = new HashSet<>(topics);
            removed.removeAll(newTopics);
            topics = Set.copyOf(newTopics);
            Mqtt3AsyncClient current = client;
            if (current != null && current.getState() == MqttClientState.CONNECTED) {
                removed.forEach(topic -> current.unsubscribeWith().topicFilter(topic).send());
                added.forEach(topic -> subscribe(current, topic));
            }
        }
    }

    private CompletableFuture<Mqtt3SubAck> subscribe(Mqtt3AsyncClient current, String topic) {
        return current.subscribeWith().topicFilter(topic).qos(MqttQos.AT_LEAST_ONCE).send()
                .whenComplete((ack, error) -> {
                    if (error != null) {
                        logger.debug("Live updates from {}: subscribing {} failed: {}", host, topic,
                                error.getMessage());
                    }
                });
    }

    private void publishReceived(Mqtt3Publish publish) {
        if (closed) {
            return;
        }
        byte[] payload = publish.getPayloadAsBytes();
        if (payload.length > XSENSE_LIVE_MAX_PAYLOAD_BYTES) {
            logger.debug("Live updates from {}: ignoring a message of {} bytes", host, payload.length);
            return;
        }
        listener.messageReceived(publish.getTopic().toString(), new String(payload, StandardCharsets.UTF_8));
    }

    /**
     * Disconnects. No message is passed on afterwards.
     */
    public void close() {
        synchronized (lock) {
            closed = true;
            ScheduledFuture<?> job = restartJob;
            restartJob = null;
            if (job != null) {
                job.cancel(false);
            }
            Mqtt3AsyncClient current = client;
            client = null;
            if (current != null) {
                current.disconnect();
            }
        }
    }
}
