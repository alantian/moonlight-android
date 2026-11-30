package com.limelight.binding.input;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class JoyConRumbleTest {
    @Test
    public void eachHalfGetsTheStrongerMotor() {
        assertEquals((short) 0x8000, JoyConRumble.stronger((short) 0x8000, (short) 0x1000));
        assertEquals((short) 0x6000, JoyConRumble.stronger((short) 0, (short) 0x6000));
    }

    @Test
    public void valuesAboveHalfAreReadUnsigned() {
        // 0xFFFF is full strength, not -1
        assertEquals((short) 0xFFFF, JoyConRumble.stronger((short) 0xFFFF, (short) 0x7FFF));
        assertEquals((short) 0xC000, JoyConRumble.stronger((short) 0x4000, (short) 0xC000));
    }

    @Test
    public void silenceStaysSilent() {
        assertEquals((short) 0, JoyConRumble.stronger((short) 0, (short) 0));
    }

    @Test
    public void onlyTheNintendoJoyConHalvesArePaired() {
        assertTrue(JoyConRumble.isLeft(0x057e, 0x2006));
        assertTrue(JoyConRumble.isRight(0x057e, 0x2007));
        assertFalse(JoyConRumble.isHalf(0x057e, 0x2009)); // Pro Controller
        assertFalse(JoyConRumble.isHalf(0x054c, 0x2006)); // another vendor
        assertFalse(JoyConRumble.isLeft(0x057e, 0x2007));
    }

    @Test
    public void aMergedPairIsRecognised() {
        // Switchroot's joycond merges both halves into one device
        assertTrue(JoyConRumble.isCombined(0x057e, 0x2008));
        assertFalse(JoyConRumble.isCombined(0x057e, 0x2006));
        assertFalse(JoyConRumble.isCombined(0x054c, 0x2008));
    }
}
