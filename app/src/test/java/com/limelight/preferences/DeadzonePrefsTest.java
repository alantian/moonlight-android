package com.limelight.preferences;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

// "Stick outer dead zone" and "Trigger dead zone" as stored by the settings screen
public class DeadzonePrefsTest {
    @Test
    public void defaultsAreOffAndAutomatic() {
        FakeSharedPreferences prefs = new FakeSharedPreferences();
        assertEquals(0, PreferenceConfiguration.readStickOuterDeadzone(prefs));
        assertEquals(PreferenceConfiguration.TRIGGER_DEADZONE_AUTO, PreferenceConfiguration.readTriggerDeadzone(prefs));
    }

    @Test
    public void storedValuesAreReadAndClamped() {
        FakeSharedPreferences prefs = new FakeSharedPreferences()
                .with(PreferenceConfiguration.STICK_OUTER_DEADZONE_PREF_STRING, 20)
                .with(PreferenceConfiguration.TRIGGER_DEADZONE_PREF_STRING, "10");
        assertEquals(20, PreferenceConfiguration.readStickOuterDeadzone(prefs));
        assertEquals(10, PreferenceConfiguration.readTriggerDeadzone(prefs));

        prefs.with(PreferenceConfiguration.STICK_OUTER_DEADZONE_PREF_STRING, 80)
                .with(PreferenceConfiguration.TRIGGER_DEADZONE_PREF_STRING, "45");
        assertEquals(50, PreferenceConfiguration.readStickOuterDeadzone(prefs));
        assertEquals(30, PreferenceConfiguration.readTriggerDeadzone(prefs));

        prefs.with(PreferenceConfiguration.TRIGGER_DEADZONE_PREF_STRING, "0");
        assertEquals(0, PreferenceConfiguration.readTriggerDeadzone(prefs));
    }

    @Test
    public void garbageFallsBackToTheDefaults() {
        FakeSharedPreferences prefs = new FakeSharedPreferences()
                .with(PreferenceConfiguration.STICK_OUTER_DEADZONE_PREF_STRING, "big")
                .with(PreferenceConfiguration.TRIGGER_DEADZONE_PREF_STRING, "x");
        assertEquals(0, PreferenceConfiguration.readStickOuterDeadzone(prefs));
        assertEquals(PreferenceConfiguration.TRIGGER_DEADZONE_AUTO, PreferenceConfiguration.readTriggerDeadzone(prefs));
        prefs.with(PreferenceConfiguration.TRIGGER_DEADZONE_PREF_STRING, "-7");
        assertEquals(PreferenceConfiguration.TRIGGER_DEADZONE_AUTO, PreferenceConfiguration.readTriggerDeadzone(prefs));
        prefs.with(PreferenceConfiguration.STICK_OUTER_DEADZONE_PREF_STRING, -3);
        assertEquals(0, PreferenceConfiguration.readStickOuterDeadzone(prefs));
    }
}
