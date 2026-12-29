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
package org.openhab.binding.xsense.internal.handler;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jetty.client.ContentResponse;
import org.eclipse.jetty.client.HttpClient;
import org.eclipse.jetty.client.Request;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.openhab.binding.xsense.internal.XSenseBindingConstants;
import org.openhab.binding.xsense.internal.config.XSenseBindingConfiguration;
import org.openhab.core.config.core.Configuration;
import org.openhab.core.i18n.LocaleProvider;
import org.openhab.core.i18n.TranslationProvider;
import org.openhab.core.thing.Bridge;
import org.openhab.core.thing.ThingStatus;
import org.openhab.core.thing.ThingStatusDetail;
import org.openhab.core.thing.ThingStatusInfo;
import org.openhab.core.thing.binding.ThingHandlerCallback;
import org.openhab.core.thing.binding.builder.BridgeBuilder;

/**
 * Tests that the {@link XSenseAccountHandler} recovers from malformed cloud responses, using scripted HTTP responses.
 *
 * @author Andreas Rothstein - Initial contribution
 */
@NonNullByDefault
public class XSenseAccountHandlerTest {

    private static final long TIMEOUT_MS = 10000;
    private static final String CLIENT_INFO = """
            {"reCode":200,"reData":{"clientId":"cid","clientSecret":"AAECA215c2VjcmV0/w==",
             "cgtRegion":"us-east-1","userPoolId":"us-east-1_pool"}}
            """;
    private static final String CHALLENGE = """
            {"ChallengeName":"PASSWORD_VERIFIER","ChallengeParameters":{"USERNAME":"user-id","USER_ID_FOR_SRP":"user-id",
             "SALT":"a1b2c3d4e5f6","SRP_B":"%s","SECRET_BLOCK":"c2VjcmV0LWJsb2Nr"}}
            """;
    private static final String TOKENS = """
            {"AuthenticationResult":{"AccessToken":"token","RefreshToken":"refresh","ExpiresIn":3600}}
            """;

    private final HttpClient httpClient = mock(HttpClient.class);
    private final Request request = mock(Request.class, RETURNS_SELF);
    private final ThingHandlerCallback callback = mock(ThingHandlerCallback.class);
    private final List<ThingStatusInfo> statuses = new CopyOnWriteArrayList<>();
    private final XSenseBindingConfiguration bindingConfig = new XSenseBindingConfiguration();
    private final Bridge bridge = BridgeBuilder.create(XSenseBindingConstants.THING_TYPE_ACCOUNT, "test")
            .withConfiguration(new Configuration(Map.of("email", "user@example.com", "password", "pw"))).build();
    private final XSenseAccountHandler handler = new XSenseAccountHandler(bridge, httpClient, () -> bindingConfig,
            mock(TranslationProvider.class), mock(LocaleProvider.class));

    @BeforeEach
    public void setUp() {
        bindingConfig.refreshInterval = 1;
        when(httpClient.newRequest(anyString())).thenReturn(request);
        doAnswer(invocation -> statuses.add(invocation.getArgument(1))).when(callback).statusUpdated(any(), any());
        handler.setCallback(callback);
    }

    @AfterEach
    public void tearDown() {
        handler.dispose();
    }

    private static ContentResponse response(String content) {
        ContentResponse response = mock(ContentResponse.class);
        when(response.getStatus()).thenReturn(200);
        when(response.getContentAsString()).thenReturn(content);
        return response;
    }

    private static String houses(String json) {
        return "{\"reCode\":200,\"reData\":" + json + "}";
    }

    private boolean reached(ThingStatus status, ThingStatusDetail detail) {
        return statuses.stream().anyMatch(info -> info.getStatus() == status && info.getStatusDetail() == detail);
    }

    private void assertReached(ThingStatus status, ThingStatusDetail detail) throws InterruptedException {
        long deadline = System.currentTimeMillis() + TIMEOUT_MS;
        while (!reached(status, detail) && System.currentTimeMillis() < deadline) {
            Thread.sleep(20);
        }
        assertTrue(reached(status, detail), statuses.toString());
    }

    @Test
    public void malformedChallengeIsACommunicationErrorNotAConfigurationError() throws Exception {
        ContentResponse clientInfo = response(CLIENT_INFO);
        ContentResponse challenge = response(CHALLENGE.formatted("not-hex"));
        when(request.send()).thenReturn(clientInfo, challenge);

        handler.initialize();

        assertReached(ThingStatus.OFFLINE, ThingStatusDetail.COMMUNICATION_ERROR);
        assertFalse(reached(ThingStatus.OFFLINE, ThingStatusDetail.CONFIGURATION_ERROR));
    }

    @Test
    public void pollingContinuesAfterAnUnexpectedInventory() throws Exception {
        ContentResponse clientInfo = response(CLIENT_INFO);
        ContentResponse challenge = response(CHALLENGE.formatted("5a7b9c1d3e5f7a9b"));
        ContentResponse tokens = response(TOKENS);
        ContentResponse unexpected = response(houses("[null]"));
        ContentResponse valid = response(houses("[]"));
        when(request.send()).thenReturn(clientInfo, challenge, tokens, unexpected, valid);

        handler.initialize();

        assertReached(ThingStatus.OFFLINE, ThingStatusDetail.COMMUNICATION_ERROR);
        assertReached(ThingStatus.ONLINE, ThingStatusDetail.NONE);
    }
}
