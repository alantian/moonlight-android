package com.limelight.binding.video;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

// Vectors from Nightjar's FramePacingPolicyTest (RamazanKara/nightjar@6d78d154a) plus the
// replace-on-overtake rule; moonlight-qt's tests/fractionalvsync uses the same rate vectors.
public class FractionalVsyncTest {
    @Test public void holdsFramesOnWholeMultiplesOnly() {
        assertEquals(2, FractionalVsync.refreshesPerFrame(120, 60, false, true));
        assertEquals(3, FractionalVsync.refreshesPerFrame(120, 40, false, true));
        assertEquals(4, FractionalVsync.refreshesPerFrame(240, 60, false, true));
        assertEquals(3, FractionalVsync.refreshesPerFrame(180, 60, false, true));
        assertEquals(2, FractionalVsync.refreshesPerFrame(119.88, 59.94, false, true));
        assertEquals(1, FractionalVsync.refreshesPerFrame(120, 120, false, true));
        assertEquals(1, FractionalVsync.refreshesPerFrame(121.5, 60, false, true));
        assertEquals(1, FractionalVsync.refreshesPerFrame(144, 60, false, true));
        assertEquals(1, FractionalVsync.refreshesPerFrame(240, 50, false, true));
        assertEquals(1, FractionalVsync.refreshesPerFrame(300, 60, false, true));
        assertEquals("VRR", 1, FractionalVsync.refreshesPerFrame(120, 60, true, true));
        assertEquals("off", 1, FractionalVsync.refreshesPerFrame(120, 60, false, false));
        assertEquals(1, FractionalVsync.refreshesPerFrame(0, 60, false, true));
        assertEquals(1, FractionalVsync.refreshesPerFrame(Double.NaN, 60, false, true));
    }

    @Test public void aHeldFrameWaitsForItsTurnAndALateOneCountsTheNextFromItself() {
        long interval = 8_333_333L, vsync = 1_000_000_000L;
        long last = vsync + 10 * interval;
        assertEquals(last + 2 * interval, FractionalVsync.heldTargetNs(last + interval, last, vsync, interval, 2));
        assertEquals(last + 3 * interval, FractionalVsync.heldTargetNs(last + interval, last, vsync, interval, 3));
        assertEquals(last + 3 * interval, FractionalVsync.heldTargetNs(last + 3 * interval, last, vsync, interval, 2));
        assertEquals(last + interval, FractionalVsync.heldTargetNs(last + interval, last, vsync, interval, 1));
        assertEquals(last + interval, FractionalVsync.heldTargetNs(last + interval, 0, vsync, interval, 2));
        assertEquals(last + 2 * interval, FractionalVsync.heldTargetNs(last, last + 3_000, vsync, interval, 2));
    }

    @Test public void nextGridVsync() {
        long interval = 8_333_333L, vsync = 1_000_000_000L;
        assertEquals(vsync, FractionalVsync.nextGridVsyncNs(vsync, vsync, interval));
        assertEquals(vsync + interval, FractionalVsync.nextGridVsyncNs(vsync + 1, vsync, interval));
        assertEquals(vsync + 3 * interval, FractionalVsync.nextGridVsyncNs(vsync + 3 * interval, vsync, interval));
        // Before the grid's anchor too.
        assertEquals(vsync - interval, FractionalVsync.nextGridVsyncNs(vsync - interval - 4, vsync, interval));
        assertEquals(vsync - interval, FractionalVsync.nextGridVsyncNs(vsync - 2 * interval + 1, vsync, interval));
    }

    // 60 fps on 120 Hz with jittery release times: every frame lands exactly two refreshes
    // after the last one, except where a frame is late (the next counts from it).
    @Test public void steadyStreamKeepsAnEvenCadence() {
        long interval = 8_333_333L, vsync = 1_000_000_000L;
        long[] jitter = {0, -3_000_000, 2_500_000, -4_000_000, 1_000_000, -2_000_000, 3_000_000, 0};
        long last = 0;
        for (int k = 0; k < jitter.length; k++) {
            long now = vsync + k * 2 * interval + 1_000_000 + jitter[k];
            long target = FractionalVsync.targetNs(now, last, vsync, interval, 2);
            assertEquals("on grid", 0, (target - vsync) % interval);
            if (last != 0) assertEquals("frame " + k, 2 * interval, target - last);
            last = target;
        }
    }

    @Test public void aFrameThatOvertakesTheLastOneTakesItsRefresh() {
        long interval = 8_333_333L, vsync = 1_000_000_000L;
        long first = FractionalVsync.targetNs(vsync + 1_000_000, 0, vsync, interval, 2);
        long second = FractionalVsync.targetNs(vsync + 2_000_000, first, vsync, interval, 2);
        assertEquals(first, second);
    }
}
