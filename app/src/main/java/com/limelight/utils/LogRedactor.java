package com.limelight.utils;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.Reader;
import java.io.Writer;
import java.util.HashMap;
import java.util.LinkedHashSet;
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
    private static final Pattern LIVE_ID_TOKEN = Pattern.compile("\\b(uniqueid|token|sleeptoken)=[^&\\s\"']+", Pattern.CASE_INSENSITIVE);

    // ---- Export (also applied to the live log: pairing responses are logged in debug mode) ----
    private static final Pattern EXPORT_PARAMS = Pattern.compile(
            "\\b(salt|clientcert|clientchallenge|serverchallengeresp|clientpairingsecret|rikey|rikeyid|pin|uniqueid|token|sleeptoken)=[^&\\s\"']+",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern XML_SECRETS = Pattern.compile(
            "<(plaincert|challengeresponse|pairingsecret|encodedcipher|secret|sleeptoken|token)>[^<]*(?=</|\\z)",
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
    // MAC addresses (aa:bb:cc:dd:ee:ff or aa-bb-...), before IPv6, which would take them as 6 groups
    private static final Pattern MAC = Pattern.compile(
            "(?<![0-9A-Fa-f:-])[0-9A-Fa-f]{2}([:-])(?:[0-9A-Fa-f]{2}\\1){4}[0-9A-Fa-f]{2}(?![0-9A-Fa-f:-])");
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
        text = XML_SECRETS.matcher(text).replaceAll("<$1>REDACTED");
        return replaceUniqueId(text);
    }

    /** Applied to each exported file; MAC (&lt;mac#N&gt;) and host address (&lt;ip#N&gt;) tokens are numbered per file. */
    public static String redactForExport(String input) {
        FileState state = new FileState(false);
        String text = redactSecretsForExport(input);
        text = XML_SECRETS.matcher(text).replaceAll("<$1>REDACTED");
        text = replaceStage("", text, MAC, state::mac);
        text = replaceStage("", text, IPV6, state::ipv6);
        return replaceStage("", text, IPV4, state::ipv4);
    }

    /** Streams one exported file through the same rules as redactForExport(), with identical output. */
    public interface Source {
        Reader open() throws IOException;
    }

    /**
     * Record by record, so a 32 MB log is never held as one string. Two passes over
     * the source: whole-text redaction numbers every IPv6 address before any IPv4
     * one, so the first pass only collects addresses and the second writes.
     */
    public static void redactForExport(Source source, Writer out) throws IOException {
        FileState state = new FileState(true);
        streamPass(source, state, null);
        state.finishFirstPass();
        streamPass(source, state, out);
    }

    // Rules that never look outside the current line (or XML element)
    private static String redactSecretsForExport(String text) {
        text = EXPORT_PARAMS.matcher(text).replaceAll("$1=REDACTED");
        return replaceUniqueId(text);
    }

    private static final Pattern OPEN_XML_SECRET = Pattern.compile(
            "<(plaincert|challengeresponse|pairingsecret|encodedcipher|secret|sleeptoken|token)>[^<]*\\z",
            Pattern.CASE_INSENSITIVE);
    // A record never grows beyond this while waiting for a secret element to close
    private static final int MAX_RECORD_CHARS = 4 * 1024 * 1024;
    // Each address rule sees this much of the previous record (version prefix window)
    private static final int CONTEXT_CHARS = 24;

    private static void streamPass(Source source, FileState state, Writer out) throws IOException {
        String[] context = {"", "", ""};
        StringBuilder record = new StringBuilder();
        StringBuilder line = new StringBuilder();
        try (Reader reader = new BufferedReader(source.open(), 64 * 1024)) {
            int c;
            while (true) {
                c = reader.read();
                if (c >= 0) {
                    line.append((char) c);
                    if (c != '\n') {
                        continue;
                    }
                }
                if (line.length() > 0) {
                    // The per-line rules can't span a newline, so applying them line by line is exact
                    record.append(redactSecretsForExport(line.toString()));
                    line.setLength(0);
                }
                // A secret element still open at the end of the record may close on a later line
                if (c >= 0 && record.length() < MAX_RECORD_CHARS && OPEN_XML_SECRET.matcher(record).find()) {
                    continue;
                }
                if (record.length() > 0) {
                    String text = XML_SECRETS.matcher(record).replaceAll("<$1>REDACTED");
                    record.setLength(0);
                    String macInput = text;
                    text = replaceStage(context[0], text, MAC, state::mac);
                    String ipv6Input = text;
                    text = replaceStage(context[1], text, IPV6, state::ipv6);
                    String ipv4Input = text;
                    text = replaceStage(context[2], text, IPV4, state::ipv4);
                    context[0] = tail(context[0], macInput);
                    context[1] = tail(context[1], ipv6Input);
                    context[2] = tail(context[2], ipv4Input);
                    if (out != null) {
                        out.write(text);
                    }
                }
                if (c < 0) {
                    break;
                }
            }
        }
    }

    private static String tail(String context, String text) {
        if (text.length() >= CONTEXT_CHARS) {
            return text.substring(text.length() - CONTEXT_CHARS);
        }
        String joined = context + text;
        return joined.substring(Math.max(0, joined.length() - CONTEXT_CHARS));
    }

    private interface Replacer {
        // Replacement for address, or null to keep it; before = up to 24 chars preceding it
        String replace(String address, String before);
    }

    // Replaces the matches in text; context is the end of the previous record, visible
    // to lookbehinds and the version-prefix window as in a whole-text pass.
    private static String replaceStage(String context, String text, Pattern re, Replacer replacer) {
        String all = context + text;
        Matcher m = re.matcher(all);
        m.region(context.length(), all.length());
        m.useTransparentBounds(true);
        m.useAnchoringBounds(false);
        StringBuilder out = new StringBuilder(text.length());
        int last = context.length();
        while (m.find()) {
            out.append(all, last, m.start());
            String address = m.group();
            String replacement = replacer.replace(address, all.substring(Math.max(0, m.start() - CONTEXT_CHARS), m.start()));
            out.append(replacement != null ? replacement : address);
            last = m.end();
        }
        out.append(all, last, all.length());
        return out.toString();
    }

    /** Token numbering of one exported file. */
    private static final class FileState {
        private final HashMap<String, Integer> macs = new HashMap<>();
        private final HashMap<String, Integer> ips = new HashMap<>();
        // Streaming first pass: IPv4 numbers are assigned only after every IPv6 one
        private boolean deferIpv4;
        private final LinkedHashSet<String> pendingIpv4 = new LinkedHashSet<>();

        FileState(boolean streaming) {
            deferIpv4 = streaming;
        }

        void finishFirstPass() {
            for (String key : pendingIpv4) {
                token(ips, key);
            }
            pendingIpv4.clear();
            deferIpv4 = false;
        }

        private static int token(HashMap<String, Integer> tokens, String key) {
            Integer token = tokens.get(key);
            if (token == null) {
                token = tokens.size() + 1;
                tokens.put(key, token);
            }
            return token;
        }

        String mac(String address, String before) {
            String key = address.toLowerCase(Locale.ROOT);
            // All-zero MAC (stock hosts without one) is kept like 0.0.0.0
            if (key.replaceAll("[0:-]", "").isEmpty()) {
                return null;
            }
            return "<mac#" + token(macs, key) + ">";
        }

        private static boolean keepAddress(String address, String before) {
            return address.equals("127.0.0.1") || address.equals("0.0.0.0") || address.equals("::1") ||
                    VERSION_PREFIX.matcher(before).find();
        }

        String ipv6(String address, String before) {
            // A MAC still present here is a kept all-zero one, not an IPv6 address
            if (keepAddress(address, before) || MAC.matcher(address).matches()) {
                return null;
            }
            return "<ip#" + token(ips, address.toLowerCase(Locale.ROOT)) + ">";
        }

        String ipv4(String address, String before) {
            if (keepAddress(address, before)) {
                return null;
            }
            String key = address.toLowerCase(Locale.ROOT);
            if (deferIpv4 && !ips.containsKey(key)) {
                // Placeholder; the first pass output is discarded
                pendingIpv4.add(key);
                return "<ip#?>";
            }
            return "<ip#" + token(ips, key) + ">";
        }
    }
}
