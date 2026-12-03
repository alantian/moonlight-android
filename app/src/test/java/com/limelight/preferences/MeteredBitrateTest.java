package com.limelight.preferences;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

// The bitrate a launch asks for with "Separate bitrate on metered networks"
public class MeteredBitrateTest {
    private static final int VIDEO = 40000;
    private static final int MODE_DEFAULT = 20000;
    private static final int METERED = 8000;

    private static int launch(boolean pyroWave, boolean enabled, boolean metered) {
        return PreferenceConfiguration.stockLaunchBitrate(pyroWave, VIDEO, MODE_DEFAULT, enabled, METERED, metered);
    }

    @Test
    public void offByDefaultLeavesTheVideoBitrate() {
        assertEquals(VIDEO, launch(false, false, true));
        assertEquals(VIDEO, launch(false, false, false));
        assertEquals(MODE_DEFAULT, launch(true, false, true));
    }

    @Test
    public void onlyAMeteredNetworkUsesIt() {
        assertEquals(VIDEO, launch(false, true, false));
        assertEquals(MODE_DEFAULT, launch(true, true, false));
        assertEquals(METERED, launch(false, true, true));
    }

    @Test
    public void pyroWaveChosenStockFallbackUsesItToo() {
        // The Video bitrate is PyroWave's; a stock codec on a metered network gets the metered value
        assertEquals(METERED, launch(true, true, true));
    }

    @Test
    public void useOnlyWhenEnabledAndMetered() {
        assertTrue(PreferenceConfiguration.useMeteredBitrate(true, true));
        assertFalse(PreferenceConfiguration.useMeteredBitrate(true, false));
        assertFalse(PreferenceConfiguration.useMeteredBitrate(false, true));
        assertFalse(PreferenceConfiguration.useMeteredBitrate(false, false));
    }

    @Test
    public void storedValueStaysInTheStockRange() {
        assertEquals(PreferenceConfiguration.DEFAULT_METERED_BITRATE_KBPS, PreferenceConfiguration.normalizeMeteredBitrate(0));
        assertEquals(PreferenceConfiguration.DEFAULT_METERED_BITRATE_KBPS, PreferenceConfiguration.normalizeMeteredBitrate(-5));
        assertEquals(500, PreferenceConfiguration.normalizeMeteredBitrate(100));
        assertEquals(12000, PreferenceConfiguration.normalizeMeteredBitrate(12000));
        assertEquals(PreferenceConfiguration.STOCK_MAX_BITRATE_KBPS,
                PreferenceConfiguration.normalizeMeteredBitrate(PreferenceConfiguration.STOCK_MAX_BITRATE_KBPS + 1));
    }

    @Test
    public void defaultIsANotch() {
        boolean found = false;
        for (int kbps : PreferenceConfiguration.STOCK_BITRATE_TABLE_KBPS) {
            found |= kbps == PreferenceConfiguration.DEFAULT_METERED_BITRATE_KBPS;
        }
        assertTrue(found);
    }
}
