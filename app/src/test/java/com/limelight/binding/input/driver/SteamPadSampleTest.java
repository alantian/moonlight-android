package com.limelight.binding.input.driver;

import org.junit.Test;
import static org.junit.Assert.*;

public class SteamPadSampleTest {
    @Test public void onlyFirstContactFollowsUnpacedState() {
        assertTrue(SteamControllerInput.deferPadDown(false, true, false));
        assertFalse(SteamControllerInput.deferPadDown(false, true, true));
        assertFalse(SteamControllerInput.deferPadDown(false, false, true));
        assertFalse(SteamControllerInput.deferPadDown(true, true, false));
    }

    @Test public void rumbleLimitsRespectTheChosenDuration() {
        assertEquals(60000, SteamControllerInput.rumbleHoldMs(0, true));
        assertEquals(500, SteamControllerInput.rumbleHoldMs(0, false));
        assertEquals(250, SteamControllerInput.rumbleHoldMs(250, true));
        assertEquals(2000, SteamControllerInput.rumbleHoldMs(2000, false));
    }
}
