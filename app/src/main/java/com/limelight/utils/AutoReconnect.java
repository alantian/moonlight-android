package com.limelight.utils;

import com.limelight.nvstream.jni.MoonBridge;

/**
 * Auto-reconnect rules, the same as our Qt (qt-reconnect-deeplinks) and iOS (ios-reconnect)
 * clients: which terminations reconnect, how many attempts, and the backoff between them.
 */
public final class AutoReconnect {
    public static final int MAX_ATTEMPTS = 5;
    public static final long BUDGET_MS = 60 * 1000;

    private AutoReconnect() {}

    /**
     * Only transport failures reconnect: -1 (ENet disconnect/timeout), a socket errno,
     * ML_ERROR_NO_VIDEO_TRAFFIC and ML_ERROR_NO_VIDEO_FRAME. Host-sent reasons (graceful quit,
     * including the host ending the game, early termination, DRM/encoder errors and host
     * HRESULTs, which are negative as int) mean the host ended the stream on purpose, so they
     * end it as before. This holds for GFE, stock Sunshine and Vibeshine alike.
     */
    public static boolean isTransportFailure(int errorCode) {
        switch (errorCode) {
            case -1:
            case MoonBridge.ML_ERROR_NO_VIDEO_TRAFFIC:
            case MoonBridge.ML_ERROR_NO_VIDEO_FRAME:
                return true;
            case MoonBridge.ML_ERROR_GRACEFUL_TERMINATION:
            case MoonBridge.ML_ERROR_UNEXPECTED_EARLY_TERMINATION:
            case MoonBridge.ML_ERROR_PROTECTED_CONTENT:
            case MoonBridge.ML_ERROR_FRAME_CONVERSION:
                return false;
            default:
                // Socket errors (errno values) are small positive numbers
                return errorCode > 0 && errorCode <= 12000;
        }
    }

    /** Seconds to wait after the given (1-based) failed attempt: 1, 2, 4, 8, 8 ... */
    public static int backoffSeconds(int failedAttempt) {
        return 1 << Math.min(Math.max(failedAttempt - 1, 0), 3);
    }

    /** Whether another attempt may follow the given failed one, within the attempt and time budget. */
    public static boolean mayRetry(int failedAttempt, long elapsedMs) {
        return failedAttempt < MAX_ATTEMPTS &&
                elapsedMs + backoffSeconds(failedAttempt) * 1000L <= BUDGET_MS;
    }
}
