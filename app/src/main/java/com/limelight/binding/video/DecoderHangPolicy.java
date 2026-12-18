package com.limelight.binding.video;

/**
 * What to do about a decoder that took no input for 5 seconds after start(), which no configure()
 * fallback can catch (ported from RamazanKara/nightjar). Free of Android so it can be unit tested.
 *
 * The first hang gets a reset with the same format: a hang alone does not show that the vendor
 * low-latency keys caused it. If the decoder hangs again before it has run well since (600 frames
 * over 10 seconds without another recovery), or with no recovery attempt left, and its format
 * carries vendor keys, it is set up again on a new codec without them instead of ending the
 * stream. If that hangs too before it has run well, the stream ends as before. Once the decoder
 * without the keys has run well, the caller records it so later streams start without them.
 *
 * Called from the input thread (onHang), the output thread (onFrameOut) and under the codec
 * recovery quiescence (onRecovery, onSetUpWithoutVendorKeys), so every method is synchronized.
 */
final class DecoderHangPolicy {
    static final int RAN_WELL_FRAMES = 600;
    static final long RAN_WELL_MS = 10_000;

    enum Action {
        /** Reset the decoder with the same format. */
        RESET,
        /** Set the decoder up again on a new codec without its vendor low-latency keys. */
        DROP_VENDOR_KEYS,
        /** Give up: end the stream with a decoder hang report, as without this policy. */
        END_STREAM,
    }

    // Hangs since the decoder last ran well (0 or 1)
    private int hangsSinceRanWell;
    // The vendor keys are off for this stream (dropped after a hang, or by an earlier stream's record)
    private boolean vendorKeysOff;
    // The keys were dropped in this stream and the decoder without them hasn't run well yet
    private boolean recordPending;
    // The current run-well window: since the last recovery
    private long windowStartMs;
    private int windowFrames;

    DecoderHangPolicy(long nowMs) {
        windowStartMs = nowMs;
    }

    /** The stream starts without vendor keys, as an earlier stream recorded for this decoder. */
    synchronized void startWithoutVendorKeys() {
        vendorKeysOff = true;
    }

    synchronized boolean vendorKeysOff() {
        return vendorKeysOff;
    }

    /**
     * The decoder took no input for the hang limit.
     *
     * @param attemptLeft a codec recovery attempt is left
     * @param hasVendorKeys the configured format carries vendor low-latency keys
     */
    synchronized Action onHang(boolean attemptLeft, boolean hasVendorKeys) {
        if (hangsSinceRanWell == 0 && attemptLeft) {
            hangsSinceRanWell = 1;
            return Action.RESET;
        }
        if (hasVendorKeys && !vendorKeysOff) {
            vendorKeysOff = true;
            // A hang of the decoder without the keys before it has run well ends the stream
            hangsSinceRanWell = 1;
            return Action.DROP_VENDOR_KEYS;
        }
        return Action.END_STREAM;
    }

    /** A recovery (other than a flush) set the decoder up again: the run-well window starts afresh. */
    synchronized void onRecovery(long nowMs) {
        windowStartMs = nowMs;
        windowFrames = 0;
    }

    /** The decoder was set up again without its vendor keys after a hang. */
    synchronized void onSetUpWithoutVendorKeys(long nowMs) {
        recordPending = true;
        onRecovery(nowMs);
    }

    /**
     * A frame came out of the decoder. Returns true once, when the decoder set up without its
     * vendor keys after a hang in this stream has run well, so the caller records it.
     */
    synchronized boolean onFrameOut(long nowMs) {
        if (hangsSinceRanWell == 0 && !recordPending) {
            return false;
        }
        windowFrames++;
        if (windowFrames < RAN_WELL_FRAMES || nowMs - windowStartMs < RAN_WELL_MS) {
            return false;
        }
        hangsSinceRanWell = 0;
        if (recordPending) {
            recordPending = false;
            return true;
        }
        return false;
    }
}
