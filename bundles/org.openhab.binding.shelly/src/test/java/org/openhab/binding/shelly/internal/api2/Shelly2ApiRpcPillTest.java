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
package org.openhab.binding.shelly.internal.api2;

import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.openhab.binding.shelly.internal.ShellyBindingConstants.*;
import static org.openhab.binding.shelly.internal.ShellyDevices.THING_TYPE_SHELLYPLUSPILL;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ScheduledExecutorService;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.eclipse.jetty.client.HttpClient;
import org.eclipse.jetty.websocket.client.WebSocketClient;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.openhab.binding.shelly.internal.api.ShellyApiException;
import org.openhab.binding.shelly.internal.api.ShellyDeviceProfile;
import org.openhab.binding.shelly.internal.config.ShellyApiConfiguration;
import org.openhab.binding.shelly.internal.config.ShellyBindingConfiguration;
import org.openhab.binding.shelly.internal.config.ShellyBindingRuntimeConfig;
import org.openhab.binding.shelly.internal.handler.ShellyThingInterface;
import org.openhab.binding.shelly.internal.handler.ShellyThingTable;
import org.openhab.core.net.NetworkAddressChangeListener;
import org.openhab.core.net.NetworkAddressService;
import org.openhab.core.thing.Thing;
import org.openhab.core.thing.ThingUID;
import org.openhab.core.types.UnDefType;

import com.google.gson.Gson;

/**
 * Tests that {@link Shelly2ApiRpc} refreshes the device profile when components of the Pill appear, so that the
 * channels of a re-connected sensor get created.
 *
 * @author Markus Michels - Initial contribution
 */
@NonNullByDefault
@SuppressWarnings("null")
public class Shelly2ApiRpcPillTest {

    private static final String GET_COMPONENTS_SWITCH_AND_SENSOR = """
            {"components":[
            {"key":"switch:200","status":{"id":200,"output":false},"config":{"id":200}},
            {"key":"temperature:202","status":{"id":202,"tC":21.5},"config":{"id":202}}],"offset":0,"total":2}
            """;

    private final ShellyThingInterface thing = mock(ShellyThingInterface.class);
    private final ShellyDeviceProfile profile = new ShellyDeviceProfile(THING_TYPE_SHELLYPLUSPILL);
    private String components = GET_COMPONENTS_SWITCH_AND_SENSOR;

    @BeforeEach
    void setUp() {
        profile.isPill = true;
        Thing ohThing = mock(Thing.class);
        when(ohThing.getUID()).thenReturn(new ThingUID(THING_TYPE_SHELLYPLUSPILL, "test"));
        when(thing.getThing()).thenReturn(ohThing);
        when(thing.getHttpClient()).thenReturn(mock(HttpClient.class));
        when(thing.getProfile()).thenReturn(profile);
    }

    @Test
    void reconnectedSensorTriggersProfileRefreshOnPoll() throws ShellyApiException {
        profile.pillComponents = List.of("switch:200");

        buildApi().getStatus();

        verify(thing).requestUpdates(1, true);
    }

    @Test
    void unchangedComponentsDoNotTriggerProfileRefresh() throws ShellyApiException {
        profile.pillComponents = List.of("switch:200", "temperature:202");

        buildApi().getStatus();

        verify(thing, never()).requestUpdates(anyInt(), anyBoolean());
    }

    @Test
    void unpluggedSensorDoesNotTriggerProfileRefresh() throws ShellyApiException {
        profile.pillComponents = List.of("switch:200", "temperature:202");
        components = """
                {"components":[{"key":"switch:200","status":{"id":200,"output":false},"config":{"id":200}}],
                "offset":0,"total":1}
                """;

        buildApi().getStatus();

        verify(thing, never()).requestUpdates(anyInt(), anyBoolean());
    }

    @Test
    void sensorMissingInPollIsSetToUndef() throws ShellyApiException {
        profile.pillComponents = List.of("switch:200", "temperature:202");
        components = """
                {"components":[{"key":"switch:200","status":{"id":200,"output":false},"config":{"id":200}}],
                "offset":0,"total":1}
                """;

        buildApi().getStatus();

        verify(thing).updateChannel(CHANNEL_GROUP_SENSOR, CHANNEL_ESENSOR_TEMP3, UnDefType.UNDEF);
    }

    @Test
    void componentAddedEventTriggersProfileRefresh() throws ShellyApiException {
        buildApi().onNotifyEvent("""
                {"src":"shellypill-test","method":"NotifyEvent","params":{"ts":1.0,"events":[
                {"component":"sys","event":"component_added","target":"temperature:202","ts":1.0}]}}
                """);

        verify(thing).requestUpdates(1, true);
    }

    private Shelly2ApiRpc buildApi() {
        ShellyBindingConfiguration raw = ShellyBindingConfiguration
                .fromProperties(Map.of(ShellyBindingConfiguration.CONFIG_LOCAL_IP, "192.168.1.1"));
        ShellyBindingRuntimeConfig bindingConfig = new ShellyBindingRuntimeConfig(raw, 8080, nullNas());
        ShellyApiConfiguration config = new ShellyApiConfiguration(bindingConfig, "test-rpc", "");

        return new Shelly2ApiRpc("test-rpc", mock(ShellyThingTable.class), thing, config, mock(WebSocketClient.class),
                mock(ScheduledExecutorService.class)) {
            @Override
            public <T> T apiRequest(String method, @Nullable Object params, Class<T> classOfT) {
                String json = "Shelly.GetComponents".equals(method) ? components : "{}";
                return Objects.requireNonNull(new Gson().fromJson(json, classOfT));
            }
        };
    }

    private static NetworkAddressService nullNas() {
        return new NetworkAddressService() {
            @Override
            public @Nullable String getPrimaryIpv4HostAddress() {
                return null;
            }

            @Override
            public @Nullable String getConfiguredBroadcastAddress() {
                return null;
            }

            @Override
            public boolean isUseOnlyOneAddress() {
                return false;
            }

            @Override
            public boolean isUseIPv6() {
                return false;
            }

            @Override
            public void addNetworkAddressChangeListener(NetworkAddressChangeListener listener) {
            }

            @Override
            public void removeNetworkAddressChangeListener(NetworkAddressChangeListener listener) {
            }
        };
    }
}
