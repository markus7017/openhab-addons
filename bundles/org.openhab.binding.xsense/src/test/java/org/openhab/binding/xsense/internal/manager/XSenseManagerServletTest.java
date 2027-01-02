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

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.security.Principal;
import java.util.HashMap;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.openhab.binding.xsense.internal.handler.XSenseAccountHandler;
import org.openhab.core.auth.AuthenticationException;
import org.openhab.core.auth.Role;
import org.openhab.core.io.rest.auth.AuthFilter;
import org.openhab.core.thing.Thing;
import org.openhab.core.thing.ThingRegistry;
import org.openhab.core.thing.ThingUID;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;
import jakarta.ws.rs.core.SecurityContext;

/**
 * Tests login and request forgery protection of the {@link XSenseManagerServlet}.
 *
 * @author Markus Michels - Initial contribution
 */
@NonNullByDefault
public class XSenseManagerServletTest {

    private static final String URI = XSenseManagerServlet.XSENSE_MANAGER_SERVLET_URI;
    private static final String LOGIN = XSenseManagerAuth.XSENSE_AUTH_LOGIN_URI;
    private static final String TOKEN = "access-token";
    private static final ThingUID ACCOUNT = new ThingUID("xsense:account:1");

    private final ThingRegistry registry = mock(ThingRegistry.class);
    private final AuthFilter authFilter = mock(AuthFilter.class);
    private final XSenseAccountHandler account = mock(XSenseAccountHandler.class);
    private final HttpSession session = mock(HttpSession.class);
    private final Map<String, Object> attributes = new HashMap<>();
    private final XSenseManagerServlet servlet = new XSenseManagerServlet(registry, authFilter);

    @BeforeEach
    public void setUp() {
        when(session.getAttribute(anyString())).thenAnswer(call -> attributes.get(call.getArgument(0)));
        doAnswer(call -> attributes.put(call.getArgument(0), call.getArgument(1))).when(session)
                .setAttribute(anyString(), any());
        doAnswer(call -> attributes.remove(call.getArgument(0))).when(session).removeAttribute(anyString());
        Thing thing = mock(Thing.class);
        when(thing.getHandler()).thenReturn(account);
        when(registry.get(ACCOUNT)).thenReturn(thing);
        when(registry.stream()).thenAnswer(call -> Stream.empty());
    }

    @Test
    public void anonymousUserCanOnlyStartLogin() throws Exception {
        verify(send(request("GET", URI))).sendRedirect(LOGIN);
        verify(send(action("reconnect", ""))).sendError(HttpServletResponse.SC_UNAUTHORIZED);
        verify(send(request("PUT", URI))).sendError(HttpServletResponse.SC_METHOD_NOT_ALLOWED);
        verifyNoInteractions(registry, account);
    }

    @Test
    public void loginRequiresMatchingState() throws Exception {
        beginLogin();
        verify(send(loginRequest("wrong-state"))).sendError(HttpServletResponse.SC_FORBIDDEN);
        verifyNoInteractions(authFilter);
    }

    @Test
    public void loginRequiresAdministrator() throws Exception {
        mockToken(false);
        verify(send(loginRequest(beginLogin()))).sendError(HttpServletResponse.SC_FORBIDDEN);
        verify(send(request("GET", URI))).sendRedirect(LOGIN);
    }

    @Test
    public void expiredTokenLosesAccess() throws Exception {
        signIn();
        assertTrue(body(request("GET", URI)).contains("X-Sense Manager"));

        when(authFilter.getSecurityContext(TOKEN)).thenThrow(new AuthenticationException("expired"));
        verify(send(request("GET", URI))).sendRedirect(LOGIN);
    }

    @Test
    public void actionsRequirePostWithSessionToken() throws Exception {
        String csrf = signIn();
        HttpServletRequest get = action("reconnect", csrf);
        when(get.getMethod()).thenReturn("GET");
        body(get);
        verify(send(action("reconnect", "wrong"))).sendError(HttpServletResponse.SC_FORBIDDEN);
        verifyNoInteractions(account);

        verify(send(action("reconnect", csrf))).setStatus(HttpServletResponse.SC_SEE_OTHER);
        verify(account).reconnect();
        send(action("rescan", csrf));
        verify(account).requestRefresh();
    }

    /** Signs in as administrator and returns the token protecting the page's forms. */
    private String signIn() throws Exception {
        mockToken(true);
        HttpServletRequest login = loginRequest(beginLogin());
        verify(send(login)).setStatus(HttpServletResponse.SC_NO_CONTENT);
        verify(login).changeSessionId();
        XSenseManagerAuth auth = new XSenseManagerAuth(authFilter);
        String csrf = auth.csrfToken(request("GET", URI));
        assertNotNull(csrf);
        return csrf;
    }

    private String beginLogin() throws IOException {
        Matcher state = Pattern.compile("state: '([^']+)'").matcher(body(request("GET", LOGIN)));
        assertTrue(state.find());
        return state.group(1);
    }

    private HttpServletRequest loginRequest(String state) {
        HttpServletRequest request = request("POST", LOGIN);
        when(request.getHeader("X-XSense-Login-State")).thenReturn(state);
        when(request.getHeader("X-OPENHAB-TOKEN")).thenReturn(TOKEN);
        return request;
    }

    private void mockToken(boolean administrator) throws AuthenticationException {
        SecurityContext context = mock(SecurityContext.class);
        when(context.getUserPrincipal()).thenReturn(mock(Principal.class));
        when(context.isUserInRole(Role.ADMIN)).thenReturn(administrator);
        when(authFilter.getSecurityContext(TOKEN)).thenReturn(context);
    }

    private HttpServletRequest action(String action, String csrf) {
        HttpServletRequest request = request("POST", URI);
        when(request.getParameter("action")).thenReturn(action);
        when(request.getParameter("uid")).thenReturn(ACCOUNT.getAsString());
        when(request.getParameter(XSenseManagerAuth.XSENSE_AUTH_CSRF_PARAMETER)).thenReturn(csrf);
        return request;
    }

    private HttpServletRequest request(String method, String uri) {
        HttpServletRequest request = mock(HttpServletRequest.class);
        when(request.getMethod()).thenReturn(method);
        when(request.getRequestURI()).thenReturn(uri);
        when(request.getSession()).thenReturn(session);
        when(request.getSession(false)).thenReturn(session);
        return request;
    }

    private HttpServletResponse send(HttpServletRequest request) throws IOException {
        HttpServletResponse response = mock(HttpServletResponse.class);
        servlet.service(request, response);
        return response;
    }

    private String body(HttpServletRequest request) throws IOException {
        StringWriter body = new StringWriter();
        HttpServletResponse response = mock(HttpServletResponse.class);
        when(response.getWriter()).thenReturn(new PrintWriter(body));
        servlet.service(request, response);
        return body.toString();
    }
}
