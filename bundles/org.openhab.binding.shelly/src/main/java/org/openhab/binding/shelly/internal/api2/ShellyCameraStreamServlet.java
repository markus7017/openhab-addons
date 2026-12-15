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

import static org.openhab.binding.shelly.internal.ShellyBindingConstants.SHELLY_CAMERA_STREAM_URI;
import static org.openhab.binding.shelly.internal.handler.component.ShellyComponentCameraStream.*;
import static org.openhab.binding.shelly.internal.util.ShellyUtils.getString;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Base64;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.eclipse.jetty.http.HttpHeader;
import org.openhab.binding.shelly.internal.api.ShellyApiException;
import org.openhab.binding.shelly.internal.handler.ShellyCameraHandler;
import org.openhab.binding.shelly.internal.handler.ShellyThingInterface;
import org.openhab.binding.shelly.internal.handler.ShellyThingTable;
import org.openhab.binding.shelly.internal.handler.component.ShellyComponentCameraStream;
import org.openhab.core.thing.ThingStatus;
import org.osgi.service.component.annotations.Activate;
import org.osgi.service.component.annotations.Component;
import org.osgi.service.component.annotations.ConfigurationPolicy;
import org.osgi.service.component.annotations.Reference;
import org.osgi.service.servlet.whiteboard.propertytypes.HttpWhiteboardServletName;
import org.osgi.service.servlet.whiteboard.propertytypes.HttpWhiteboardServletPattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import jakarta.servlet.Servlet;
import jakarta.servlet.http.HttpServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

/**
 * The {@link ShellyCameraStreamServlet} relays the WebRTC signaling between a browser and a Shelly Camera, so the
 * Main UI video widget (player type webrtc) shows the live view without exposing the device or its credentials.
 * <p>
 * {@code POST /shelly/camera/<token>/<stream>} takes the browser's SDP offer, either as form field {@code data}
 * (base64, as sent by the Main UI) or as raw {@code application/sdp} body, and returns the device's SDP answer in
 * the same encoding.
 *
 * @author Markus Michels - Initial contribution
 */
@NonNullByDefault
@Component(service = Servlet.class, configurationPolicy = ConfigurationPolicy.OPTIONAL)
@HttpWhiteboardServletName(SHELLY_CAMERA_STREAM_URI)
@HttpWhiteboardServletPattern(SHELLY_CAMERA_STREAM_URI + "/*")
public class ShellyCameraStreamServlet extends HttpServlet {
    private static final long serialVersionUID = 4710553118221207427L;
    private static final int SHELLY_CAM_MAX_OFFER_SIZE = 64 * 1024;
    private static final int SHELLY_CAM_MAX_ENCODED_OFFER_SIZE = (SHELLY_CAM_MAX_OFFER_SIZE + 2) / 3 * 4; // Base64
    private static final String SHELLY_CAM_CONTENT_TYPE_SDP = "application/sdp";
    private static final String SHELLY_CAM_CONTENT_TYPE_TEXT = "text/plain";
    private static final String SHELLY_CAM_CACHE_CONTROL_NO_STORE = "no-store";
    private static final String SHELLY_CAM_PARAM_OFFER = "data";
    private static final String SHELLY_CAM_SDP_VERSION_PREFIX = "v=0";

    private final Logger logger = LoggerFactory.getLogger(ShellyCameraStreamServlet.class);
    private final ShellyThingTable thingTable;

    @Activate
    public ShellyCameraStreamServlet(@Reference ShellyThingTable thingTable) {
        this.thingTable = thingTable;
    }

    @Override
    protected void doPost(@Nullable HttpServletRequest request, @Nullable HttpServletResponse response)
            throws IOException {
        if (request == null || response == null) {
            return;
        }

        response.setHeader(HttpHeader.CACHE_CONTROL.asString(), SHELLY_CAM_CACHE_CONTROL_NO_STORE);
        String[] path = getString(request.getPathInfo()).split("/");
        int stream = path.length == 3 ? getStream(path[2]) : -1;
        ShellyThingInterface camera = stream >= 0 ? findCamera(path[1]) : null;
        if (camera == null) {
            response.sendError(HttpServletResponse.SC_NOT_FOUND);
            return;
        }
        // the URL is published while the Thing initializes, so only reject a camera that is offline
        if (camera.getThingStatus() == ThingStatus.OFFLINE) {
            response.sendError(HttpServletResponse.SC_SERVICE_UNAVAILABLE, "Camera is offline");
            return;
        }

        String encoded = request.getParameter(SHELLY_CAM_PARAM_OFFER);
        String offer;
        try {
            offer = encoded != null ? decodeOffer(encoded) : readOffer(request.getInputStream());
        } catch (IllegalArgumentException e) {
            response.sendError(HttpServletResponse.SC_BAD_REQUEST, "Invalid SDP offer");
            return;
        }
        if (!offer.startsWith(SHELLY_CAM_SDP_VERSION_PREFIX)) {
            response.sendError(HttpServletResponse.SC_BAD_REQUEST, "Invalid SDP offer");
            return;
        }

        String answer;
        try {
            answer = ShellyComponentCameraStream.getAnswer(camera, stream, offer);
        } catch (ShellyApiException e) {
            // e.g. privacy mode or streamer not running
            logger.debug("{}: WebRTC session could not be established: {}", camera.getThingName(), e.toString());
            response.sendError(HttpServletResponse.SC_BAD_GATEWAY, "Camera did not answer the offer");
            return;
        }

        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        if (encoded != null) {
            response.setContentType(SHELLY_CAM_CONTENT_TYPE_TEXT);
            response.getWriter().write(Base64.getEncoder().encodeToString(answer.getBytes(StandardCharsets.UTF_8)));
        } else {
            response.setStatus(HttpServletResponse.SC_CREATED);
            response.setContentType(SHELLY_CAM_CONTENT_TYPE_SDP);
            response.getWriter().write(answer);
        }
    }

    private @Nullable ShellyThingInterface findCamera(String token) {
        for (ShellyThingInterface thing : thingTable.getAll().values()) {
            if (thing instanceof ShellyCameraHandler camera && !camera.isStopping()
                    && matches(camera.getStreamToken(), token)) {
                return camera;
            }
        }
        return null;
    }

    private static int getStream(String stream) {
        if (Integer.toString(SHELLY_CAM_STREAM_MAIN).equals(stream)) {
            return SHELLY_CAM_STREAM_MAIN;
        }
        if (Integer.toString(SHELLY_CAM_STREAM_SUB).equals(stream)) {
            return SHELLY_CAM_STREAM_SUB;
        }
        return -1;
    }

    private static String decodeOffer(String encoded) {
        if (encoded.length() > SHELLY_CAM_MAX_ENCODED_OFFER_SIZE) {
            throw new IllegalArgumentException("SDP offer too large");
        }
        return new String(Base64.getDecoder().decode(encoded), StandardCharsets.UTF_8);
    }

    private static String readOffer(InputStream input) throws IOException {
        byte[] body = input.readNBytes(SHELLY_CAM_MAX_OFFER_SIZE + 1);
        if (body.length > SHELLY_CAM_MAX_OFFER_SIZE) {
            throw new IllegalArgumentException("SDP offer too large");
        }
        return new String(body, StandardCharsets.UTF_8);
    }
}
