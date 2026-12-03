package com.limelight.binding.input.driver;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.util.ArrayList;
import java.util.List;

import org.junit.Test;

/**
 * SteamPadSmoother in virtual time: the owner's worker is modelled as polling exactly at
 * nextPollNs (optionally late), the link as one sample per interval.
 */
public class SteamPadSmootherTest {
    private static final long MS = 1_000_000L;
    private static final long LINK_NS = 15 * MS;

    /** A packet as the host receives it. */
    private static final class Sent {
        final long t;
        final SteamPadSmoother.Event e;

        Sent(long t, SteamPadSmoother.Event e) {
            this.t = t;
            this.e = e;
        }
    }

    /** Runs the worker from fromNs until untilNs, polling at every due time (plus lateNs). */
    private static void drain(SteamPadSmoother s, List<Sent> out, long fromNs, long untilNs, long lateNs) {
        long now = fromNs;
        while (true) {
            long next = s.nextPollNs(now);
            if (next == Long.MAX_VALUE) {
                return;
            }
            now = Math.max(now, next) + lateNs;
            if (now >= untilNs) {
                return;
            }
            SteamPadSmoother.Event e = s.poll(now);
            if (e != null) {
                out.add(new Sent(now, e));
            }
        }
    }

    /** A straight swipe on pad 0: samples every LINK_NS, x += step, then a release. */
    private static List<Sent> swipe(SteamPadSmoother s, int samples, float step, long startNs) {
        List<Sent> out = new ArrayList<>();
        long t = startNs;
        float x = 0.2f;
        for (int i = 0; i < samples; i++) {
            s.sample(0, t, i == 0 ? 0 : LINK_NS, true, x, 0.5f, 0.5f);
            drain(s, out, t, t + LINK_NS, 0);
            t += LINK_NS;
            x += step;
        }
        s.sample(0, t, LINK_NS, false, 0, 0, 0);
        drain(s, out, t, t + 200 * MS, 0);
        return out;
    }

    @Test
    public void steadySwipeIsPacedAndEndsWhereTheFingerDid() {
        SteamPadSmoother s = new SteamPadSmoother();
        float step = 0.01f;
        int samples = 20;
        List<Sent> out = swipe(s, samples, step, 1_000 * MS);

        assertEquals(SteamPadSmoother.DOWN, out.get(0).e.type);
        assertEquals(SteamPadSmoother.UP, out.get(out.size() - 1).e.type);
        // The last position the host is told before the release is the last sample.
        Sent lastMove = out.get(out.size() - 2);
        assertEquals(SteamPadSmoother.MOVE, lastMove.e.type);
        assertEquals(0.2f + step * (samples - 1), lastMove.e.x, 1e-4f);

        // While the pad moves no gap reaches the host's own repeat (4 ms), and travel over time
        // stays near the finger's speed (step per LINK_NS) on every non-repeat step.
        double fingerSpeed = step / (double) LINK_NS;
        float prevX = out.get(0).e.x;
        long prevT = out.get(0).t;
        int steps = 0;
        for (int i = 1; i < out.size() - 1; i++) {
            Sent p = out.get(i);
            // LATE_NS (3.3 ms) is the planner's own keep-alive repeat, still ahead of the host's 4 ms.
            assertTrue("gap " + (p.t - prevT) / 1e6 + " ms", p.t - prevT <= SteamPadSmoother.LATE_NS);
            if (!p.e.repeat && p.e.x != prevX) {
                double speed = (p.e.x - prevX) / (double) (p.t - prevT);
                // Never faster than the finger; after the first step (which starts from rest
                // part-way into a slot) at the finger's speed.
                assertTrue("step read at " + speed / fingerSpeed + "x the finger's speed",
                        speed <= fingerSpeed * 1.05 && (steps == 0 || speed >= fingerSpeed * 0.95));
                steps++;
            }
            prevX = p.e.x;
            prevT = p.t;
        }
        // About one packet per 2.5 ms slot instead of one per 15 ms sample.
        assertTrue("steps " + steps, steps >= (samples - 1) * 5);
    }

    @Test
    public void aLateWakeUpRestoresTheTimingBeforeMovingAgain() {
        SteamPadSmoother s = new SteamPadSmoother();
        List<Sent> out = new ArrayList<>();
        long t = 0;
        s.sample(0, t, 0, true, 0.2f, 0.5f, 0.5f);
        drain(s, out, t, t + LINK_NS, 0);
        t += LINK_NS;
        s.sample(0, t, LINK_NS, true, 0.3f, 0.5f, 0.5f);
        // Worker on time for a few slots, then woken 5 ms late.
        drain(s, out, t, t + 6 * MS, 0);
        Sent before = out.get(out.size() - 1);
        long late = Math.max(t + 6 * MS, s.nextPollNs(t + 6 * MS)) + 5 * MS;
        SteamPadSmoother.Event e = s.poll(late);
        assertTrue(e != null && e.type == SteamPadSmoother.MOVE && e.repeat);
        assertEquals(before.e.x, e.x, 0f);
        // The movement resumes a full slot behind the packet that restored the timing.
        assertNull(s.poll(late + SteamPadSmoother.SLOT_NS - 1));
        assertTrue(s.nextPollNs(late) >= late + SteamPadSmoother.SLOT_NS);
    }

    @Test
    public void aFastLinkIsNotStretched() {
        // At 4 ms there is nothing to divide: positions are taken as sampled.
        assertEquals(0, SteamPadSmoother.playbackNs(4 * MS, 0));
        assertEquals(LINK_NS, SteamPadSmoother.playbackNs(LINK_NS, 0));
        assertEquals(SteamPadSmoother.DEFAULT_INTERVAL_NS, SteamPadSmoother.playbackNs(0, 0));
        // A path far ahead is played faster, never slower than a quarter of the interval.
        assertEquals(LINK_NS / 4, SteamPadSmoother.playbackNs(LINK_NS, 3 * LINK_NS));
        assertTrue(SteamPadSmoother.playbackNs(LINK_NS, LINK_NS) >= LINK_NS / 2);
    }

    @Test
    public void clearReportsOnlyTouchesTheHostWasTold() {
        SteamPadSmoother s = new SteamPadSmoother();
        s.sample(0, 0, 0, true, 0.5f, 0.5f, 0.5f);
        s.sample(1, 0, 0, true, 0.5f, 0.5f, 0.5f);
        // Nothing polled yet: the host has seen neither DOWN.
        assertEquals(0, s.clear());

        s.sample(1, 10 * MS, 0, true, 0.5f, 0.5f, 0.5f);
        SteamPadSmoother.Event e = s.poll(10 * MS);
        assertEquals(1, e.pad);
        assertEquals(SteamPadSmoother.DOWN, e.type);
        assertEquals(2, s.clear());
        assertFalse(s.holdsInput(10 * MS));
        assertEquals(Long.MAX_VALUE, s.nextPollNs(10 * MS));
    }

    @Test
    public void inputIsHeldOnlyWhilePadPacketsFlow() {
        SteamPadSmoother s = new SteamPadSmoother();
        assertFalse(s.holdsInput(0));
        s.sample(0, 0, 0, true, 0.5f, 0.5f, 0.5f);
        assertTrue(s.holdsInput(0));
        List<Sent> out = new ArrayList<>();
        drain(s, out, 0, 500 * MS, 0);
        // A touched pad at rest stops the cadence after ACTIVE_HOLD_NS.
        assertFalse(s.holdsInput(SteamPadSmoother.ACTIVE_HOLD_NS + 1));
    }
}
