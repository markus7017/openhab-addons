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

import static org.hamcrest.CoreMatchers.is;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;
import static org.openhab.binding.shelly.internal.ShellyBindingConstants.*;
import static org.openhab.binding.shelly.internal.ShellyDevices.THING_TYPE_SHELLYPLUSWALLDISPLAY;

import java.util.Map;
import java.util.Objects;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.openhab.binding.shelly.internal.api.ShellyApiException;
import org.openhab.binding.shelly.internal.api.ShellyApiInterface;
import org.openhab.binding.shelly.internal.api.ShellyDeviceProfile;
import org.openhab.binding.shelly.internal.api2.dto.Shelly2StatusJsonDTO.Shelly2DeviceStatus.Shelly2DeviceStatusResult;
import org.openhab.binding.shelly.internal.config.ShellyApiConfiguration;
import org.openhab.binding.shelly.internal.config.ShellyBindingConfiguration;
import org.openhab.binding.shelly.internal.config.ShellyBindingRuntimeConfig;
import org.openhab.binding.shelly.internal.handler.ShellyThingInterface;
import org.openhab.binding.shelly.internal.provider.ShellyChannelDefinitions;
import org.openhab.core.library.types.OnOffType;
import org.openhab.core.net.NetworkAddressService;
import org.openhab.core.thing.Thing;
import org.openhab.core.thing.ThingUID;

import com.google.gson.Gson;

/**
 * Tests the motion sensor of the Wall Display XL.
 *
 * @author Markus Michels - Initial contribution
 */
@NonNullByDefault
public class Shelly2ApiClientMotionTest {
    private static final String MOTION_CHANNEL = CHANNEL_GROUP_SENSOR + "#" + CHANNEL_SENSOR_MOTION;

    private final ShellyDeviceProfile profile = new ShellyDeviceProfile(THING_TYPE_SHELLYPLUSWALLDISPLAY);
    private @NonNullByDefault({}) Shelly2ApiClient client;
    private @NonNullByDefault({}) ShellyThingInterface thing;

    @BeforeEach
    void setUp() throws ShellyApiException {
        profile.initFromThingType(THING_TYPE_SHELLYPLUSWALLDISPLAY);
        thing = mock(ShellyThingInterface.class);
        when(thing.getProfile()).thenReturn(profile);
        when(thing.areChannelsCreated()).thenReturn(true);
        ShellyBindingConfiguration raw = ShellyBindingConfiguration
                .fromProperties(Map.of(ShellyBindingConfiguration.CONFIG_LOCAL_IP, "192.168.1.50"));
        ShellyBindingRuntimeConfig bindingConfig = new ShellyBindingRuntimeConfig(raw, 8080,
                mock(NetworkAddressService.class));
        client = new Shelly2ApiClient("test", new ShellyApiConfiguration(bindingConfig, "test", "192.168.1.100"),
                thing);
        ShellyApiInterface api = mock(ShellyApiInterface.class);
        when(api.getSensorStatus()).thenReturn(client.sensorData);
        when(thing.getApi()).thenReturn(api);
    }

    @Test
    void motionStatusUpdatesMotionChannel() throws ShellyApiException {
        apply("{\"motion:0\":{\"id\":0,\"motion\":true}}");
        verify(thing).updateChannel(CHANNEL_GROUP_SENSOR, CHANNEL_SENSOR_MOTION, OnOffType.ON);

        apply("{\"motion:0\":{\"id\":0,\"motion\":false}}");
        verify(thing).updateChannel(CHANNEL_GROUP_SENSOR, CHANNEL_SENSOR_MOTION, OnOffType.OFF);
    }

    @Test
    void motionChannelIsCreatedWhenReported() throws ShellyApiException {
        apply("{\"motion:0\":{\"id\":0,\"motion\":false}}");

        assertThat(hasMotionChannel(), is(true));
    }

    @Test
    void displayWithoutMotionSensorHasNoMotionChannel() throws ShellyApiException {
        apply("{\"illuminance:0\":{\"id\":0,\"lux\":5,\"illumination\":\"twilight\"}}");

        assertThat(hasMotionChannel(), is(false));
        verify(thing, never()).updateChannel(eq(CHANNEL_GROUP_SENSOR), eq(CHANNEL_SENSOR_MOTION), any());
    }

    private boolean hasMotionChannel() throws ShellyApiException {
        Thing ohThing = mock(Thing.class);
        when(ohThing.getUID()).thenReturn(new ThingUID(THING_TYPE_SHELLYPLUSWALLDISPLAY, "test"));
        return ShellyChannelDefinitions.createSensorChannels(ohThing, profile, client.sensorData)
                .containsKey(MOTION_CHANNEL);
    }

    private void apply(String json) throws ShellyApiException {
        Shelly2DeviceStatusResult result = Objects
                .requireNonNull(new Gson().fromJson(json, Shelly2DeviceStatusResult.class));
        client.fillDeviceStatus(profile.status, result, false);
    }
}
