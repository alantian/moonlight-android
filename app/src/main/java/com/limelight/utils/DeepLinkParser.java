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

    // Address rule for long DNS names (see isValidHost): starts with a letter, digit or '[',
    // then only letters, digits and . _ : % - [ ].
    private static final Pattern ADDRESS_PATTERN = Pattern.compile("^[A-Za-z0-9\\[][A-Za-z0-9._:%\\-\\[\\]]*$");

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

    /**
     * The host is only ever matched against the locally paired PCs (UUID, then name, then
     * address; DeepLinkActivity.findPairedComputers), never contacted as a new address. Same
     * rule as the Qt and iOS clients (deeplinkparser.cpp, MainFrameViewController.m):
     * <ul>
     * <li>a paired PC's name: 1-64 characters (code points), not only whitespace, no control or
     *     formatting characters (Unicode Cc, Cf, Zl, Zp: also bidi overrides, zero-width
     *     characters, BOM, U+2028/2029) and none of / \ ? # @ (spaces and non-ASCII letters
     *     are fine),</li>
     * <li>or, for long DNS names, {@link #ADDRESS_PATTERN}, up to 253 characters.</li>
     * </ul>
     */
    static boolean isValidHost(String host) {
        // U+FFFD: replacement for invalid UTF-8 (decode() already refuses that; same check as Qt and iOS)
        if (host == null || host.isEmpty() || host.length() > 253 || host.indexOf('\uFFFD') >= 0) {
            return false;
        }
        return isValidPcName(host) || ADDRESS_PATTERN.matcher(host).matches();
    }

    // The host is echoed in error dialogs, so these rules also keep a link from putting
    // multi-line or reordered text into them.
    static boolean isValidPcName(String host) {
        int count = host.codePointCount(0, host.length());
        if (count < 1 || count > 64 || isBlank(host)) {
            return false;
        }
        for (int i = 0; i < host.length(); ) {
            int c = host.codePointAt(i);
            i += Character.charCount(c);
            int type = Character.getType(c);
            if (type == Character.CONTROL || type == Character.FORMAT ||
                    type == Character.LINE_SEPARATOR || type == Character.PARAGRAPH_SEPARATOR) {
                return false;
            }
            if (c == '/' || c == '\\' || c == '?' || c == '#' || c == '@') {
                return false;
            }
        }
        return true;
    }

    // App names are free text, but reject control characters and absurd lengths
    static boolean isValidAppName(String app) {
        if (app == null || app.isEmpty() || app.length() > 256 || isBlank(app)) {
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

    // Only whitespace, in the Unicode sense (like Qt's QString::trimmed() and iOS's
    // whitespaceAndNewlineCharacterSet): String.trim() only strips <= U+0020, so it would
    // let an NBSP-only (U+00A0) or ideographic-space-only (U+3000) name through.
    static boolean isBlank(String s) {
        for (int i = 0; i < s.length(); ) {
            int c = s.codePointAt(i);
            i += Character.charCount(c);
            if (!Character.isWhitespace(c) && !Character.isSpaceChar(c)) {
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
