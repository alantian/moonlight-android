package com.limelight.preferences;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

public class TvDisplayKeepaliveTest {
    @Test
    public void knownValuesAreKept() {
        assertEquals("auto", PreferenceConfiguration.normalizeTvKeepalive("auto"));
        assertEquals("always", PreferenceConfiguration.normalizeTvKeepalive("always"));
        assertEquals("off", PreferenceConfiguration.normalizeTvKeepalive("off"));
    }

    @Test
    public void unknownOrMissingValuesMeanOff() {
        // Off is stock behaviour: no frame-rendered listener, no extra layer
        assertEquals("off", PreferenceConfiguration.normalizeTvKeepalive(null));
        assertEquals("off", PreferenceConfiguration.normalizeTvKeepalive("true"));
        assertEquals("off", PreferenceConfiguration.normalizeTvKeepalive(""));
    }
}
