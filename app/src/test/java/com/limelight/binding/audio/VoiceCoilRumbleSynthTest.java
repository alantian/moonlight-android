package com.limelight.binding.audio;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class VoiceCoilRumbleSynthTest {
    private static final int CHANNELS = 4;

    private static short[] render(VoiceCoilRumbleSynth synth, int frames) {
        short[] out = new short[frames * CHANNELS];
        java.util.Arrays.fill(out, (short) 7);
        synth.render(out, 2, CHANNELS, frames);
        return out;
    }

    @Test public void silentUntilRumble() {
        VoiceCoilRumbleSynth synth = new VoiceCoilRumbleSynth();
        assertFalse(synth.isActive());
        synth.setLevels((short) 0, (short) 0);
        assertFalse(synth.isActive());
        synth.setLevels((short) 0xFFFF, (short) 0);
        assertTrue(synth.isActive());
    }

    @Test public void speakerChannelsUntouchedAndCarriersOnTheRightCoils() {
        VoiceCoilRumbleSynth synth = new VoiceCoilRumbleSynth();
        synth.setLevels((short) 0xFFFF, (short) 0);
        // One full 80 Hz period after the 1 ms ramp: 600 frames
        short[] out = render(synth, 48 + 600);
        int peakLeft = 0, peakRight = 0;
        for (int f = 0; f < 48 + 600; f++) {
            assertEquals(7, out[f * CHANNELS]);
            assertEquals(7, out[f * CHANNELS + 1]);
            if (f >= 48) {
                peakLeft = Math.max(peakLeft, Math.abs(out[f * CHANNELS + 2]));
                peakRight = Math.max(peakRight, Math.abs(out[f * CHANNELS + 3]));
            }
        }
        assertTrue(peakLeft > 32000);
        assertEquals(0, peakRight);
    }

    @Test public void highMotorPlays160HzOnTheRight() {
        VoiceCoilRumbleSynth synth = new VoiceCoilRumbleSynth();
        synth.setLevels((short) 0, (short) 0xFFFF);
        short[] out = render(synth, 48 + 3000);
        // Count upward zero crossings of the right channel over 3000 frames (62.5 ms): 10 periods
        int crossings = 0;
        for (int f = 49; f < 48 + 3000; f++) {
            if (out[(f - 1) * CHANNELS + 3] < 0 && out[f * CHANNELS + 3] >= 0) {
                crossings++;
            }
        }
        assertEquals(10, crossings, 1);
    }

    @Test public void phaseContinuousAcrossCallsAndLevelChanges() {
        VoiceCoilRumbleSynth split = new VoiceCoilRumbleSynth();
        VoiceCoilRumbleSynth whole = new VoiceCoilRumbleSynth();
        split.setLevels((short) 0x8000, (short) 0x8000);
        whole.setLevels((short) 0x8000, (short) 0x8000);
        short[] a = render(whole, 480);
        short[] b1 = render(split, 100);
        short[] b2 = render(split, 380);
        for (int f = 0; f < 480; f++) {
            short[] b = f < 100 ? b1 : b2;
            int bf = f < 100 ? f : f - 100;
            assertEquals(a[f * CHANNELS + 2], b[bf * CHANNELS + 2]);
            assertEquals(a[f * CHANNELS + 3], b[bf * CHANNELS + 3]);
        }

        // A level change ramps: no sample step bigger than a full-scale 160 Hz sine's slope allows
        split.setLevels((short) 0xFFFF, (short) 0);
        short[] c = render(split, 96);
        int previous = b2[379 * CHANNELS + 2];
        for (int f = 0; f < 96; f++) {
            int sample = c[f * CHANNELS + 2];
            assertTrue(Math.abs(sample - previous) < 800);
            previous = sample;
        }
    }

    @Test public void rampsToSilenceThenIdles() {
        VoiceCoilRumbleSynth synth = new VoiceCoilRumbleSynth();
        synth.setLevels((short) 0xFFFF, (short) 0xFFFF);
        render(synth, 240);
        synth.setLevels((short) 0, (short) 0);
        assertTrue(synth.isActive());
        render(synth, 48);
        assertFalse(synth.isActive());
        short[] out = render(synth, 48);
        for (int f = 0; f < 48; f++) {
            assertEquals(0, out[f * CHANNELS + 2]);
            assertEquals(0, out[f * CHANNELS + 3]);
        }
    }

    @Test public void resetSilencesAtOnce() {
        VoiceCoilRumbleSynth synth = new VoiceCoilRumbleSynth();
        synth.setLevels((short) 0xFFFF, (short) 0xFFFF);
        render(synth, 240);
        synth.reset();
        assertFalse(synth.isActive());
    }

    @Test public void intensityScalesAmplitude() {
        VoiceCoilRumbleSynth full = new VoiceCoilRumbleSynth();
        VoiceCoilRumbleSynth half = new VoiceCoilRumbleSynth();
        full.setLevels((short) 0xFFFF, (short) 0);
        half.setLevels((short) 0x8000, (short) 0);
        short[] out = new short[(48 + 600) * CHANNELS];
        render(full, 48);
        render(half, 48);
        int peakFull = full.render(out, 2, CHANNELS, 600);
        int peakHalf = half.render(out, 2, CHANNELS, 600);
        assertEquals(peakFull / 2.0, peakHalf, 200);
    }
}
