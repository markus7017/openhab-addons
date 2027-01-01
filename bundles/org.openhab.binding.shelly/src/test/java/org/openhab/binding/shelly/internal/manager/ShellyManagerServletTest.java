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
package org.openhab.binding.shelly.internal.manager;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.openhab.binding.shelly.internal.manager.ShellyManagerConstants.*;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.regex.Pattern;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.InOrder;
import org.openhab.binding.shelly.internal.manager.ShellyManagerPage.ShellyMgrResponse;
import org.openhab.core.auth.AuthenticationException;
import org.openhab.core.auth.Role;
import org.openhab.core.io.rest.auth.AuthFilter;

import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.ws.rs.core.SecurityContext;

/**
 * Tests authentication and CSRF protection at the Shelly Manager servlet boundary.
 *
 * @author Leo Siepel - Initial contribution
 */
@NonNullByDefault
class ShellyManagerServletTest {
    private static final String LOGIN = SHELLY_MANAGER_URI + "/login";
    private static final String ACCESS_TOKEN = "test-access-token";
    private static final int OK = HttpServletResponse.SC_OK;

    private static final String TOKEN = "[A-Za-z0-9_-]{43}";

    private final ShellyManager manager = mock(ShellyManager.class);
    private final AuthFilter authFilter = mock(AuthFilter.class);
    private final Clock clock = mock(Clock.class);
    private final Map<String, String> cookies = new HashMap<>();
    private final ShellyManagerServlet servlet = new ShellyManagerServlet(manager,
            new ShellyManagerAuth(authFilter, clock));
    private Instant now = Instant.parse("2027-01-01T00:00:00Z");

    @BeforeEach
    void setUp() {
        when(clock.instant()).thenAnswer(call -> now);
    }

    @Test
    void anonymousUserCanOnlyStartLogin() throws Exception {
        HttpServletResponse response = response();
        servlet.service(request("GET", SHELLY_MANAGER_URI), response);
        verify(response).sendRedirect(LOGIN);

        HttpServletResponse actionResponse = response();
        servlet.service(request("POST", SHELLY_MGR_ACTION_URI), actionResponse);
        verify(actionResponse).sendError(HttpServletResponse.SC_UNAUTHORIZED);
        verifyNoInteractions(manager);
    }

    @Test
    void loginRequiresMatchingState() throws Exception {
        beginLogin();
        HttpServletResponse response = response();
        servlet.service(loginRequest("wrong-state"), response);

        verify(response).sendError(HttpServletResponse.SC_FORBIDDEN);
        verifyNoInteractions(authFilter, manager);
    }

    @Test
    void loginRequiresAnAdministrator() throws Exception {
        mockToken(false);
        HttpServletRequest request = loginRequest(beginLogin());
        HttpServletResponse response = response();
        servlet.service(request, response);

        verify(response).sendError(HttpServletResponse.SC_FORBIDDEN);
        assertFalse(cookies.containsKey(ShellyManagerAuth.SHELLY_MGR_AUTH_SESSION_COOKIE));
        verifyNoInteractions(manager);
    }

    @Test
    void loginRequiresTheBrowserThatStartedIt() throws Exception {
        mockToken(true);
        String state = beginLogin();
        cookies.clear();
        HttpServletResponse response = response();
        servlet.service(loginRequest(state), response);

        verify(response).sendError(HttpServletResponse.SC_FORBIDDEN);
        verifyNoInteractions(authFilter);
    }

    @Test
    void loginSetsSessionCookieWithoutContainerSession() throws Exception {
        mockToken(true);
        HttpServletRequest request = loginRequest(beginLogin());
        HttpServletResponse response = response();
        servlet.service(request, response);

        verify(response).setStatus(HttpServletResponse.SC_NO_CONTENT);
        verify(response).addHeader(eq("Set-Cookie"), matches(ShellyManagerAuth.SHELLY_MGR_AUTH_SESSION_COOKIE + "="
                + TOKEN + "; Path=" + SHELLY_MANAGER_URI + "; HttpOnly; SameSite=Lax"));
        verify(response).addHeader("Set-Cookie", ShellyManagerAuth.SHELLY_MGR_AUTH_LOGIN_COOKIE + "=; Path=" + LOGIN
                + "; HttpOnly; SameSite=Lax; Max-Age=0");
        assertFalse(cookies.containsKey(ShellyManagerAuth.SHELLY_MGR_AUTH_LOGIN_COOKIE));
        verify(request, never()).getSession();
        verify(request, never()).getSession(anyBoolean());

        HttpServletResponse reused = response();
        servlet.service(loginRequest("any-state"), reused);
        verify(reused).sendError(HttpServletResponse.SC_FORBIDDEN);
    }

    @Test
    void newLoginReplacesPreviousSession() throws Exception {
        signIn();
        String previous = Objects.requireNonNull(cookies.get(ShellyManagerAuth.SHELLY_MGR_AUTH_SESSION_COOKIE));
        signIn();
        assertNotEquals(previous, cookies.get(ShellyManagerAuth.SHELLY_MGR_AUTH_SESSION_COOKIE));

        cookies.put(ShellyManagerAuth.SHELLY_MGR_AUTH_SESSION_COOKIE, previous);
        HttpServletResponse response = response();
        servlet.service(request("GET", SHELLY_MANAGER_URI), response);
        verify(response).sendRedirect(LOGIN);
    }

    @Test
    void sessionEndsAfterIdleTimeout() throws Exception {
        signIn();
        when(manager.generateContent(SHELLY_MANAGER_URI, Map.of())).thenReturn(new ShellyMgrResponse("page", OK));
        Duration almostIdle = ShellyManagerAuth.SHELLY_MGR_AUTH_SESSION_IDLE_TIMEOUT.minusMinutes(1);

        now = now.plus(almostIdle);
        verify(capture(request("GET", SHELLY_MANAGER_URI)).response()).setStatus(OK);
        now = now.plus(almostIdle);
        verify(capture(request("GET", SHELLY_MANAGER_URI)).response()).setStatus(OK);

        now = now.plus(ShellyManagerAuth.SHELLY_MGR_AUTH_SESSION_IDLE_TIMEOUT);
        HttpServletResponse expired = response();
        servlet.service(request("GET", SHELLY_MANAGER_URI), expired);
        verify(expired).sendRedirect(LOGIN);
    }

    @Test
    void administratorCanViewManagerAndExpiredTokenLosesAccess() throws Exception {
        signIn();
        when(manager.generateContent(SHELLY_MANAGER_URI, Map.of()))
                .thenReturn(new ShellyMgrResponse("csrf:" + ShellyManagerAuth.CSRF_PLACEHOLDER, OK));

        Captured view = capture(request("GET", SHELLY_MANAGER_URI));
        verify(view.response()).setStatus(OK);
        assertTrue(view.body().toString().matches("csrf:" + TOKEN));

        when(authFilter.getSecurityContext(ACCESS_TOKEN)).thenThrow(new AuthenticationException("Expired"));
        HttpServletResponse expired = response();
        servlet.service(request("GET", SHELLY_MANAGER_URI), expired);
        verify(expired).sendRedirect(LOGIN);
        verify(manager, times(1)).generateContent(SHELLY_MANAGER_URI, Map.of());
    }

    @Test
    void managementActionsRequirePostAndSessionCsrfToken() throws Exception {
        signIn();
        Map<String, String[]> action = Map.of(URLPARM_ACTION, new String[] { ACTION_PROTECT });
        HttpServletRequest get = request("GET", SHELLY_MGR_ACTION_URI);
        when(get.getParameterMap()).thenReturn(action);
        HttpServletResponse getResponse = response();
        servlet.service(get, getResponse);
        verify(getResponse).sendError(HttpServletResponse.SC_METHOD_NOT_ALLOWED);

        HttpServletRequest post = request("POST", SHELLY_MGR_ACTION_URI);
        when(post.getParameterMap()).thenReturn(action);
        HttpServletResponse denied = response();
        servlet.service(post, denied);
        verify(denied).sendError(HttpServletResponse.SC_FORBIDDEN);
        verifyNoInteractions(manager);

        when(manager.generateContent(SHELLY_MANAGER_URI, Map.of()))
                .thenReturn(new ShellyMgrResponse(ShellyManagerAuth.CSRF_PLACEHOLDER, OK));
        String csrf = capture(request("GET", SHELLY_MANAGER_URI)).body().toString();
        when(post.getParameter(ShellyManagerAuth.CSRF_PARAMETER)).thenReturn(csrf);
        Map<String, String[]> form = new HashMap<>(action);
        form.put(ShellyManagerAuth.CSRF_PARAMETER, new String[] { csrf });
        when(post.getParameterMap()).thenReturn(form);
        when(manager.generateContent(SHELLY_MGR_ACTION_URI, action)).thenReturn(new ShellyMgrResponse("submitted", OK));

        Captured accepted = capture(post);
        assertEquals("submitted", accepted.body().toString());
        verify(manager).generateContent(SHELLY_MGR_ACTION_URI, action);
    }

    @Test
    void onlyExactOtaPathIsAvailableForDeviceDownloads() throws Exception {
        when(manager.generateContent(SHELLY_MGR_OTA_URI, Map.of()))
                .thenReturn(new ShellyMgrResponse("Invalid ticket", HttpServletResponse.SC_FORBIDDEN));
        Captured ota = capture(request("GET", SHELLY_MGR_OTA_URI));
        verify(ota.response()).setStatus(HttpServletResponse.SC_FORBIDDEN);

        HttpServletResponse other = response();
        servlet.service(request("GET", SHELLY_MGR_OTA_URI + "/other"), other);
        verify(other).sendError(HttpServletResponse.SC_UNAUTHORIZED);
        verify(manager).generateContent(SHELLY_MGR_OTA_URI, Map.of());
        verifyNoMoreInteractions(manager);
    }

    @ParameterizedTest
    @ValueSource(ints = { HttpServletResponse.SC_BAD_REQUEST, HttpServletResponse.SC_BAD_GATEWAY })
    void sendsOtaErrorStatusAndBody(int status) throws Exception {
        String errorBody = "Firmware unavailable";
        when(manager.generateContent(SHELLY_MGR_OTA_URI, Map.of()))
                .thenReturn(new ShellyMgrResponse(errorBody, status));

        Captured captured = capture(request("GET", SHELLY_MGR_OTA_URI));

        InOrder order = inOrder(captured.response());
        order.verify(captured.response()).setStatus(status);
        order.verify(captured.response()).getWriter();
        assertEquals(errorBody, captured.body().toString());
    }

    private HttpServletRequest request(String method, String path) {
        HttpServletRequest request = mock(HttpServletRequest.class);
        when(request.getMethod()).thenReturn(method);
        when(request.getRequestURI()).thenReturn(path);
        when(request.getParameterMap()).thenReturn(Map.of());
        when(request.getCookies()).thenAnswer(call -> cookies.entrySet().stream()
                .map(cookie -> new Cookie(cookie.getKey(), cookie.getValue())).toArray(Cookie[]::new));
        return request;
    }

    private HttpServletResponse response() {
        HttpServletResponse response = mock(HttpServletResponse.class);
        doAnswer(call -> {
            String[] cookie = call.<String> getArgument(1).split(";")[0].split("=", 2);
            if (call.<String> getArgument(1).contains("Max-Age=0")) {
                cookies.remove(cookie[0]);
            } else {
                cookies.put(cookie[0], cookie[1]);
            }
            return null;
        }).when(response).addHeader(eq("Set-Cookie"), anyString());
        return response;
    }

    private String beginLogin() throws Exception {
        String page = capture(request("GET", LOGIN)).body().toString();
        var state = Pattern.compile("state: '(" + TOKEN + ")'").matcher(page);
        assertTrue(state.find());
        return state.group(1);
    }

    private HttpServletRequest loginRequest(String state) {
        HttpServletRequest request = request("POST", LOGIN);
        when(request.getHeader("X-Shelly-Login-State")).thenReturn(state);
        when(request.getHeader("X-OPENHAB-TOKEN")).thenReturn(ACCESS_TOKEN);
        return request;
    }

    private void mockToken(boolean admin) throws AuthenticationException {
        SecurityContext context = mock(SecurityContext.class);
        when(context.getUserPrincipal()).thenReturn(() -> "test-user");
        when(context.isUserInRole(Role.ADMIN)).thenReturn(admin);
        when(authFilter.getSecurityContext(ACCESS_TOKEN)).thenReturn(context);
    }

    private void signIn() throws Exception {
        mockToken(true);
        HttpServletRequest request = loginRequest(beginLogin());
        HttpServletResponse response = response();
        servlet.service(request, response);
        verify(response).setStatus(HttpServletResponse.SC_NO_CONTENT);
    }

    private Captured capture(HttpServletRequest request) throws Exception {
        HttpServletResponse response = response();
        StringWriter body = new StringWriter();
        when(response.getWriter()).thenReturn(new PrintWriter(body));
        servlet.service(request, response);
        return new Captured(response, body);
    }

    private record Captured(HttpServletResponse response, StringWriter body) {
    }
}
