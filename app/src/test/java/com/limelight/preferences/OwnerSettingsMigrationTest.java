package com.limelight.preferences;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;

import org.junit.Test;

// PreferenceConfiguration.migrateOwnerSettings: the "Use a virtual display on the host" checkbox
// becomes the Automatic / Always / Never list, the 20-200% "Host display scale" slider the
// 50-300% list.
public class OwnerSettingsMigrationTest {
    private static final String OLD_VIRTUAL_DISPLAY = "checkbox_use_virtual_display";
    private static final String NEW_VIRTUAL_DISPLAY = "list_virtual_display";
    private static final String OLD_SCALE = "seekbar_resolution_scale_factor";
    private static final String NEW_SCALE = "list_host_display_scale";

    private static FakeSharedPreferences migrated(FakeSharedPreferences prefs) {
        PreferenceConfiguration.migrateOwnerSettings(prefs);
        return prefs;
    }

    @Test
    public void keysAreTheStoredOnes() {
        // The old keys are what released versions wrote
        assertEquals(OLD_VIRTUAL_DISPLAY, PreferenceConfiguration.LEGACY_USE_VIRTUAL_DISPLAY_PREF_STRING);
        assertEquals(NEW_VIRTUAL_DISPLAY, PreferenceConfiguration.VIRTUAL_DISPLAY_PREF_STRING);
        assertEquals(OLD_SCALE, PreferenceConfiguration.LEGACY_RESOLUTION_SCALE_FACTOR_PREF_STRING);
        assertEquals(NEW_SCALE, PreferenceConfiguration.HOST_DISPLAY_SCALE_PREF_STRING);
    }

    @Test
    public void virtualDisplayOnBecomesAlways() {
        FakeSharedPreferences prefs = migrated(new FakeSharedPreferences().with(OLD_VIRTUAL_DISPLAY, true));
        assertEquals("always", prefs.getString(NEW_VIRTUAL_DISPLAY, null));
        assertFalse(prefs.contains(OLD_VIRTUAL_DISPLAY));
    }

    @Test
    public void virtualDisplayOffBecomesAutomatic() {
        FakeSharedPreferences prefs = migrated(new FakeSharedPreferences().with(OLD_VIRTUAL_DISPLAY, false));
        assertEquals("auto", prefs.getString(NEW_VIRTUAL_DISPLAY, null));
        assertFalse(prefs.contains(OLD_VIRTUAL_DISPLAY));
    }

    @Test
    public void virtualDisplayOfAnotherTypeBecomesAutomatic() {
        FakeSharedPreferences prefs = migrated(new FakeSharedPreferences().with(OLD_VIRTUAL_DISPLAY, "true"));
        assertEquals("auto", prefs.getString(NEW_VIRTUAL_DISPLAY, null));
        assertFalse(prefs.contains(OLD_VIRTUAL_DISPLAY));
    }

    @Test
    public void nothingStoredStaysUnset() {
        // A new install: the list defaults (Automatic, 100%) apply, nothing is written for them
        FakeSharedPreferences prefs = migrated(new FakeSharedPreferences());
        assertFalse(prefs.contains(NEW_VIRTUAL_DISPLAY));
        assertFalse(prefs.contains(NEW_SCALE));
    }

    @Test
    public void laterChoicesAreKept() {
        FakeSharedPreferences prefs = migrated(new FakeSharedPreferences()
                .with(OLD_VIRTUAL_DISPLAY, true).with(OLD_SCALE, 150));
        // The user then picks other values in the new lists
        prefs.with(NEW_VIRTUAL_DISPLAY, "never").with(NEW_SCALE, "275");
        migrated(prefs);
        assertEquals("never", prefs.getString(NEW_VIRTUAL_DISPLAY, null));
        assertEquals("275", prefs.getString(NEW_SCALE, null));
    }

    private static String migratedScale(Object oldValue) {
        FakeSharedPreferences prefs = migrated(new FakeSharedPreferences().with(OLD_SCALE, oldValue));
        assertFalse(prefs.contains(OLD_SCALE));
        return prefs.getString(NEW_SCALE, null);
    }

    @Test
    public void scaleBelowFiftyClampsToFifty() {
        assertEquals("50", migratedScale(20));
        assertEquals("50", migratedScale(37));
        assertEquals("50", migratedScale(49));
        assertEquals("50", migratedScale(50));
    }

    @Test
    public void scaleRoundsToTheNearestStep() {
        assertEquals("100", migratedScale(100));
        assertEquals("100", migratedScale(112));
        assertEquals("125", migratedScale(113));
        assertEquals("125", migratedScale(120));
        assertEquals("150", migratedScale(150));
        assertEquals("200", migratedScale(199));
        assertEquals("200", migratedScale(200));
    }

    @Test
    public void scaleOfAnotherTypeBecomesTheDefault() {
        assertEquals("100", migratedScale("150"));
    }

    @Test
    public void normalizeHostDisplayScale() {
        assertEquals(50, PreferenceConfiguration.normalizeHostDisplayScale(-10));
        assertEquals(50, PreferenceConfiguration.normalizeHostDisplayScale(0));
        assertEquals(75, PreferenceConfiguration.normalizeHostDisplayScale(75));
        assertEquals(225, PreferenceConfiguration.normalizeHostDisplayScale(225));
        assertEquals(300, PreferenceConfiguration.normalizeHostDisplayScale(300));
        assertEquals(300, PreferenceConfiguration.normalizeHostDisplayScale(1000));
    }
}
