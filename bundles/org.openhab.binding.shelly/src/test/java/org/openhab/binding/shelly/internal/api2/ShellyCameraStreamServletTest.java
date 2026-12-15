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
package org.openhab.binding.shelly.internal.api2;

import static org.hamcrest.CoreMatchers.*;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.Map;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.openhab.binding.shelly.internal.api.ShellyApiException;
import org.openhab.binding.shelly.internal.api2.dto.ShellyStreamerJsonDTO.Shelly2StreamerAnswer;
import org.openhab.binding.shelly.internal.api2.dto.ShellyStreamerJsonDTO.Shelly2StreamerGetAnswerParams;
import org.openhab.binding.shelly.internal.handler.ShellyCameraHandler;
import org.openhab.binding.shelly.internal.handler.ShellyThingTable;
import org.openhab.core.thing.ThingStatus;

import jakarta.servlet.ReadListener;
import jakarta.servlet.ServletInputStream;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

/**
 * @author Markus Michels - Initial contribution
 */
@NonNullByDefault
@SuppressWarnings("null")
public class ShellyCameraStreamServletTest {
    private static final String SHELLY_CAM_TOKEN = "Xk3vR9tQ2mLpW7sZ";
    private static final String SHELLY_CAM_OFFER = "v=0\r\no=- 1 2 IN IP4 127.0.0.1\r\n";
    private static final String SHELLY_CAM_ANSWER = "v=0\r\no=rtc 3 0 IN IP4 127.0.0.1\r\n";

    private final Shelly2ApiRpc api = mock(Shelly2ApiRpc.class);
    private final ShellyCameraHandler camera = mock(ShellyCameraHandler.class);
    private final ShellyCameraStreamServlet servlet = newServlet();
    private final HttpServletResponse response = mock(HttpServletResponse.class);
    private final StringWriter body = new StringWriter();

    @BeforeEach
    void setUp() throws Exception {
        when(response.getWriter()).thenReturn(new PrintWriter(body));
        Shelly2StreamerAnswer answer = new Shelly2StreamerAnswer();
        answer.sdp = SHELLY_CAM_ANSWER;
        when(api.apiRequest(anyString(), any(), eq(Shelly2StreamerAnswer.class))).thenReturn(answer);
    }

    @Test
    void base64OfferReturnsBase64Answer() throws Exception {
        servlet.doPost(formRequest("/" + SHELLY_CAM_TOKEN + "/0", encode(SHELLY_CAM_OFFER)), response);

        assertThat(new String(Base64.getDecoder().decode(body.toString()), StandardCharsets.UTF_8),
                is(SHELLY_CAM_ANSWER));
        verify(response, never()).sendError(anyInt(), anyString());
        verify(response).setHeader("Cache-Control", "no-store");
        verify(api).apiRequest(eq("Streamer.GetAnswer"),
                argThat(p -> p instanceof Shelly2StreamerGetAnswerParams params && SHELLY_CAM_OFFER.equals(params.sdp)
                        && Integer.valueOf(0).equals(params.streamId) && params.iceServers != null
                        && params.iceServers.isEmpty()),
                eq(Shelly2StreamerAnswer.class));
    }

    @Test
    void rawOfferReturnsSdpAnswerForSubStream() throws Exception {
        servlet.doPost(rawRequest("/" + SHELLY_CAM_TOKEN + "/1", SHELLY_CAM_OFFER), response);

        assertThat(body.toString(), is(SHELLY_CAM_ANSWER));
        verify(response).setStatus(HttpServletResponse.SC_CREATED);
        verify(response).setContentType("application/sdp");
        verify(api).apiRequest(anyString(), argThat(
                p -> p instanceof Shelly2StreamerGetAnswerParams params && Integer.valueOf(1).equals(params.streamId)),
                any());
    }

    @Test
    void unknownTokenIsNotFound() throws Exception {
        servlet.doPost(formRequest("/wrong-token/0", encode(SHELLY_CAM_OFFER)), response);

        verify(response).sendError(HttpServletResponse.SC_NOT_FOUND);
        verifyNoInteractions(api);
    }

    @Test
    void disabledCameraIsNotFound() throws Exception {
        when(camera.isStopping()).thenReturn(true);

        servlet.doPost(formRequest("/" + SHELLY_CAM_TOKEN + "/0", encode(SHELLY_CAM_OFFER)), response);

        verify(response).sendError(HttpServletResponse.SC_NOT_FOUND);
        verifyNoInteractions(api);
    }

    @Test
    void unknownStreamIsNotFound() throws Exception {
        servlet.doPost(formRequest("/" + SHELLY_CAM_TOKEN + "/2", encode(SHELLY_CAM_OFFER)), response);

        verify(response).sendError(HttpServletResponse.SC_NOT_FOUND);
        verifyNoInteractions(api);
    }

    @Test
    void missingPathIsNotFound() throws Exception {
        servlet.doPost(formRequest(null, encode(SHELLY_CAM_OFFER)), response);

        verify(response).sendError(HttpServletResponse.SC_NOT_FOUND);
    }

    @Test
    void invalidOfferIsRejected() throws Exception {
        servlet.doPost(formRequest("/" + SHELLY_CAM_TOKEN + "/0", "not base64!"), response);
        servlet.doPost(formRequest("/" + SHELLY_CAM_TOKEN + "/0", encode("hello")), response);

        verify(response, times(2)).sendError(eq(HttpServletResponse.SC_BAD_REQUEST), anyString());
        verifyNoInteractions(api);
    }

    @Test
    void oversizedOfferIsRejected() throws Exception {
        servlet.doPost(rawRequest("/" + SHELLY_CAM_TOKEN + "/0", SHELLY_CAM_OFFER + "a".repeat(64 * 1024)), response);

        verify(response).sendError(eq(HttpServletResponse.SC_BAD_REQUEST), anyString());
        verifyNoInteractions(api);
    }

    @Test
    void oversizedFormOfferIsRejected() throws Exception {
        servlet.doPost(formRequest("/" + SHELLY_CAM_TOKEN + "/0", encode(SHELLY_CAM_OFFER + "a".repeat(64 * 1024))),
                response);

        verify(response).sendError(eq(HttpServletResponse.SC_BAD_REQUEST), anyString());
        verifyNoInteractions(api);
    }

    @Test
    void offlineCameraIsUnavailable() throws Exception {
        when(camera.getThingStatus()).thenReturn(ThingStatus.OFFLINE);

        servlet.doPost(formRequest("/" + SHELLY_CAM_TOKEN + "/0", encode(SHELLY_CAM_OFFER)), response);

        verify(response).sendError(eq(HttpServletResponse.SC_SERVICE_UNAVAILABLE), anyString());
        verify(response).setHeader("Cache-Control", "no-store");
        verifyNoInteractions(api);
    }

    @Test
    void initializingCameraAcceptsOffer() throws Exception {
        when(camera.getThingStatus()).thenReturn(ThingStatus.UNKNOWN);

        servlet.doPost(rawRequest("/" + SHELLY_CAM_TOKEN + "/0", SHELLY_CAM_OFFER), response);

        assertThat(body.toString(), is(SHELLY_CAM_ANSWER));
        verify(response, never()).sendError(anyInt(), anyString());
    }

    @Test
    void deviceErrorIsBadGateway() throws Exception {
        when(api.apiRequest(anyString(), any(), eq(Shelly2StreamerAnswer.class)))
                .thenThrow(new ShellyApiException("privacy mode"));

        servlet.doPost(formRequest("/" + SHELLY_CAM_TOKEN + "/0", encode(SHELLY_CAM_OFFER)), response);

        verify(response).sendError(eq(HttpServletResponse.SC_BAD_GATEWAY), anyString());
    }

    private ShellyCameraStreamServlet newServlet() {
        when(camera.getStreamToken()).thenReturn(SHELLY_CAM_TOKEN);
        when(camera.getThingStatus()).thenReturn(ThingStatus.ONLINE);
        when(camera.getApi()).thenReturn(api);
        when(camera.getThingName()).thenReturn("shellycamera-test");
        ShellyThingTable thingTable = mock(ShellyThingTable.class);
        when(thingTable.getAll()).thenReturn(Map.of("shellycamera-test", camera));
        return new ShellyCameraStreamServlet(thingTable);
    }

    private static String encode(String value) {
        return Base64.getEncoder().encodeToString(value.getBytes(StandardCharsets.UTF_8));
    }

    private static HttpServletRequest formRequest(@Nullable String path, String data) {
        HttpServletRequest request = mock(HttpServletRequest.class);
        when(request.getPathInfo()).thenReturn(path);
        when(request.getParameter("data")).thenReturn(data);
        return request;
    }

    private static HttpServletRequest rawRequest(String path, String sdp) throws IOException {
        HttpServletRequest request = mock(HttpServletRequest.class);
        when(request.getPathInfo()).thenReturn(path);
        ByteArrayInputStream input = new ByteArrayInputStream(sdp.getBytes(StandardCharsets.UTF_8));
        when(request.getInputStream()).thenReturn(new ServletInputStream() {
            @Override
            public int read() {
                return input.read();
            }

            @Override
            public boolean isFinished() {
                return input.available() == 0;
            }

            @Override
            public boolean isReady() {
                return true;
            }

            @Override
            public void setReadListener(@Nullable ReadListener readListener) {
            }
        });
        return request;
    }
}
