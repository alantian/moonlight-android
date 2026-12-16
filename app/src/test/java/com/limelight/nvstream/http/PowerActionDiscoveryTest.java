package com.limelight.nvstream.http;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/**
 * Vibeshine GET /power-actions/v1 discovery: Quit and Sleep waits only while the host grants
 * sleep but still reports SleepAvailable=0 (same rule as Moonlight Qt's PowerActions::grantedButBusy).
 */
public class PowerActionDiscoveryTest {
    private static String discovery(String allowed, String available) {
        return "<?xml version=\"1.0\" encoding=\"utf-8\"?><root status_code=\"200\">" +
                "<PowerActionVersion>1</PowerActionVersion><SleepSupported>1</SleepSupported>" +
                "<SleepAllowed>" + allowed + "</SleepAllowed><SleepAvailable>" + available + "</SleepAvailable>" +
                "<SleepActiveSessionPolicy>idle-only</SleepActiveSessionPolicy>" +
                "<SleepToken>" + "ab".repeat(32) + "</SleepToken></root>";
    }

    @Test
    public void availableHost() throws Exception {
        assertTrue(NvHTTP.isSleepGranted(discovery("1", "1")));
        assertTrue(NvHTTP.isSleepAvailable(discovery("1", "1")));
    }

    @Test
    public void grantedButBusyHost() throws Exception {
        // An app retained for Resume, or a session still tearing down after the quit
        assertTrue(NvHTTP.isSleepGranted(discovery("1", "0")));
        assertFalse(NvHTTP.isSleepAvailable(discovery("1", "0")));
    }

    @Test
    public void notGranted() throws Exception {
        assertFalse(NvHTTP.isSleepGranted(discovery("0", "0")));
        // Only the integer 1 counts (rule SL-1)
        assertFalse(NvHTTP.isSleepGranted(discovery("true", "1")));
        assertFalse(NvHTTP.isSleepAvailable(discovery("1", "true")));
        assertFalse(NvHTTP.isSleepGranted("<root status_code=\"200\"></root>"));
    }
}
