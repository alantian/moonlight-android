package com.limelight.preferences;

import static org.junit.Assert.assertEquals;

import android.view.KeyEvent;

import org.junit.Test;

// SeekBarPreference.keyStepTarget: the Video bitrate slider's D-pad / arrow steps (1 Mbps below
// 100 Mbps, 25 Mbps above; PyroWave's 5 Mbps step below 100 Mbps), within the codec's range.
public class BitrateKeyStepTest {
    private static final int FINE = PreferenceConfiguration.BITRATE_FINE_KEY_STEP_KBPS;
    private static final int COARSE = PreferenceConfiguration.BITRATE_KEY_STEP_KBPS;
    private static final int BELOW = PreferenceConfiguration.BITRATE_FINE_KEY_STEP_BELOW_KBPS;
    private static final int STOCK_MAX = PreferenceConfiguration.STOCK_MAX_BITRATE_KBPS;

    private static int stock(int value, boolean up) {
        return SeekBarPreference.keyStepTarget(value, up, 500, STOCK_MAX, Math.max(500, FINE), COARSE, BELOW);
    }

    @Test
    public void stockRangeStopsAt2000Mbps() {
        assertEquals(2000000, STOCK_MAX);
        assertEquals(3000000, PreferenceConfiguration.PYROWAVE_MAX_BITRATE_KBPS);
    }

    @Test
    public void fineBelow100Mbps() {
        assertEquals(21000, stock(20000, true));
        assertEquals(19000, stock(20000, false));
        assertEquals(500, stock(1000, false));
        assertEquals(500, stock(500, false));
    }

    @Test
    public void neverJumpsAcross100Mbps() {
        assertEquals(100000, stock(99500, true));
        assertEquals(125000, stock(100000, true));
        assertEquals(99000, stock(100000, false));
        assertEquals(100000, stock(110000, false));
        assertEquals(100000, stock(125000, false));
    }

    @Test
    public void coarseAbove100MbpsAndClampedAtMax() {
        assertEquals(1025000, stock(1000000, true));
        assertEquals(975000, stock(1000000, false));
        assertEquals(STOCK_MAX, stock(1990000, true));
        assertEquals(STOCK_MAX, stock(STOCK_MAX, true));
    }

    @Test
    public void pyroWaveUsesItsStepBelow100Mbps() {
        int pw = PreferenceConfiguration.PYROWAVE_BITRATE_STEP_KBPS;
        int max = PreferenceConfiguration.PYROWAVE_MAX_BITRATE_KBPS;
        assertEquals(55000, SeekBarPreference.keyStepTarget(50000, true, 5000, max, Math.max(pw, FINE), COARSE, BELOW));
        assertEquals(45000, SeekBarPreference.keyStepTarget(50000, false, 5000, max, Math.max(pw, FINE), COARSE, BELOW));
        assertEquals(max, SeekBarPreference.keyStepTarget(2990000, true, 5000, max, Math.max(pw, FINE), COARSE, BELOW));
    }

    @Test
    public void keysAbsSeekBarStepsWith() {
        assertEquals(1, SeekBarPreference.keyStepDirection(KeyEvent.KEYCODE_DPAD_RIGHT, false));
        assertEquals(-1, SeekBarPreference.keyStepDirection(KeyEvent.KEYCODE_DPAD_LEFT, false));
        assertEquals(-1, SeekBarPreference.keyStepDirection(KeyEvent.KEYCODE_DPAD_RIGHT, true));
        assertEquals(1, SeekBarPreference.keyStepDirection(KeyEvent.KEYCODE_DPAD_LEFT, true));
        assertEquals(1, SeekBarPreference.keyStepDirection(KeyEvent.KEYCODE_PLUS, false));
        assertEquals(1, SeekBarPreference.keyStepDirection(KeyEvent.KEYCODE_EQUALS, true));
        assertEquals(1, SeekBarPreference.keyStepDirection(KeyEvent.KEYCODE_NUMPAD_ADD, false));
        assertEquals(-1, SeekBarPreference.keyStepDirection(KeyEvent.KEYCODE_MINUS, false));
        assertEquals(-1, SeekBarPreference.keyStepDirection(KeyEvent.KEYCODE_NUMPAD_SUBTRACT, true));
        assertEquals(0, SeekBarPreference.keyStepDirection(KeyEvent.KEYCODE_DPAD_UP, false));
        assertEquals(0, SeekBarPreference.keyStepDirection(KeyEvent.KEYCODE_ENTER, false));
    }
}
