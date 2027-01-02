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

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.Base64;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.eclipse.jetty.http.HttpMethod;
import org.openhab.core.auth.AuthenticationException;
import org.openhab.core.auth.Role;
import org.openhab.core.io.rest.auth.AuthFilter;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;
import jakarta.ws.rs.core.SecurityContext;

/**
 * Uses openHAB's OAuth authorization code flow to establish an administrator session for X-Sense Manager.
 *
 * @author Leo Siepel - Initial contribution
 * @author Markus Michels - Adapted for the X-Sense Manager
 */
@NonNullByDefault
final class XSenseManagerAuth {
    static final String XSENSE_AUTH_LOGIN_URI = XSenseManagerServlet.XSENSE_MANAGER_SERVLET_URI + "/login";
    static final String XSENSE_AUTH_CSRF_PARAMETER = "csrf";
    private static final String XSENSE_AUTH_PENDING_LOGIN = XSenseManagerAuth.class.getName() + ".pending";
    private static final String XSENSE_AUTH_ADMIN_SESSION = XSenseManagerAuth.class.getName() + ".admin";
    private static final String XSENSE_AUTH_TOKEN_HEADER = "X-OPENHAB-TOKEN";
    private static final int XSENSE_AUTH_LOGIN_TIMEOUT_SECONDS = 300;
    private static final String XSENSE_AUTH_PARAM_CODE = "code";
    private static final String XSENSE_AUTH_PARAM_STATE = "state";
    private static final String XSENSE_AUTH_PARAM_ERROR = "error";
    private static final String XSENSE_AUTH_LOGIN_STATE_HEADER = "X-XSense-Login-State";
    private static final String XSENSE_AUTH_HEADER_REFERRER_POLICY = "Referrer-Policy";
    private static final String XSENSE_AUTH_NO_REFERRER = "no-referrer";
    private static final String XSENSE_AUTH_CONTENT_TYPE = "text/html";
    private static final String XSENSE_AUTH_CHALLENGE_ALGORITHM = "SHA-256";
    private static final SecureRandom XSENSE_AUTH_RANDOM = new SecureRandom();
    private static final Base64.Encoder XSENSE_AUTH_BASE64 = Base64.getUrlEncoder().withoutPadding();

    private static final String XSENSE_AUTH_START_PAGE = """
            <!DOCTYPE html><html lang="en"><head><meta charset="UTF-8"><title>X-Sense Manager</title></head>
            <body><p>Signing in to openHAB…</p><script>
            const redirect = location.origin + location.pathname;
            const params = new URLSearchParams({
                response_type: 'code', client_id: redirect, redirect_uri: redirect, scope: 'admin',
                code_challenge_method: 'S256', code_challenge: '%s', state: '%s'
            });
            location.replace('/auth?' + params);
            </script></body></html>
            """;

    private static final String XSENSE_AUTH_CALLBACK_PAGE = """
            <!DOCTYPE html><html lang="en"><head><meta charset="UTF-8"><title>X-Sense Manager</title></head>
            <body><p id="message">Signing in to openHAB…</p><a href="/xsense/manager/login">Sign in again</a><script>
            const redirect = location.origin + location.pathname;
            const callback = new URLSearchParams(location.search);
            history.replaceState(null, '', location.pathname);
            const params = new URLSearchParams({
                grant_type: 'authorization_code', client_id: redirect, redirect_uri: redirect,
                code: callback.get('code'), code_verifier: '%s'
            });
            (async () => {
                const exchange = await fetch('/rest/auth/token', {
                    method: 'POST', body: params, redirect: 'error'
                });
                if (!exchange.ok) throw new Error();
                const token = (await exchange.json()).access_token;
                if (typeof token !== 'string' || !token) throw new Error();
                const login = await fetch(location.pathname, {
                    method: 'POST', redirect: 'error',
                    headers: { 'X-OPENHAB-TOKEN': token, 'X-XSense-Login-State': callback.get('state') }
                });
                if (!login.ok) throw new Error();
                location.replace('/xsense/manager');
            })().catch(() => {
                document.getElementById('message').textContent = 'Sign in with an openHAB administrator account.';
            });
            </script></body></html>
            """;

    private final AuthFilter authFilter;

    private record PendingLogin(String state, String verifier, Instant expiresAt) {
        boolean matches(@Nullable String providedState) {
            return state.equals(providedState) && Instant.now().isBefore(expiresAt);
        }
    }

    private record AdminSession(String token, String csrfToken) {
    }

    XSenseManagerAuth(AuthFilter authFilter) {
        this.authFilter = authFilter;
    }

    static String randomToken() {
        byte[] bytes = new byte[32];
        XSENSE_AUTH_RANDOM.nextBytes(bytes);
        return XSENSE_AUTH_BASE64.encodeToString(bytes);
    }

    @Nullable
    String csrfToken(HttpServletRequest request) {
        HttpSession session = request.getSession(false);
        if (session != null && session.getAttribute(XSENSE_AUTH_ADMIN_SESSION) instanceof AdminSession admin) {
            if (isAdministrator(admin.token())) {
                return admin.csrfToken();
            }
            session.removeAttribute(XSENSE_AUTH_ADMIN_SESSION);
        }
        return null;
    }

    void handleLogin(HttpServletRequest request, HttpServletResponse response) throws IOException {
        String method = request.getMethod();
        if (HttpMethod.GET.asString().equals(method)) {
            renderLogin(request, response);
        } else if (HttpMethod.POST.asString().equals(method)) {
            completeLogin(request, response);
        } else {
            response.sendError(HttpServletResponse.SC_METHOD_NOT_ALLOWED);
        }
    }

    private void renderLogin(HttpServletRequest request, HttpServletResponse response) throws IOException {
        String page;
        if (request.getParameter(XSENSE_AUTH_PARAM_CODE) != null) {
            HttpSession session = request.getSession(false);
            if (session == null || !(session.getAttribute(XSENSE_AUTH_PENDING_LOGIN) instanceof PendingLogin pending)
                    || !pending.matches(request.getParameter(XSENSE_AUTH_PARAM_STATE))) {
                response.sendError(HttpServletResponse.SC_FORBIDDEN);
                return;
            }
            page = XSENSE_AUTH_CALLBACK_PAGE.formatted(pending.verifier());
        } else if (request.getParameter(XSENSE_AUTH_PARAM_ERROR) != null) {
            response.sendError(HttpServletResponse.SC_FORBIDDEN);
            return;
        } else {
            String state = randomToken();
            String verifier = randomToken();
            request.getSession().setAttribute(XSENSE_AUTH_PENDING_LOGIN,
                    new PendingLogin(state, verifier, Instant.now().plusSeconds(XSENSE_AUTH_LOGIN_TIMEOUT_SECONDS)));
            page = XSENSE_AUTH_START_PAGE.formatted(challenge(verifier), state);
        }
        response.setHeader(XSENSE_AUTH_HEADER_REFERRER_POLICY, XSENSE_AUTH_NO_REFERRER);
        response.setHeader(XSenseManagerServlet.XSENSE_MANAGER_HEADER_FRAME_OPTIONS,
                XSenseManagerServlet.XSENSE_MANAGER_FRAME_OPTIONS_DENY);
        response.setContentType(XSENSE_AUTH_CONTENT_TYPE);
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        response.getWriter().write(page);
    }

    private void completeLogin(HttpServletRequest request, HttpServletResponse response) throws IOException {
        HttpSession session = request.getSession(false);
        if (session == null || !(session.getAttribute(XSENSE_AUTH_PENDING_LOGIN) instanceof PendingLogin pending)
                || !pending.matches(request.getHeader(XSENSE_AUTH_LOGIN_STATE_HEADER))) {
            response.sendError(HttpServletResponse.SC_FORBIDDEN);
            return;
        }
        session.removeAttribute(XSENSE_AUTH_PENDING_LOGIN);
        String token = request.getHeader(XSENSE_AUTH_TOKEN_HEADER);
        if (token == null || !isAdministrator(token)) {
            response.sendError(HttpServletResponse.SC_FORBIDDEN);
            return;
        }
        request.changeSessionId();
        session.setAttribute(XSENSE_AUTH_ADMIN_SESSION, new AdminSession(token, randomToken()));
        response.setStatus(HttpServletResponse.SC_NO_CONTENT);
    }

    private boolean isAdministrator(String token) {
        try {
            SecurityContext context = authFilter.getSecurityContext(token);
            return context != null && context.getUserPrincipal() != null && context.isUserInRole(Role.ADMIN);
        } catch (AuthenticationException | IllegalArgumentException e) {
            return false;
        }
    }

    private static String challenge(String verifier) {
        try {
            byte[] digest = MessageDigest.getInstance(XSENSE_AUTH_CHALLENGE_ALGORITHM)
                    .digest(verifier.getBytes(StandardCharsets.US_ASCII));
            return XSENSE_AUTH_BASE64.encodeToString(digest);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is unavailable", e);
        }
    }
}
