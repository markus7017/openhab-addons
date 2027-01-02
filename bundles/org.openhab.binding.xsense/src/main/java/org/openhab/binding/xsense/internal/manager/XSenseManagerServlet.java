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
package org.openhab.binding.xsense.internal.manager;

import static org.openhab.binding.xsense.internal.XSenseBindingConstants.*;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.eclipse.jetty.http.HttpHeader;
import org.eclipse.jetty.http.HttpMethod;
import org.openhab.binding.xsense.internal.api.XSenseDtoUtil;
import org.openhab.binding.xsense.internal.handler.XSenseAccountHandler;
import org.openhab.binding.xsense.internal.manager.XSenseManagerPage.Row;
import org.openhab.core.io.rest.auth.AuthFilter;
import org.openhab.core.thing.Bridge;
import org.openhab.core.thing.Thing;
import org.openhab.core.thing.ThingRegistry;
import org.openhab.core.thing.ThingStatusDetail;
import org.openhab.core.thing.ThingStatusInfo;
import org.openhab.core.thing.ThingUID;
import org.osgi.service.component.annotations.Activate;
import org.osgi.service.component.annotations.Component;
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
 * The {@link XSenseManagerServlet} serves the X-Sense Manager at /xsense/manager: an overview of
 * all X-Sense things (account → home → station → device tree) with status and core configuration
 * plus rescan/reconnect actions per account. Served on HTTP and HTTPS through the framework,
 * for openHAB administrators only.
 *
 * @author Markus Michels - Initial contribution
 */
@NonNullByDefault
@Component(service = Servlet.class)
@HttpWhiteboardServletName(XSenseManagerServlet.XSENSE_MANAGER_SERVLET_URI)
@HttpWhiteboardServletPattern(XSenseManagerServlet.XSENSE_MANAGER_SERVLET_URI
        + XSenseManagerServlet.XSENSE_MANAGER_WILDCARD)
public class XSenseManagerServlet extends HttpServlet {

    public static final String XSENSE_MANAGER_SERVLET_URI = "/xsense/manager";
    static final String XSENSE_MANAGER_WILDCARD = "/*";
    static final String XSENSE_MANAGER_HEADER_FRAME_OPTIONS = "X-Frame-Options";
    static final String XSENSE_MANAGER_FRAME_OPTIONS_DENY = "DENY";
    static final String XSENSE_MANAGER_PARAM_ACTION = "action";
    static final String XSENSE_MANAGER_PARAM_UID = "uid";
    static final String XSENSE_MANAGER_ACTION_RESCAN = "rescan";
    static final String XSENSE_MANAGER_ACTION_RECONNECT = "reconnect";
    private static final String XSENSE_MANAGER_NO_STORE = "no-store";
    private static final String XSENSE_MANAGER_CONTENT_TYPE = "text/html; charset=utf-8";
    private static final String XSENSE_MANAGER_CONFIG_EMAIL = "email";
    private static final String XSENSE_MANAGER_CONFIG_PASSWORD = "password";
    private static final String XSENSE_MANAGER_CONFIG_ASSIGNMENT = "=";
    private static final String XSENSE_MANAGER_CONFIG_SEPARATOR = ", ";
    private static final String XSENSE_MANAGER_EMPTY = "";
    private static final long serialVersionUID = 1L;

    private final Logger logger = LoggerFactory.getLogger(XSenseManagerServlet.class);
    private final ThingRegistry thingRegistry;
    private final transient XSenseManagerAuth auth;

    @Activate
    public XSenseManagerServlet(@Reference ThingRegistry thingRegistry, @Reference AuthFilter authFilter) {
        this.thingRegistry = thingRegistry;
        this.auth = new XSenseManagerAuth(authFilter);
    }

    @Override
    protected void service(@Nullable HttpServletRequest request, @Nullable HttpServletResponse response)
            throws IOException {
        if (request == null || response == null) {
            return;
        }
        response.setHeader(HttpHeader.CACHE_CONTROL.asString(), XSENSE_MANAGER_NO_STORE);
        response.setHeader(XSENSE_MANAGER_HEADER_FRAME_OPTIONS, XSENSE_MANAGER_FRAME_OPTIONS_DENY);
        if (XSenseManagerAuth.XSENSE_AUTH_LOGIN_URI.equals(request.getRequestURI())) {
            auth.handleLogin(request, response);
            return;
        }
        boolean get = HttpMethod.GET.asString().equals(request.getMethod());
        if (!get && !HttpMethod.POST.asString().equals(request.getMethod())) {
            response.sendError(HttpServletResponse.SC_METHOD_NOT_ALLOWED);
            return;
        }
        String csrfToken = auth.csrfToken(request);
        if (csrfToken == null) {
            if (get) {
                response.sendRedirect(XSenseManagerAuth.XSENSE_AUTH_LOGIN_URI);
            } else {
                response.sendError(HttpServletResponse.SC_UNAUTHORIZED);
            }
        } else if (get) {
            renderPage(response, csrfToken);
        } else if (csrfToken.equals(request.getParameter(XSenseManagerAuth.XSENSE_AUTH_CSRF_PARAMETER))) {
            executeAction(request, response);
        } else {
            response.sendError(HttpServletResponse.SC_FORBIDDEN);
        }
    }

    private void renderPage(HttpServletResponse response, String csrfToken) throws IOException {
        response.setContentType(XSENSE_MANAGER_CONTENT_TYPE);
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        response.getWriter().write(XSenseManagerPage.render(buildRows(), XSENSE_MANAGER_SERVLET_URI, csrfToken));
    }

    private void executeAction(HttpServletRequest request, HttpServletResponse response) {
        String action = request.getParameter(XSENSE_MANAGER_PARAM_ACTION);
        String uid = request.getParameter(XSENSE_MANAGER_PARAM_UID);
        if (action != null && uid != null) {
            Thing thing = findThing(uid);
            if (thing != null && thing.getHandler() instanceof XSenseAccountHandler accountHandler) {
                switch (action) {
                    case XSENSE_MANAGER_ACTION_RESCAN -> accountHandler.requestRefresh();
                    case XSENSE_MANAGER_ACTION_RECONNECT -> accountHandler.reconnect();
                    default -> logger.debug("Unknown manager action {}", action);
                }
            }
        }
        // Redirect so a browser refresh never repeats the action
        response.setStatus(HttpServletResponse.SC_SEE_OTHER);
        response.setHeader(HttpHeader.LOCATION.asString(), XSENSE_MANAGER_SERVLET_URI);
    }

    private @Nullable Thing findThing(String uid) {
        try {
            return thingRegistry.get(new ThingUID(uid));
        } catch (IllegalArgumentException e) {
            logger.debug("Invalid thing UID {} in manager request", uid);
            return null;
        }
    }

    private List<Row> buildRows() {
        List<Row> rows = new ArrayList<>();
        addRows(rows, thingRegistry.stream().filter(thing -> THING_TYPE_ACCOUNT.equals(thing.getThingTypeUID())), 0);
        return rows;
    }

    /**
     * Adds the things sorted by UID, each followed by its children.
     */
    private void addRows(List<Row> rows, Stream<Thing> things, int level) {
        things.sorted(Comparator.comparing(thing -> thing.getUID().getAsString())).forEach(thing -> {
            rows.add(toRow(thing, level));
            if (thing instanceof Bridge bridge) {
                addRows(rows, bridge.getThings().stream(), level + 1);
            }
        });
    }

    private Row toRow(Thing thing, int level) {
        ThingStatusInfo statusInfo = thing.getStatusInfo();
        String detail = statusInfo.getDescription();
        if (detail == null) {
            detail = statusInfo.getStatusDetail() == ThingStatusDetail.NONE ? XSENSE_MANAGER_EMPTY
                    : statusInfo.getStatusDetail().name();
        }
        String label = thing.getLabel();
        String uniqueId = thing.getProperties().getOrDefault(PROPERTY_UNIQUE_ID, XSENSE_MANAGER_EMPTY);
        return new Row(level, thing.getUID().getAsString(), thing.getThingTypeUID().getId(),
                label != null ? label : thing.getUID().getId(), thing.getStatus().name(), detail, configSummary(thing),
                uniqueId, level == 0);
    }

    /**
     * Builds a compact configuration summary; credentials are masked, passwords never shown.
     */
    private static String configSummary(Thing thing) {
        return thing.getConfiguration().getProperties().entrySet().stream()
                .filter(entry -> !XSENSE_MANAGER_CONFIG_PASSWORD.equals(entry.getKey())).map(entry -> {
                    String value = entry.getValue().toString();
                    return entry.getKey() + XSENSE_MANAGER_CONFIG_ASSIGNMENT
                            + (XSENSE_MANAGER_CONFIG_EMAIL.equals(entry.getKey()) ? XSenseDtoUtil.maskEmail(value)
                                    : value);
                }).collect(Collectors.joining(XSENSE_MANAGER_CONFIG_SEPARATOR));
    }
}
