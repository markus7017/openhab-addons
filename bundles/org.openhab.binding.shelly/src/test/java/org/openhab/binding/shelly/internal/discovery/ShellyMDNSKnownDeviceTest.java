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
package org.openhab.binding.shelly.internal.discovery;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import java.net.InetAddress;
import java.util.List;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.junit.jupiter.api.Test;
import org.openhab.binding.shelly.internal.config.ShellyApiConfiguration;
import org.openhab.binding.shelly.internal.config.ShellyThingConfiguration;
import org.openhab.binding.shelly.internal.handler.ShellyThingInterface;
import org.openhab.binding.shelly.internal.handler.ShellyThingTable;

/**
 * @author Markus Michels - Initial contribution
 */
@NonNullByDefault
@SuppressWarnings("null")
class ShellyMDNSKnownDeviceTest {

    private static final String SERVICE_NAME = "shellyplus1pm-a8032ab12345";

    @Test
    void unknownDeviceIsAddedToInbox() {
        ShellyThingTable thingTable = mock(ShellyThingTable.class);

        assertFalse(
                ShellyMDNSDiscoveryParticipant.handleKnownDevice(thingTable, SERVICE_NAME, List.of("192.168.1.20")));
    }

    @Test
    void knownDeviceWithSameIpIsIgnored() throws Exception {
        ShellyThingInterface thing = mockThing("192.168.1.20", "192.168.1.20");

        assertTrue(ShellyMDNSDiscoveryParticipant.handleKnownDevice(tableWith(thing), SERVICE_NAME,
                List.of("192.168.1.20")));
        verify(thing, never()).updateDeviceIp(anyString());
    }

    @Test
    void knownDeviceWithNewIpIsMovedToThatIp() throws Exception {
        ShellyThingInterface thing = mockThing("192.168.1.20", "192.168.1.20");

        assertTrue(ShellyMDNSDiscoveryParticipant.handleKnownDevice(tableWith(thing), SERVICE_NAME,
                List.of("192.168.1.30")));
        verify(thing).updateDeviceIp("192.168.1.30");
    }

    @Test
    void knownDeviceWithUnresolvedIpIsMovedToReportedIp() throws Exception {
        ShellyThingInterface thing = mockThing("192.168.1.20", null);

        assertTrue(ShellyMDNSDiscoveryParticipant.handleKnownDevice(tableWith(thing), SERVICE_NAME,
                List.of("192.168.1.30")));
        verify(thing).updateDeviceIp("192.168.1.30");
    }

    @Test
    void deviceAnnouncingCurrentIpAmongOthersIsIgnored() throws Exception {
        ShellyThingInterface thing = mockThing("192.168.1.20", "192.168.1.20");

        assertTrue(ShellyMDNSDiscoveryParticipant.handleKnownDevice(tableWith(thing), SERVICE_NAME,
                List.of("192.168.1.30", "192.168.1.20")));
        verify(thing, never()).updateDeviceIp(anyString());
    }

    @Test
    void configuredHostnameIsKept() throws Exception {
        ShellyThingInterface thing = mockThing("shelly-kitchen.local", "192.168.1.20");

        assertTrue(ShellyMDNSDiscoveryParticipant.handleKnownDevice(tableWith(thing), SERVICE_NAME,
                List.of("192.168.1.30")));
        verify(thing, never()).updateDeviceIp(anyString());
    }

    @Test
    void configuredRangeExtenderPortIsKept() throws Exception {
        ShellyThingInterface thing = mockThing("192.168.1.20:8001", "192.168.1.20");

        assertTrue(ShellyMDNSDiscoveryParticipant.handleKnownDevice(tableWith(thing), SERVICE_NAME,
                List.of("192.168.1.30")));
        verify(thing, never()).updateDeviceIp(anyString());
    }

    private static ShellyThingTable tableWith(ShellyThingInterface thing) {
        ShellyThingTable thingTable = mock(ShellyThingTable.class);
        when(thingTable.findThing(SERVICE_NAME)).thenReturn(thing);
        return thingTable;
    }

    private static ShellyThingInterface mockThing(String configuredIp, @Nullable String resolvedIp) throws Exception {
        ShellyThingConfiguration thingConfig = mock(ShellyThingConfiguration.class);
        when(thingConfig.getDeviceIp()).thenReturn(configuredIp);
        ShellyApiConfiguration apiConfig = mock(ShellyApiConfiguration.class);
        when(apiConfig.getDeviceIpAddress()).thenReturn(resolvedIp == null ? null : InetAddress.getByName(resolvedIp));
        ShellyThingInterface thing = mock(ShellyThingInterface.class);
        when(thing.getThingConfig()).thenReturn(thingConfig);
        when(thing.getApiConfig()).thenReturn(apiConfig);
        return thing;
    }
}
