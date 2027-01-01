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

import static org.hamcrest.CoreMatchers.is;
import static org.hamcrest.CoreMatchers.nullValue;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.mockito.Mockito.*;
import static org.openhab.binding.shelly.internal.ShellyBindingConstants.BINDING_ID;
import static org.openhab.binding.shelly.internal.ShellyBindingConstants.CONFIG_DEVICEIP;
import static org.openhab.binding.shelly.internal.ShellyDevices.THING_TYPE_SHELLYUNKNOWN;
import static org.openhab.core.thing.Thing.PROPERTY_MAC_ADDRESS;

import java.net.Inet4Address;
import java.net.InetAddress;
import java.util.Hashtable;
import java.util.Locale;
import java.util.Map;
import java.util.stream.Stream;

import javax.jmdns.ServiceInfo;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.eclipse.jetty.client.HttpClient;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.mockito.MockedStatic;
import org.openhab.binding.shelly.internal.api.ShellyDeviceProfile;
import org.openhab.binding.shelly.internal.config.ShellyApiConfiguration;
import org.openhab.binding.shelly.internal.config.ShellyThingConfiguration;
import org.openhab.binding.shelly.internal.handler.ShellyThingInterface;
import org.openhab.binding.shelly.internal.handler.ShellyThingTable;
import org.openhab.binding.shelly.internal.provider.ShellyTranslationProvider;
import org.openhab.core.config.discovery.DiscoveryResult;
import org.openhab.core.i18n.LocaleProvider;
import org.openhab.core.io.net.http.HttpClientFactory;
import org.openhab.core.net.NetworkAddressService;
import org.openhab.core.thing.Thing;
import org.openhab.core.thing.ThingStatus;
import org.openhab.core.thing.ThingStatusDetail;
import org.openhab.core.thing.ThingTypeUID;
import org.osgi.service.cm.Configuration;
import org.osgi.service.cm.ConfigurationAdmin;
import org.osgi.service.component.ComponentContext;

/**
 * Tests for {@link ShellyMDNSDiscoveryParticipantTest}.
 *
 * @author Jacob Laursen - Initial contribution
 */
@NonNullByDefault
@SuppressWarnings("null")
public class ShellyMDNSDiscoveryParticipantTest {

    private static final String SERVICE_NAME = "shellyplussmoke-666edfe225ed";
    private static final String IP_ADDRESS = "192.168.1.17";
    private static final String OLD_IP_ADDRESS = "192.168.1.10";
    private static final String MAC_ADDRESS = "666EDFE225ED";
    private static final ThingTypeUID THING_TYPE = new ThingTypeUID(BINDING_ID, "shellyplussmoke");

    @Test
    void createResultNotifiesThingOfAnnouncedDevice() throws Exception {
        ShellyThingInterface thing = mockThing(OLD_IP_ADDRESS, ThingStatus.ONLINE, ThingStatusDetail.NONE, false);

        createResult(mockThingTable(thing), mock(DiscoveryResult.class));

        verify(thing).onDeviceWakeup();
    }

    @Test
    void createResultIgnoresAnnouncementWhenDeviceDoesNotAnswer() throws Exception {
        ShellyThingTable thingTable = mock(ShellyThingTable.class);

        assertThat(createResult(thingTable, null), is(nullValue()));

        verify(thingTable, never()).findAnnouncedThing(anyString(), anyString());
    }

    @Test
    void createResultForUnknownDeviceReturnsResult() throws Exception {
        ShellyThingTable thingTable = mock(ShellyThingTable.class);
        DiscoveryResult result = mock(DiscoveryResult.class);

        assertThat(createResult(thingTable, result), is(result));

        verify(thingTable).findAnnouncedThing(SERVICE_NAME, IP_ADDRESS);
    }

    @Test
    void createResultMovesOfflineThingToAnnouncedAddress() throws Exception {
        ShellyThingInterface thing = mockThing(OLD_IP_ADDRESS, ThingStatus.OFFLINE,
                ThingStatusDetail.COMMUNICATION_ERROR, false);

        createResult(mockThingTable(thing), mockResult(THING_TYPE, "66:6e:df:e2:25:ed"));

        verify(thing).updateDeviceIp(IP_ADDRESS);
        verify(thing, never()).onDeviceWakeup();
    }

    @Test
    void createResultMovesBatteryThingAtOnce() throws Exception {
        ShellyThingInterface thing = mockThing(OLD_IP_ADDRESS, ThingStatus.ONLINE, ThingStatusDetail.NONE, true);

        createResult(mockThingTable(thing), mockResult(THING_TYPE, MAC_ADDRESS));

        verify(thing).updateDeviceIp(IP_ADDRESS);
    }

    @Test
    void createResultKeepsAddressOfOnlineThing() throws Exception {
        ShellyThingInterface thing = mockThing(OLD_IP_ADDRESS, ThingStatus.ONLINE, ThingStatusDetail.NONE, false);

        createResult(mockThingTable(thing), mockResult(THING_TYPE, MAC_ADDRESS));

        verify(thing, never()).updateDeviceIp(anyString());
        verify(thing).onDeviceWakeup();
    }

    @Test
    void createResultKeepsThingAtAnnouncedAddress() throws Exception {
        ShellyThingInterface thing = mockThing(IP_ADDRESS, ThingStatus.OFFLINE, ThingStatusDetail.COMMUNICATION_ERROR,
                false);
        when(thing.isIdentifiedBy(IP_ADDRESS)).thenReturn(true);

        createResult(mockThingTable(thing), mockResult(THING_TYPE, MAC_ADDRESS));

        verify(thing, never()).updateDeviceIp(anyString());
        verify(thing).onDeviceWakeup();
    }

    @Test
    void createResultKeepsAddressWhenModelDiffers() throws Exception {
        ShellyThingInterface thing = mockThing(OLD_IP_ADDRESS, ThingStatus.OFFLINE,
                ThingStatusDetail.COMMUNICATION_ERROR, false);

        createResult(mockThingTable(thing), mockResult(new ThingTypeUID(BINDING_ID, "shellyplusht"), MAC_ADDRESS));

        verify(thing, never()).updateDeviceIp(anyString());
        verify(thing).onDeviceWakeup();
    }

    @Test
    void createResultKeepsAddressWhenMacDiffers() throws Exception {
        ShellyThingInterface thing = mockThing(OLD_IP_ADDRESS, ThingStatus.OFFLINE,
                ThingStatusDetail.COMMUNICATION_ERROR, false);

        createResult(mockThingTable(thing), mockResult(THING_TYPE, "AABBCCDDEEFF"));

        verify(thing, never()).updateDeviceIp(anyString());
        verify(thing).onDeviceWakeup();
    }

    @Test
    void createResultKeepsAddressWhenThingHasNoMac() throws Exception {
        ShellyThingInterface thing = mockThing(OLD_IP_ADDRESS, ThingStatus.OFFLINE,
                ThingStatusDetail.COMMUNICATION_ERROR, false);
        when(thing.getProperty(PROPERTY_MAC_ADDRESS)).thenReturn("");

        createResult(mockThingTable(thing), mockResult(THING_TYPE, ""));

        verify(thing, never()).updateDeviceIp(anyString());
        verify(thing).onDeviceWakeup();
    }

    @Test
    void createResultKeepsAddressOfProtectedDeviceWithoutMac() throws Exception {
        ShellyThingInterface thing = mockThing(OLD_IP_ADDRESS, ThingStatus.ONLINE, ThingStatusDetail.NONE, true);
        DiscoveryResult result = mock(DiscoveryResult.class);
        when(result.getThingTypeUID()).thenReturn(THING_TYPE);
        when(result.getProperties()).thenReturn(Map.of(CONFIG_DEVICEIP, IP_ADDRESS));

        createResult(mockThingTable(thing), result);

        verify(thing, never()).updateDeviceIp(anyString());
        verify(thing).onDeviceWakeup();
    }

    @Test
    void createResultKeepsAddressOfProtectedDeviceWithEmptyMac() throws Exception {
        ShellyThingInterface thing = mockThing(OLD_IP_ADDRESS, ThingStatus.ONLINE, ThingStatusDetail.NONE, true);

        createResult(mockThingTable(thing), mockResult(THING_TYPE, ""));

        verify(thing, never()).updateDeviceIp(anyString());
        verify(thing).onDeviceWakeup();
    }

    @Test
    void createResultKeepsAddressWhenDeviceIsUnknown() throws Exception {
        ShellyThingInterface thing = mockThing(OLD_IP_ADDRESS, ThingStatus.OFFLINE,
                ThingStatusDetail.COMMUNICATION_ERROR, false);

        createResult(mockThingTable(thing), mockResult(THING_TYPE_SHELLYUNKNOWN, MAC_ADDRESS));

        verify(thing, never()).updateDeviceIp(anyString());
        verify(thing).onDeviceWakeup();
    }

    @Test
    void canMoveToAddressRejectsHostname() {
        ShellyThingInterface thing = mockThing("shelly-smoke.local", ThingStatus.OFFLINE,
                ThingStatusDetail.COMMUNICATION_ERROR, false);

        assertThat(ShellyMDNSDiscoveryParticipant.canMoveToAddress(thing, SERVICE_NAME), is(false));
    }

    @Test
    void canMoveToAddressRejectsAddressWithPort() {
        ShellyThingInterface thing = mockThing(OLD_IP_ADDRESS + ":8001", ThingStatus.OFFLINE,
                ThingStatusDetail.COMMUNICATION_ERROR, false);

        assertThat(ShellyMDNSDiscoveryParticipant.canMoveToAddress(thing, SERVICE_NAME), is(false));
    }

    @Test
    void canMoveToAddressRejectsOtherServiceName() {
        ShellyThingInterface thing = mockThing(OLD_IP_ADDRESS, ThingStatus.OFFLINE,
                ThingStatusDetail.COMMUNICATION_ERROR, false);

        assertThat(ShellyMDNSDiscoveryParticipant.canMoveToAddress(thing, "shellyplussmoke-aabbccddeeff"), is(false));
    }

    @Test
    void canMoveToAddressRejectsThingWithConfigurationError() {
        ShellyThingInterface thing = mockThing(OLD_IP_ADDRESS, ThingStatus.OFFLINE,
                ThingStatusDetail.CONFIGURATION_ERROR, false);

        assertThat(ShellyMDNSDiscoveryParticipant.canMoveToAddress(thing, SERVICE_NAME), is(false));
    }

    @Test
    void canMoveToAddressAcceptsOfflineThing() {
        ShellyThingInterface thing = mockThing(OLD_IP_ADDRESS, ThingStatus.OFFLINE,
                ThingStatusDetail.COMMUNICATION_ERROR, false);

        assertThat(ShellyMDNSDiscoveryParticipant.canMoveToAddress(thing, SERVICE_NAME.toUpperCase(Locale.ROOT)),
                is(true));
    }

    private static ShellyThingInterface mockThing(String deviceIp, ThingStatus status, ThingStatusDetail detail,
            boolean hasBattery) {
        ShellyThingInterface thing = mock(ShellyThingInterface.class);
        ShellyApiConfiguration apiConfig = mock(ShellyApiConfiguration.class);
        when(apiConfig.getRealm()).thenReturn(SERVICE_NAME);
        ShellyThingConfiguration thingConfig = mock(ShellyThingConfiguration.class);
        when(thingConfig.getDeviceIp()).thenReturn(deviceIp);
        ShellyDeviceProfile profile = mock(ShellyDeviceProfile.class);
        profile.hasBattery = hasBattery;
        when(thing.getApiConfig()).thenReturn(apiConfig);
        when(thing.getThingConfig()).thenReturn(thingConfig);
        when(thing.getProfile()).thenReturn(profile);
        when(thing.getThingStatus()).thenReturn(status);
        when(thing.getThingStatusDetail()).thenReturn(detail);
        when(thing.getThingName()).thenReturn(SERVICE_NAME);
        when(thing.getProperty(PROPERTY_MAC_ADDRESS)).thenReturn(MAC_ADDRESS);
        Thing ohThing = mock(Thing.class);
        when(ohThing.getThingTypeUID()).thenReturn(THING_TYPE);
        when(thing.getThing()).thenReturn(ohThing);
        return thing;
    }

    private static DiscoveryResult mockResult(ThingTypeUID thingType, String mac) {
        DiscoveryResult result = mock(DiscoveryResult.class);
        when(result.getThingTypeUID()).thenReturn(thingType);
        when(result.getProperties()).thenReturn(Map.of(PROPERTY_MAC_ADDRESS, mac));
        return result;
    }

    private static ShellyThingTable mockThingTable(ShellyThingInterface thing) {
        ShellyThingTable thingTable = mock(ShellyThingTable.class);
        when(thingTable.findAnnouncedThing(SERVICE_NAME, IP_ADDRESS)).thenReturn(thing);
        return thingTable;
    }

    private static @Nullable DiscoveryResult createResult(ShellyThingTable thingTable,
            @Nullable DiscoveryResult discoveryResult) throws Exception {
        ServiceInfo service = mock(ServiceInfo.class);
        when(service.getName()).thenReturn(SERVICE_NAME);
        when(service.getInet4Addresses())
                .thenReturn(new Inet4Address[] { (Inet4Address) InetAddress.getByName(IP_ADDRESS) });
        when(service.getPropertyString("gen")).thenReturn("2");

        HttpClientFactory httpClientFactory = mock(HttpClientFactory.class);
        when(httpClientFactory.getCommonHttpClient()).thenReturn(mock(HttpClient.class));
        ConfigurationAdmin configurationAdmin = mock(ConfigurationAdmin.class);
        when(configurationAdmin.getConfiguration(anyString())).thenReturn(mock(Configuration.class));
        ComponentContext componentContext = mock(ComponentContext.class);
        when(componentContext.getProperties()).thenReturn(new Hashtable<String, Object>());
        ShellyMDNSDiscoveryParticipant participant = new ShellyMDNSDiscoveryParticipant(configurationAdmin,
                httpClientFactory, mock(LocaleProvider.class), mock(ShellyTranslationProvider.class), thingTable,
                mock(NetworkAddressService.class), componentContext);

        try (MockedStatic<ShellyBasicDiscoveryService> discovery = mockStatic(ShellyBasicDiscoveryService.class)) {
            discovery.when(() -> ShellyBasicDiscoveryService.createResult(anyBoolean(), anyString(), anyString(), any(),
                    any(), any(), any())).thenReturn(discoveryResult);
            return participant.createResult(service);
        }
    }

    @ParameterizedTest
    @MethodSource("provideTestCasesForIsValidShellyServiceName")
    void isValidShellyServiceName(String serviceName, boolean expected) {
        assertThat("serviceName: " + serviceName, ShellyMDNSDiscoveryParticipant.isValidShellyServiceName(serviceName),
                is(expected));
    }

    private static Stream<Arguments> provideTestCasesForIsValidShellyServiceName() {
        return Stream.of( //
                Arguments.of("shellypmmini-123456789012", true), //
                Arguments.of("ShellyPlusPMMini-Test", true), //
                Arguments.of("shelly1-ABC", true), //
                Arguments.of("ShellyOne-001", true), //
                Arguments.of("MyShelly-001", true), //
                Arguments.of("my-shelly", false), //
                Arguments.of("shelly_one-001", false), //
                Arguments.of("shelly-", false), //
                Arguments.of("shelly 1-001", false), //
                Arguments.of("shelly1-001!", false), //
                Arguments.of("shell-001", false), //
                Arguments.of("ShellyPlusPMMini", false), //
                Arguments.of("ShellyPlusPMMini - Test", false));
    }
}
