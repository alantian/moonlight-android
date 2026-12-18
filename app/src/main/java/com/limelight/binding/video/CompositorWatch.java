package com.limelight.binding.video;

import java.util.ArrayDeque;
import java.util.Arrays;

/**
 * Self-detecting monitor for display compositor stalls and post-handoff judder (Settings ›
 * TV display keepalive › Automatic).
 *
 * <p>Tracks the decoder's output releases to the display surface ({@link #onReleased}) against
 * {@code MediaCodec.OnFrameRenderedListener} callbacks ({@link #onRendered}) in roughly 1 s
 * buckets, evaluated by {@link #poll} once per second:
 *
 * <ol>
 *   <li><b>Trigger 1, dead render callbacks:</b> if callbacks are expected but fewer than 15 %
 *   arrive for 3 seconds in a row after the warm-up, hold the keepalive on for a 5 s probe
 *   ({@link #ACTION_KEEP_ON}). Lock it on for the rest of the stream if callbacks recover to at
 *   least 50 %; otherwise stop and don't use Trigger 1 again in this stream (the HAL simply never
 *   delivers them).</li>
 *   <li><b>Trigger 2, late-onset judder:</b> while callbacks are live and the decoder's release
 *   cadence is steady (under 5 % abnormal gaps) but the displayed render times stray from that
 *   cadence by more than max(5 ms, 35 % of a frame) on at least 20 % of frames for 4 seconds in a
 *   row: first a single 500 ms {@link #ACTION_PULSE}, then a 2 s settle and a 20 s watch; if the
 *   judder persists for 3 s after the pulse (or recurs after 2 pulses within 15 minutes), an 8 s
 *   keep-on probe that locks on if pacing recovers.</li>
 * </ol>
 *
 * <p>Healthy streams never act. Everything is suppressed while something else already keeps the
 * compositor busy (a visible performance overlay) or the keepalive is forced on.
 *
 * <p>Port of RamazanKara/nightjar@c2b02e8c5, protocol/policy/src/video_queue/compositor_watch.rs
 * (Rust behind JNI there), to plain Java with the same thresholds and transitions. Thread-safe:
 * the decoder threads feed it and the UI thread polls it.
 */
public final class CompositorWatch {
    public static final int ACTION_NONE = 0;
    public static final int ACTION_PULSE = 1;
    public static final int ACTION_KEEP_ON = 2;
    public static final int ACTION_STOP = 3;

    static final long WARMUP_NS = 3_000_000_000L;
    static final long BUCKET_MIN_NS = 850_000_000L;
    static final long IDLE_GAP_BREAK_NS = 1_000_000_000L;
    static final long MAX_RENDER_DRIFT_FROM_HANDOFF_NS = 5_000_000_000L;
    static final long MAX_SENTINEL_NS = Long.MAX_VALUE - 1_000_000_000L;
    static final int MAX_GAP_SAMPLES = 512;

    static final int TRIGGER1_MIN_RELEASES = 15;
    static final int TRIGGER1_DEAD_STREAK_SECS = 3;
    static final long TRIGGER1_PROBE_NS = 5_000_000_000L;

    static final int TRIGGER2_MIN_RELEASES = 20;
    static final int TRIGGER2_MIN_RENDER_GAPS = 10;
    static final int TRIGGER2_JUDDER_STREAK_SECS = 4;
    static final long STAGE1_SETTLE_NS = 2_000_000_000L;
    static final long STAGE1_WATCH_NS = 20_000_000_000L;
    static final int STAGE1_GOOD_STREAK_SECS = 3;
    static final int STAGE1_BAD_STREAK_SECS = 3;
    static final long STAGE1_COOLDOWN_NS = 30_000_000_000L;
    static final long PULSE_WINDOW_NS = 900_000_000_000L; // 15 min
    static final int PULSE_ESCALATE_COUNT = 2;

    static final long STAGE2_PROBE_NS = 8_000_000_000L;
    static final int STAGE2_GOOD_STREAK_SECS = 3;
    static final long STAGE2_COOLDOWN_NS = 300_000_000_000L; // 5 min
    static final int STAGE2_MAX_FAILURES = 2;

    static final long MIN_CADENCE_NS = 1_000_000L; // 1000 Hz upper bound
    static final long MAX_CADENCE_NS = 100_000_000L; // 10 Hz lower bound
    static final long MIN_REL_TOL_NS = 4_000_000L;
    static final long MIN_REN_TOL_NS = 5_000_000L;

    private static final long UNSET = Long.MIN_VALUE;

    private enum State {
        WATCHING,
        PROBING_TRIGGER1,
        STAGE1_SETTLING,
        STAGE1_WATCHING,
        PROBING_TRIGGER2,
        LOCKED_ON
    }

    // One bucket of samples
    private int released;
    private int expectedCb;
    private int rendered;
    private final long[] releaseGaps = new long[MAX_GAP_SAMPLES];
    private int releaseGapCount;
    private final long[] renderGaps = new long[MAX_GAP_SAMPLES];
    private int renderGapCount;

    private State state = State.WATCHING;
    // Per-state fields (only those of the current state are meaningful)
    private int deadCbStreak;
    private int judderStreak;
    private int badStreak;
    private int goodStreak;
    private long cooldownUntilNs;
    private long stateStartNs;
    private int baselineBadPct;

    private long warmupStartNs = UNSET;
    private long bucketStartNs = UNSET;
    private long prevReleaseNs = UNSET;
    private long prevRenderNs = UNSET;
    private boolean trigger1GaveUp;
    private boolean keepOnActive;
    private final ArrayDeque<Long> recentPulsesNs = new ArrayDeque<>();
    private int stage2Failures;
    private final ArrayDeque<String> events = new ArrayDeque<>();

    /**
     * Resets the warm-up grace and the current sampling window (a new or reconfigured decoder, the
     * window going to the background) while keeping an already proven lock-on.
     */
    public synchronized void resetWindow() {
        warmupStartNs = UNSET;
        bucketStartNs = UNSET;
        prevReleaseNs = UNSET;
        prevRenderNs = UNSET;
        clearBucket();
        if (state != State.LOCKED_ON) {
            long cooldown = state == State.WATCHING ? cooldownUntilNs : 0;
            enterWatching(cooldown);
        }
    }

    /** Records a decoder output buffer released to the display surface for rendering. */
    public synchronized void onReleased(long releaseNs, boolean expectsRenderCallback) {
        released++;
        if (expectsRenderCallback) {
            expectedCb++;
        }
        if (prevReleaseNs != UNSET && releaseNs >= prevReleaseNs) {
            long gap = releaseNs - prevReleaseNs;
            if (gap <= IDLE_GAP_BREAK_NS && releaseGapCount < MAX_GAP_SAMPLES) {
                releaseGaps[releaseGapCount++] = gap;
            }
        }
        if (prevReleaseNs == UNSET || releaseNs >= prevReleaseNs) {
            prevReleaseNs = releaseNs;
        }
    }

    /**
     * Records a delivered {@code OnFrameRendered} callback. {@code handoffNs} is when that frame
     * was released (0 if unknown: then the latest release is the reference), {@code renderNs} the
     * callback's render time; both {@code System.nanoTime()} based.
     */
    public synchronized void onRendered(long handoffNs, long renderNs) {
        long reference = handoffNs != 0 ? handoffNs : (prevReleaseNs != UNSET ? prevReleaseNs : 0);
        if (renderNs <= 0 || renderNs >= MAX_SENTINEL_NS
                || (reference != 0 && Math.abs(renderNs - reference) > MAX_RENDER_DRIFT_FROM_HANDOFF_NS)) {
            return;
        }
        rendered++;
        if (prevRenderNs != UNSET && renderNs >= prevRenderNs) {
            long gap = renderNs - prevRenderNs;
            if (gap <= IDLE_GAP_BREAK_NS && renderGapCount < MAX_GAP_SAMPLES) {
                renderGaps[renderGapCount++] = gap;
            }
        }
        if (prevRenderNs == UNSET || renderNs >= prevRenderNs) {
            prevRenderNs = renderNs;
        }
    }

    /** True once the automatic keepalive proved it helps and stays on for this stream. */
    public synchronized boolean isLockedOn() {
        return state == State.LOCKED_ON;
    }

    /** One human-readable transition message for the log, or {@code null}. */
    public synchronized String takeEvent() {
        return events.pollFirst();
    }

    /**
     * Evaluates the collected bucket (about once per second) and returns the keepalive action:
     * {@link #ACTION_NONE}, {@link #ACTION_PULSE} (500 ms), {@link #ACTION_KEEP_ON} or
     * {@link #ACTION_STOP} (end a keep-on).
     */
    public synchronized int poll(long nowNs, boolean overlayVisible, boolean manualKeepaliveOn) {
        if (warmupStartNs == UNSET) {
            warmupStartNs = nowNs;
        }
        if (bucketStartNs == UNSET) {
            bucketStartNs = nowNs;
        }
        boolean needsKeepOn = state == State.PROBING_TRIGGER1 || state == State.PROBING_TRIGGER2
                || state == State.LOCKED_ON;
        if (keepOnActive && !needsKeepOn) {
            keepOnActive = false;
            restartBucket(nowNs);
            return ACTION_STOP;
        }

        if (overlayVisible || manualKeepaliveOn) {
            restartBucket(nowNs);
            return finishAction(suppressTransientState());
        }

        if (nowNs - warmupStartNs < WARMUP_NS) {
            restartBucket(nowNs);
            return ACTION_NONE;
        }

        if (state == State.LOCKED_ON) {
            restartBucket(nowNs);
            return ACTION_NONE;
        }

        if (nowNs - bucketStartNs < BUCKET_MIN_NS) {
            return ACTION_NONE;
        }
        bucketStartNs = nowNs;
        return finishAction(evaluateBucket(nowNs));
    }

    private void restartBucket(long nowNs) {
        clearBucket();
        bucketStartNs = nowNs;
    }

    private void clearBucket() {
        released = 0;
        expectedCb = 0;
        rendered = 0;
        releaseGapCount = 0;
        renderGapCount = 0;
    }

    private void enterWatching(long cooldownUntil) {
        state = State.WATCHING;
        deadCbStreak = 0;
        judderStreak = 0;
        cooldownUntilNs = cooldownUntil;
    }

    private int finishAction(int action) {
        if (action == ACTION_KEEP_ON) {
            keepOnActive = true;
        }
        else if (action == ACTION_STOP) {
            keepOnActive = false;
        }
        return action;
    }

    private int suppressTransientState() {
        boolean wasProbingKeepOn = state == State.PROBING_TRIGGER1 || state == State.PROBING_TRIGGER2;
        if (state != State.LOCKED_ON) {
            long cooldown = state == State.WATCHING ? cooldownUntilNs : 0;
            enterWatching(cooldown);
        }
        return wasProbingKeepOn ? ACTION_STOP : ACTION_NONE;
    }

    private void pushEvent(String msg) {
        if (events.size() >= 16) {
            events.pollFirst();
        }
        events.addLast("CompositorWatch: " + msg);
    }

    // Returns {upstreamSteady ? 1 : 0, renderBadPct}, or null when the bucket has too few samples.
    private int[] computeCadenceStats() {
        if (released < TRIGGER2_MIN_RELEASES
                || expectedCb < TRIGGER1_MIN_RELEASES
                || (long) rendered * 100 < (long) expectedCb * 50
                || releaseGapCount < TRIGGER1_MIN_RELEASES
                || renderGapCount < TRIGGER2_MIN_RENDER_GAPS) {
            return null;
        }

        long[] rel = Arrays.copyOf(releaseGaps, releaseGapCount);
        Arrays.sort(rel);
        long cadenceNs = rel[rel.length / 2];
        if (cadenceNs < MIN_CADENCE_NS || cadenceNs > MAX_CADENCE_NS) {
            return null;
        }

        long relTolNs = Math.max(MIN_REL_TOL_NS, cadenceNs * 30 / 100);
        int relBad = 0;
        for (long gap : rel) {
            if (Math.abs(gap - cadenceNs) > relTolNs) {
                relBad++;
            }
        }
        boolean upstreamSteady = relBad * 100 < rel.length * 5;

        long renTolNs = Math.max(MIN_REN_TOL_NS, cadenceNs * 35 / 100);
        int renBad = 0;
        for (int i = 0; i < renderGapCount; i++) {
            if (Math.abs(renderGaps[i] - cadenceNs) > renTolNs) {
                renBad++;
            }
        }
        return new int[] { upstreamSteady ? 1 : 0, (renBad * 100) / renderGapCount };
    }

    private int evaluateBucket(long nowNs) {
        int bucketReleased = released;
        int bucketExpectedCb = expectedCb;
        int bucketRendered = rendered;
        boolean callbacksDead = !trigger1GaveUp
                && bucketExpectedCb >= TRIGGER1_MIN_RELEASES
                && (long) bucketRendered * 100 < (long) bucketExpectedCb * 15;
        boolean callbacksRecovered = bucketExpectedCb >= TRIGGER1_MIN_RELEASES
                && (long) bucketRendered * 100 >= (long) bucketExpectedCb * 50;
        int[] stats = computeCadenceStats();
        clearBucket();

        switch (state) {
            case LOCKED_ON:
                return ACTION_NONE;

            case WATCHING: {
                if (callbacksDead) {
                    deadCbStreak++;
                    judderStreak = 0;
                    if (deadCbStreak >= TRIGGER1_DEAD_STREAK_SECS) {
                        state = State.PROBING_TRIGGER1;
                        stateStartNs = nowNs;
                        pushEvent("dead onFrameRendered callbacks (rendered=" + bucketRendered + "/" + bucketExpectedCb
                                + "); starting 5s keepalive probe");
                        return ACTION_KEEP_ON;
                    }
                    return ACTION_NONE;
                }
                deadCbStreak = 0;

                if (nowNs >= cooldownUntilNs && stage2Failures < STAGE2_MAX_FAILURES) {
                    if (stats != null && stats[0] != 0 && stats[1] >= 20) {
                        judderStreak++;
                        if (judderStreak >= TRIGGER2_JUDDER_STREAK_SECS) {
                            return startTrigger2(nowNs, stats[1]);
                        }
                    }
                    else {
                        judderStreak = 0;
                    }
                }
                else {
                    judderStreak = 0;
                }
                return ACTION_NONE;
            }

            case PROBING_TRIGGER1: {
                if (callbacksRecovered) {
                    state = State.LOCKED_ON;
                    pushEvent("render callbacks recovered (rendered=" + bucketRendered + "/" + bucketExpectedCb
                            + ", released=" + bucketReleased + "); locking compositor keepalive ON");
                    return ACTION_NONE;
                }
                if (nowNs - stateStartNs >= TRIGGER1_PROBE_NS) {
                    trigger1GaveUp = true;
                    enterWatching(nowNs);
                    pushEvent("render callbacks did not recover within 5s (rendered=" + bucketRendered + "/"
                            + bucketExpectedCb + "); stopping keepalive");
                    return ACTION_STOP;
                }
                return ACTION_NONE;
            }

            case STAGE1_SETTLING: {
                if (nowNs - stateStartNs < STAGE1_SETTLE_NS) {
                    return ACTION_NONE;
                }
                state = State.STAGE1_WATCHING;
                stateStartNs = nowNs;
                deadCbStreak = 0;
                badStreak = 0;
                goodStreak = 0;
                return evaluateStage1Watch(nowNs, callbacksDead, stats);
            }

            case STAGE1_WATCHING:
                return evaluateStage1Watch(nowNs, callbacksDead, stats);

            case PROBING_TRIGGER2: {
                if (stats != null && stats[0] != 0) {
                    boolean halfBaseline = stats[1] <= Math.max(baselineBadPct / 2, 1);
                    if (stats[1] < 10 || halfBaseline) {
                        goodStreak++;
                        if (goodStreak >= STAGE2_GOOD_STREAK_SECS) {
                            state = State.LOCKED_ON;
                            pushEvent("keepalive cleared post-handoff judder (bad=" + stats[1] + "% vs baseline="
                                    + baselineBadPct + "%); locking ON");
                            return ACTION_NONE;
                        }
                    }
                    else {
                        goodStreak = 0;
                    }
                }

                if (nowNs - stateStartNs >= STAGE2_PROBE_NS) {
                    stage2Failures++;
                    enterWatching(nowNs + STAGE2_COOLDOWN_NS);
                    pushEvent("keepalive did not clear judder within 8s (attempt " + stage2Failures + "/"
                            + STAGE2_MAX_FAILURES + "); stopping");
                    return ACTION_STOP;
                }
                return ACTION_NONE;
            }
        }
        return ACTION_NONE;
    }

    private int startTrigger2(long nowNs, int baseline) {
        while (!recentPulsesNs.isEmpty() && nowNs - recentPulsesNs.peekFirst() > PULSE_WINDOW_NS) {
            recentPulsesNs.pollFirst();
        }
        baselineBadPct = baseline;
        stateStartNs = nowNs;
        if (recentPulsesNs.size() < PULSE_ESCALATE_COUNT) {
            recentPulsesNs.addLast(nowNs);
            state = State.STAGE1_SETTLING;
            pushEvent("steady upstream with post-handoff judder (bad=" + baseline + "%); sending 500ms compositor pulse");
            return ACTION_PULSE;
        }
        state = State.PROBING_TRIGGER2;
        goodStreak = 0;
        pushEvent("repeated post-handoff judder (bad=" + baseline + "%); promoting directly to Stage 2 keepalive probe");
        return ACTION_KEEP_ON;
    }

    private int evaluateStage1Watch(long nowNs, boolean callbacksDead, int[] stats) {
        if (callbacksDead) {
            deadCbStreak++;
            badStreak = 0;
            goodStreak = 0;
            if (deadCbStreak >= TRIGGER1_DEAD_STREAK_SECS) {
                state = State.PROBING_TRIGGER1;
                stateStartNs = nowNs;
                pushEvent("callbacks went dead during post-pulse watch; starting keepalive probe");
                return ACTION_KEEP_ON;
            }
        }
        else {
            deadCbStreak = 0;
            if (stats != null && stats[0] != 0) {
                if (stats[1] < 10) {
                    goodStreak++;
                    badStreak = 0;
                    if (goodStreak >= STAGE1_GOOD_STREAK_SECS) {
                        enterWatching(nowNs + STAGE1_COOLDOWN_NS);
                        pushEvent("500ms compositor pulse cleared judder; returning to watch");
                        return ACTION_NONE;
                    }
                }
                else if (stats[1] >= 20) {
                    badStreak++;
                    goodStreak = 0;
                    if (badStreak >= STAGE1_BAD_STREAK_SECS) {
                        int previousBaseline = baselineBadPct;
                        state = State.PROBING_TRIGGER2;
                        stateStartNs = nowNs;
                        baselineBadPct = Math.max(previousBaseline, stats[1]);
                        goodStreak = 0;
                        pushEvent("judder persisted post-pulse (bad=" + stats[1] + "% vs baseline=" + previousBaseline
                                + "%); escalating to Stage 2 keepalive");
                        return ACTION_KEEP_ON;
                    }
                }
                else {
                    goodStreak = 0;
                    badStreak = 0;
                }
            }
        }

        if (nowNs - stateStartNs >= STAGE1_WATCH_NS) {
            enterWatching(nowNs + STAGE1_COOLDOWN_NS);
            pushEvent("post-pulse watch elapsed without sustained relapse; returning to watch");
            return ACTION_NONE;
        }
        return ACTION_NONE;
    }
}
