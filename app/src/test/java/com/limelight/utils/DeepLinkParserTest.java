package com.limelight.utils;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;

import org.junit.Test;

/**
 * moonlight://stream host/app rules. The host vectors are shared with the Qt client
 * (tests/deeplink/tst_deeplinkparser.cpp) and iOS: same rule, same results.
 */
public class DeepLinkParserTest {
    private static String repeat(String s, int n) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < n; i++) {
            sb.append(s);
        }
        return sb.toString();
    }

    private static void valid(String encodedHost, String decodedHost) {
        DeepLinkParser.StreamLink link = DeepLinkParser.parse("moonlight://stream?host=" + encodedHost + "&app=Desktop");
        assertNotNull(encodedHost, link);
        assertEquals(decodedHost, link.host);
        assertEquals("Desktop", link.app);
    }

    private static void invalid(String encodedHost) {
        assertNull(encodedHost, DeepLinkParser.parse("moonlight://stream?host=" + encodedHost + "&app=Desktop"));
    }

    @Test
    public void addressesAndUuidsStillWork() {
        valid("192.168.1.5", "192.168.1.5");
        valid("%5Bfe80%3A%3A1%25eth0%5D", "[fe80::1%eth0]");
        valid("gaming-pc", "gaming-pc");
        valid("0123ABCD-4567-89ab-cdef-0123456789AB", "0123ABCD-4567-89ab-cdef-0123456789AB");
        String longDns = repeat("a", 60) + "." + repeat("b", 60) + ".example.com";
        valid(longDns, longDns); // > 64 characters, but a DNS name
    }

    @Test
    public void pcNamesWithSpacesAndNonAscii() {
        valid("Gaming%20PC", "Gaming PC");
        valid("B%C3%BCro", "Büro");
        valid("%E5%AE%A2%E5%BB%B3", "客廳");
        valid("Tom's%20PC%20(2)", "Tom's PC (2)");
        valid("-leading-dash", "-leading-dash");
        valid(repeat("a", 64), repeat("a", 64));
        valid(repeat("a", 65), repeat("a", 65)); // DNS-name rule
    }

    @Test
    public void lengthCountsCodePoints() {
        // U+1F3AE: 64 code points = 128 UTF-16 units
        valid(repeat("%F0%9F%8E%AE", 64), repeat("🎮", 64));
        invalid(repeat("%F0%9F%8E%AE", 65));
        invalid(repeat("a", 64) + "%20");
    }

    @Test
    public void rejectedHosts() {
        invalid("");
        invalid("Gaming%0APC");
        invalid("Gaming%09PC");
        invalid("Gaming%00PC");
        invalid("Gaming%7FPC");
        invalid("a%2Fb");
        invalid("a%5Cb");
        invalid("a%3Fb");
        invalid("a%23b");
        invalid("user%40pc");
    }

    @Test
    public void rejectedInvisibleAndMultiLineHosts() {
        // The host is echoed in error dialogs
        invalid("%20");
        invalid("%20%20%20");
        invalid("%C2%A0");            // U+00A0 only
        invalid("%E3%80%80");         // U+3000 only
        invalid("%20%C2%A0%E2%80%83"); // mixed Unicode spaces
        invalid("Gaming%E2%80%A8PC"); // U+2028
        invalid("Gaming%E2%80%A9PC"); // U+2029
        invalid("Gaming%E2%80%AEPC"); // U+202E
        invalid("Gaming%C2%85PC");    // U+0085
        invalid("Gaming%E2%80%8BPC"); // U+200B
        invalid("%EF%BB%BFGaming");   // U+FEFF
        // Invalid UTF-8
        invalid("B%FCro");
        invalid("Gaming%C3PC");
        invalid("Gaming%EF%BF%BDPC"); // U+FFFD
    }

    @Test
    public void onlyTheStreamActionIsAccepted() {
        assertNull(DeepLinkParser.parse("moonlight://pair?host=Gaming%20PC&app=Desktop"));
        assertNull(DeepLinkParser.parse("moonlight:stream?host=Gaming%20PC&app=Desktop"));
        assertNull(DeepLinkParser.parse("moonlight://stream?host=Gaming%20PC"));
    }

    @Test
    public void unicodeSpacesInsideNamesAreFineButNotBlankNames() {
        valid("Gaming%C2%A0PC", "Gaming\u00A0PC");
        assertNull(DeepLinkParser.parse("moonlight://stream?host=Gaming%20PC&app=%C2%A0"));
        assertNull(DeepLinkParser.parse("moonlight://stream?host=Gaming%20PC&app=%E3%80%80"));
    }
}
