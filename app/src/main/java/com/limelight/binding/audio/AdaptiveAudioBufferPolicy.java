package com.limelight.binding.audio;

/**
 * "Adaptive audio buffer": rides out bursty packet delivery (typically Wi-Fi), where the 5 ms
 * audio packets sometimes stop for ~100 ms and then arrive all at once. Without it the output
 * queue drains during the gap (crackle) and the pending-audio rule throws most of the burst away.
 *
 * Same algorithm and constants as alantian/moonlight-ios PR #1 (Aixile, iPad):
 * <ul>
 * <li>Each stream starts paused and primes {@value #INITIAL_TARGET_MS} ms before playing.</li>
 * <li>If the queue is empty when a packet arrives and that packet came at least
 *     {@value #GAP_THRESHOLD_MS} ms after the previous one, playback pauses and refills to
 *     min(gap, {@value #MAX_COUNTED_GAP_MS}) + {@value #GAP_MARGIN_MS} ms. The target only grows
 *     (at most {@value #MAX_TARGET_MS} ms) and is reset per stream.</li>
 * <li>Queued audio is capped at {@value #MAX_QUEUED_MS} ms: a packet that would exceed it is dropped.</li>
 * <li>The renderer skips the stock "too much pending audio" drop rule while this is on.</li>
 * </ul>
 *
 * Pure logic (no Android APIs) so it can be unit tested on the JVM. Not thread-safe: call it from
 * the audio decoder thread only. When constructed disabled it never pauses, resumes or drops.
 * Works in audio frames with the same rounding as the Qt client's AdaptiveAudioBufferPolicy
 * (app/streaming/audio/adaptiveaudiobuffer.cpp), so both make the same decision for the same input.
 */
public final class AdaptiveAudioBufferPolicy {
    public static final int INITIAL_TARGET_MS = 20;
    public static final int GAP_THRESHOLD_MS = 30;
    public static final int MAX_COUNTED_GAP_MS = 120;
    public static final int GAP_MARGIN_MS = 60;
    public static final int MAX_TARGET_MS = MAX_COUNTED_GAP_MS + GAP_MARGIN_MS; // 180
    public static final int MAX_QUEUED_MS = 220;

    /** Result bits of {@link #onPacket}. */
    public static final int QUEUE = 1;  // write the packet (otherwise drop it)
    public static final int PAUSE = 2;  // pause output before writing (a refill starts)
    public static final int RESUME = 4; // (re)start output after writing (target reached)

    private final boolean enabled;
    private final int sampleRate;
    private boolean priming;
    private boolean havePrevious;
    private long previousPacketMs;
    private int targetMs;
    private long lastGapMs;
    private PcmCatchUp catchUp;

    /** @param sampleRate audio frames (samples per channel) per second */
    public AdaptiveAudioBufferPolicy(boolean enabled, int sampleRate) {
        this.enabled = enabled;
        this.sampleRate = sampleRate;
        reset();
    }

    public boolean isEnabled() {
        return enabled;
    }

    /** Starts a new stream: output paused until the initial target is queued. */
    public void reset() {
        catchUp = new PcmCatchUp();
        priming = enabled;
        havePrevious = false;
        previousPacketMs = 0;
        targetMs = INITIAL_TARGET_MS;
        lastGapMs = 0;
    }

    /** Whether output must be paused right now (true at stream start while enabled). */
    public boolean isPaused() {
        return priming;
    }

    short[] preparePcm(short[] data, int channels, long queuedFrames, long nowMs) {
        if (!enabled) return data;
        int excess = (int) queuedFrames - sampleRate * targetMs / 1000;
        return catchUp.process(data, channels, sampleRate, excess, queuedFrames == 0 || priming, nowMs);
    }

    /** Current refill target in ms. */
    public int getTargetMs() {
        return targetMs;
    }

    /**
     * The caller skipped packets on purpose (not a network stall): the next packet's distance to
     * the last one is not a delivery gap. Same as Qt's forgetLastPacket(), which Qt calls while
     * the stream is muted in the background. Android currently has no such path (every decoded
     * packet reaches the renderer; leaving the activity ends the stream).
     */
    public void forgetLastPacket() {
        havePrevious = false;
    }

    private long msToFrames(long ms) {
        return (long) sampleRate * ms / 1000;
    }

    /** Gap before the latest packet in ms (for logging refills). */
    public long getLastGapMs() {
        return lastGapMs;
    }

    /**
     * Decides what to do with one decoded packet.
     *
     * @param packetFrames frames (samples per channel) in the decoded packet
     * @param queuedFrames frames already queued for output (not yet played)
     * @param nowMs monotonic time in ms at which the packet arrived
     * @return a combination of {@link #QUEUE}, {@link #PAUSE} and {@link #RESUME}
     */
    public int onPacket(long packetFrames, long queuedFrames, long nowMs) {
        if (!enabled) {
            return QUEUE;
        }

        int result = 0;

        long gapMs = havePrevious ? nowMs - previousPacketMs : 0;
        havePrevious = true;
        previousPacketMs = nowMs;
        lastGapMs = gapMs;

        if (!priming && queuedFrames <= 0 && gapMs >= GAP_THRESHOLD_MS) {
            // Keep a margin beyond the observed gap for variation between bursts
            targetMs = Math.max(targetMs, (int) Math.min(gapMs, MAX_COUNTED_GAP_MS) + GAP_MARGIN_MS);
            priming = true;
            result |= PAUSE;
        }

        if (queuedFrames + packetFrames > msToFrames(MAX_QUEUED_MS)) {
            return result;
        }
        result |= QUEUE;

        if (priming && queuedFrames + packetFrames >= msToFrames(targetMs)) {
            priming = false;
            result |= RESUME;
        }
        return result;
    }
}
