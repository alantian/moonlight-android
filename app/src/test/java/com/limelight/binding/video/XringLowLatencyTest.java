package com.limelight.binding.video;

import org.junit.Test;
import static org.junit.Assert.*;

public class XringLowLatencyTest {
    @Test public void matchOnlyXringDecodersOnAndroid11OrLater() {
        assertTrue(XringLowLatency.matches(30, "C2.XRing.hevc.decoder"));
        assertTrue(XringLowLatency.matches(35, "c2.xring.av1.decoder"));
        assertFalse(XringLowLatency.matches(29, "c2.xring.avc.decoder"));
        assertFalse(XringLowLatency.matches(35, "c2.xring.hevc.encoder"));
        assertFalse(XringLowLatency.matches(35, "c2.qti.avc.decoder"));
    }

    @Test public void retryNeverReappliesHints() {
        assertTrue(XringLowLatency.useHints(true, true, 0));
        assertFalse(XringLowLatency.useHints(false, true, 0));
        assertFalse(XringLowLatency.useHints(true, false, 0));
        assertFalse(XringLowLatency.useHints(true, true, 1));
    }
}
