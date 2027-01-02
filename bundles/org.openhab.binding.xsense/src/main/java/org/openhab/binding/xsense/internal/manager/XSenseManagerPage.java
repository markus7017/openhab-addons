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

import java.util.List;
import java.util.Locale;

import org.eclipse.jdt.annotation.NonNullByDefault;

/**
 * The {@link XSenseManagerPage} renders the X-Sense Manager HTML page from a prepared row model.
 * Pure string rendering without framework dependencies so it can be unit tested.
 *
 * @author Markus Michels - Initial contribution
 */
@NonNullByDefault
public class XSenseManagerPage {

    /**
     * Inline SVG data URI so the header icon always renders without depending on x-sense.com being
     * reachable from the browser (the servlet page never loads any other external resource).
     */
    static final String XSENSE_PAGE_LOGO_URL = "data:image/svg+xml,"
            + "%3Csvg xmlns='http://www.w3.org/2000/svg' viewBox='0 0 24 24'%3E"
            + "%3Ccircle cx='12' cy='12' r='11' fill='%23e64a19'/%3E"
            + "%3Cpath d='M12 5c-2.5 3-4 5.2-4 7.5A4 4 0 0 0 12 16.5a4 4 0 0 0 4-4C16 10.2 14.5 8 12 5z' "
            + "fill='%23fff'/%3E%3C/svg%3E";

    private static final String XSENSE_PAGE_LOGO_PLACEHOLDER = "%LOGO%";
    private static final String XSENSE_PAGE_HEAD = """
            <!DOCTYPE html>
            <html lang="en">
            <head>
            <meta charset="utf-8">
            <meta name="viewport" content="width=device-width, initial-scale=1">
            <title>X-Sense Manager</title>
            <style>
            body { font-family: 'Roboto', 'Helvetica Neue', Arial, sans-serif; margin: 0; background: #f5f5f5; color: #212121; }
            header { background: #e64a19; color: #fff; padding: 12px 24px; display: flex; align-items: center; gap: 12px; }
            header img { height: 28px; width: 28px; background: #fff; border-radius: 4px; padding: 2px; }
            header h1 { font-size: 20px; font-weight: 500; margin: 0; }
            main { padding: 24px; }
            table { border-collapse: collapse; width: 100%; background: #fff; box-shadow: 0 1px 3px rgba(0,0,0,.2); border-radius: 4px; overflow: hidden; }
            th { background: #fafafa; text-align: left; padding: 10px 12px; font-weight: 500; border-bottom: 2px solid #e0e0e0; }
            td { padding: 8px 12px; border-bottom: 1px solid #eee; vertical-align: top; }
            tr:hover td { background: #fff8f5; }
            .lvl1 { padding-left: 32px; } .lvl2 { padding-left: 56px; } .lvl3 { padding-left: 80px; }
            .status { font-weight: 500; padding: 2px 8px; border-radius: 10px; font-size: 12px; display: inline-block; }
            .ONLINE { background: #e8f5e9; color: #2e7d32; }
            .OFFLINE { background: #ffebee; color: #c62828; }
            .UNKNOWN, .INITIALIZING, .UNINITIALIZED { background: #fff3e0; color: #ef6c00; }
            .uid { color: #757575; font-size: 12px; }
            .cfg { font-size: 13px; color: #424242; }
            button { background: #e64a19; color: #fff; border: 0; border-radius: 4px; padding: 5px 10px; cursor: pointer; font-size: 12px; }
            button:hover { background: #bf360c; }
            form { display: inline; margin-right: 6px; }
            footer { padding: 12px 24px; color: #757575; font-size: 12px; }
            footer a { color: #e64a19; }
            </style>
            </head>
            <body>
            <header><img src="%LOGO%" alt="X-Sense"><h1>X-Sense Manager</h1></header>
            <main>
            <table>
            <tr><th>Thing</th><th>Type</th><th>Status</th><th>Configuration</th><th>Unique ID</th><th>Actions</th></tr>
            """
            .replace(XSENSE_PAGE_LOGO_PLACEHOLDER, XSENSE_PAGE_LOGO_URL);
    private static final String XSENSE_PAGE_FOOT = """
            </table>
            </main>
            <footer>openHAB X-Sense Binding &mdash; read-only overview with account actions. <a href="/settings/things/">Open Things in Main UI</a></footer>
            </body>
            </html>
            """;
    private static final String XSENSE_PAGE_ROW = "<tr><td class=\"lvl%d\"><b>%s</b><br><span class=\"uid\">%s</span></td>"
            + "<td>%s</td><td><span class=\"status %s\">%s</span>";
    private static final String XSENSE_PAGE_ROW_DETAIL = "<br><span class=\"cfg\">%s</span>";
    private static final String XSENSE_PAGE_ROW_CONFIG = "</td><td class=\"cfg\">%s</td><td class=\"cfg\">%s</td><td>";
    private static final String XSENSE_PAGE_ROW_END = "</td></tr>\n";
    private static final String XSENSE_PAGE_ACTION_FORM = "<form method=\"post\" action=\"%s\">"
            + "<input type=\"hidden\" name=\"%s\" value=\"%s\">" + "<input type=\"hidden\" name=\"%s\" value=\"%s\">"
            + "<input type=\"hidden\" name=\"%s\" value=\"%s\"><button>%s</button></form>";
    private static final String XSENSE_PAGE_LABEL_RESCAN = "Rescan";
    private static final String XSENSE_PAGE_LABEL_RECONNECT = "Reconnect";
    // Replaced in this order, so the ampersands of the entities are not escaped again
    private static final String[][] XSENSE_PAGE_ESCAPES = { { "&", "&amp;" }, { "<", "&lt;" }, { ">", "&gt;" },
            { "\"", "&quot;" } };

    /**
     * One row of the manager table.
     *
     * @param level tree indentation depth: 0 = account, 1 = home, 2 = station, 3 = sensor
     * @param type thing type id, e.g. "account" or "smoke"
     * @param status thing status name, e.g. "ONLINE"; drives the status badge CSS class
     * @param statusDetail status detail text, e.g. an offline reason; empty when not applicable
     * @param config pre-formatted, credential-masked configuration summary
     * @param accountActions whether to render the rescan/reconnect action buttons (account rows only)
     */
    public record Row(int level, String uid, String type, String label, String status, String statusDetail,
            String config, String uniqueId, boolean accountActions) {
    }

    /**
     * Escapes HTML special characters.
     */
    public static String escape(String text) {
        String escaped = text;
        for (String[] escape : XSENSE_PAGE_ESCAPES) {
            escaped = escaped.replace(escape[0], escape[1]);
        }
        return escaped;
    }

    /**
     * Renders the complete manager page.
     */
    public static String render(List<Row> rows, String servletUri, String csrfToken) {
        StringBuilder html = new StringBuilder();
        html.append(XSENSE_PAGE_HEAD);
        for (Row row : rows) {
            html.append(String.format(Locale.ROOT, XSENSE_PAGE_ROW, row.level(), escape(row.label()), escape(row.uid()),
                    escape(row.type()), escape(row.status()), escape(row.status())));
            if (!row.statusDetail().isBlank()) {
                html.append(String.format(Locale.ROOT, XSENSE_PAGE_ROW_DETAIL, escape(row.statusDetail())));
            }
            html.append(
                    String.format(Locale.ROOT, XSENSE_PAGE_ROW_CONFIG, escape(row.config()), escape(row.uniqueId())));
            if (row.accountActions()) {
                appendActionForm(html, servletUri, csrfToken, row, XSenseManagerServlet.XSENSE_MANAGER_ACTION_RESCAN,
                        XSENSE_PAGE_LABEL_RESCAN);
                appendActionForm(html, servletUri, csrfToken, row, XSenseManagerServlet.XSENSE_MANAGER_ACTION_RECONNECT,
                        XSENSE_PAGE_LABEL_RECONNECT);
            }
            html.append(XSENSE_PAGE_ROW_END);
        }
        html.append(XSENSE_PAGE_FOOT);
        return html.toString();
    }

    private static void appendActionForm(StringBuilder html, String servletUri, String csrfToken, Row row,
            String action, String label) {
        html.append(String.format(Locale.ROOT, XSENSE_PAGE_ACTION_FORM, escape(servletUri),
                XSenseManagerAuth.XSENSE_AUTH_CSRF_PARAMETER, escape(csrfToken),
                XSenseManagerServlet.XSENSE_MANAGER_PARAM_ACTION, action, XSenseManagerServlet.XSENSE_MANAGER_PARAM_UID,
                escape(row.uid()), label));
    }
}
