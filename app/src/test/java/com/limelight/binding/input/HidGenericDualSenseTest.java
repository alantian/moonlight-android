package com.limelight.binding.input;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import android.view.KeyEvent;

import org.junit.Test;

public class HidGenericDualSenseTest {
    private static final int R = 30; // Android 11
    private static final int S = 31; // Android 12

    @Test
    public void hidGenericDualSenseOnAndroid11Matches() {
        assertTrue(HidGenericDualSense.matches(R, 0x054c, 0x0ce6, true, 0.06f, false, true));
    }

    @Test
    public void hidPlaystationDriverDoesNotMatch() {
        // hid-playstation: no flat on the triggers and BTN_THUMBR present
        assertFalse(HidGenericDualSense.matches(R, 0x054c, 0x0ce6, true, 0f, true, true));
        assertFalse(HidGenericDualSense.matches(R, 0x054c, 0x0ce6, true, 0f, false, true));
        assertFalse(HidGenericDualSense.matches(R, 0x054c, 0x0ce6, true, 0.06f, true, true));
    }

    @Test
    public void onlyAndroid11AndOlder() {
        assertFalse(HidGenericDualSense.matches(S, 0x054c, 0x0ce6, true, 0.06f, false, true));
        assertTrue(HidGenericDualSense.matches(29, 0x054c, 0x0ce6, true, 0.06f, false, true));
    }

    @Test
    public void onlyTheDualSense() {
        assertFalse(HidGenericDualSense.matches(R, 0x054c, 0x09cc, true, 0.06f, false, true)); // DS4
        assertFalse(HidGenericDualSense.matches(R, 0x054c, 0x0df2, true, 0.06f, false, true)); // Edge
        assertFalse(HidGenericDualSense.matches(R, 0x045e, 0x0ce6, true, 0.06f, false, true));
    }

    @Test
    public void needsBothAxisPairs() {
        assertFalse(HidGenericDualSense.matches(R, 0x054c, 0x0ce6, false, 0.06f, false, true));
        assertFalse(HidGenericDualSense.matches(R, 0x054c, 0x0ce6, true, 0.06f, false, false));
    }

    @Test
    public void buttonsByScanCode() {
        assertEquals(KeyEvent.KEYCODE_BUTTON_X, HidGenericDualSense.keyCodeForScanCode(0x130));
        assertEquals(KeyEvent.KEYCODE_BUTTON_A, HidGenericDualSense.keyCodeForScanCode(0x131));
        assertEquals(KeyEvent.KEYCODE_BUTTON_B, HidGenericDualSense.keyCodeForScanCode(0x132));
        assertEquals(KeyEvent.KEYCODE_BUTTON_Y, HidGenericDualSense.keyCodeForScanCode(0x133));
        assertEquals(KeyEvent.KEYCODE_BUTTON_L1, HidGenericDualSense.keyCodeForScanCode(0x134));
        assertEquals(KeyEvent.KEYCODE_BUTTON_R1, HidGenericDualSense.keyCodeForScanCode(0x135));
        assertEquals(KeyEvent.KEYCODE_BUTTON_L2, HidGenericDualSense.keyCodeForScanCode(0x136));
        assertEquals(KeyEvent.KEYCODE_BUTTON_R2, HidGenericDualSense.keyCodeForScanCode(0x137));
        assertEquals(KeyEvent.KEYCODE_BUTTON_SELECT, HidGenericDualSense.keyCodeForScanCode(0x138));
        assertEquals(KeyEvent.KEYCODE_BUTTON_START, HidGenericDualSense.keyCodeForScanCode(0x139));
        assertEquals(KeyEvent.KEYCODE_BUTTON_THUMBL, HidGenericDualSense.keyCodeForScanCode(0x13A));
        assertEquals(KeyEvent.KEYCODE_BUTTON_THUMBR, HidGenericDualSense.keyCodeForScanCode(0x13B));
        assertEquals(KeyEvent.KEYCODE_BUTTON_MODE, HidGenericDualSense.keyCodeForScanCode(0x13C));
        assertEquals(KeyEvent.KEYCODE_BUTTON_1, HidGenericDualSense.keyCodeForScanCode(0x13D));
    }

    @Test
    public void otherScanCodesKeepTheirLayoutMapping() {
        assertEquals(-1, HidGenericDualSense.keyCodeForScanCode(0x12F));
        assertEquals(-1, HidGenericDualSense.keyCodeForScanCode(0x13E));
        assertEquals(-1, HidGenericDualSense.keyCodeForScanCode(167)); // KEY_RECORD
    }

    @Test
    public void rightStickIsCentredUntilReported() {
        assertEquals(0f, HidGenericDualSense.stickValue(0f, false), 0f);
        assertEquals(0f, HidGenericDualSense.stickValue(0.5f, true), 1e-6f);
        assertEquals(-1f, HidGenericDualSense.stickValue(0f, true), 1e-6f);
        assertEquals(1f, HidGenericDualSense.stickValue(1f, true), 1e-6f);
    }
}
