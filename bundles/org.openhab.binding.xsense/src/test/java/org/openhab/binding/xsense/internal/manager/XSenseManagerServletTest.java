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

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.junit.jupiter.api.Test;

/**
 * Tests for {@link XSenseManagerServlet}.
 *
 * @author Markus Michels - Initial contribution
 */
@NonNullByDefault
public class XSenseManagerServletTest {

    @Test
    public void acceptsSameOriginPost() {
        assertTrue(XSenseManagerServlet.isSameOrigin("http://openhab:8080", "openhab:8080"));
        assertTrue(XSenseManagerServlet.isSameOrigin("https://OpenHAB:8443", "openhab:8443"));
    }

    @Test
    public void acceptsPostWithoutOrigin() {
        assertTrue(XSenseManagerServlet.isSameOrigin(null, "openhab:8080"));
    }

    @Test
    public void rejectsCrossOriginPost() {
        assertFalse(XSenseManagerServlet.isSameOrigin("https://evil.example", "openhab:8080"));
        assertFalse(XSenseManagerServlet.isSameOrigin("http://openhab:8081", "openhab:8080"));
        assertFalse(XSenseManagerServlet.isSameOrigin("null", "openhab:8080"));
        assertFalse(XSenseManagerServlet.isSameOrigin("http://openhab:8080", null));
    }
}
