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

import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.openhab.binding.shelly.internal.ShellyDevices.THING_TYPE_SHELLYPLUS1PM;

import java.lang.reflect.Field;
import java.util.List;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.openhab.binding.shelly.internal.api.ShellyApiException;
import org.openhab.binding.shelly.internal.api.ShellyApiInterface;
import org.openhab.binding.shelly.internal.api.ShellyApiResult;
import org.openhab.binding.shelly.internal.api.ShellyDeviceProfile;
import org.openhab.core.thing.Thing;
import org.openhab.core.thing.ThingStatusDetail;
import org.slf4j.LoggerFactory;

/**
 * @author Markus Michels - Initial contribution
 */
@NonNullByDefault({})
@SuppressWarnings("null")
class ShellyBaseHandlerInitRetryTest {

    @Test
    void httpErrorDuringInitKeepsRetrying() throws Exception {
        ShellyBaseHandler handler = runInitJobFailingWith(httpError(404));

        verify(handler).startUpdateJob();
    }

    @Test
    void invalidJsonDuringInitKeepsRetrying() throws Exception {
        ShellyBaseHandler handler = runInitJobFailingWith(
                new ShellyApiException("Unable to create object of type Shelly2DeviceStatus"));

        verify(handler).startUpdateJob();
    }

    @Test
    void authErrorDuringInitDoesNotRetry() throws Exception {
        ShellyBaseHandler handler = runInitJobFailingWith(httpError(401));

        verify(handler, never()).startUpdateJob();
    }

    private static ShellyApiException httpError(int httpCode) {
        return new ShellyApiException(new ShellyApiResult("GET", "http://192.168.1.20/shelly", "", httpCode, "", null));
    }

    private ShellyBaseHandler runInitJobFailingWith(ShellyApiException error) throws Exception {
        ShellyBaseHandler handler = mock(ShellyBaseHandler.class, CALLS_REAL_METHODS);
        ScheduledExecutorService scheduler = mock(ScheduledExecutorService.class);
        setField(handler, "logger", LoggerFactory.getLogger(ShellyBaseHandler.class));
        setField(handler, "scheduler", scheduler);
        setField(handler, "api", mock(ShellyApiInterface.class));
        Thing thing = mock(Thing.class);
        when(thing.getThingTypeUID()).thenReturn(THING_TYPE_SHELLYPLUS1PM);
        setField(handler, "thing", thing);
        handler.profile = new ShellyDeviceProfile(THING_TYPE_SHELLYPLUS1PM);
        doReturn(true).when(handler).initializeThingConfig();
        doThrow(error).when(handler).initializeThing();
        doNothing().when(handler).setThingOfflineAndDisconnect(any(ThingStatusDetail.class), anyString(), any());
        doNothing().when(handler).startUpdateJob();

        handler.initialize();

        ArgumentCaptor<Runnable> initJob = ArgumentCaptor.forClass(Runnable.class);
        verify(scheduler).schedule(initJob.capture(), anyLong(), any(TimeUnit.class));
        initJob.getValue().run();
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
