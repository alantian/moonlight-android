package com.limelight.preferences;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.Arrays;

// The Video bitrate slider's notch tables (the same on Moonlight Qt and iOS) and SeekBarPreference's
// mapping between a stored kbps value and a notch.
public class BitrateTableTest {
    private static final int[] STOCK = PreferenceConfiguration.STOCK_BITRATE_TABLE_KBPS;
    private static final int[] PYROWAVE = PreferenceConfiguration.PYROWAVE_BITRATE_TABLE_KBPS;

    @Test
    public void rangesMatchTheCodecLimits() {
        assertEquals(500, STOCK[0]);
        assertEquals(PreferenceConfiguration.STOCK_MAX_BITRATE_KBPS, STOCK[STOCK.length - 1]);
        assertEquals(PreferenceConfiguration.PYROWAVE_MIN_BITRATE_KBPS, PYROWAVE[0]);
        assertEquals(PreferenceConfiguration.PYROWAVE_MAX_BITRATE_KBPS, PYROWAVE[PYROWAVE.length - 1]);
    }

    // Choosing PyroWave raises the bitrate to the PyroWave default (the shared core's wire budget,
    // native), never below the 200 Mbps warning threshold, also when the native value is missing.
    @Test
    public void pyroWaveDefaultNeverBelowTheWarningThreshold() {
        assertEquals(PreferenceConfiguration.PYROWAVE_LOW_BITRATE_KBPS,
                PreferenceConfiguration.pyroWaveDefaultAtLeastThreshold(0));
        assertEquals(PreferenceConfiguration.PYROWAVE_LOW_BITRATE_KBPS,
                PreferenceConfiguration.pyroWaveDefaultAtLeastThreshold(100000));
        assertEquals(285000, PreferenceConfiguration.pyroWaveDefaultAtLeastThreshold(285000));
    }

    @Test
    public void tablesAscendAndStayShort() {
        for (int[] table : new int[][] {STOCK, PYROWAVE}) {
            for (int i = 1; i < table.length; i++) {
                assertTrue(table[i - 1] < table[i]);
            }
            assertTrue(table.length <= 60);
        }
        assertEquals(43, STOCK.length);
        assertEquals(38, PYROWAVE.length);
    }

    @Test
    public void sameNotchesWhereTheRangesOverlap() {
        int[] stockFrom5 = Arrays.stream(STOCK).filter(v -> v >= PYROWAVE[0]).toArray();
        int[] pyroWaveTo2000 = Arrays.stream(PYROWAVE).filter(v -> v <= STOCK[STOCK.length - 1]).toArray();
        assertArrayEquals(stockFrom5, pyroWaveTo2000);
    }

    @Test
    public void fineStepsAtCommonBitrates() {
        // 0.5 Mbps up to 3 Mbps, 1 Mbps up to 10, then 12/15/18/20/25/30 and 10 Mbps up to 80
        int[] low = Arrays.copyOfRange(STOCK, 0, 24);
        assertArrayEquals(new int[] {500, 1000, 1500, 2000, 2500, 3000, 4000, 5000, 6000, 7000, 8000, 9000,
                10000, 12000, 15000, 18000, 20000, 25000, 30000, 40000, 50000, 60000, 70000, 80000}, low);
    }

    @Test
    public void nearestNotch() {
        assertEquals(0, SeekBarPreference.nearestIndex(STOCK, 500));
        assertEquals(0, SeekBarPreference.nearestIndex(STOCK, 0));
        assertEquals(STOCK.length - 1, SeekBarPreference.nearestIndex(STOCK, 3000000));
        assertEquals(indexOf(STOCK, 20000), SeekBarPreference.nearestIndex(STOCK, 20000));
        assertEquals(indexOf(STOCK, 20000), SeekBarPreference.nearestIndex(STOCK, 22000));
        assertEquals(indexOf(STOCK, 25000), SeekBarPreference.nearestIndex(STOCK, 23000));
        // Ties go to the lower notch
        assertEquals(indexOf(STOCK, 80000), SeekBarPreference.nearestIndex(STOCK, 90000));
        assertEquals(indexOf(STOCK, 100000), SeekBarPreference.nearestIndex(STOCK, 90500));
        // PyroWave's table starts at 5 Mbps
        assertEquals(0, SeekBarPreference.nearestIndex(PYROWAVE, 500));
        assertEquals(PYROWAVE.length - 1, SeekBarPreference.nearestIndex(PYROWAVE, Integer.MAX_VALUE));
    }

    @Test
    public void storedValueKeptUntilMoved() {
        int index = SeekBarPreference.nearestIndex(STOCK, 22000);
        assertEquals(22000, SeekBarPreference.shownValue(STOCK, index, 22000, false));
        assertEquals(20000, SeekBarPreference.shownValue(STOCK, index, 22000, true));
        assertEquals(25000, SeekBarPreference.shownValue(STOCK, index + 1, 22000, true));
    }

    private static int indexOf(int[] table, int value) {
        for (int i = 0; i < table.length; i++) {
            if (table[i] == value) {
                return i;
            }
        }
        throw new AssertionError(value + " is not a notch");
    }
}
