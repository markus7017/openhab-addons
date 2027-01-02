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
import static org.openhab.binding.shelly.internal.ShellyBindingConstants.PROPERTY_SERVICE_NAME;
import static org.openhab.binding.shelly.internal.ShellyDevices.THING_TYPE_SHELLYUNKNOWN;
import static org.openhab.core.thing.Thing.PROPERTY_MAC_ADDRESS;

import java.net.Inet4Address;
import java.net.InetAddress;
import java.util.Hashtable;
import java.util.List;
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
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.MockedStatic;
import org.openhab.binding.shelly.internal.api.ShellyDeviceProfile;
import org.openhab.binding.shelly.internal.config.ShellyApiConfiguration;
import org.openhab.binding.shelly.internal.config.ShellyThingConfiguration;
import org.openhab.binding.shelly.internal.handler.ShellyThingInterface;
import org.openhab.binding.shelly.internal.handler.ShellyThingTable;
import org.openhab.binding.shelly.internal.provider.ShellyTranslationProvider;
import org.openhab.core.config.core.Configuration;
import org.openhab.core.config.discovery.DiscoveryResult;
import org.openhab.core.i18n.LocaleProvider;
import org.openhab.core.io.net.http.HttpClientFactory;
import org.openhab.core.net.NetworkAddressService;
import org.openhab.core.thing.Thing;
import org.openhab.core.thing.ThingRegistry;
import org.openhab.core.thing.ThingStatus;
import org.openhab.core.thing.ThingStatusDetail;
import org.openhab.core.thing.ThingTypeUID;
import org.openhab.core.thing.ThingUID;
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

    private int probes = 0;

    @ParameterizedTest
    @ValueSource(booleans = { false, true })
    void createResultSkipsProbeOfOnlineThingAtOtherAddress(boolean shellyTcp) throws Exception {
        ShellyThingInterface thing = mockThing(OLD_IP_ADDRESS, ThingStatus.ONLINE, ThingStatusDetail.NONE, false);

        assertThat(createResult(mockThingTable(thing), mock(ThingRegistry.class), mockResult(THING_TYPE, MAC_ADDRESS),
                shellyTcp), is(nullValue()));

        assertThat(probes, is(0));
        verify(thing).onDeviceWakeup();
        verify(thing, never()).updateDeviceIp(anyString());
    }

    @ParameterizedTest
    @MethodSource("provideThingsAtOtherAddress")
    void createResultForThingAtOtherAddressDoesNotConsultRegistry(ThingStatus status, ThingStatusDetail detail,
            int expectedProbes) throws Exception {
        ShellyThingInterface thing = mockThing(OLD_IP_ADDRESS, status, detail, false);
        ThingRegistry thingRegistry = mock(ThingRegistry.class);

        createResult(mockThingTable(thing), thingRegistry, mockResult(THING_TYPE, MAC_ADDRESS), false);

        assertThat(probes, is(expectedProbes));
        verifyNoInteractions(thingRegistry);
    }

    private static Stream<Arguments> provideThingsAtOtherAddress() {
        return Stream.of( //
                Arguments.of(ThingStatus.ONLINE, ThingStatusDetail.NONE, 0), //
                Arguments.of(ThingStatus.OFFLINE, ThingStatusDetail.CONFIGURATION_ERROR, 0), //
                Arguments.of(ThingStatus.OFFLINE, ThingStatusDetail.COMMUNICATION_ERROR, 1));
    }

    @ParameterizedTest
    @ValueSource(booleans = { false, true })
    void createResultSkipsProbeOfThingAtAnnouncedAddress(boolean shellyTcp) throws Exception {
        ShellyThingInterface thing = mockThing(IP_ADDRESS, ThingStatus.ONLINE, ThingStatusDetail.NONE, false);
        when(thing.isIdentifiedBy(IP_ADDRESS)).thenReturn(true);
        ThingRegistry thingRegistry = mock(ThingRegistry.class);

        assertThat(createResult(mockThingTable(thing), thingRegistry, mock(DiscoveryResult.class), shellyTcp),
                is(nullValue()));

        assertThat(probes, is(0));
        verify(thing).onDeviceWakeup();
        verify(thing, never()).updateDeviceIp(anyString());
        verifyNoInteractions(thingRegistry);
    }

    @ParameterizedTest
    @ValueSource(booleans = { false, true })
    void createResultSkipsProbeOfDisabledThing(boolean shellyTcp) throws Exception {
        ShellyThingTable thingTable = mock(ShellyThingTable.class);
        Thing disabled = mockRegistryThing("other", Map.of(PROPERTY_SERVICE_NAME, SERVICE_NAME),
                Map.of(CONFIG_DEVICEIP, OLD_IP_ADDRESS));

        assertThat(createResult(thingTable, mockThingRegistry(disabled), mock(DiscoveryResult.class), shellyTcp),
                is(nullValue()));

        assertThat(probes, is(0));
    }

    @Test
    void createResultProbesUnknownDeviceWithOtherThingsInRegistry() throws Exception {
        DiscoveryResult result = mock(DiscoveryResult.class);
        Thing other = mockRegistryThing("aabbccddeeff", Map.of(PROPERTY_SERVICE_NAME, "shellyplussmoke-aabbccddeeff"),
                Map.of(CONFIG_DEVICEIP, IP_ADDRESS));
        Thing otherBinding = mock(Thing.class);
        when(otherBinding.getThingTypeUID()).thenReturn(new ThingTypeUID("other", "device"));

        assertThat(createResult(mock(ShellyThingTable.class), mockThingRegistry(other, otherBinding), result, false),
                is(result));
        assertThat(probes, is(1));
    }

    @Test
    void createResultIgnoresAnnouncementWhenDeviceDoesNotAnswer() throws Exception {
        ShellyThingInterface thing = mockThing(OLD_IP_ADDRESS, ThingStatus.OFFLINE,
                ThingStatusDetail.COMMUNICATION_ERROR, false);

        assertThat(createResult(mockThingTable(thing), null), is(nullValue()));

        verify(thing, never()).onDeviceWakeup();
        verify(thing, never()).updateDeviceIp(anyString());
    }

    @ParameterizedTest
    @ValueSource(booleans = { false, true })
    void createResultForUnknownDeviceReturnsResult(boolean shellyTcp) throws Exception {
        ShellyThingTable thingTable = mock(ShellyThingTable.class);
        DiscoveryResult result = mock(DiscoveryResult.class);

        assertThat(createResult(thingTable, mock(ThingRegistry.class), result, shellyTcp), is(result));

        assertThat(probes, is(1));

        verify(thingTable).findAnnouncedThing(SERVICE_NAME, IP_ADDRESS);
    }

    @Test
    void isThingOfDeviceMatchesServiceNameProperty() {
        Thing thing = mockRegistryThing("mysmoke", Map.of(PROPERTY_SERVICE_NAME, SERVICE_NAME.toUpperCase(Locale.ROOT)),
                Map.of(CONFIG_DEVICEIP, OLD_IP_ADDRESS));

        assertThat(ShellyMDNSDiscoveryParticipant.isThingOfDevice(thing, SERVICE_NAME, IP_ADDRESS), is(true));
    }

    @Test
    void isThingOfDeviceRejectsOtherServiceNameAtSameAddress() {
        Thing thing = mockRegistryThing("666edfe225ed", Map.of(PROPERTY_SERVICE_NAME, "shellyplussmoke-aabbccddeeff"),
                Map.of(CONFIG_DEVICEIP, IP_ADDRESS));

        assertThat(ShellyMDNSDiscoveryParticipant.isThingOfDevice(thing, SERVICE_NAME, IP_ADDRESS), is(false));
    }

    @Test
    void isThingOfDeviceMatchesUidOfThingWithoutServiceName() {
        Thing thing = mockRegistryThing("666EDFE225ED", Map.of(), Map.of(CONFIG_DEVICEIP, OLD_IP_ADDRESS));

        assertThat(ShellyMDNSDiscoveryParticipant.isThingOfDevice(thing, SERVICE_NAME, IP_ADDRESS), is(true));
    }

    @Test
    void isThingOfDeviceMatchesAddressOfThingWithoutServiceName() {
        Thing thing = mockRegistryThing("mysmoke", Map.of(), Map.of(CONFIG_DEVICEIP, IP_ADDRESS));

        assertThat(ShellyMDNSDiscoveryParticipant.isThingOfDevice(thing, SERVICE_NAME, IP_ADDRESS), is(true));
    }

    @Test
    void isThingOfDeviceRejectsThingWithoutServiceNameAtOtherAddress() {
        Thing thing = mockRegistryThing("mysmoke", Map.of(), Map.of(CONFIG_DEVICEIP, OLD_IP_ADDRESS));

        assertThat(ShellyMDNSDiscoveryParticipant.isThingOfDevice(thing, SERVICE_NAME, IP_ADDRESS), is(false));
    }

    @Test
    void createResultMovesOfflineThingToAnnouncedAddress() throws Exception {
        ShellyThingInterface thing = mockThing(OLD_IP_ADDRESS, ThingStatus.OFFLINE,
                ThingStatusDetail.COMMUNICATION_ERROR, false);

        createResult(mockThingTable(thing), mockResult(THING_TYPE, "66:6e:df:e2:25:ed"));

        assertThat(probes, is(1));

        verify(thing).updateDeviceIp(IP_ADDRESS);
        verify(thing, never()).onDeviceWakeup();
    }

    @Test
    void createResultMovesBatteryThingAtOnce() throws Exception {
        ShellyThingInterface thing = mockThing(OLD_IP_ADDRESS, ThingStatus.ONLINE, ThingStatusDetail.NONE, true);

        createResult(mockThingTable(thing), mockResult(THING_TYPE, MAC_ADDRESS));

        assertThat(probes, is(1));
        verify(thing).updateDeviceIp(IP_ADDRESS);
        verify(thing, never()).onDeviceWakeup();
    }

    @Test
    void createResultKeepsThingAtAnnouncedAddress() throws Exception {
        ShellyThingInterface thing = mockThing(IP_ADDRESS, ThingStatus.OFFLINE, ThingStatusDetail.COMMUNICATION_ERROR,
                false);
        when(thing.isIdentifiedBy(IP_ADDRESS)).thenReturn(true);

        assertThat(createResult(mockThingTable(thing), mockResult(THING_TYPE, MAC_ADDRESS)), is(nullValue()));

        assertThat(probes, is(0));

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
    void createResultSkipsProbeWhenThingHasNoMac() throws Exception {
        ShellyThingInterface thing = mockThing(OLD_IP_ADDRESS, ThingStatus.OFFLINE,
                ThingStatusDetail.COMMUNICATION_ERROR, false);
        when(thing.getProperty(PROPERTY_MAC_ADDRESS)).thenReturn("");

        assertThat(createResult(mockThingTable(thing), mockResult(THING_TYPE, "")), is(nullValue()));

        assertThat(probes, is(0));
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

        assertThat(probes, is(1));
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
    void canMoveToAddressRejectsThingWithoutMac() {
        ShellyThingInterface thing = mockThing(OLD_IP_ADDRESS, ThingStatus.OFFLINE,
                ThingStatusDetail.COMMUNICATION_ERROR, true);
        when(thing.getProperty(PROPERTY_MAC_ADDRESS)).thenReturn("");

        assertThat(ShellyMDNSDiscoveryParticipant.canMoveToAddress(thing, SERVICE_NAME), is(false));
    }

    @Test
    void canMoveToAddressRejectsOnlineThing() {
        ShellyThingInterface thing = mockThing(OLD_IP_ADDRESS, ThingStatus.ONLINE, ThingStatusDetail.NONE, false);

        assertThat(ShellyMDNSDiscoveryParticipant.canMoveToAddress(thing, SERVICE_NAME), is(false));
    }

    @Test
    void canMoveToAddressAcceptsOnlineBatteryThing() {
        ShellyThingInterface thing = mockThing(OLD_IP_ADDRESS, ThingStatus.ONLINE, ThingStatusDetail.NONE, true);

        assertThat(ShellyMDNSDiscoveryParticipant.canMoveToAddress(thing, SERVICE_NAME), is(true));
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

    private static Thing mockRegistryThing(String id, Map<String, String> properties, Map<String, Object> config) {
        Thing thing = mock(Thing.class);
        when(thing.getUID()).thenReturn(new ThingUID(THING_TYPE, id));
        when(thing.getThingTypeUID()).thenReturn(THING_TYPE);
        when(thing.getProperties()).thenReturn(properties);
        when(thing.getConfiguration()).thenReturn(new Configuration(config));
        return thing;
    }

    private static ThingRegistry mockThingRegistry(Thing... things) {
        ThingRegistry thingRegistry = mock(ThingRegistry.class);
        when(thingRegistry.getAll()).thenReturn(List.of(things));
        return thingRegistry;
    }

    private static ShellyThingTable mockThingTable(ShellyThingInterface thing) {
        ShellyThingTable thingTable = mock(ShellyThingTable.class);
        when(thingTable.findAnnouncedThing(SERVICE_NAME, IP_ADDRESS)).thenReturn(thing);
        return thingTable;
    }

    private @Nullable DiscoveryResult createResult(ShellyThingTable thingTable,
            @Nullable DiscoveryResult discoveryResult) throws Exception {
        return createResult(thingTable, mock(ThingRegistry.class), discoveryResult, false);
    }

    /**
     * Run {@code createResult()} of the {@code _http._tcp} or {@code _shelly._tcp} participant. The probe of the
     * device is replaced by the given result, a test that expects no probe fails if it happens.
     */
    private @Nullable DiscoveryResult createResult(ShellyThingTable thingTable, ThingRegistry thingRegistry,
            @Nullable DiscoveryResult discoveryResult, boolean shellyTcp) throws Exception {
        ServiceInfo service = mock(ServiceInfo.class);
        when(service.getName()).thenReturn(SERVICE_NAME);
        when(service.getInet4Addresses())
                .thenReturn(new Inet4Address[] { (Inet4Address) InetAddress.getByName(IP_ADDRESS) });
        when(service.getPropertyString("gen")).thenReturn("2");

        HttpClientFactory httpClientFactory = mock(HttpClientFactory.class);
        when(httpClientFactory.getCommonHttpClient()).thenReturn(mock(HttpClient.class));
        ConfigurationAdmin configurationAdmin = mock(ConfigurationAdmin.class);
        when(configurationAdmin.getConfiguration(anyString()))
                .thenReturn(mock(org.osgi.service.cm.Configuration.class));
        ComponentContext componentContext = mock(ComponentContext.class);
        when(componentContext.getProperties()).thenReturn(new Hashtable<String, Object>());
        ShellyMDNSDiscoveryParticipant participant = shellyTcp
                ? new ShellyShellyTcpDiscoveryParticipant(configurationAdmin, httpClientFactory,
                        mock(LocaleProvider.class), mock(ShellyTranslationProvider.class), thingTable,
                        mock(NetworkAddressService.class), thingRegistry, componentContext)
                : new ShellyMDNSDiscoveryParticipant(configurationAdmin, httpClientFactory, mock(LocaleProvider.class),
                        mock(ShellyTranslationProvider.class), thingTable, mock(NetworkAddressService.class),
                        thingRegistry, componentContext);

        try (MockedStatic<ShellyBasicDiscoveryService> discovery = mockStatic(ShellyBasicDiscoveryService.class)) {
            discovery.when(() -> ShellyBasicDiscoveryService.createResult(anyBoolean(), anyString(), anyString(), any(),
                    any(), any(), any())).thenAnswer(invocation -> {
                        probes++;
                        return discoveryResult;
                    });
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
