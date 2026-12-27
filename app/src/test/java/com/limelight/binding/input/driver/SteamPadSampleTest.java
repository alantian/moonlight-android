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
}
