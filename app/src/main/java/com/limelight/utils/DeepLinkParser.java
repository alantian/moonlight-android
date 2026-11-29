package com.limelight.utils;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * Parses "moonlight://" deep links. Same grammar and validation as the Qt client
 * (app/cli/deeplinkparser.cpp):
 *
 *   moonlight://stream?host=&lt;name|uuid|address&gt;&amp;app=&lt;app name&gt;
 *
 * Values must be percent-encoded ('+' is a literal plus, not a space). Only the
 * stream action exists: links never pair a host or quit a running app. The host
 * must be a locally paired computer and the stream must be confirmed by the user;
 * both are enforced by {@link com.limelight.DeepLinkActivity}, not here.
 *
 * Pure Java (no Android dependencies) so the parsing rules are easy to check.
 */
public final class DeepLinkParser {
    public static final String SCHEME = "moonlight";

    // Host names, IPv4/IPv6 literals (optionally bracketed, with zone id) and
    // UUIDs only. Notably no leading '-', whitespace or shell/option syntax.
    private static final Pattern HOST_PATTERN = Pattern.compile("^[A-Za-z0-9\\[][A-Za-z0-9._:%\\-\\[\\]]*$");

    public static final class StreamLink {
        public final String host;
        public final String app;

        StreamLink(String host, String app) {
            this.host = host;
            this.app = app;
        }
    }

    private DeepLinkParser() {}

    /** True for anything using our scheme ("moonlight:" — not just "moonlight://"). */
    public static boolean isDeepLink(String uri) {
        return uri != null && uri.regionMatches(true, 0, SCHEME + ":", 0, SCHEME.length() + 1);
    }

    /**
     * Returns the stream request carried by a well-formed stream link, or null if the
     * link is malformed, uses another action, or has a missing/invalid host or app.
     */
    public static StreamLink parse(String uri) {
        if (!isDeepLink(uri)) {
            return null;
        }

        String rest = uri.substring(SCHEME.length() + 1);
        if (!rest.startsWith("//")) {
            // "moonlight:stream?..." has no authority, so no action (Qt: empty host)
            return null;
        }
        rest = rest.substring(2);

        // Drop any fragment
        int hash = rest.indexOf('#');
        if (hash >= 0) {
            rest = rest.substring(0, hash);
        }

        String query = "";
        int q = rest.indexOf('?');
        if (q >= 0) {
            query = rest.substring(q + 1);
            rest = rest.substring(0, q);
        }

        // Authority (the action) ends at the first '/'. Any path is ignored, as in Qt.
        int slash = rest.indexOf('/');
        String action = slash >= 0 ? rest.substring(0, slash) : rest;
        if (!action.toLowerCase(Locale.ROOT).equals("stream")) {
            // Pairing (and quitting a running game) is never driven by a link:
            // a web page must not be able to pair a host or end a session.
            return null;
        }

        String host = null;
        String app = null;
        if (!query.isEmpty()) {
            for (String item : query.split("&", -1)) {
                int eq = item.indexOf('=');
                String key = decode(eq >= 0 ? item.substring(0, eq) : item);
                String value = decode(eq >= 0 ? item.substring(eq + 1) : "");
                if (key == null || value == null) {
                    // Invalid percent-encoding: treat the whole link as malformed
                    return null;
                }
                // First occurrence wins (QUrlQuery::queryItemValue)
                if (key.equals("host") && host == null) {
                    host = value;
                }
                else if (key.equals("app") && app == null) {
                    app = value;
                }
            }
        }

        if (!isValidHost(host) || !isValidAppName(app)) {
            return null;
        }

        return new StreamLink(host, app);
    }

    static boolean isValidHost(String host) {
        return host != null && !host.isEmpty() && host.length() <= 253 && HOST_PATTERN.matcher(host).matches();
    }

    // App names are free text, but reject control characters and absurd lengths
    static boolean isValidAppName(String app) {
        if (app == null || app.isEmpty() || app.length() > 256 || app.trim().isEmpty()) {
            return false;
        }
        for (int i = 0; i < app.length(); i++) {
            int type = Character.getType(app.charAt(i));
            if (type == Character.CONTROL || type == Character.FORMAT ||
                    type == Character.LINE_SEPARATOR || type == Character.PARAGRAPH_SEPARATOR) {
                return false;
            }
        }
        return true;
    }

    // Strict UTF-8 percent-decoding. '+' stays '+'. Returns null on invalid input.
    private static String decode(String s) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '%') {
                if (i + 2 >= s.length()) {
                    return null;
                }
                int hi = Character.digit(s.charAt(i + 1), 16);
                int lo = Character.digit(s.charAt(i + 2), 16);
                if (hi < 0 || lo < 0) {
                    return null;
                }
                out.write((hi << 4) | lo);
                i += 2;
            }
            else if (c > 0x7F) {
                // Raw non-ASCII isn't valid in a URI; browsers percent-encode it
                return null;
            }
            else {
                out.write(c);
            }
        }
        try {
            return StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(out.toByteArray()))
                    .toString();
        } catch (CharacterCodingException e) {
            return null;
        }
    }
}
