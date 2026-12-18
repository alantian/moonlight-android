package com.limelight.utils;

import com.limelight.nvstream.http.NvApp;

import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.xml.sax.InputSource;
import org.xml.sax.SAXException;

import java.io.IOException;
import java.io.Reader;
import java.io.StringReader;
import java.io.StringWriter;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.parsers.ParserConfigurationException;
import javax.xml.transform.TransformerException;
import javax.xml.transform.TransformerFactory;
import javax.xml.transform.dom.DOMSource;
import javax.xml.transform.stream.StreamResult;

/**
 * Game entry files for ES-DE, Daijisho, Pegasus and other Android frontends.
 *
 * The format matches Artemis' ".art" files, so entries made by Apollo tools launch here too:
 * "#" comment lines, then one "[key] value" pair per line. Frontends start
 * {@link com.limelight.ShortcutTrampoline} with an explicit component, ACTION_VIEW and the file's
 * content URI.
 *
 * Ported from RamazanKara/nightjar@1a9f6ac11 (FrontendEntry), with the XML merge done on a parsed
 * document as Nightjar does it today.
 */
public final class FrontendEntry {
    public static final String EXTENSION = ".art";
    public static final String KEY_HOST_UUID = "host_uuid";
    public static final String KEY_HOST_NAME = "host_name";
    public static final String KEY_APP_UUID = "app_uuid";
    public static final String KEY_APP_NAME = "app_name";
    public static final String KEY_APP_ID = "app_id";
    /** Marks entries our export wrote, so a later export may delete them. Others are never touched. */
    public static final String KEY_EXPORTED = "moonlight_export";

    /** Entries are a few hundred bytes; anything larger is not a game entry. */
    public static final int MAX_CHARS = 16 * 1024;

    public static final String ES_SYSTEM_NAME = "moonlight_vibe";
    public static final String ES_EMULATOR_NAME = "MOONLIGHT_VIBE";
    public static final String ES_LABEL = "Moonlight";

    private FrontendEntry() {}

    public static String serialize(String hostUuid, String hostName, String appUuid, String appName, int appId) {
        StringBuilder sb = new StringBuilder("# Moonlight game entry\n");
        appendLine(sb, KEY_HOST_UUID, hostUuid);
        appendLine(sb, KEY_HOST_NAME, hostName);
        appendLine(sb, KEY_APP_UUID, appUuid);
        appendLine(sb, KEY_APP_NAME, appName);
        if (appId > 0) {
            appendLine(sb, KEY_APP_ID, Integer.toString(appId));
        }
        appendLine(sb, KEY_EXPORTED, "1");
        return sb.toString();
    }

    private static void appendLine(StringBuilder sb, String key, String value) {
        if (value == null) {
            return;
        }
        // Values are single-line by construction; strip line breaks a host or app name might carry
        String clean = value.replace('\r', ' ').replace('\n', ' ').trim();
        if (!clean.isEmpty()) {
            sb.append('[').append(key).append("] ").append(clean).append('\n');
        }
    }

    /**
     * Parses an entry. Unknown keys are kept; malformed lines, oversized files and entries without
     * a host are rejected, so an arbitrary file handed to us never starts a stream.
     */
    public static Map<String, String> parse(Reader source) throws IOException {
        char[] buffer = new char[MAX_CHARS + 1];
        int length = 0;
        int count;
        while (length < buffer.length && (count = source.read(buffer, length, buffer.length - length)) != -1) {
            length += count;
        }
        if (length > MAX_CHARS) {
            throw new IOException("Entry file is too large");
        }

        Map<String, String> values = new HashMap<>();
        String text = new String(buffer, 0, length);
        // A UTF-8 byte order mark from desktop editors precedes the first line
        if (text.startsWith("\uFEFF")) {
            text = text.substring(1);
        }
        for (String rawLine : text.split("\r\n|\r|\n")) {
            String line = rawLine.trim();
            if (line.isEmpty() || line.startsWith("#")) {
                continue;
            }
            int close = line.indexOf(']');
            if (!line.startsWith("[") || close < 2) {
                throw new IOException("Not a game entry file");
            }
            String key = line.substring(1, close).trim().toLowerCase(Locale.ROOT);
            String value = line.substring(close + 1).trim();
            if (key.isEmpty()) {
                throw new IOException("Not a game entry file");
            }
            if (!value.isEmpty()) {
                values.put(key, value);
            }
        }
        if (!values.containsKey(KEY_HOST_UUID) && !values.containsKey(KEY_HOST_NAME)) {
            throw new IOException("Entry names no host");
        }
        return values;
    }

    /** True if the entry names an app; entries without one open the host's app list. */
    public static boolean namesApp(Map<String, String> entry) {
        return entry.containsKey(KEY_APP_UUID) || entry.containsKey(KEY_APP_ID) || entry.containsKey(KEY_APP_NAME);
    }

    /**
     * Finds the entry's app in the host's (cached) app list: app UUID first, then app id, then
     * app name. Returns null if nothing matches. The caller refuses host-control tiles.
     */
    public static NvApp findApp(List<NvApp> apps, String appUuid, String appId, String appName) {
        if (appUuid != null && !appUuid.isEmpty()) {
            for (NvApp app : apps) {
                if (appUuid.equalsIgnoreCase(app.getUuid())) {
                    return app;
                }
            }
        }
        if (appId != null && !appId.isEmpty()) {
            for (NvApp app : apps) {
                if (appId.equals(Integer.toString(app.getAppId()))) {
                    return app;
                }
            }
        }
        if (appName != null && !appName.isEmpty()) {
            for (NvApp app : apps) {
                if (appName.equals(app.getAppName())) {
                    return app;
                }
            }
        }
        return null;
    }

    /** True if our export wrote this entry for this host (so it may update or delete it). */
    public static boolean exportedFor(Map<String, String> entry, String hostUuid) {
        return "1".equals(entry.get(KEY_EXPORTED)) && hostUuid != null &&
                hostUuid.equalsIgnoreCase(entry.get(KEY_HOST_UUID));
    }

    /** A file name that works on FAT/exFAT SD cards and in frontends' file lists. */
    public static String fileBaseName(String appName) {
        String name = appName == null ? "" : appName;
        StringBuilder sb = new StringBuilder(name.length());
        for (int i = 0; i < name.length(); i++) {
            char c = name.charAt(i);
            if (c < 0x20 || c == 0x7f || "\\/:*?\"<>|".indexOf(c) >= 0) {
                sb.append(' ');
            } else {
                sb.append(c);
            }
        }
        String base = sb.toString().replaceAll("\\s+", " ").trim();
        // Leading dots hide files; trailing dots and spaces are dropped by FAT
        base = base.replaceAll("^[.\\s]+", "").replaceAll("[.\\s]+$", "");
        if (base.length() > 120) {
            base = base.substring(0, 120).replaceAll("[.\\s]+$", "");
        }
        return base.isEmpty() ? "Game" : base;
    }

    /**
     * Picks the entry file name (without extension) for an app. Keeps the plain app name unless
     * that file is already used in this export, or exists and is not ours for this host (another
     * host's export or a file the user made); then the host name is added, then a number.
     * FAT/exFAT names are case-insensitive, so both maps are keyed by the lower-case file name.
     *
     * @param usedLower file names (lower case, with extension) already written by this export
     * @param existingLower entries in the folder (lower case, with extension); the value is the
     *                      parsed entry, or null for a file that isn't a readable entry
     */
    public static String chooseBaseName(String appName, String hostName, String hostUuid,
                                        Set<String> usedLower, Map<String, Map<String, String>> existingLower) {
        String base = fileBaseName(appName);
        if (isFree(base, hostUuid, usedLower, existingLower)) {
            return base;
        }
        // Shortened parts keep the suffix (and so the uniqueness) inside fileBaseName's length cap
        String app = shorten(base, 60);
        String host = shorten(fileBaseName(hostName), 40);
        String withHost = fileBaseName(app + " (" + host + ")");
        if (isFree(withHost, hostUuid, usedLower, existingLower)) {
            return withHost;
        }
        for (int n = 2; ; n++) {
            String numbered = fileBaseName(app + " (" + host + " " + n + ")");
            if (isFree(numbered, hostUuid, usedLower, existingLower)) {
                return numbered;
            }
        }
    }

    private static String shorten(String value, int max) {
        return value.length() <= max ? value : value.substring(0, max).trim();
    }

    private static boolean isFree(String base, String hostUuid, Set<String> usedLower,
                                  Map<String, Map<String, String>> existingLower) {
        String key = (base + EXTENSION).toLowerCase(Locale.ROOT);
        if (usedLower.contains(key)) {
            return false;
        }
        if (!existingLower.containsKey(key)) {
            return true;
        }
        Map<String, String> entry = existingLower.get(key);
        return entry != null && exportedFor(entry, hostUuid);
    }

    public static String esSystemBlock() {
        return "    <system>\n" +
                "        <name>" + ES_SYSTEM_NAME + "</name>\n" +
                "        <fullname>" + ES_LABEL + "</fullname>\n" +
                "        <path>%ROMPATH%/" + ES_SYSTEM_NAME + "</path>\n" +
                "        <extension>" + EXTENSION + " " + EXTENSION.toUpperCase(Locale.ROOT) + "</extension>\n" +
                "        <command label=\"" + ES_LABEL + "\">%EMULATOR_" + ES_EMULATOR_NAME + "% %ACTIVITY_CLEAR_TASK% %ACTIVITY_CLEAR_TOP% " +
                "%ACTION%=android.intent.action.VIEW %DATA%=%ROMPROVIDER%</command>\n" +
                "        <platform>pc</platform>\n" +
                "        <theme>windows</theme>\n" +
                "    </system>\n";
    }

    public static String esFindRuleBlock(String packageName) {
        return "    <emulator name=\"" + ES_EMULATOR_NAME + "\">\n" +
                "        <!-- Moonlight game streaming client -->\n" +
                "        <rule type=\"androidpackage\">\n" +
                "            <entry>" + xmlEscape(packageName) + "/com.limelight.ShortcutTrampoline</entry>\n" +
                "        </rule>\n" +
                "    </emulator>\n";
    }

    /** Adds or replaces our system in ES-DE's custom_systems/es_systems.xml; keeps everything else. */
    public static String mergeEsSystems(String existing) {
        return mergeBlock(existing, "systemList", "system", ES_SYSTEM_NAME, esSystemBlock());
    }

    /** Adds or replaces our emulator in ES-DE's custom_systems/es_find_rules.xml; keeps everything else. */
    public static String mergeEsFindRules(String existing, String packageName) {
        return mergeBlock(existing, "ruleList", "emulator", ES_EMULATOR_NAME, esFindRuleBlock(packageName));
    }

    /** @throws IllegalArgumentException if the existing file is not a valid ES-DE file of that kind */
    private static String mergeBlock(String existing, String root, String tag, String name, String block) {
        if (existing != null && existing.startsWith("\uFEFF")) {
            existing = existing.substring(1);
        }
        if (existing == null || existing.trim().isEmpty()) {
            return "<?xml version=\"1.0\"?>\n<" + root + ">\n" + block + "</" + root + ">\n";
        }
        // ES-DE files have no DTD; never resolve entities from files or the network
        if (existing.contains("<!DOCTYPE")) {
            throw new IllegalArgumentException("ES-DE XML must not contain a DTD");
        }
        try {
            DocumentBuilder builder = DocumentBuilderFactory.newInstance().newDocumentBuilder();
            builder.setEntityResolver((publicId, systemId) -> {
                throw new SAXException("External entities are not supported");
            });
            Document document = builder.parse(new InputSource(new StringReader(existing)));
            Element parent = document.getDocumentElement();
            if (!root.equals(parent.getTagName())) {
                throw new IllegalArgumentException("Unexpected ES-DE XML root " + parent.getTagName());
            }
            Node replacement = document.importNode(
                    builder.parse(new InputSource(new StringReader(block))).getDocumentElement(), true);
            boolean replaced = false;
            for (Node child = parent.getFirstChild(); child != null; ) {
                Node next = child.getNextSibling();
                if (child instanceof Element && tag.equals(child.getNodeName()) &&
                        name.equals(blockName((Element) child, tag))) {
                    if (replaced) {
                        parent.removeChild(child);
                    } else {
                        parent.replaceChild(replacement, child);
                        replaced = true;
                    }
                }
                child = next;
            }
            if (!replaced) {
                parent.appendChild(document.createTextNode("    "));
                parent.appendChild(replacement);
                parent.appendChild(document.createTextNode("\n"));
            }
            StringWriter result = new StringWriter();
            TransformerFactory.newInstance().newTransformer().transform(new DOMSource(document), new StreamResult(result));
            return result.toString().replace("\r\n", "\n");
        } catch (ParserConfigurationException | SAXException | IOException | TransformerException e) {
            throw new IllegalArgumentException("Unable to merge ES-DE XML", e);
        }
    }

    // <system><name>x</name>…</system> or <emulator name="x">…</emulator>
    private static String blockName(Element element, String tag) {
        if ("system".equals(tag)) {
            for (Node field = element.getFirstChild(); field != null; field = field.getNextSibling()) {
                if (field instanceof Element && "name".equals(field.getNodeName())) {
                    return field.getTextContent().trim();
                }
            }
            return "";
        }
        return element.getAttribute("name");
    }

    static String xmlEscape(String value) {
        if (value == null) {
            return "";
        }
        return value.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
                .replace("\"", "&quot;").replace("'", "&apos;");
    }
}
