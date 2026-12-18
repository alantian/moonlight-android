package com.limelight.binding.video;

/**
 * Fractional V-Sync (port of RamazanKara/nightjar@6d78d154a, FramePacingPolicy): on a display
 * that refreshes at a whole multiple (2 to 4 times) of the stream's rate, every frame stays on
 * screen for exactly that many refreshes, so the cadence is even (2-2-2 for 60 fps on 120 Hz)
 * instead of an early frame cutting the previous one short. Pure arithmetic, unit-tested.
 * The same rules are in moonlight-qt's pacer/fractionalvsync.h.
 */
final class FractionalVsync {
    private FractionalVsync() {}

    /** How far a refresh may be from a whole multiple of the stream's rate, per multiple. */
    static final double RATE_TOLERANCE_HZ = 0.5;
    /** The most refreshes a frame is held for. */
    static final int MAX_HELD_REFRESHES = 4;

    /**
     * The refreshes each frame stays on a display that refreshes at a whole multiple of the
     * stream's rate (2 for 60 fps on 120 Hz), else 1. VRR and the setting off take 1 too.
     */
    static int refreshesPerFrame(double refreshHz, double fps, boolean vrr, boolean enabled) {
        if (!enabled || vrr || !(refreshHz > 0) || !(fps > 0)) return 1;
        for (int k = 1; k <= MAX_HELD_REFRESHES; k++) {
            if (Math.abs(refreshHz - fps * k) <= RATE_TOLERANCE_HZ * k) return k;
        }
        return 1;
    }

    /** The first refresh of the grid through {@code vsyncNs} (period {@code intervalNs}) at or after {@code atNs}. */
    static long nextGridVsyncNs(long atNs, long vsyncNs, long intervalNs) {
        long periods = Math.floorDiv(atNs - vsyncNs + intervalNs - 1, intervalNs);
        return vsyncNs + periods * intervalNs;
    }

    /**
     * The refresh a frame held for {@code refreshes} refreshes is shown at: the refresh
     * {@code refreshes} after the last frame's ({@code lastTargetNs}), or the first one it can
     * still make ({@code earliestNs}) when that comes later, which the next frames then count
     * from. The turn is put on the refresh grid of {@code vsyncNs}, so a rounded interval never
     * drifts off it. (Nightjar's FramePacingPolicy.heldTargetNs.)
     */
    static long heldTargetNs(long earliestNs, long lastTargetNs, long vsyncNs, long intervalNs, int refreshes) {
        if (refreshes <= 1 || intervalNs <= 0 || lastTargetNs == 0) return earliestNs;
        long turnNs = lastTargetNs + refreshes * intervalNs;
        long offsetNs = turnNs - vsyncNs;
        turnNs = vsyncNs + Math.floorDiv(offsetNs + intervalNs / 2, intervalNs) * intervalNs;
        return Math.max(earliestNs, turnNs);
    }

    /**
     * The refresh a frame released at {@code nowNs} is held for. The first refresh it can make
     * is the first grid refresh at least half a refresh away (time for the compositor to latch
     * it). If the last frame's refresh is still to come at that point, the new frame takes the
     * same refresh and replaces it (as stock "lowest latency" pacing drops a frame that a newer
     * one overtakes within one refresh), so a burst never queues frames up behind each other.
     */
    static long targetNs(long nowNs, long lastTargetNs, long vsyncNs, long intervalNs, int refreshes) {
        long earliestNs = nextGridVsyncNs(nowNs + intervalNs / 2, vsyncNs, intervalNs);
        if (lastTargetNs != 0 && lastTargetNs >= earliestNs) return lastTargetNs;
        return heldTargetNs(earliestNs, lastTargetNs, vsyncNs, intervalNs, refreshes);
    }
}
