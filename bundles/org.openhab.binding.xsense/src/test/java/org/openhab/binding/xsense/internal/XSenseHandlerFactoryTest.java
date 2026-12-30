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
package org.openhab.binding.xsense.internal;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.*;

import java.util.HashMap;
import java.util.Map;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jetty.client.HttpClient;
import org.junit.jupiter.api.Test;
import org.mockito.MockedConstruction;
import org.openhab.binding.xsense.internal.handler.XSenseAccountHandler;
import org.openhab.core.i18n.LocaleProvider;
import org.openhab.core.i18n.TranslationProvider;
import org.openhab.core.io.net.http.HttpClientFactory;
import org.openhab.core.thing.binding.builder.BridgeBuilder;

/**
 * Tests that the {@link XSenseHandlerFactory} passes changes of the binding configuration to the existing accounts.
 *
 * @author Markus Michels - Initial contribution
 */
@NonNullByDefault
public class XSenseHandlerFactoryTest {

    @Test
    public void changedBindingConfigurationReachesEveryAccount() {
        HttpClientFactory httpClientFactory = mock(HttpClientFactory.class);
        when(httpClientFactory.getCommonHttpClient()).thenReturn(mock(HttpClient.class));
        Map<String, Object> properties = new HashMap<>(Map.of("mqttHost", "broker"));
        XSenseHandlerFactory factory = new XSenseHandlerFactory(httpClientFactory, mock(TranslationProvider.class),
                mock(LocaleProvider.class), properties);
        try (MockedConstruction<XSenseAccountHandler> accounts = mockConstruction(XSenseAccountHandler.class)) {
            for (String id : new String[] { "a1", "a2" }) {
                factory.createHandler(BridgeBuilder.create(XSenseBindingConstants.THING_TYPE_ACCOUNT, id).build());
            }
            assertEquals(2, accounts.constructed().size());

            properties.put("refreshInterval", 60);
            factory.modified(properties);
            for (XSenseAccountHandler account : accounts.constructed()) {
                verify(account).defaultRefreshIntervalChanged();
                verify(account, never()).localMqttConfigurationChanged();
            }

            properties.put("mqttPassword", "changed");
            factory.modified(properties);
            for (XSenseAccountHandler account : accounts.constructed()) {
                verify(account).defaultRefreshIntervalChanged();
                verify(account).localMqttConfigurationChanged();
            }
        }
    }
}
