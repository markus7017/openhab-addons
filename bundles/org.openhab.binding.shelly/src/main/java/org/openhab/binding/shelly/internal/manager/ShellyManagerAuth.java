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

import static org.openhab.binding.shelly.internal.manager.ShellyManagerConstants.SHELLY_MANAGER_URI;
import static org.openhab.binding.shelly.internal.manager.ShellyManagerConstants.UTF_8;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.Comparator;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.eclipse.jetty.http.HttpHeader;
import org.openhab.core.auth.AuthenticationException;
import org.openhab.core.auth.Role;
import org.openhab.core.io.rest.auth.AuthFilter;

import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.ws.rs.core.SecurityContext;

/**
 * Uses openHAB's OAuth authorization code flow to establish an administrator session for Shelly Manager.
 * The sessions are kept by the binding and identified by a cookie, independent of the servlet container's
 * HTTP session handling.
 *
 * @author Leo Siepel - Initial contribution
 * @author Markus Michels - Keep sessions independent of the servlet container
 */
@NonNullByDefault
final class ShellyManagerAuth {
    static final String LOGIN_URI = SHELLY_MANAGER_URI + "/login";
    static final String CSRF_PARAMETER = "shellyManagerCsrf";
    static final String CSRF_PLACEHOLDER = "{{shellyManagerCsrf}}";
    static final String SHELLY_MGR_AUTH_SESSION_COOKIE = "ShellyManagerSession";
    static final String SHELLY_MGR_AUTH_LOGIN_COOKIE = "ShellyManagerLogin";
    static final Duration SHELLY_MGR_AUTH_SESSION_IDLE_TIMEOUT = Duration.ofMinutes(10);
    private static final Duration SHELLY_MGR_AUTH_LOGIN_TIMEOUT = Duration.ofMinutes(5);
    private static final int SHELLY_MGR_AUTH_MAX_ENTRIES = 1000;
    private static final String SHELLY_MGR_AUTH_COOKIE_PATH = "; Path=";
    private static final String SHELLY_MGR_AUTH_COOKIE_FLAGS = "; HttpOnly; SameSite=Lax";
    private static final String SHELLY_MGR_AUTH_COOKIE_SECURE = "; Secure";
    private static final String SHELLY_MGR_AUTH_COOKIE_EXPIRED = "; Max-Age=0";
    private static final String TOKEN_HEADER = "X-OPENHAB-TOKEN";
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final Base64.Encoder BASE64 = Base64.getUrlEncoder().withoutPadding();

    private static final String START_PAGE = """
            <!DOCTYPE html><html lang="en"><head><meta charset="UTF-8"><title>Shelly Manager</title></head>
            <body><p>Signing in to openHAB…</p><script>
            const redirect = location.origin + location.pathname;
            const params = new URLSearchParams({
                response_type: 'code', client_id: redirect, redirect_uri: redirect, scope: 'admin',
                code_challenge_method: 'S256', code_challenge: '%s', state: '%s'
            });
            location.replace('/auth?' + params);
            </script></body></html>
            """;

    private static final String CALLBACK_PAGE = """
            <!DOCTYPE html><html lang="en"><head><meta charset="UTF-8"><title>Shelly Manager</title></head>
            <body><p id="message">Signing in to openHAB…</p><a href="/shelly/manager/login">Sign in again</a><script>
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
                    headers: { 'X-OPENHAB-TOKEN': token, 'X-Shelly-Login-State': callback.get('state') }
                });
                if (!login.ok) throw new Error();
                location.replace('/shelly/manager');
            })().catch(() => {
                document.getElementById('message').textContent = 'Sign in with an openHAB administrator account.';
            });
            </script></body></html>
            """;

    private final AuthFilter authFilter;
    private final Clock clock;
    private final Map<String, PendingLogin> pendingLogins = new ConcurrentHashMap<>();
    private final Map<String, AdminSession> sessions = new ConcurrentHashMap<>();

    private interface Expiring {
        Instant expiresAt();

        default boolean isValid(Instant now) {
            return now.isBefore(expiresAt());
        }
    }

    private record PendingLogin(String state, String verifier, Instant expiresAt) implements Expiring {
        boolean matches(@Nullable String providedState, Instant now) {
            return state.equals(providedState) && isValid(now);
        }
    }

    private record AdminSession(String token, String csrfToken, Instant expiresAt) implements Expiring {
        AdminSession extend(Instant now) {
            return new AdminSession(token, csrfToken, now.plus(SHELLY_MGR_AUTH_SESSION_IDLE_TIMEOUT));
        }
    }

    ShellyManagerAuth(AuthFilter authFilter) {
        this(authFilter, Clock.systemUTC());
    }

    ShellyManagerAuth(AuthFilter authFilter, Clock clock) {
        this.authFilter = authFilter;
        this.clock = clock;
    }

    static String randomToken() {
        byte[] bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        return BASE64.encodeToString(bytes);
    }

    @Nullable
    String csrfToken(HttpServletRequest request) {
        String id = cookie(request, SHELLY_MGR_AUTH_SESSION_COOKIE);
        AdminSession admin = id != null ? sessions.get(id) : null;
        if (id == null || admin == null) {
            return null;
        }
        Instant now = clock.instant();
        if (!admin.isValid(now) || !isAdministrator(admin.token())) {
            sessions.remove(id, admin);
            return null;
        }
        sessions.replace(id, admin, admin.extend(now));
        return admin.csrfToken();
    }

    void handleLogin(HttpServletRequest request, HttpServletResponse response) throws IOException {
        switch (request.getMethod()) {
            case "GET" -> renderLogin(request, response);
            case "POST" -> completeLogin(request, response);
            default -> response.sendError(HttpServletResponse.SC_METHOD_NOT_ALLOWED);
        }
    }

    private void renderLogin(HttpServletRequest request, HttpServletResponse response) throws IOException {
        String page;
        if (request.getParameter("code") != null) {
            PendingLogin pending = pendingLogin(request);
            if (pending == null || !pending.matches(request.getParameter("state"), clock.instant())) {
                response.sendError(HttpServletResponse.SC_FORBIDDEN);
                return;
            }
            page = CALLBACK_PAGE.formatted(pending.verifier());
        } else if (request.getParameter("error") != null) {
            response.sendError(HttpServletResponse.SC_FORBIDDEN);
            return;
        } else {
            String id = randomToken();
            String state = randomToken();
            String verifier = randomToken();
            Instant now = clock.instant();
            store(pendingLogins, id, new PendingLogin(state, verifier, now.plus(SHELLY_MGR_AUTH_LOGIN_TIMEOUT)), now);
            setCookie(request, response, SHELLY_MGR_AUTH_LOGIN_COOKIE, id, LOGIN_URI);
            page = START_PAGE.formatted(challenge(verifier), state);
        }
        response.setHeader("Referrer-Policy", "no-referrer");
        response.setHeader("X-Frame-Options", "DENY");
        response.setContentType("text/html");
        response.setCharacterEncoding(UTF_8);
        response.getWriter().write(page);
    }

    private void completeLogin(HttpServletRequest request, HttpServletResponse response) throws IOException {
        String loginId = cookie(request, SHELLY_MGR_AUTH_LOGIN_COOKIE);
        PendingLogin pending = loginId != null ? pendingLogins.get(loginId) : null;
        Instant now = clock.instant();
        if (loginId == null || pending == null || !pending.matches(request.getHeader("X-Shelly-Login-State"), now)
                || !pendingLogins.remove(loginId, pending)) {
            response.sendError(HttpServletResponse.SC_FORBIDDEN);
            return;
        }
        clearCookie(request, response, SHELLY_MGR_AUTH_LOGIN_COOKIE, LOGIN_URI);
        String token = request.getHeader(TOKEN_HEADER);
        if (token == null || !isAdministrator(token)) {
            response.sendError(HttpServletResponse.SC_FORBIDDEN);
            return;
        }
        String previous = cookie(request, SHELLY_MGR_AUTH_SESSION_COOKIE);
        if (previous != null) {
            sessions.remove(previous);
        }
        String id = randomToken();
        store(sessions, id, new AdminSession(token, randomToken(), now.plus(SHELLY_MGR_AUTH_SESSION_IDLE_TIMEOUT)),
                now);
        setCookie(request, response, SHELLY_MGR_AUTH_SESSION_COOKIE, id, SHELLY_MANAGER_URI);
        response.setStatus(HttpServletResponse.SC_NO_CONTENT);
    }

    private @Nullable PendingLogin pendingLogin(HttpServletRequest request) {
        String id = cookie(request, SHELLY_MGR_AUTH_LOGIN_COOKIE);
        return id != null ? pendingLogins.get(id) : null;
    }

    private static <T extends Expiring> void store(Map<String, T> entries, String id, T entry, Instant now) {
        entries.values().removeIf(existing -> !existing.isValid(now));
        while (entries.size() >= SHELLY_MGR_AUTH_MAX_ENTRIES) {
            entries.entrySet().stream().min(Comparator.comparing(existing -> existing.getValue().expiresAt()))
                    .ifPresent(oldest -> entries.remove(oldest.getKey()));
        }
        entries.put(id, entry);
    }

    private static @Nullable String cookie(HttpServletRequest request, String name) {
        Cookie[] cookies = request.getCookies();
        if (cookies != null) {
            for (Cookie cookie : cookies) {
                if (name.equals(cookie.getName())) {
                    return cookie.getValue();
                }
            }
        }
        return null;
    }

    private static void setCookie(HttpServletRequest request, HttpServletResponse response, String name, String value,
            String path) {
        response.addHeader(HttpHeader.SET_COOKIE.asString(), cookieHeader(request, name, value, path));
    }

    private static void clearCookie(HttpServletRequest request, HttpServletResponse response, String name,
            String path) {
        response.addHeader(HttpHeader.SET_COOKIE.asString(),
                cookieHeader(request, name, "", path) + SHELLY_MGR_AUTH_COOKIE_EXPIRED);
    }

    private static String cookieHeader(HttpServletRequest request, String name, String value, String path) {
        return name + "=" + value + SHELLY_MGR_AUTH_COOKIE_PATH + path + SHELLY_MGR_AUTH_COOKIE_FLAGS
                + (request.isSecure() ? SHELLY_MGR_AUTH_COOKIE_SECURE : "");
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
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(verifier.getBytes(StandardCharsets.US_ASCII));
            return BASE64.encodeToString(digest);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is unavailable", e);
        }
    }
}
