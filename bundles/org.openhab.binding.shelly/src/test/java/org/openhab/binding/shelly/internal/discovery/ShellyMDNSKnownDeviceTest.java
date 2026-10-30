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
import static org.openhab.core.thing.Thing.PROPERTY_MAC_ADDRESS;

import java.net.InetAddress;
import java.util.List;
import java.util.function.Function;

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
    private static final String OWN_MAC = "A8032AB12345";
    private static final String OTHER_MAC = "A8032AB99999";
    private static final Function<String, String> OWN_DEVICE = address -> OWN_MAC;

    @Test
    void unknownDeviceIsAddedToInbox() {
        ShellyThingTable thingTable = mock(ShellyThingTable.class);

        assertFalse(handle(thingTable, List.of("192.168.1.20"), OWN_DEVICE));
    }

    @Test
    void knownDeviceWithSameIpIsIgnored() throws Exception {
        ShellyThingInterface thing = mockThing("192.168.1.20", "192.168.1.20", OWN_MAC);

        assertTrue(handle(tableWith(thing), List.of("192.168.1.20"), OWN_DEVICE));
        verify(thing, never()).updateDeviceIp(anyString());
    }

    @Test
    void knownDeviceWithNewIpIsMovedToThatIp() throws Exception {
        ShellyThingInterface thing = mockThing("192.168.1.20", "192.168.1.20", OWN_MAC);

        assertTrue(handle(tableWith(thing), List.of("192.168.1.30"), OWN_DEVICE));
        verify(thing).updateDeviceIp("192.168.1.30");
    }

    @Test
    void knownDeviceWithUnresolvedIpIsMovedToReportedIp() throws Exception {
        ShellyThingInterface thing = mockThing("192.168.1.20", null, OWN_MAC);

        assertTrue(handle(tableWith(thing), List.of("192.168.1.30"), OWN_DEVICE));
        verify(thing).updateDeviceIp("192.168.1.30");
    }

    @Test
    void unresolvedThingAnnouncingConfiguredIpIsNotRestarted() throws Exception {
        ShellyThingInterface thing = mockThing("192.168.1.20", null, OWN_MAC);

        assertTrue(handle(tableWith(thing), List.of("192.168.1.20"), OWN_DEVICE));
        verify(thing, never()).updateDeviceIp(anyString());
    }

    @Test
    void deviceAnnouncingCurrentIpAmongOthersIsIgnored() throws Exception {
        ShellyThingInterface thing = mockThing("192.168.1.20", "192.168.1.20", OWN_MAC);

        assertTrue(handle(tableWith(thing), List.of("192.168.1.30", "192.168.1.20"), OWN_DEVICE));
        verify(thing, never()).updateDeviceIp(anyString());
    }

    @Test
    void configuredHostnameIsKept() throws Exception {
        ShellyThingInterface thing = mockThing("shelly-kitchen.local", "192.168.1.20", OWN_MAC);

        assertTrue(handle(tableWith(thing), List.of("192.168.1.30"), OWN_DEVICE));
        verify(thing, never()).updateDeviceIp(anyString());
    }

    @Test
    void configuredRangeExtenderPortIsKept() throws Exception {
        ShellyThingInterface thing = mockThing("192.168.1.20:8001", "192.168.1.20", OWN_MAC);

        assertTrue(handle(tableWith(thing), List.of("192.168.1.30"), OWN_DEVICE));
        verify(thing, never()).updateDeviceIp(anyString());
    }

    @Test
    void otherDeviceAtNewIpDoesNotMoveThing() throws Exception {
        ShellyThingInterface thing = mockThing("192.168.1.20", "192.168.1.20", OWN_MAC);

        assertTrue(handle(tableWith(thing), List.of("192.168.1.30"), address -> OTHER_MAC));
        verify(thing, never()).updateDeviceIp(anyString());
    }

    @Test
    void noAnswerAtNewIpDoesNotMoveThing() throws Exception {
        ShellyThingInterface thing = mockThing("192.168.1.20", "192.168.1.20", OWN_MAC);

        assertTrue(handle(tableWith(thing), List.of("192.168.1.30"), address -> ""));
        verify(thing, never()).updateDeviceIp(anyString());
    }

    @Test
    void firstAddressWithOwnDeviceIsUsed() throws Exception {
        ShellyThingInterface thing = mockThing("192.168.1.20", "192.168.1.20", OWN_MAC);
        Function<String, String> macs = address -> "192.168.1.31".equals(address) ? OWN_MAC : OTHER_MAC;

        assertTrue(handle(tableWith(thing), List.of("192.168.1.30", "192.168.1.31"), macs));
        verify(thing).updateDeviceIp("192.168.1.31");
    }

    @Test
    void serviceNameConfirmsDeviceWithoutMacProperty() throws Exception {
        ShellyThingInterface thing = mockThing("192.168.1.20", null, "");

        assertTrue(handle(tableWith(thing), List.of("192.168.1.30"), OWN_DEVICE));
        verify(thing).updateDeviceIp("192.168.1.30");
    }

    @Test
    void serviceNameRejectsOtherDeviceWithoutMacProperty() throws Exception {
        ShellyThingInterface thing = mockThing("192.168.1.20", null, "");

        assertTrue(handle(tableWith(thing), List.of("192.168.1.30"), address -> OTHER_MAC));
        verify(thing, never()).updateDeviceIp(anyString());
    }

    private static boolean handle(ShellyThingTable thingTable, List<String> addresses,
            Function<String, String> macByAddress) {
        return ShellyMDNSDiscoveryParticipant.handleKnownDevice(thingTable, SERVICE_NAME, addresses, macByAddress);
    }

    private static ShellyThingTable tableWith(ShellyThingInterface thing) {
        ShellyThingTable thingTable = mock(ShellyThingTable.class);
        when(thingTable.findThing(SERVICE_NAME)).thenReturn(thing);
        return thingTable;
    }

    private static ShellyThingInterface mockThing(String configuredIp, @Nullable String resolvedIp, String mac)
            throws Exception {
        ShellyThingConfiguration thingConfig = mock(ShellyThingConfiguration.class);
        when(thingConfig.getDeviceIp()).thenReturn(configuredIp);
        ShellyApiConfiguration apiConfig = mock(ShellyApiConfiguration.class);
        when(apiConfig.getDeviceIpAddress()).thenReturn(resolvedIp == null ? null : InetAddress.getByName(resolvedIp));
        ShellyThingInterface thing = mock(ShellyThingInterface.class);
        when(thing.getThingConfig()).thenReturn(thingConfig);
        when(thing.getApiConfig()).thenReturn(apiConfig);
        when(thing.getProperty(PROPERTY_MAC_ADDRESS)).thenReturn(mac);
        return thing;
    }
}
