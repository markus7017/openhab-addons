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
package org.openhab.binding.shelly.internal.handler;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.openhab.binding.shelly.internal.ShellyBindingConstants.CONFIG_DEVICEIP;
import static org.openhab.binding.shelly.internal.ShellyDevices.THING_TYPE_SHELLYPLUS1PM;

import java.lang.reflect.Field;
import java.util.List;
import java.util.Map;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.openhab.binding.shelly.internal.api.ShellyDeviceProfile;
import org.openhab.binding.shelly.internal.config.ShellyThingConfiguration;
import org.openhab.core.config.core.Configuration;
import org.openhab.core.config.core.validation.ConfigValidationException;
import org.openhab.core.i18n.TranslationProvider;
import org.openhab.core.thing.Thing;
import org.osgi.framework.Bundle;
import org.slf4j.LoggerFactory;

/**
 * @author Markus Michels - Initial contribution
 */
@NonNullByDefault({})
@SuppressWarnings({ "null", "unchecked" })
class ShellyBaseHandlerDeviceIpTest {

    private static final String UPDATE_INTERVAL = "updateInterval";
    private static final String NEW_IP = "192.168.1.30";

    @Test
    void moveKeepsAllOtherConfigParameters() throws Exception {
        ShellyBaseHandler handler = buildHandler();
        doNothing().when(handler).handleConfigurationUpdate(anyMap());

        handler.updateDeviceIp(NEW_IP);

        ArgumentCaptor<Map<String, Object>> captor = ArgumentCaptor.forClass(Map.class);
        verify(handler).handleConfigurationUpdate(captor.capture());
        assertEquals(NEW_IP, captor.getValue().get(CONFIG_DEVICEIP));
        assertEquals(60, ((Number) captor.getValue().get(UPDATE_INTERVAL)).intValue());
    }

    @Test
    void rejectedConfigurationDoesNotEscapeToDiscovery() throws Exception {
        ShellyBaseHandler handler = buildHandler();
        doThrow(new ConfigValidationException(mock(Bundle.class), mock(TranslationProvider.class), List.of()))
                .when(handler).handleConfigurationUpdate(anyMap());

        assertDoesNotThrow(() -> handler.updateDeviceIp(NEW_IP));
    }

    private ShellyBaseHandler buildHandler() throws Exception {
        ShellyBaseHandler handler = mock(ShellyBaseHandler.class, CALLS_REAL_METHODS);
        ShellyDeviceProfile profile = new ShellyDeviceProfile(THING_TYPE_SHELLYPLUS1PM);
        profile.alwaysOn = true;
        Thing thing = mock(Thing.class);
        when(thing.getConfiguration()).thenReturn(
                new Configuration(Map.of(CONFIG_DEVICEIP, "192.168.1.20", UPDATE_INTERVAL, Integer.valueOf(60))));

        setField(handler, "logger", LoggerFactory.getLogger(ShellyBaseHandler.class));
        setField(handler, "thing", thing);
        setField(handler, "config", mock(ShellyThingConfiguration.class));
        handler.profile = profile;
        return handler;
    }

    private static void setField(Object target, String fieldName, Object value) throws Exception {
        for (Class<?> c = target.getClass(); c != null; c = c.getSuperclass()) {
            for (Field f : List.of(c.getDeclaredFields())) {
                if (f.getName().equals(fieldName)) {
                    f.setAccessible(true);
                    f.set(target, value);
                    return;
                }
            }
        }
        throw new NoSuchFieldException(fieldName);
    }
}
