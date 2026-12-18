package com.limelight.utils;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import com.limelight.nvstream.http.NvApp;

import org.junit.Test;

import java.io.IOException;
import java.io.StringReader;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Frontend game entries (.art) for ES-DE / Daijisho / Pegasus. Vectors partly from
 * RamazanKara/nightjar@1a9f6ac11 (FrontendEntryTest), adapted to our names and rules.
 */
public class FrontendEntryTest {
    private static final String HOST = "6a1b2c3d-0000-4000-8000-000000000001";
    private static final String OTHER_HOST = "6a1b2c3d-0000-4000-8000-000000000002";

    private static Map<String, String> parse(String text) throws IOException {
        return FrontendEntry.parse(new StringReader(text));
    }

    private static NvApp app(String name, int id, String uuid) {
        NvApp app = new NvApp(name, id, false);
        app.setUuid(uuid);
        return app;
    }

    @Test
    public void roundTripsAnEntry() throws IOException {
        String text = FrontendEntry.serialize(HOST, "Gaming PC", "app-uuid", "Elden Ring", 42);
        Map<String, String> values = parse(text);
        assertEquals(HOST, values.get(FrontendEntry.KEY_HOST_UUID));
        assertEquals("Gaming PC", values.get(FrontendEntry.KEY_HOST_NAME));
        assertEquals("app-uuid", values.get(FrontendEntry.KEY_APP_UUID));
        assertEquals("Elden Ring", values.get(FrontendEntry.KEY_APP_NAME));
        assertEquals("42", values.get(FrontendEntry.KEY_APP_ID));
        assertTrue(FrontendEntry.exportedFor(values, HOST.toUpperCase()));
        assertFalse(FrontendEntry.exportedFor(values, OTHER_HOST));
    }

    @Test
    public void readsArtemisEntries() throws IOException {
        // As written by ApolloLauncherExport's generic generator: no export marker
        Map<String, String> values = parse("# Artemis app entry\n" +
                "[host_uuid] " + HOST + "\n[host_name] Desk\n[app_uuid] ABCD\n[app_name] Steam Big Picture\n");
        assertEquals(HOST, values.get(FrontendEntry.KEY_HOST_UUID));
        assertEquals("Steam Big Picture", values.get(FrontendEntry.KEY_APP_NAME));
        assertFalse(values.containsKey(FrontendEntry.KEY_APP_ID));
        assertTrue(FrontendEntry.namesApp(values));
        // Not ours: an export never overwrites or removes it
        assertFalse(FrontendEntry.exportedFor(values, HOST));
    }

    @Test
    public void hostOnlyEntryOpensTheAppList() throws IOException {
        assertFalse(FrontendEntry.namesApp(parse("[host_name] Desk\n")));
    }

    @Test
    public void toleratesBomCrlfAndBlankValues() throws IOException {
        Map<String, String> values = parse("\uFEFF[host_name] Desk\r\n[app_uuid]\r\n\r\n[APP_NAME] Hades\r\n");
        assertEquals("Desk", values.get(FrontendEntry.KEY_HOST_NAME));
        assertEquals("Hades", values.get(FrontendEntry.KEY_APP_NAME));
        assertFalse(values.containsKey(FrontendEntry.KEY_APP_UUID));
    }

    @Test
    public void rejectsFilesThatAreNotEntries() {
        String[] bad = {
                "PK\u0003\u0004 binary",
                "[app_name] No host here\n",
                "[] empty key\n",
                "[ ] blank key\n[host_name] Desk\n",
                "[host_name] Desk\nplain text line\n",
                "",
        };
        for (String text : bad) {
            try {
                parse(text);
                fail("accepted: " + text);
            } catch (IOException expected) {
                // expected
            }
        }
    }

    @Test
    public void rejectsOversizedFiles() {
        StringBuilder sb = new StringBuilder("[host_name] Desk\n");
        while (sb.length() <= FrontendEntry.MAX_CHARS) {
            sb.append("# padding padding padding padding padding padding\n");
        }
        try {
            parse(sb.toString());
            fail("accepted oversized entry");
        } catch (IOException expected) {
            // expected
        }
    }

    @Test
    public void serializeDropsLineBreaksAndMissingFields() throws IOException {
        String text = FrontendEntry.serialize(HOST, "Two\nLines", null, "Game", 0);
        assertFalse(text.contains("[app_uuid]"));
        assertFalse(text.contains("[app_id]"));
        assertEquals("Two Lines", parse(text).get(FrontendEntry.KEY_HOST_NAME));
    }

    @Test
    public void findsAppsByUuidThenIdThenName() {
        NvApp desktop = app("Desktop", 1, "UUID-D");
        NvApp steam = app("Steam", 2, "UUID-S");
        NvApp stock = app("Hades", 3, null); // stock Sunshine/GFE: no app UUID
        List<NvApp> apps = Arrays.asList(desktop, steam, stock);

        assertSame(steam, FrontendEntry.findApp(apps, "uuid-s", "1", "Desktop"));
        // Renamed on the host: still found by UUID
        assertSame(desktop, FrontendEntry.findApp(apps, "UUID-D", null, "Old name"));
        // Unknown UUID (app re-created): falls back to id, then name
        assertSame(steam, FrontendEntry.findApp(apps, "gone", "2", "Desktop"));
        assertSame(stock, FrontendEntry.findApp(apps, "gone", "99", "Hades"));
        assertSame(stock, FrontendEntry.findApp(apps, null, null, "Hades"));
        assertNull(FrontendEntry.findApp(apps, "gone", "99", "hades"));
        assertNull(FrontendEntry.findApp(apps, null, null, null));
    }

    @Test
    public void hostControlTilesAreRecognised() {
        // The trampoline refuses these even when an entry names them
        assertTrue(app("Remote Monitor", 5, "9a1c5a25-58fe-40e0-b9aa-7d3f00000005").isHostControl());
    }

    @Test
    public void fileNamesAreSafeForSdCards() {
        assertEquals("Half-Life 2 Episode One", FrontendEntry.fileBaseName("Half-Life 2: Episode One"));
        assertEquals("a b", FrontendEntry.fileBaseName("a/\\b"));
        assertEquals("Game", FrontendEntry.fileBaseName("..."));
        assertEquals("Game", FrontendEntry.fileBaseName(null));
        assertEquals("Desktop", FrontendEntry.fileBaseName(".Desktop. "));
        assertTrue(FrontendEntry.fileBaseName(new String(new char[300]).replace('\0', 'x')).length() <= 120);
    }

    @Test
    public void namesAvoidOtherFilesAndDuplicates() throws IOException {
        Map<String, Map<String, String>> existing = new HashMap<>();
        existing.put("desktop.art", parse(FrontendEntry.serialize(OTHER_HOST, "Laptop", null, "Desktop", 1)));
        existing.put("steam.art", parse(FrontendEntry.serialize(HOST, "Desk", null, "Steam", 2)));
        existing.put("notes.art", null); // unreadable / not an entry
        Set<String> used = new HashSet<>();

        // Our own earlier entry is reused
        assertEquals("Steam", FrontendEntry.chooseBaseName("Steam", "Desk", HOST, used, existing));
        // Another host's entry is kept; ours gets the host name (case-insensitive on FAT)
        assertEquals("DESKTOP (Desk)", FrontendEntry.chooseBaseName("DESKTOP", "Desk", HOST, used, existing));
        assertEquals("Notes (Desk)", FrontendEntry.chooseBaseName("Notes", "Desk", HOST, used, existing));

        // Two apps with the same file name in one export
        used.add("hades.art");
        assertEquals("Hades (Desk)", FrontendEntry.chooseBaseName("Hades", "Desk", HOST, used, existing));
        used.add("hades (desk).art");
        assertEquals("Hades (Desk 2)", FrontendEntry.chooseBaseName("Hades", "Desk", HOST, used, existing));
    }

    @Test
    public void longNamesStillGetUniqueSuffixes() {
        String longName = new String(new char[200]).replace('\0', 'x');
        Set<String> used = new HashSet<>();
        Map<String, Map<String, String>> existing = new HashMap<>();
        Set<String> seen = new HashSet<>();
        for (int i = 0; i < 4; i++) {
            String base = FrontendEntry.chooseBaseName(longName, longName, HOST, used, existing);
            assertTrue(base.length() <= 120);
            assertTrue(seen.add(base));
            used.add((base + FrontendEntry.EXTENSION).toLowerCase());
        }
    }

    @Test
    public void createsEsDeFilesWhenMissing() {
        String systems = FrontendEntry.mergeEsSystems(null);
        assertTrue(systems.startsWith("<?xml"));
        assertTrue(systems.contains("<name>moonlight_vibe</name>"));
        assertTrue(systems.contains("<path>%ROMPATH%/moonlight_vibe</path>"));
        assertTrue(systems.contains("%EMULATOR_MOONLIGHT_VIBE%"));
        assertTrue(systems.contains("%DATA%=%ROMPROVIDER%"));
        assertTrue(systems.trim().endsWith("</systemList>"));

        String rules = FrontendEntry.mergeEsFindRules("", "com.limelight.debug");
        assertTrue(rules.contains("<entry>com.limelight.debug/com.limelight.ShortcutTrampoline</entry>"));
        assertTrue(rules.trim().endsWith("</ruleList>"));
    }

    @Test
    public void keepsOtherCustomSystemsAndReplacesOurs() {
        String other = "<system>\n        <name>n64</name>\n        <path>/sdcard/n64</path>\n    </system>";
        String existing = "\uFEFF<?xml version=\"1.0\"?>\n<!-- my systems -->\n<systemList>\n    " + other + "\n</systemList>\n";

        String once = FrontendEntry.mergeEsSystems(existing);
        assertTrue(once.contains(other));
        assertTrue(once.contains("my systems"));
        assertEquals(1, count(once, "<name>moonlight_vibe</name>"));

        String twice = FrontendEntry.mergeEsSystems(once);
        assertTrue(twice.contains(other));
        assertEquals(1, count(twice, "<name>moonlight_vibe</name>"));
        assertEquals(1, count(twice, "</systemList>"));
    }

    @Test
    public void keepsOtherFindRulesAndReplacesOurs() {
        String existing = "<ruleList>\n    <emulator name=\"SPECCY\">\n        <rule type=\"androidpackage\">\n" +
                "            <entry>a/b</entry>\n        </rule>\n    </emulator>\n</ruleList>";
        String once = FrontendEntry.mergeEsFindRules(existing, "com.limelight");
        String twice = FrontendEntry.mergeEsFindRules(once, "com.limelight.root");
        assertTrue(twice.contains("<emulator name=\"SPECCY\">"));
        assertTrue(twice.contains("<entry>a/b</entry>"));
        assertTrue(twice.contains("com.limelight.root/com.limelight.ShortcutTrampoline"));
        assertFalse(twice.contains(">com.limelight/com.limelight.ShortcutTrampoline"));
        assertEquals(1, count(twice, "name=\"MOONLIGHT_VIBE\""));
        assertEquals(2, count(twice, "</emulator>"));
    }

    @Test
    public void neverRewritesFilesItCannotParse() {
        String[] bad = {
                "<systemList><system>", // truncated
                "<?xml version=\"1.0\"?><!DOCTYPE x [<!ENTITY e SYSTEM \"file:///etc/passwd\">]><systemList>&e;</systemList>",
                "<somethingElse/>",
        };
        for (String text : bad) {
            try {
                FrontendEntry.mergeEsSystems(text);
                fail("merged: " + text);
            } catch (IllegalArgumentException expected) {
                // expected
            }
        }
    }

    private static int count(String haystack, String needle) {
        int n = 0;
        for (int i = haystack.indexOf(needle); i >= 0; i = haystack.indexOf(needle, i + 1)) {
            n++;
        }
        return n;
    }
}
