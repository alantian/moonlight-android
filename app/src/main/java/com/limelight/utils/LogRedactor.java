package com.limelight.utils;

import java.util.HashMap;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Log redaction, rule for rule the same as our Qt client (alantian/moonlight-qt
 * app/main.cpp logToLoggerStream() for the live log, app/diagnostics/debuglogs.cpp
 * DebugLogs::redact() for exported logs).
 */
public final class LogRedactor {
    private LogRedactor() {}

    // ---- Live log (every LimeLog line, debug mode on or off) ----
    // Session encryption key and key id from launch/resume URLs
    private static final Pattern LIVE_RIKEY = Pattern.compile("&rikey=\\w+");
    private static final Pattern LIVE_RIKEYID = Pattern.compile("&rikeyid=[\\d-]+");
    // Pairing requests carry the PIN-derived salt/challenges and certificates.
    // Together they allow brute-forcing the 4-digit PIN, so never log them.
    private static final Pattern LIVE_PAIRING = Pattern.compile(
            "\\b(salt|clientcert|clientchallenge|serverchallengeresp|clientpairingsecret)=[0-9A-Fa-f]+");
    // The client unique id and one-time request tokens (power actions, PyroWave probe)
    private static final Pattern LIVE_ID_TOKEN = Pattern.compile("\\b(uniqueid|token)=[^&\\s\"']+");

    // ---- Export (also applied to the live log: pairing responses are logged in debug mode) ----
    private static final Pattern EXPORT_PARAMS = Pattern.compile(
            "\\b(salt|clientcert|clientchallenge|serverchallengeresp|clientpairingsecret|rikey|rikeyid|pin|uniqueid|token)=[^&\\s\"']+",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern XML_SECRETS = Pattern.compile(
            "<(plaincert|challengeresponse|pairingsecret|encodedcipher|secret)>[^<]*</",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern IPV4 = Pattern.compile(
            "(?<![\\d.])(?:(?:25[0-5]|2[0-4]\\d|1\\d\\d|[1-9]?\\d)\\.){3}(?:25[0-5]|2[0-4]\\d|1\\d\\d|[1-9]?\\d)(?![\\d.])");
    // IPv6: either 5+ colon-separated hex groups, or a "::"-compressed form
    // containing a digit. Clock times (12:34:56) have too few groups.
    private static final Pattern IPV6 = Pattern.compile(
            "(?<![\\w:])(?:(?:[0-9a-fA-F]{1,4}:){4,7}[0-9a-fA-F]{1,4}"
                    + "|(?=[0-9a-fA-F:]*\\d)(?:[0-9a-fA-F]{1,4}:){1,6}:(?:[0-9a-fA-F]{1,4}(?::[0-9a-fA-F]{1,4}){0,5})?)"
                    + "(?:%\\w+)?(?![\\w:])");
    // Dotted version numbers (GFE/Sunshine "appversion") look like IPv4
    // addresses; keep them when the line talks about versions.
    private static final Pattern VERSION_PREFIX = Pattern.compile(
            "(version|gfe)[\"'=:\\s]{0,4}$", Pattern.CASE_INSENSITIVE);

    private static volatile Pattern uniqueIdPattern;

    /** The client unique id; also printed outside URLs, so every literal occurrence is removed. */
    public static void setUniqueId(String id) {
        uniqueIdPattern = (id == null || id.length() < 8) ? null :
                Pattern.compile(Pattern.quote(id), Pattern.CASE_INSENSITIVE);
    }

    private static String replaceUniqueId(String text) {
        Pattern p = uniqueIdPattern;
        return p == null ? text : p.matcher(text).replaceAll("<uniqueid>");
    }

    /** Applied to every line before it reaches logcat or a log file. */
    public static String redactLive(String message) {
        if (message == null) {
            return null;
        }
        String text = LIVE_RIKEY.matcher(message).replaceAll("&rikey=REDACTED");
        text = LIVE_RIKEYID.matcher(text).replaceAll("&rikeyid=REDACTED");
        text = LIVE_PAIRING.matcher(text).replaceAll("$1=REDACTED");
        text = LIVE_ID_TOKEN.matcher(text).replaceAll("$1=REDACTED");
        text = XML_SECRETS.matcher(text).replaceAll("<$1>REDACTED</");
        return replaceUniqueId(text);
    }

    /** Applied to each exported file; host address tokens (&lt;ip#N&gt;) are numbered per file. */
    public static String redactForExport(String input) {
        String text = EXPORT_PARAMS.matcher(input).replaceAll("$1=REDACTED");
        text = replaceUniqueId(text);
        text = XML_SECRETS.matcher(text).replaceAll("<$1>REDACTED</");

        // Host addresses: replace each distinct address with a stable token so
        // different hosts stay distinguishable. Loopback/unspecified are kept.
        HashMap<String, Integer> tokens = new HashMap<>();
        text = replaceAddresses(text, IPV6, tokens);
        text = replaceAddresses(text, IPV4, tokens);
        return text;
    }

    private static String replaceAddresses(String text, Pattern re, HashMap<String, Integer> tokens) {
        Matcher m = re.matcher(text);
        StringBuilder out = new StringBuilder(text.length());
        int last = 0;
        while (m.find()) {
            String address = m.group();
            out.append(text, last, m.start());
            String before = text.substring(Math.max(0, m.start() - 24), m.start());
            if (address.equals("127.0.0.1") || address.equals("0.0.0.0") || address.equals("::1") ||
                    VERSION_PREFIX.matcher(before).find()) {
                out.append(address);
            }
            else {
                String key = address.toLowerCase(Locale.ROOT);
                Integer token = tokens.get(key);
                if (token == null) {
                    token = tokens.size() + 1;
                    tokens.put(key, token);
                }
                out.append("<ip#").append(token).append('>');
            }
            last = m.end();
        }
        out.append(text, last, text.length());
        return out.toString();
    }
}
