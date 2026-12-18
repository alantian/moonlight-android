package com.limelight.binding.video;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/**
 * Port of RamazanKara/nightjar@c2b02e8c5 protocol/policy/src/video_queue/compositor_watch_tests.rs:
 * Trigger 1 probe/lock/give-up, Trigger 2 pulse and keep-on stages, upstream jitter and overlay
 * suppression, window resets and bogus render timestamps.
 */
public class CompositorWatchTest {
    private static final long FRAME_60_NS = 16_666_667L;
    private static final long FRAME_120_NS = 8_333_333L;
    private static final long SEC_NS = 1_000_000_000L;
    private static final long NO_RENDER = -1;

    private interface Gap {
        long at(int frame);
    }

    private static final Gap SMOOTH_60 = f -> FRAME_60_NS;
    private static final Gap DEAD = f -> NO_RENDER;
    // Bunched render times (0 ms / 33 ms) after steady 60 FPS releases
    private static final Gap JUDDER_60 = f -> f % 2 == 0 ? 100_000L : FRAME_60_NS * 2;

    private static void feedSecond(CompositorWatch w, long startNs, int fps, Gap rel, Gap ren) {
        long relT = startNs;
        long renT = startNs;
        for (int i = 0; i < fps; i++) {
            relT += rel.at(i);
            w.onReleased(relT, true);
            long rg = ren.at(i);
            if (rg != NO_RENDER) {
                renT += rg;
                w.onRendered(relT, renT);
            }
        }
    }

    // Warm-up with a healthy 60 FPS stream; returns the time after it
    private static long warmUp(CompositorWatch w) {
        long now = SEC_NS;
        w.poll(now, false, false);
        for (int i = 0; i < 3; i++) {
            feedSecond(w, now, 60, SMOOTH_60, SMOOTH_60);
            now += SEC_NS;
            assertEquals(CompositorWatch.ACTION_NONE, w.poll(now, false, false));
        }
        return now;
    }

    @Test
    public void healthy60And120FpsStayDormant() {
        for (int fps : new int[] { 60, 120 }) {
            final long gap = fps == 60 ? FRAME_60_NS : FRAME_120_NS;
            CompositorWatch w = new CompositorWatch();
            long now = 10 * SEC_NS;
            for (int i = 0; i < 20; i++) {
                feedSecond(w, now, fps, f -> gap, f -> gap);
                now += SEC_NS;
                assertEquals(CompositorWatch.ACTION_NONE, w.poll(now, false, false));
            }
            assertFalse(w.isLockedOn());
            assertNull(w.takeEvent());
        }
    }

    @Test
    public void trigger1DeadCallbacksProbeAndLockWhenRecovered() {
        CompositorWatch w = new CompositorWatch();
        long now = 100 * SEC_NS;
        assertEquals(CompositorWatch.ACTION_NONE, w.poll(now, false, false));

        // Warm-up (< 3 s) stays dormant even with no callbacks
        for (int i = 0; i < 2; i++) {
            feedSecond(w, now, 30, f -> 33_333_333L, DEAD);
            now += SEC_NS;
            assertEquals(CompositorWatch.ACTION_NONE, w.poll(now, false, false));
        }
        for (int i = 0; i < 3; i++) {
            feedSecond(w, now, 30, f -> 33_333_333L, DEAD);
            now += SEC_NS;
            assertEquals(i == 2 ? CompositorWatch.ACTION_KEEP_ON : CompositorWatch.ACTION_NONE,
                    w.poll(now, false, false));
        }
        assertNotNull(w.takeEvent());

        // The keepalive brings the callbacks back: locked on
        feedSecond(w, now, 60, SMOOTH_60, SMOOTH_60);
        now += SEC_NS;
        assertEquals(CompositorWatch.ACTION_NONE, w.poll(now, false, false));
        assertTrue(w.isLockedOn());
        assertNotNull(w.takeEvent());
    }

    @Test
    public void trigger1GivesUpIfHalNeverDeliversCallbacks() {
        CompositorWatch w = new CompositorWatch();
        long now = SEC_NS;
        w.poll(now, false, false);
        for (int i = 0; i < 2; i++) {
            feedSecond(w, now, 60, SMOOTH_60, DEAD);
            now += SEC_NS;
            w.poll(now, false, false);
        }
        for (int i = 0; i < 3; i++) {
            feedSecond(w, now, 60, SMOOTH_60, DEAD);
            now += SEC_NS;
            int act = w.poll(now, false, false);
            if (i == 2) {
                assertEquals(CompositorWatch.ACTION_KEEP_ON, act);
            }
        }
        boolean stopped = false;
        for (int i = 0; i < 5; i++) {
            feedSecond(w, now, 60, SMOOTH_60, DEAD);
            now += SEC_NS;
            if (w.poll(now, false, false) == CompositorWatch.ACTION_STOP) {
                stopped = true;
            }
        }
        assertTrue(stopped);
        assertFalse(w.isLockedOn());
        // Never retries Trigger 1 in this stream
        for (int i = 0; i < 10; i++) {
            feedSecond(w, now, 60, SMOOTH_60, DEAD);
            now += SEC_NS;
            assertEquals(CompositorWatch.ACTION_NONE, w.poll(now, false, false));
        }
    }

    @Test
    public void trigger2Stage1PulseClearsAndReturnsToWatch() {
        CompositorWatch w = new CompositorWatch();
        long now = warmUp(w);
        for (int i = 0; i < 4; i++) {
            feedSecond(w, now, 60, SMOOTH_60, JUDDER_60);
            now += SEC_NS;
            assertEquals(i == 3 ? CompositorWatch.ACTION_PULSE : CompositorWatch.ACTION_NONE,
                    w.poll(now, false, false));
        }
        // 2 s settle + 3 s smooth: back to watching, not locked
        for (int i = 0; i < 6; i++) {
            feedSecond(w, now, 60, SMOOTH_60, SMOOTH_60);
            now += SEC_NS;
            assertEquals(CompositorWatch.ACTION_NONE, w.poll(now, false, false));
        }
        assertFalse(w.isLockedOn());
    }

    @Test
    public void trigger2PersistentJudderEscalatesToStage2AndLocks() {
        CompositorWatch w = new CompositorWatch();
        long now = warmUp(w);
        for (int i = 0; i < 4; i++) {
            feedSecond(w, now, 60, SMOOTH_60, JUDDER_60);
            now += SEC_NS;
            int act = w.poll(now, false, false);
            if (i == 3) {
                assertEquals(CompositorWatch.ACTION_PULSE, act);
            }
        }
        boolean escalated = false;
        for (int i = 0; i < 6; i++) {
            feedSecond(w, now, 60, SMOOTH_60, JUDDER_60);
            now += SEC_NS;
            if (w.poll(now, false, false) == CompositorWatch.ACTION_KEEP_ON) {
                escalated = true;
            }
        }
        assertTrue(escalated);
        for (int i = 0; i < 3; i++) {
            feedSecond(w, now, 60, SMOOTH_60, SMOOTH_60);
            now += SEC_NS;
            assertEquals(CompositorWatch.ACTION_NONE, w.poll(now, false, false));
        }
        assertTrue(w.isLockedOn());
    }

    @Test
    public void trigger2RepeatedRelapsesSkipStage1Pulse() {
        CompositorWatch w = new CompositorWatch();
        long now = warmUp(w);
        for (int round = 0; round < 2; round++) {
            for (int i = 0; i < 4; i++) {
                feedSecond(w, now, 60, SMOOTH_60, JUDDER_60);
                now += SEC_NS;
                int act = w.poll(now, false, false);
                if (i == 3) {
                    assertEquals(CompositorWatch.ACTION_PULSE, act);
                }
            }
            for (int i = 0; i < 6; i++) {
                feedSecond(w, now, 60, SMOOTH_60, SMOOTH_60);
                now += SEC_NS;
                w.poll(now, false, false);
            }
            now += 31 * SEC_NS;
            w.poll(now, false, false);
        }
        boolean directKeepOn = false;
        for (int i = 0; i < 4; i++) {
            feedSecond(w, now, 60, SMOOTH_60, JUDDER_60);
            now += SEC_NS;
            if (w.poll(now, false, false) == CompositorWatch.ACTION_KEEP_ON) {
                directKeepOn = true;
            }
        }
        assertTrue(directKeepOn);
    }

    @Test
    public void upstreamJitterAndOverlaySuppressTriggers() {
        CompositorWatch w = new CompositorWatch();
        long now = warmUp(w);
        // Unsteady decoder output (8 ms / 25 ms) with matching render gaps never triggers Trigger 2
        Gap uneven = f -> f % 2 == 0 ? FRAME_120_NS : 25_000_000L;
        for (int i = 0; i < 10; i++) {
            feedSecond(w, now, 60, uneven, uneven);
            now += SEC_NS;
            assertEquals(CompositorWatch.ACTION_NONE, w.poll(now, false, false));
        }
        // Dead callbacks are ignored while the overlay is visible
        for (int i = 0; i < 6; i++) {
            feedSecond(w, now, 30, f -> 33_333_333L, DEAD);
            now += SEC_NS;
            assertEquals(CompositorWatch.ACTION_NONE, w.poll(now, true, false));
        }
        // ... and while the keepalive is forced on
        for (int i = 0; i < 6; i++) {
            feedSecond(w, now, 30, f -> 33_333_333L, DEAD);
            now += SEC_NS;
            assertEquals(CompositorWatch.ACTION_NONE, w.poll(now, false, true));
        }
    }

    @Test
    public void resetWindowPreservesLockedOn() {
        CompositorWatch w = new CompositorWatch();
        long now = SEC_NS;
        w.poll(now, false, false);
        for (int i = 0; i < 6; i++) {
            feedSecond(w, now, 30, f -> 33_333_333L, DEAD);
            now += SEC_NS;
            w.poll(now, false, false);
        }
        feedSecond(w, now, 60, SMOOTH_60, SMOOTH_60);
        now += SEC_NS;
        w.poll(now, false, false);
        assertTrue(w.isLockedOn());

        w.resetWindow();
        assertTrue(w.isLockedOn());
        assertEquals(CompositorWatch.ACTION_NONE, w.poll(now + SEC_NS, true, false));
        assertTrue(w.isLockedOn());
    }

    @Test
    public void stage1WatchNeedsThreeDeadBucketsBeforeTrigger1() {
        CompositorWatch w = new CompositorWatch();
        long now = warmUp(w);
        for (int i = 0; i < 4; i++) {
            feedSecond(w, now, 60, SMOOTH_60, JUDDER_60);
            now += SEC_NS;
            int act = w.poll(now, false, false);
            if (i == 3) {
                assertEquals(CompositorWatch.ACTION_PULSE, act);
            }
        }
        for (int i = 0; i < 2; i++) {
            feedSecond(w, now, 60, SMOOTH_60, SMOOTH_60);
            now += SEC_NS;
            assertEquals(CompositorWatch.ACTION_NONE, w.poll(now, false, false));
        }
        // One stalled bucket while watching after the pulse doesn't start a probe
        feedSecond(w, now, 60, SMOOTH_60, DEAD);
        now += SEC_NS;
        assertEquals(CompositorWatch.ACTION_NONE, w.poll(now, false, false));
        feedSecond(w, now, 60, SMOOTH_60, SMOOTH_60);
        now += SEC_NS;
        assertEquals(CompositorWatch.ACTION_NONE, w.poll(now, false, false));
        assertFalse(w.isLockedOn());
    }

    @Test
    public void bogusRenderTimestampDoesNotPoisonWatch() {
        CompositorWatch w = new CompositorWatch();
        long now = warmUp(w);
        w.onRendered(now, Long.MAX_VALUE);
        w.onRendered(now, now + 60 * SEC_NS);
        // Without a handoff time, the latest release is the reference
        w.onRendered(0, now + 60 * SEC_NS);

        boolean pulsed = false;
        for (int i = 0; i < 4; i++) {
            feedSecond(w, now, 60, SMOOTH_60, JUDDER_60);
            now += SEC_NS;
            if (w.poll(now, false, false) == CompositorWatch.ACTION_PULSE) {
                pulsed = true;
            }
        }
        assertTrue(pulsed);
    }

    @Test
    public void resetWindowDuringProbeStopsOnNextPoll() {
        CompositorWatch w = new CompositorWatch();
        long now = warmUp(w);
        for (int i = 0; i < 3; i++) {
            feedSecond(w, now, 60, SMOOTH_60, DEAD);
            now += SEC_NS;
            assertEquals(i == 2 ? CompositorWatch.ACTION_KEEP_ON : CompositorWatch.ACTION_NONE,
                    w.poll(now, false, false));
        }
        w.resetWindow();
        now += SEC_NS;
        assertEquals(CompositorWatch.ACTION_STOP, w.poll(now, false, false));
        now += SEC_NS;
        assertEquals(CompositorWatch.ACTION_NONE, w.poll(now, false, false));
    }

    @Test
    public void sentinelRenderTimestampsDoNotCountAsDeliveredCallbacks() {
        CompositorWatch w = new CompositorWatch();
        long now = warmUp(w);
        for (int i = 0; i < 3; i++) {
            for (int f = 0; f < 60; f++) {
                long ts = now + f * FRAME_60_NS;
                w.onReleased(ts, true);
                w.onRendered(ts, Long.MAX_VALUE);
            }
            now += SEC_NS;
            assertEquals(i == 2 ? CompositorWatch.ACTION_KEEP_ON : CompositorWatch.ACTION_NONE,
                    w.poll(now, false, false));
        }
        for (int f = 0; f < 60; f++) {
            long ts = now + f * FRAME_60_NS;
            w.onReleased(ts, true);
            w.onRendered(ts, Long.MAX_VALUE);
        }
        assertEquals(CompositorWatch.ACTION_NONE, w.poll(now + SEC_NS, false, false));
        assertFalse(w.isLockedOn());
    }

    @Test
    public void streamWithoutRenderCallbacksNeverTriggers() {
        // API < 23, or frames the codec's callbacks can't see: nothing is expected
        CompositorWatch w = new CompositorWatch();
        long now = SEC_NS;
        w.poll(now, false, false);
        for (int i = 0; i < 20; i++) {
            long t = now;
            for (int f = 0; f < 60; f++) {
                t += FRAME_60_NS;
                w.onReleased(t, false);
            }
            now += SEC_NS;
            assertEquals(CompositorWatch.ACTION_NONE, w.poll(now, false, false));
        }
        assertFalse(w.isLockedOn());
    }
}
