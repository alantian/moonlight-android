package com.limelight.binding.audio;

import static com.limelight.binding.audio.AdaptiveAudioBufferPolicy.PAUSE;
import static com.limelight.binding.audio.AdaptiveAudioBufferPolicy.QUEUE;
import static com.limelight.binding.audio.AdaptiveAudioBufferPolicy.RESUME;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class AdaptiveAudioBufferPolicyTest {
    // One frame per microsecond: the sizes below read as microseconds
    private static final int US_RATE = 1_000_000;

    /**
     * An output that plays the queue in real time while not paused, driven by the policy.
     * Time advances in 1 ms steps; packets are handed to the policy at given arrival times.
     */
    private static final class Sim {
        final AdaptiveAudioBufferPolicy policy;
        long nowMs;
        long queuedUs;
        boolean paused;
        int queued, dropped, pauses, resumes;
        long underrunMs; // ms of playing time with an empty queue (audible gap)
        long maxQueuedUs;

        Sim(boolean enabled) {
            policy = new AdaptiveAudioBufferPolicy(enabled, US_RATE);
            paused = policy.isPaused();
        }

        void advanceTo(long ms) {
            while (nowMs < ms) {
                nowMs++;
                if (!paused) {
                    if (queuedUs >= 1000) {
                        queuedUs -= 1000;
                    } else {
                        underrunMs++;
                        queuedUs = 0;
                    }
                }
            }
        }

        int packet(long packetUs) {
            int r = policy.onPacket(packetUs, queuedUs, nowMs);
            if ((r & PAUSE) != 0) {
                assertFalse("pause while paused", paused);
                paused = true;
                pauses++;
            }
            if ((r & QUEUE) != 0) {
                queuedUs += packetUs;
                queued++;
                maxQueuedUs = Math.max(maxQueuedUs, queuedUs);
            } else {
                dropped++;
            }
            if ((r & RESUME) != 0) {
                assertTrue("resume while playing", paused);
                assertTrue("resume implies queue", (r & QUEUE) != 0);
                paused = false;
                resumes++;
            }
            return r;
        }

        /** Steady packets of packetMs each, every packetMs, for durationMs. */
        void steady(int packetMs, long durationMs) {
            long end = nowMs + durationMs;
            while (nowMs < end) {
                packet(packetMs * 1000L);
                advanceTo(nowMs + packetMs);
            }
        }

        /**
         * After steady 5 ms packets: the next packet arrives gapMs after the previous one,
         * together with all packets missed in between (5 ms each).
         */
        void gapThenBurst(int gapMs) {
            advanceTo(nowMs + gapMs - 5);
            for (int i = 0; i < gapMs / 5; i++) {
                packet(5000);
            }
            // Back on the 5 ms cadence, like steady()
            advanceTo(nowMs + 5);
        }
    }

    @Test
    public void primesInitialTargetBeforePlaying() {
        Sim sim = new Sim(true);
        assertTrue(sim.paused);
        assertEquals(QUEUE, sim.packet(5000));
        assertEquals(QUEUE, sim.packet(5000));
        assertEquals(QUEUE, sim.packet(5000));
        assertEquals(QUEUE | RESUME, sim.packet(5000)); // 20 ms queued
        assertFalse(sim.paused);
        assertEquals(20, sim.policy.getTargetMs());
    }

    @Test
    public void steadyFiveMsPacketsNeverRefillOrDrop() {
        Sim sim = new Sim(true);
        sim.steady(5, 10_000);
        assertEquals(0, sim.dropped);
        assertEquals(0, sim.pauses);
        assertEquals(1, sim.resumes);
        assertEquals(0, sim.underrunMs);
        assertEquals(AdaptiveAudioBufferPolicy.INITIAL_TARGET_MS, sim.policy.getTargetMs());
        assertTrue(sim.maxQueuedUs <= 25_000);
    }

    @Test
    public void steadyTenMsPacketsNeverRefillOrDrop() {
        Sim sim = new Sim(true);
        sim.steady(10, 10_000);
        assertEquals(0, sim.dropped);
        assertEquals(0, sim.pauses);
        assertEquals(0, sim.underrunMs);
        assertEquals(AdaptiveAudioBufferPolicy.INITIAL_TARGET_MS, sim.policy.getTargetMs());
    }

    @Test
    public void repeatedHundredMsGapsSettleWithoutDropsOrUnderruns() {
        Sim sim = new Sim(true);
        sim.steady(5, 1000);
        // First gap: the queue drains, the burst refills to 100 + 60 = 160 ms
        sim.gapThenBurst(100);
        assertEquals(1, sim.pauses);
        assertEquals(160, sim.policy.getTargetMs());
        assertEquals(0, sim.dropped);

        // Hand the next packets in time to finish the refill, then gap again repeatedly
        sim.steady(5, 1000);
        long underrunAfterFirst = sim.underrunMs;
        for (int i = 0; i < 20; i++) {
            sim.gapThenBurst(100);
            sim.steady(5, 500);
        }
        assertEquals("no drop over repeated bursts", 0, sim.dropped);
        assertEquals("no more refills once the target covers the gap", 1, sim.pauses);
        assertEquals("no underrun once the target covers the gap", underrunAfterFirst, sim.underrunMs);
        assertTrue(sim.maxQueuedUs <= AdaptiveAudioBufferPolicy.MAX_QUEUED_MS * 1000L);
    }

    @Test
    public void targetGrowsOnlyAndIsCapped() {
        Sim sim = new Sim(true);
        sim.steady(5, 1000);
        sim.gapThenBurst(50);
        assertEquals(110, sim.policy.getTargetMs());
        sim.steady(5, 1000);
        sim.gapThenBurst(40); // smaller gap: target stays
        assertTrue(sim.policy.getTargetMs() >= 110);
        sim.steady(5, 1000);
        // A long stall: gap counted as at most 120 ms -> 180 ms
        sim.advanceTo(sim.nowMs + 2000);
        assertEquals(PAUSE | QUEUE, sim.packet(5000));
        assertEquals(AdaptiveAudioBufferPolicy.MAX_TARGET_MS, sim.policy.getTargetMs());
        assertEquals(180, AdaptiveAudioBufferPolicy.MAX_TARGET_MS);
    }

    @Test
    public void refillLogsGap() {
        Sim sim = new Sim(true);
        sim.steady(5, 1000);
        // steady() already advanced 5 ms past the last packet: next arrival 91 ms after it
        sim.advanceTo(sim.nowMs + 86);
        int r = sim.packet(5000);
        assertEquals(PAUSE | QUEUE, r);
        assertEquals(91, sim.policy.getLastGapMs());
        assertEquals(151, sim.policy.getTargetMs()); // as observed on the iPad in the PR
    }

    @Test
    public void longStallRefillsThenResumes() {
        Sim sim = new Sim(true);
        sim.steady(5, 1000);
        sim.advanceTo(sim.nowMs + 3000);
        sim.steady(5, 1000);
        assertEquals(1, sim.pauses);
        assertEquals(2, sim.resumes);
        assertFalse(sim.paused);
        assertEquals(0, sim.dropped);
    }

    @Test
    public void noRefillWhenQueueNotEmptyOrGapSmall() {
        AdaptiveAudioBufferPolicy p = new AdaptiveAudioBufferPolicy(true, US_RATE);
        p.onPacket(20_000, 0, 0); // primed, playing
        // Gap but queue not empty: no refill
        assertEquals(QUEUE, p.onPacket(5000, 1000, 100));
        // Queue empty but gap < 30 ms: no refill
        assertEquals(QUEUE, p.onPacket(5000, 0, 129));
        // Queue empty and gap of exactly 30 ms: refill
        assertEquals(PAUSE | QUEUE, p.onPacket(5000, 0, 159));
        assertEquals(90, p.getTargetMs());
    }

    @Test
    public void queuedAudioIsCappedAt220Ms() {
        AdaptiveAudioBufferPolicy p = new AdaptiveAudioBufferPolicy(true, US_RATE);
        p.onPacket(20_000, 0, 0);
        assertEquals(QUEUE, p.onPacket(5000, 215_000, 1)); // exactly 220 ms: kept
        assertEquals(0, p.onPacket(5000, 216_000, 2));     // 221 ms: dropped
        assertEquals(0, p.onPacket(10_000, 211_000, 3));

        // A burst far larger than the cap while playing: queue never exceeds 220 ms
        Sim sim = new Sim(true);
        sim.steady(5, 200);
        for (int i = 0; i < 100; i++) {
            sim.packet(5000);
        }
        assertEquals(220_000, sim.maxQueuedUs);
        assertTrue(sim.dropped > 0);
    }

    @Test
    public void resetStartsEachStreamFresh() {
        Sim sim = new Sim(true);
        sim.steady(5, 1000);
        sim.gapThenBurst(120);
        assertEquals(180, sim.policy.getTargetMs());

        sim.policy.reset();
        assertTrue(sim.policy.isPaused());
        assertEquals(AdaptiveAudioBufferPolicy.INITIAL_TARGET_MS, sim.policy.getTargetMs());
        // First packet of the new stream: no gap counted from the old stream
        assertEquals(QUEUE, sim.policy.onPacket(5000, 0, sim.nowMs + 10_000));
        assertEquals(0, sim.policy.getLastGapMs());
    }

    @Test
    public void disabledNeverChangesDecisions() {
        Sim sim = new Sim(false);
        assertFalse(sim.paused);
        assertFalse(sim.policy.isPaused());
        sim.steady(5, 1000);
        sim.gapThenBurst(100);
        sim.advanceTo(sim.nowMs + 3000);
        for (int i = 0; i < 100; i++) {
            assertEquals(QUEUE, sim.packet(5000));
        }
        for (long q = 0; q <= 1_000_000; q += 50_000) {
            assertEquals(QUEUE, sim.policy.onPacket(5000, q, sim.nowMs + q));
        }
        assertEquals(0, sim.pauses);
        assertEquals(0, sim.resumes);
        assertEquals(0, sim.dropped);
        assertEquals(AdaptiveAudioBufferPolicy.INITIAL_TARGET_MS, sim.policy.getTargetMs());
    }

    @Test
    public void skippedPacketsAreNotAGap() {
        // Same as the Qt test: a 2 s pause of the caller (packets skipped on purpose) is no refill
        Sim sim = new Sim(true);
        sim.steady(5, 1000);
        sim.policy.forgetLastPacket();
        sim.advanceTo(sim.nowMs + 2000);
        assertEquals(QUEUE, sim.packet(5000));
        assertEquals(0, sim.pauses);
        assertEquals(AdaptiveAudioBufferPolicy.INITIAL_TARGET_MS, sim.policy.getTargetMs());

        // A real 105 ms delivery gap afterwards still refills to min(105, 120) + 60
        sim.steady(5, 200);
        sim.gapThenBurst(105);
        assertEquals(1, sim.pauses);
        assertEquals(165, sim.policy.getTargetMs());
    }

    @Test
    public void framesAtFortyEightKilohertzMatchQt() {
        // Thresholds in frames, rounded like Qt's msToFrames(): 20 ms = 960, 220 ms = 10560 frames
        AdaptiveAudioBufferPolicy p = new AdaptiveAudioBufferPolicy(true, 48000);
        assertEquals(QUEUE, p.onPacket(1, 958, 0));             // 959 frames: still priming
        assertEquals(QUEUE | RESUME, p.onPacket(1, 959, 1));    // 960 frames: target reached
        assertEquals(QUEUE, p.onPacket(240, 10320, 2));         // exactly 10560: kept
        assertEquals(0, p.onPacket(240, 10321, 3));             // 10561: dropped
    }
}
