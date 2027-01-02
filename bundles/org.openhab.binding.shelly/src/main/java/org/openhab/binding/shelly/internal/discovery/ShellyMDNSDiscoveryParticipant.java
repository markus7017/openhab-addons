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

import static org.openhab.binding.shelly.internal.ShellyBindingConstants.BINDING_ID;
import static org.openhab.binding.shelly.internal.ShellyBindingConstants.CONFIG_DEVICEIP;
import static org.openhab.binding.shelly.internal.ShellyBindingConstants.PROPERTY_SERVICE_NAME;
import static org.openhab.binding.shelly.internal.ShellyDevices.SUPPORTED_THING_TYPES;
import static org.openhab.binding.shelly.internal.util.ShellyUtils.*;
import static org.openhab.core.thing.Thing.PROPERTY_MAC_ADDRESS;

import java.io.IOException;
import java.net.Inet4Address;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

import javax.jmdns.ServiceInfo;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.eclipse.jetty.client.HttpClient;
import org.openhab.binding.shelly.internal.api.ShellyDeviceProfile;
import org.openhab.binding.shelly.internal.config.ShellyBindingConfiguration;
import org.openhab.binding.shelly.internal.config.ShellyBindingRuntimeConfig;
import org.openhab.binding.shelly.internal.handler.ShellyThingInterface;
import org.openhab.binding.shelly.internal.handler.ShellyThingTable;
import org.openhab.binding.shelly.internal.provider.ShellyTranslationProvider;
import org.openhab.core.config.discovery.DiscoveryResult;
import org.openhab.core.config.discovery.mdns.MDNSDiscoveryParticipant;
import org.openhab.core.i18n.LocaleProvider;
import org.openhab.core.io.net.http.HttpClientFactory;
import org.openhab.core.net.NetworkAddressService;
import org.openhab.core.thing.Thing;
import org.openhab.core.thing.ThingRegistry;
import org.openhab.core.thing.ThingStatus;
import org.openhab.core.thing.ThingStatusDetail;
import org.openhab.core.thing.ThingTypeUID;
import org.openhab.core.thing.ThingUID;
import org.osgi.service.cm.Configuration;
import org.osgi.service.cm.ConfigurationAdmin;
import org.osgi.service.component.ComponentContext;
import org.osgi.service.component.annotations.Activate;
import org.osgi.service.component.annotations.Component;
import org.osgi.service.component.annotations.Modified;
import org.osgi.service.component.annotations.Reference;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * This class identifies Shelly devices by their mDNS service information.
 *
 * On discovery result
 * - Extract IPv4 address from ServiceInfo.getInet4Addresses()
 * - Skip the probe for a device that has a Thing, see {@link #createResult(ServiceInfo)}
 * - Read the gen TXT record ("2", "3", "4" → Gen2) and fall back to
 * ShellyDeviceProfile.isGeneration2(serviceName) for older firmware that
 * does not publish the property
 * - Capture a local snapshot of this.bindingConfig (volatile field) to avoid a
 * TOCTOU race with concurrent @Modified callbacks
 * - Probe the device via HTTP to read /shelly or /settings and confirm its type
 * - Call ShellyThingCreator.getThingUID() to map the device type string to a ThingTypeUID
 * - Build and return a DiscoveryResult with the device's IP as deviceIp property
 *
 * @author Markus Michels - Initial contribution
 */
@NonNullByDefault
@Component(service = MDNSDiscoveryParticipant.class)
public class ShellyMDNSDiscoveryParticipant implements MDNSDiscoveryParticipant {

    /**
     * For backwards compatibility with older Gen 1 devices and Gen 2 devices
     * with older firmware versions, <code>_http._tcp.local.</code> is used.
     * Newer firmware versions and Gen2+ devices advertise themselves as
     * <code>_shelly._tcp.local.</code> as well.
     */
    private static final String SERVICE_TYPE = "_http._tcp.local.";

    private final Logger logger = LoggerFactory.getLogger(ShellyMDNSDiscoveryParticipant.class);
    private final ShellyBindingRuntimeConfig bindingConfig;
    private final NetworkAddressService networkAddressService;
    private final ShellyTranslationProvider messages;
    private final ShellyThingTable thingTable;
    private final HttpClient httpClient;
    private final ConfigurationAdmin configurationAdmin;
    private final ThingRegistry thingRegistry;

    private static final Pattern SHELLY_MDNS_IPV4_ADDRESS_PATTERN = Pattern.compile("^\\d{1,3}(\\.\\d{1,3}){3}$");
    private static final String SHELLY_MDNS_MAC_SEPARATOR = ":";
    private static final String SHELLY_MDNS_SERVICE_NAME_SEPARATOR = "-";

    public static final Pattern SHELLY_SERVICE_NAME_PATTERN = Pattern
            .compile("^([a-z0-9]*shelly[a-z0-9]*)-([a-z0-9]+)$", Pattern.CASE_INSENSITIVE);

    public static boolean isValidShellyServiceName(String serviceName) {
        return SHELLY_SERVICE_NAME_PATTERN.matcher(serviceName).matches();
    }

    @Activate
    public ShellyMDNSDiscoveryParticipant(@Reference ConfigurationAdmin configurationAdmin,
            @Reference HttpClientFactory httpClientFactory, @Reference LocaleProvider localeProvider,
            @Reference ShellyTranslationProvider translationProvider, @Reference ShellyThingTable thingTable,
            @Reference NetworkAddressService networkAddressService, @Reference ThingRegistry thingRegistry,
            ComponentContext componentContext) {
        logger.debug("Activating Shelly mDNS discovery service");
        this.configurationAdmin = configurationAdmin;
        this.thingRegistry = thingRegistry;
        this.messages = translationProvider;
        this.httpClient = httpClientFactory.getCommonHttpClient();
        this.thingTable = thingTable;
        this.networkAddressService = networkAddressService;

        ShellyBindingConfiguration rawConfig = ShellyBindingConfiguration
                .fromProperties(componentContext.getProperties());
        bindingConfig = new ShellyBindingRuntimeConfig(rawConfig, -1, networkAddressService);
    }

    @Override
    public Set<ThingTypeUID> getSupportedThingTypeUIDs() {
        return SUPPORTED_THING_TYPES;
    }

    @Override
    public String getServiceType() {
        return SERVICE_TYPE;
    }

    /**
     * Process updates to Binding Config
     *
     * @param componentContext
     */
    @Modified
    protected void modified(final ComponentContext componentContext) {
        logger.debug("Shelly Binding Configuration refreshed");
        ShellyBindingConfiguration rawConfig = ShellyBindingConfiguration
                .fromProperties(componentContext.getProperties());
        bindingConfig.update(rawConfig, networkAddressService);
    }

    /**
     * Devices announce themselves every few seconds. Only a device without a Thing is probed and put into the
     * inbox, a configured device gets no request:
     * <ul>
     * <li>A Thing with a handler at the announced address is notified of the wake-up, see
     * {@link ShellyThingInterface#onDeviceWakeup()}.</li>
     * <li>A Thing with a handler at another address is probed only if it {@link #canMoveToAddress can move} there,
     * to check whether the device moved, see {@link #handleAnnouncement}. Otherwise it is notified of the wake-up
     * like a Thing at the announced address, e.g. for a Pro device announcing the address of its other network
     * interface.</li>
     * <li>A Thing without a handler (disabled or not yet initialized) is left alone, see
     * {@link #hasRegisteredThing}.</li>
     * </ul>
     */
    @Override
    public @Nullable DiscoveryResult createResult(final ServiceInfo service) {
        // Shelly Duo: Name starts with "Shelly" rather than "shelly"
        String serviceName = service.getName().toLowerCase(Locale.ROOT);
        if (!isValidShellyServiceName(serviceName)) {
            return null;
        }

        String address = "";
        Inet4Address[] hostAddresses = service.getInet4Addresses();
        if ((hostAddresses != null) && (hostAddresses.length > 0)) {
            address = substringAfter(hostAddresses[0].toString(), "/");
        }
        if (address.isEmpty()) {
            logger.trace("{}: Shelly device discovered with empty IP address (service-name={})", serviceName, service);
            return null;
        }
        logger.debug("{}: Shelly device discovered: IP address={}", serviceName, address);

        ShellyThingInterface thing = thingTable.findAnnouncedThing(serviceName, address);
        if (thing == null && hasRegisteredThing(serviceName, address)) {
            logger.debug("{}: Device has a Thing without handler (e.g. disabled), skipping probe", serviceName);
            return null;
        }
        if (thing != null && thing.isIdentifiedBy(address)) {
            logger.trace("{}: Device announced the address of its Thing, skipping probe", serviceName);
            thing.onDeviceWakeup();
            return null;
        }
        if (thing != null && !canMoveToAddress(thing, serviceName)) {
            logger.trace("{}: Device announced IP address {}, Thing can't move there, skipping probe", serviceName,
                    address);
            thing.onDeviceWakeup();
            return null;
        }

        @Nullable
        DiscoveryResult result;
        try {
            // Get device settings — capture a consistent local snapshot; @Modified may run concurrently
            ShellyBindingRuntimeConfig cfg = this.bindingConfig;
            Configuration serviceConfig = configurationAdmin.getConfiguration("binding." + BINDING_ID);
            if (serviceConfig.getProperties() != null) {
                ShellyBindingConfiguration rawConfig = ShellyBindingConfiguration
                        .fromProperties(serviceConfig.getProperties());
                cfg = new ShellyBindingRuntimeConfig(rawConfig, -1, networkAddressService);
            }

            String gen = getString(service.getPropertyString("gen"));
            boolean gen2 = "2".equals(gen) || "3".equals(gen) || "4".equals(gen)
                    || ShellyDeviceProfile.isGeneration2(serviceName);
            result = ShellyBasicDiscoveryService.createResult(gen2, serviceName, address, cfg, httpClient, messages,
                    thingTable);
        } catch (IOException e) {
            logger.debug("{}: Exception on processing serviceInfo '{}'", serviceName, service.getNiceTextString(), e);
            return null;
        } catch (IllegalStateException e) {
            // ConfigurationAdmin is unregistered while the framework is shutting down; discovery is moot at this
            // point, so skip this result instead of letting the exception surface as an unhandled ERROR
            logger.debug("{}: Configuration Admin unavailable, skipping discovery result", serviceName);
            return null;
        }

        if (result != null && thing != null) {
            handleAnnouncement(thing, result, address);
        }
        return result;
    }

    /**
     * Check the Thing registry for a Thing of the announced device. It covers a Thing without handler, which is
     * missing in the {@link ShellyThingTable}: a disabled Thing or one whose handler is just being created.
     * <p>
     * The Thing UID can't be derived from the service name reliably: a Thing from a .things file may have any UID,
     * and the thing type may depend on the device mode. So the Thing is matched by its service name property, which
     * the handler stores on its first initialization. A Thing without that property is matched by the device id of
     * its UID (as created by the discovery) or by its configured IP address.
     * <p>
     * A disabled Thing doesn't follow its device to another address, because moving the Thing requires its handler.
     * The device is left alone until the Thing is enabled again.
     */
    private boolean hasRegisteredThing(String serviceName, String address) {
        for (Thing thing : thingRegistry.getAll()) {
            if (BINDING_ID.equals(thing.getThingTypeUID().getBindingId())
                    && isThingOfDevice(thing, serviceName, address)) {
                return true;
            }
        }
        return false;
    }

    static boolean isThingOfDevice(Thing thing, String serviceName, String address) {
        String thingServiceName = getString(thing.getProperties().get(PROPERTY_SERVICE_NAME));
        if (!thingServiceName.isEmpty()) {
            return thingServiceName.equalsIgnoreCase(serviceName);
        }
        return thing.getUID().getId()
                .equalsIgnoreCase(substringAfterLast(serviceName, SHELLY_MDNS_SERVICE_NAME_SEPARATOR))
                || address.equals(thing.getConfiguration().get(CONFIG_DEVICEIP));
    }

    /**
     * A device announcing a new IP address moves its Thing there if the probe result of the new address
     * {@link #isSameDevice matches} the Thing. Otherwise the Thing is notified of the wake-up, a sleeping battery
     * device announces itself each time it wakes up and the Thing decides whether to use this short window for an
     * update.
     *
     * @param thing Thing of the device, configured with another address, which {@link #canMoveToAddress} allows to
     *            move
     * @param result discovery result of the device probed at the announced address
     */
    private void handleAnnouncement(ShellyThingInterface thing, DiscoveryResult result, String address) {
        if (isSameDevice(thing, result)) {
            logger.info("{}: Device moved to IP address {}, updating the Thing configuration", thing.getThingName(),
                    address);
            thing.updateDeviceIp(address);
            return;
        }
        logger.debug("{}: Device announced IP address {}, which differs from the Thing configuration",
                thing.getThingName(), address);
        thing.onDeviceWakeup();
    }

    /**
     * Check whether the Thing may follow its device to an announced address: the announcement must match the
     * Thing's service name, the Thing must be configured with a plain IP address and must have lost the connection
     * to it. Battery devices qualify at once, because they announce themselves only while awake. A Thing without MAC
     * address property can't move, because {@link #isSameDevice} can't match it.
     * <p>
     * The device is probed at the announced address only if this method allows a move.
     */
    static boolean canMoveToAddress(ShellyThingInterface thing, String serviceName) {
        if (!serviceName.equalsIgnoreCase(thing.getApiConfig().getRealm())
                || !SHELLY_MDNS_IPV4_ADDRESS_PATTERN.matcher(thing.getThingConfig().getDeviceIp()).matches()
                || normalizeMac(thing.getProperty(PROPERTY_MAC_ADDRESS)).isEmpty()) {
            return false;
        }
        return thing.getProfile().hasBattery || (thing.getThingStatus() == ThingStatus.OFFLINE
                && thing.getThingStatusDetail() == ThingStatusDetail.COMMUNICATION_ERROR);
    }

    /**
     * Check whether the device probed at the announced address is the device of the Thing: it must be the same
     * model (thing type) and report the MAC address of the Thing.
     */
    static boolean isSameDevice(ShellyThingInterface thing, DiscoveryResult result) {
        String thingMac = normalizeMac(thing.getProperty(PROPERTY_MAC_ADDRESS));
        String deviceMac = result.getProperties().get(PROPERTY_MAC_ADDRESS) instanceof String mac ? normalizeMac(mac)
                : "";
        return !thingMac.isEmpty() && thingMac.equals(deviceMac)
                && thing.getThing().getThingTypeUID().equals(result.getThingTypeUID());
    }

    private static String normalizeMac(String mac) {
        return mac.replace(SHELLY_MDNS_MAC_SEPARATOR, "").toLowerCase(Locale.ROOT);
    }

    @Override
    public @Nullable ThingUID getThingUID(ServiceInfo service) {
        logger.trace("ServiceInfo {}", service);
        String serviceName = service.getName();
        if (serviceName == null) {
            return null;
        }
        if (!isValidShellyServiceName(serviceName)) {
            logger.debug("{} is not a valid Shelly service name", serviceName);
            return null;
        }
        return ShellyThingCreator.getThingUID(serviceName);
    }
}
