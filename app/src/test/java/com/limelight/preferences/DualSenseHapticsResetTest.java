package com.limelight.preferences;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

// PreferenceConfiguration.migrateOwnerSettings: "Native DualSense haptics and speaker audio
// (Vibeshine hosts)" became off by default; a value stored before that is dropped once.
public class DualSenseHapticsResetTest {
    private static final String HAPTICS = "checkbox_dualsense_haptics";
    private static final String REVISION = "dualsense_haptics_revision";

    private static FakeSharedPreferences migrated(FakeSharedPreferences prefs) {
        PreferenceConfiguration.migrateOwnerSettings(prefs);
        return prefs;
    }

    @Test
    public void keysAreTheStoredOnes() {
        assertEquals(HAPTICS, PreferenceConfiguration.DUALSENSE_HAPTICS_PREF_STRING);
        assertEquals(REVISION, PreferenceConfiguration.DUALSENSE_HAPTICS_REVISION_PREF_STRING);
    }

    @Test
    public void storedOldValueIsDroppedOnce() {
        FakeSharedPreferences prefs = migrated(new FakeSharedPreferences().with(HAPTICS, true));
        // Unset: the new default (off) applies
        assertFalse(prefs.contains(HAPTICS));
        assertEquals(1, prefs.getInt(REVISION, 0));
    }

    @Test
    public void laterChoiceIsKept() {
        FakeSharedPreferences prefs = migrated(new FakeSharedPreferences().with(HAPTICS, true));
        prefs.with(HAPTICS, true);
        migrated(prefs);
        assertTrue(prefs.getBoolean(HAPTICS, false));
    }

    @Test
    public void newInstallOnlyGetsTheRevision() {
        FakeSharedPreferences prefs = migrated(new FakeSharedPreferences());
        assertFalse(prefs.contains(HAPTICS));
        assertEquals(1, prefs.getInt(REVISION, 0));
    }
}
