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

import java.nio.charset.StandardCharsets;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.LongSupplier;
import java.util.regex.Pattern;

import javax.net.ssl.TrustManager;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.openhab.binding.xsense.internal.XSenseBindingConstants;
import org.openhab.binding.xsense.internal.api.XSenseShadowRequests;
import org.openhab.binding.xsense.internal.config.XSenseMqttConfiguration;
import org.openhab.core.io.transport.mqtt.MqttBrokerConnection;
import org.openhab.core.io.transport.mqtt.MqttBrokerConnection.MqttVersion;
import org.openhab.core.io.transport.mqtt.MqttBrokerConnection.Protocol;
import org.openhab.core.io.transport.mqtt.MqttConnectionObserver;
import org.openhab.core.io.transport.mqtt.MqttConnectionState;
import org.openhab.core.io.transport.mqtt.MqttMessageSubscriber;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;

/**
 * The {@link XSenseLocalMqttClient} receives the states an SBS50 base station publishes for Home Assistant on the MQTT
 * broker of the user: the alarm and the fault state of smoke and CO detectors and the CO level of CO detectors. Only
 * the topics of the given detectors are subscribed, so messages of unknown devices are never received and the number
 * of kept reports is limited.
 * <p>
 * Optionally the client asks the base stations to publish all states again after every connect, with the birth message
 * of Home Assistant. Reports received a grace period after that request was confirmed are live even if they repeat a
 * retained one.
 *
 * @author Markus Michels - Initial contribution
 */
@NonNullByDefault
public class XSenseLocalMqttClient implements MqttMessageSubscriber, MqttConnectionObserver {

    // The base station repeats all states every 15 minutes
    static final long XSENSE_MQTT_REPORT_VALIDITY_MIN = 35;
    // Well below the repetition interval, but longer than a retained message delivered twice by overlapping
    // subscriptions of the transport takes
    static final long XSENSE_MQTT_RETAINED_DELIVERY_SEC = 60;
    // The transport delivers messages and completed requests on separate threads, so the confirmation of the report
    // request may overtake retained messages that are still queued
    static final long XSENSE_MQTT_REQUEST_GRACE_SEC = 3;
    static final int XSENSE_MQTT_MAX_PAYLOAD_BYTES = 2048;
    static final String XSENSE_MQTT_REPORT_REQUEST_TOPIC = "homeassistant/status";
    static final String XSENSE_MQTT_REPORT_REQUEST_PAYLOAD = "online";

    private static final int XSENSE_MQTT_CONNECT_TIMEOUT_MS = 10000;
    private static final int XSENSE_MQTT_QOS_AT_LEAST_ONCE = 1;
    private static final String XSENSE_MQTT_TOPIC_SEPARATOR = "/";
    private static final String XSENSE_MQTT_NODE_SEPARATOR = "_";
    private static final String XSENSE_MQTT_STATE_SUFFIX = "/state";
    private static final String XSENSE_MQTT_BINARY_SENSOR_PREFIX = "homeassistant/binary_sensor/";
    // Sensor states are plain values instead of JSON
    private static final String XSENSE_MQTT_SENSOR_PREFIX = "homeassistant/sensor/";
    private static final String XSENSE_MQTT_AVAILABILITY_PREFIX = "xsense/sbs50/";
    private static final String XSENSE_MQTT_AVAILABILITY_SUFFIX = "/availability";
    private static final String XSENSE_MQTT_ENTITY_ONLINE = "online";
    private static final String XSENSE_MQTT_ENTITY_SMOKE_ALARM = "smokealarm";
    private static final String XSENSE_MQTT_ENTITY_SMOKE_FAULT = "smokefault";
    private static final String XSENSE_MQTT_ENTITY_CO_ALARM = "coalarm";
    private static final String XSENSE_MQTT_ENTITY_CO_FAULT = "cofault";
    private static final String XSENSE_MQTT_ENTITY_CO_PPM = "co_ppm";
    private static final String XSENSE_MQTT_JSON_STATUS = "status";
    private static final String XSENSE_MQTT_AVAILABILITY_ONLINE = "online";
    private static final String XSENSE_MQTT_AVAILABILITY_OFFLINE = "offline";
    private static final String XSENSE_MQTT_STATUS_ONLINE = "Online";
    private static final String XSENSE_MQTT_STATUS_OFFLINE = "Offline";
    private static final String XSENSE_MQTT_STATUS_DETECTED = "Detected";
    private static final String XSENSE_MQTT_STATUS_CLEARED = "Cleared";
    private static final String XSENSE_MQTT_STATUS_FAULT = "Fault";
    private static final String XSENSE_MQTT_STATUS_NORMAL = "Normal";
    // A missing, expired or unusable report
    private static final String XSENSE_MQTT_NO_STATUS = "";
    // Excludes the topic separator and the wildcards
    private static final Pattern XSENSE_MQTT_SERIAL_NUMBER = Pattern.compile("[0-9A-Za-z]{1,32}");
    private static final Pattern XSENSE_MQTT_PPM = Pattern.compile("[0-9]+(\\.[0-9]+)?");

    /**
     * The kind of detector, which decides on the subscribed topics.
     */
    public enum Kind {
        SMOKE(XSENSE_MQTT_ENTITY_SMOKE_ALARM, XSENSE_MQTT_ENTITY_SMOKE_FAULT),
        CO(XSENSE_MQTT_ENTITY_CO_ALARM, XSENSE_MQTT_ENTITY_CO_FAULT);

        private final String alarmEntity;
        private final String faultEntity;

        Kind(String alarmEntity, String faultEntity) {
            this.alarmEntity = alarmEntity;
            this.faultEntity = faultEntity;
        }
    }

    /**
     * Identifies a detector by the serial numbers of its base station and its own.
     */
    public record Detector(String stationSn, String deviceSn, Kind kind) {
    }

    /**
     * @param live whether the base station sent the report during this connection. The transport doesn't tell retained
     *            messages from live ones, so this is only known when another report has been received before
     */
    private record Report(String status, long time, boolean live) {
    }

    private final Logger logger = LoggerFactory.getLogger(XSenseLocalMqttClient.class);
    private final MqttBrokerConnection connection;
    private final Runnable listener;
    private final LongSupplier nanoTime;
    private final ScheduledFuture<?> expiryJob;
    private final boolean requestReports;

    // The subscribed topics with their latest report, null until one is received. Guarded by itself
    private final Map<String, @Nullable Report> reports = new HashMap<>();
    // Topics whose subscription was passed to the transport. Guarded by reports
    private final Set<String> subscribedTopics = new HashSet<>();
    // Topics whose retained report the broker sent before it confirmed the report request of this connection, so
    // reports received after the grace period are live. Guarded by reports
    private final Set<String> requestedTopics = new HashSet<>();
    private boolean reportsRequested;
    // When the report request of this connection was confirmed. Guarded by reports
    private long requestTime;
    // Tells the report request of the current connection from one of an earlier connection. Guarded by reports
    private long connectionNumber;
    private volatile boolean closed;
    private final AtomicBoolean stopped = new AtomicBoolean();

    /**
     * Creates the client for the configured broker. Every client uses its own generated client id.
     *
     * @param requestReports whether to ask the base stations to publish all states again after every connect
     * @param listener called without any lock whenever a state may have changed, also because it expired
     */
    public XSenseLocalMqttClient(XSenseMqttConfiguration config, boolean requestReports,
            ScheduledExecutorService scheduler, Runnable listener) {
        this(createConnection(config, scheduler), requestReports, scheduler, listener, System::nanoTime);
    }

    XSenseLocalMqttClient(MqttBrokerConnection connection, boolean requestReports, ScheduledExecutorService scheduler,
            Runnable listener, LongSupplier nanoTime) {
        this.connection = connection;
        this.requestReports = requestReports;
        this.listener = listener;
        this.nanoTime = nanoTime;
        expiryJob = scheduler.scheduleWithFixedDelay(this::notifyListener, 1, 1, TimeUnit.MINUTES);
    }

    static MqttBrokerConnection createConnection(XSenseMqttConfiguration config, ScheduledExecutorService scheduler) {
        MqttBrokerConnection connection = new MqttBrokerConnection(Protocol.TCP, MqttVersion.V3, config.host(),
                config.port() > 0 ? config.port() : null, config.secure(), null);
        // Without own trust managers the transport accepts any certificate, an empty list selects those of the JVM
        connection.setTrustManagers(new TrustManager[0]);
        if (!config.user().isEmpty()) {
            connection.setCredentials(config.user(), config.password());
        }
        connection.setQos(XSENSE_MQTT_QOS_AT_LEAST_ONCE);
        connection.setTimeoutExecutor(scheduler, XSENSE_MQTT_CONNECT_TIMEOUT_MS);
        return connection;
    }

    /**
     * Connects to the broker. The transport repeats failed attempts and restores the subscriptions on every connect.
     */
    public void start() {
        connection.addConnectionObserver(this);
        connection.start();
    }

    /**
     * Disconnects from the broker. The listener is not called for messages that arrive later.
     */
    public void close() {
        closed = true;
        expiryJob.cancel(false);
        if (connection.connectionState() == MqttConnectionState.CONNECTING) {
            // The transport can't abort the attempt and would leave the connection open if stopped now, so
            // connectionStateChanged() stops it. Without topics a rejected subscription can't prevent that call
            Set<String> topics;
            synchronized (reports) {
                topics = Set.copyOf(reports.keySet());
            }
            topics.forEach(topic -> connection.unsubscribe(topic, this));
            // Unless the attempt ended before the topics were removed
            if (connection.connectionState() != MqttConnectionState.CONNECTING) {
                stopConnection();
            }
        } else {
            stopConnection();
        }
    }

    private void stopConnection() {
        if (stopped.compareAndSet(false, true)) {
            connection.removeConnectionObserver(this);
            connection.stop();
        }
    }

    /**
     * Asks the transport, because it doesn't report the connection to its observers if the broker rejects one of the
     * subscriptions. The alarms of the other topics must still be used then.
     */
    public boolean isConnected() {
        return !closed && connection.connectionState() == MqttConnectionState.CONNECTED;
    }

    /**
     * Subscribes to the topics of the given detectors and drops those of all others. Must not be called concurrently.
     */
    public void setDetectors(Collection<Detector> detectors) {
        Set<String> topics = new HashSet<>();
        for (Detector detector : detectors) {
            String stationSn = detector.stationSn;
            String deviceSn = detector.deviceSn;
            if (XSENSE_MQTT_SERIAL_NUMBER.matcher(stationSn).matches()
                    && XSENSE_MQTT_SERIAL_NUMBER.matcher(deviceSn).matches()) {
                topics.add(availabilityTopic(stationSn));
                topics.add(onlineTopic(stationSn, deviceSn));
                topics.add(alarmTopic(detector));
                topics.add(faultTopic(detector));
                if (detector.kind == Kind.CO) {
                    topics.add(coPpmTopic(stationSn, deviceSn));
                }
            } else {
                logger.debug("Local MQTT: serial number {} or {} is not valid", stationSn, deviceSn);
            }
        }

        Set<String> added = new HashSet<>(topics);
        Set<String> removed;
        synchronized (reports) {
            removed = new HashSet<>(reports.keySet());
            removed.removeAll(topics);
            added.removeAll(reports.keySet());
            added.forEach(topic -> reports.put(topic, null));
            reports.keySet().removeAll(removed);
            // Their retained reports may arrive after the report request
            requestedTopics.removeAll(added);
            requestedTopics.removeAll(removed);
            subscribedTopics.removeAll(removed);
        }
        if (closed) {
            return;
        }
        // Outside the lock, because the transport may deliver a retained message right away
        removed.forEach(topic -> connection.unsubscribe(topic, this));
        added.forEach(topic -> connection.subscribe(topic, this));
        synchronized (reports) {
            // Only complete subscriptions precede a later report request
            added.stream().filter(reports::containsKey).forEach(subscribedTopics::add);
        }
        if (!added.isEmpty() || !removed.isEmpty()) {
            logger.debug("Local MQTT: {} topic(s) added, {} removed", added.size(), removed.size());
        }
    }

    /**
     * Returns the current state of a detector. A reported alarm is only dropped when the broker or the base station is
     * gone or the report expired. No alarm is only returned when the detector is known to be connected and the base
     * station has reported it during this connection, because a retained report may be from before an alarm. For the
     * same reason the CO level is only returned from such a report. The fault state follows the rules of the alarm.
     */
    public XSenseLocalState getState(Detector detector) {
        String stationSn = detector.stationSn;
        String deviceSn = detector.deviceSn;
        synchronized (reports) {
            Report availability = reports.get(availabilityTopic(stationSn));
            String station = availability != null ? availability.status : XSENSE_MQTT_NO_STATUS;
            if (!isConnected() || XSENSE_MQTT_AVAILABILITY_OFFLINE.equals(station)) {
                return XSenseLocalState.XSENSE_LOCAL_STATE_UNKNOWN;
            }
            Boolean online = !XSENSE_MQTT_AVAILABILITY_ONLINE.equals(station) ? null
                    : toBoolean(currentStatus(onlineTopic(stationSn, deviceSn), XSENSE_MQTT_STATUS_ONLINE),
                            XSENSE_MQTT_STATUS_ONLINE, XSENSE_MQTT_STATUS_OFFLINE);
            String alarmTopic = alarmTopic(detector);
            Boolean alarm = toBoolean(currentStatus(alarmTopic, XSENSE_MQTT_STATUS_CLEARED),
                    XSENSE_MQTT_STATUS_DETECTED, XSENSE_MQTT_STATUS_CLEARED);
            if (Boolean.FALSE.equals(alarm) && !Boolean.TRUE.equals(online)) {
                alarm = null;
            }
            Boolean fault = toBoolean(currentStatus(faultTopic(detector), XSENSE_MQTT_STATUS_NORMAL),
                    XSENSE_MQTT_STATUS_FAULT, XSENSE_MQTT_STATUS_NORMAL);
            if (Boolean.FALSE.equals(fault) && !Boolean.TRUE.equals(online)) {
                fault = null;
            }
            Report alarmReport = reports.get(alarmTopic);
            Double coPpm = detector.kind == Kind.CO && Boolean.TRUE.equals(online)
                    ? toPpm(liveStatus(coPpmTopic(stationSn, deviceSn)))
                    : null;
            return new XSenseLocalState(online, alarm, alarm != null && alarmReport != null ? alarmReport.time : 0,
                    coPpm, fault);
        }
    }

    private String liveStatus(String topic) {
        Report report = reports.get(topic);
        return report != null && report.live && isValid(report) ? report.status : XSENSE_MQTT_NO_STATUS;
    }

    private static @Nullable Double toPpm(String status) {
        if (!XSENSE_MQTT_PPM.matcher(status).matches()) {
            return null;
        }
        try {
            double ppm = Double.parseDouble(status);
            return Double.isFinite(ppm) && ppm >= 0 ? ppm : null;
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /**
     * @param normalStatus the status that is only trusted in a live report
     */
    private String currentStatus(String topic, String normalStatus) {
        Report report = reports.get(topic);
        return report != null && isValid(report) && (report.live || !normalStatus.equals(report.status)) ? report.status
                : XSENSE_MQTT_NO_STATUS;
    }

    private boolean isValid(Report report) {
        return nanoTime.getAsLong() - report.time < TimeUnit.MINUTES.toNanos(XSENSE_MQTT_REPORT_VALIDITY_MIN);
    }

    private static @Nullable Boolean toBoolean(String status, String trueStatus, String falseStatus) {
        return trueStatus.equals(status) ? Boolean.TRUE : falseStatus.equals(status) ? Boolean.FALSE : null;
    }

    @Override
    public void processMessage(String topic, byte[] payload) {
        String status = topic.endsWith(XSENSE_MQTT_STATE_SUFFIX) && !topic.startsWith(XSENSE_MQTT_SENSOR_PREFIX)
                ? parseStatus(payload)
                : payload.length <= XSENSE_MQTT_MAX_PAYLOAD_BYTES ? new String(payload, StandardCharsets.UTF_8).trim()
                        : XSENSE_MQTT_NO_STATUS;
        synchronized (reports) {
            if (closed || !reports.containsKey(topic)) {
                return;
            }
            long now = nanoTime.getAsLong();
            Report previous = reports.get(topic);
            boolean live = previous != null
                    && (previous.live || !previous.status.equals(status)
                            || now - previous.time >= TimeUnit.SECONDS.toNanos(XSENSE_MQTT_RETAINED_DELIVERY_SEC))
                    || reportsRequested && now - requestTime >= TimeUnit.SECONDS.toNanos(XSENSE_MQTT_REQUEST_GRACE_SEC)
                            && requestedTopics.contains(topic);
            reports.put(topic, new Report(status, now, live));
            if (XSENSE_MQTT_AVAILABILITY_OFFLINE.equals(status)) {
                distrustReports(topic);
            }
        }
        notifyListener();
    }

    /**
     * Handles the reports of a lost base station like retained ones, because an alarm may start before it is back. The
     * report request of the connection no longer makes its reports live for the same reason.
     */
    private void distrustReports(String availabilityTopic) {
        String nodePrefix = XSENSE_MQTT_TOPIC_SEPARATOR + availabilityTopic.split(XSENSE_MQTT_TOPIC_SEPARATOR)[2]
                + XSENSE_MQTT_NODE_SEPARATOR;
        reports.replaceAll((topic, report) -> report != null && topic.contains(nodePrefix)
                ? new Report(report.status, report.time, false)
                : report);
        requestedTopics.removeIf(topic -> topic.contains(nodePrefix));
    }

    /**
     * Returns the status of a state message or an empty string when the message is unusable.
     */
    private static String parseStatus(byte[] payload) {
        if (payload.length <= XSENSE_MQTT_MAX_PAYLOAD_BYTES) {
            try {
                if (JsonParser.parseString(new String(payload, StandardCharsets.UTF_8)) instanceof JsonObject state
                        && state.get(XSENSE_MQTT_JSON_STATUS) instanceof JsonPrimitive status) {
                    return status.getAsString();
                }
            } catch (JsonParseException e) {
                // Unusable like any other unexpected content
            }
        }
        return XSENSE_MQTT_NO_STATUS;
    }

    @Override
    public void connectionStateChanged(MqttConnectionState state, @Nullable Throwable error) {
        if (closed) {
            if (state != MqttConnectionState.CONNECTING) {
                stopConnection();
            }
            return;
        }
        logger.debug("Local MQTT: broker connection is {}{}", state, error != null ? ": " + error.getMessage() : "");
        long number;
        synchronized (reports) {
            number = ++connectionNumber;
            reportsRequested = false;
            requestedTopics.clear();
            if (state != MqttConnectionState.CONNECTED) {
                // The broker sends the retained messages again after the next connect
                reports.replaceAll((topic, report) -> null);
            } else if (requestReports) {
                // The transport reports the connection once it restored all subscriptions
                requestedTopics.addAll(subscribedTopics);
            }
        }
        if (state == MqttConnectionState.CONNECTED && requestReports) {
            requestReports(number);
        }
        notifyListener();
    }

    /**
     * Publishes the birth message of Home Assistant, which makes integrations publish their states again. The broker
     * has sent the retained reports of all subscribed topics before it confirms the message, but the transport may
     * deliver them after the confirmation. So only reports received a grace period after the confirmation are live.
     */
    private void requestReports(long number) {
        logger.debug("Local MQTT: requesting the states of the base stations");
        connection.publish(XSENSE_MQTT_REPORT_REQUEST_TOPIC,
                XSENSE_MQTT_REPORT_REQUEST_PAYLOAD.getBytes(StandardCharsets.UTF_8), XSENSE_MQTT_QOS_AT_LEAST_ONCE,
                false).whenComplete((success, error) -> {
                    if (Boolean.TRUE.equals(success)) {
                        synchronized (reports) {
                            if (number == connectionNumber) {
                                reportsRequested = true;
                                requestTime = nanoTime.getAsLong();
                            }
                        }
                    } else {
                        logger.debug("Local MQTT: requesting the states failed{}",
                                error != null ? ": " + error.getMessage() : "");
                    }
                });
    }

    private void notifyListener() {
        if (!closed) {
            listener.run();
        }
    }

    private static String availabilityTopic(String stationSn) {
        return XSENSE_MQTT_AVAILABILITY_PREFIX + stationNode(stationSn) + XSENSE_MQTT_AVAILABILITY_SUFFIX;
    }

    private static String onlineTopic(String stationSn, String deviceSn) {
        return detectorTopic(stationSn, deviceSn, XSENSE_MQTT_ENTITY_ONLINE);
    }

    private static String alarmTopic(Detector detector) {
        return detectorTopic(detector.stationSn, detector.deviceSn, detector.kind.alarmEntity);
    }

    private static String faultTopic(Detector detector) {
        return detectorTopic(detector.stationSn, detector.deviceSn, detector.kind.faultEntity);
    }

    private static String coPpmTopic(String stationSn, String deviceSn) {
        return entityTopic(XSENSE_MQTT_SENSOR_PREFIX, stationSn, deviceSn, XSENSE_MQTT_ENTITY_CO_PPM);
    }

    private static String detectorTopic(String stationSn, String deviceSn, String entity) {
        return entityTopic(XSENSE_MQTT_BINARY_SENSOR_PREFIX, stationSn, deviceSn, entity);
    }

    private static String entityTopic(String componentPrefix, String stationSn, String deviceSn, String entity) {
        String node = stationNode(stationSn) + XSENSE_MQTT_NODE_SEPARATOR + deviceSn;
        return componentPrefix + node + XSENSE_MQTT_TOPIC_SEPARATOR + node + XSENSE_MQTT_NODE_SEPARATOR + entity
                + XSENSE_MQTT_STATE_SUFFIX;
    }

    private static String stationNode(String stationSn) {
        return XSenseShadowRequests.stationThingName(XSenseBindingConstants.STATION_TYPE_SBS50, stationSn);
    }
}
