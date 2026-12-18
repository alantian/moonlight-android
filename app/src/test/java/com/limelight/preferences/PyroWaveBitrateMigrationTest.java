package com.limelight.preferences;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

// PreferenceConfiguration.migrateOwnerSettings: the separate "PyroWave bitrate" setting is merged
// into the Video bitrate, once, and only for a user whose codec is PyroWave.
public class PyroWaveBitrateMigrationTest {
    private static final String BITRATE = "seekbar_bitrate_kbps";
    private static final String OLD_PYROWAVE_BITRATE = "pyroWaveBitrate";
    private static final String MERGED = "pyroWaveBitrateMerged";
    private static final String VIDEO_FORMAT = "video_format";

    private static FakeSharedPreferences migrated(FakeSharedPreferences prefs) {
        PreferenceConfiguration.migrateOwnerSettings(prefs);
        return prefs;
    }

    private static FakeSharedPreferences pyroWaveUser() {
        return new FakeSharedPreferences().with(VIDEO_FORMAT, "forcepyrowave").with(BITRATE, 20000);
    }

    @Test
    public void keysAreTheStoredOnes() {
        assertEquals(BITRATE, PreferenceConfiguration.BITRATE_PREF_STRING);
        assertEquals(OLD_PYROWAVE_BITRATE, PreferenceConfiguration.LEGACY_PYROWAVE_BITRATE_PREF_STRING);
        assertEquals(MERGED, PreferenceConfiguration.PYROWAVE_BITRATE_MERGED_PREF_STRING);
        assertEquals(VIDEO_FORMAT, PreferenceConfiguration.VIDEO_FORMAT_PREF_STRING);
    }

    @Test
    public void pyroWaveBitrateBecomesTheVideoBitrate() {
        FakeSharedPreferences prefs = migrated(pyroWaveUser().with(OLD_PYROWAVE_BITRATE, "300000"));
        assertEquals(300000, prefs.getInt(BITRATE, 0));
        assertFalse(prefs.contains(OLD_PYROWAVE_BITRATE));
        assertTrue(prefs.getBoolean(MERGED, false));
    }

    @Test
    public void oldDefaultBecomesTheWarningThreshold() {
        // An install from before the old setting existed has nothing stored for it; a newer one
        // had the 150 Mbps default stored by its first start. Neither is a choice, and 150 Mbps
        // would warn on every stream: both become 200 Mbps
        FakeSharedPreferences prefs = migrated(pyroWaveUser());
        assertEquals(200000, prefs.getInt(BITRATE, 0));
        assertTrue(prefs.getBoolean(MERGED, false));

        prefs = migrated(pyroWaveUser().with(OLD_PYROWAVE_BITRATE, "150000"));
        assertEquals(200000, prefs.getInt(BITRATE, 0));
        assertFalse(prefs.contains(OLD_PYROWAVE_BITRATE));
        assertTrue(prefs.getBoolean(MERGED, false));

        // A Video bitrate that is already higher is kept (as iOS): the old default only sets a floor
        assertEquals(500000, migrated(pyroWaveUser().with(BITRATE, 500000)).getInt(BITRATE, 0));
        assertEquals(500000, migrated(pyroWaveUser().with(BITRATE, 500000)
                .with(OLD_PYROWAVE_BITRATE, "150000")).getInt(BITRATE, 0));
        assertEquals(500000, migrated(pyroWaveUser().with(BITRATE, 500000)
                .with(OLD_PYROWAVE_BITRATE, "fast")).getInt(BITRATE, 0));
        // Still clamped to the PyroWave slider
        assertEquals(3000000, migrated(pyroWaveUser().with(BITRATE, 4000000)).getInt(BITRATE, 0));
    }

    @Test
    public void oldDefaultUsesTheVideoBitrateTheStreamWouldUse() {
        // Video bitrate unset: its resolution and frame rate default (below 200 Mbps) -> 200 Mbps
        FakeSharedPreferences prefs = migrated(new FakeSharedPreferences()
                .with(VIDEO_FORMAT, "forcepyrowave").with("list_resolution", "3840x2160").with("list_fps", "120"));
        assertEquals(200000, prefs.getInt(BITRATE, 0));
        // An unparsable frame rate doesn't break the migration
        prefs = migrated(new FakeSharedPreferences()
                .with(VIDEO_FORMAT, "forcepyrowave").with("list_fps", "fast"));
        assertEquals(200000, prefs.getInt(BITRATE, 0));
        // The pre-kbps Video bitrate (Mbps) counts as the current one
        prefs = migrated(new FakeSharedPreferences()
                .with(VIDEO_FORMAT, "forcepyrowave").with("seekbar_bitrate", 400));
        assertEquals(400000, prefs.getInt(BITRATE, 0));
        // A chosen PyroWave bitrate still replaces a higher Video bitrate
        assertEquals(300000, migrated(pyroWaveUser().with(BITRATE, 500000)
                .with(OLD_PYROWAVE_BITRATE, "300000")).getInt(BITRATE, 0));
    }

    @Test
    public void chosenLowPyroWaveBitrateIsKept() {
        // A value the user picked stays, also below the warning threshold
        assertEquals(100000, migrated(pyroWaveUser().with(OLD_PYROWAVE_BITRATE, "100000")).getInt(BITRATE, 0));
        assertTrue(PreferenceConfiguration.isPyroWaveBitrateLow(100000));
        assertFalse(PreferenceConfiguration.isPyroWaveBitrateLow(200000));
    }

    @Test
    public void unreadablePyroWaveBitrateCountsAsTheOldDefault() {
        assertEquals(200000, migrated(pyroWaveUser().with(OLD_PYROWAVE_BITRATE, "fast")).getInt(BITRATE, 0));
        assertEquals(200000, migrated(pyroWaveUser().with(OLD_PYROWAVE_BITRATE, "0")).getInt(BITRATE, 0));
        assertEquals(200000, migrated(pyroWaveUser().with(OLD_PYROWAVE_BITRATE, 300000)).getInt(BITRATE, 0));
    }

    @Test
    public void pyroWaveBitrateIsClampedToTheSlider() {
        assertEquals(3000000, migrated(pyroWaveUser().with(OLD_PYROWAVE_BITRATE, "9000000")).getInt(BITRATE, 0));
        assertEquals(5000, migrated(pyroWaveUser().with(OLD_PYROWAVE_BITRATE, "100")).getInt(BITRATE, 0));
    }

    @Test
    public void otherCodecsKeepTheirVideoBitrate() {
        for (String format : new String[] {"auto", "forceav1", "forceh265", "neverh265"}) {
            FakeSharedPreferences prefs = migrated(new FakeSharedPreferences()
                    .with(VIDEO_FORMAT, format).with(BITRATE, 20000).with(OLD_PYROWAVE_BITRATE, "300000"));
            assertEquals(format, 20000, prefs.getInt(BITRATE, 0));
            assertFalse(format, prefs.contains(OLD_PYROWAVE_BITRATE));
            assertTrue(format, prefs.getBoolean(MERGED, false));
        }
    }

    @Test
    public void newInstallGetsNoBitrate() {
        // Nothing stored: the Video bitrate stays unset, so its resolution-based default applies
        FakeSharedPreferences prefs = migrated(new FakeSharedPreferences());
        assertFalse(prefs.contains(BITRATE));
        assertTrue(prefs.getBoolean(MERGED, false));
    }

    @Test
    public void runsOnlyOnce() {
        FakeSharedPreferences prefs = migrated(pyroWaveUser().with(OLD_PYROWAVE_BITRATE, "300000"));
        // The user then lowers the single slider; later starts must not bring 300 or 200 Mbps back
        prefs.with(BITRATE, 50000);
        migrated(prefs);
        assertEquals(50000, prefs.getInt(BITRATE, 0));

        // Nor does choosing PyroWave later count as an old PyroWave setup
        prefs = migrated(new FakeSharedPreferences().with(VIDEO_FORMAT, "auto").with(BITRATE, 20000));
        prefs.with(VIDEO_FORMAT, "forcepyrowave").with(BITRATE, 250000);
        migrated(prefs);
        assertEquals(250000, prefs.getInt(BITRATE, 0));
    }
}
