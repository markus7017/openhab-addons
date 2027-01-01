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

import static org.mockito.Mockito.*;
import static org.openhab.binding.shelly.internal.ShellyBindingConstants.CONFIG_DEVICEIP;

import java.lang.reflect.Field;
import java.util.Map;
import java.util.concurrent.ScheduledExecutorService;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.openhab.binding.shelly.internal.config.ShellyThingConfiguration;
import org.openhab.core.config.core.Configuration;

@NonNullByDefault({})
@SuppressWarnings("null")
class ShellyBaseHandlerUpdateDeviceIpTest {

    private static final String OLD_IP_ADDRESS = "192.168.1.10";
    private static final String NEW_IP_ADDRESS = "192.168.1.17";

    @Test
    void updateDeviceIpUpdatesConfigurationOnScheduler() throws Exception {
        ScheduledExecutorService scheduler = mock(ScheduledExecutorService.class);
        ShellyBaseHandler handler = buildHandler(scheduler, false);

        handler.updateDeviceIp(NEW_IP_ADDRESS);

        verify(handler, never()).handleConfigurationUpdate(anyMap());
        runScheduledJob(scheduler);
        verify(handler).handleConfigurationUpdate(Map.of(CONFIG_DEVICEIP, NEW_IP_ADDRESS));
    }

    @Test
    void updateDeviceIpIgnoresConfiguredAddress() throws Exception {
        ScheduledExecutorService scheduler = mock(ScheduledExecutorService.class);
        ShellyBaseHandler handler = buildHandler(scheduler, false);

        handler.updateDeviceIp(OLD_IP_ADDRESS);

        runScheduledJob(scheduler);
        verify(handler, never()).handleConfigurationUpdate(anyMap());
    }

    @Test
    void updateDeviceIpIgnoresStoppingHandler() throws Exception {
        ScheduledExecutorService scheduler = mock(ScheduledExecutorService.class);
        ShellyBaseHandler handler = buildHandler(scheduler, true);

        handler.updateDeviceIp(NEW_IP_ADDRESS);

        runScheduledJob(scheduler);
        verify(handler, never()).handleConfigurationUpdate(anyMap());
    }

    private static void runScheduledJob(ScheduledExecutorService scheduler) {
        ArgumentCaptor<Runnable> job = ArgumentCaptor.forClass(Runnable.class);
        verify(scheduler).execute(job.capture());
        job.getValue().run();
    }

    private static ShellyBaseHandler buildHandler(ScheduledExecutorService scheduler, boolean stopping)
            throws Exception {
        ShellyBaseHandler handler = mock(ShellyBaseHandler.class, CALLS_REAL_METHODS);
        handler.config = new Configuration(Map.of(CONFIG_DEVICEIP, OLD_IP_ADDRESS)).as(ShellyThingConfiguration.class);
        setField(handler, "scheduler", scheduler);
        setField(handler, "stopping", stopping);
        doNothing().when(handler).handleConfigurationUpdate(anyMap());
        return handler;
    }

    private static void setField(Object target, String fieldName, Object value) throws Exception {
        for (Class<?> c = target.getClass(); c != null; c = c.getSuperclass()) {
            try {
                Field f = c.getDeclaredField(fieldName);
                f.setAccessible(true);
                f.set(target, value);
                return;
            } catch (NoSuchFieldException e) {
                continue;
            }
        }
        throw new NoSuchFieldException(fieldName);
    }
}
