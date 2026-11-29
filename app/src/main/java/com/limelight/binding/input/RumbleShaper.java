package com.limelight.binding.input;

/**
 * Optional shaping of host rumble before it reaches a controller: a "rumble feel" envelope
 * followed by a controller rumble intensity gain. The default (feel {@link #FEEL_ORIGINAL},
 * intensity {@link #INTENSITY_DEFAULT}) is the identity and ControllerHandler does not create
 * a shaper at all in that case, so stock rumble is untouched.
 *
 * Motor values are the host's unsigned 16-bit strengths (low, high, left trigger, right trigger).
 *
 * Haptic feel (after DELOS-STREAM/DELOS-android@0f768dc3): a square-root curve lifts quiet
 * detail, and a rise of more than 40/255 of full scale on a channel plays as a 40 ms 1.3x boost
 * that then drops back at once. Channel history is per controller and per motor; a zero resets it.
 */
public final class RumbleShaper {
    public static final String FEEL_ORIGINAL = "ORIGINAL";
    public static final String FEEL_HAPTIC = "haptic";

    public static final int INTENSITY_DEFAULT = 100;
    public static final int INTENSITY_MIN = 0;
    public static final int INTENSITY_MAX = 200;

    public static final int CHANNEL_LOW = 0;
    public static final int CHANNEL_HIGH = 1;
    public static final int CHANNEL_LEFT_TRIGGER = 2;
    public static final int CHANNEL_RIGHT_TRIGGER = 3;
    private static final int CHANNELS = 4;
    // Controller numbers are 0-15 on the wire
    private static final int CONTROLLERS = 16;

    static final double HAPTIC_CURVE = 0.5;
    static final double HAPTIC_KICK_RISE = 40.0 / 255.0;
    static final long HAPTIC_KICK_MS = 40;
    static final double HAPTIC_KICK_GAIN = 1.3;

    private final boolean haptic;
    private final int intensity;

    // Last raw host values and feel history, per controller and channel
    private final short[][] raw = new short[CONTROLLERS][CHANNELS];
    private final double[][] previousInput = new double[CONTROLLERS][CHANNELS];
    private final long[][] kickUntilMs = new long[CONTROLLERS][CHANNELS];

    public RumbleShaper(String feel, int intensityPercent) {
        this.haptic = FEEL_HAPTIC.equals(feel);
        this.intensity = clampIntensity(intensityPercent);
    }

    /** Null when the settings leave rumble exactly as the host sent it. */
    public static RumbleShaper create(String feel, int intensityPercent) {
        if (!FEEL_HAPTIC.equals(feel) && clampIntensity(intensityPercent) == INTENSITY_DEFAULT) {
            return null;
        }
        return new RumbleShaper(feel, intensityPercent);
    }

    public static int clampIntensity(int percent) {
        return Math.max(INTENSITY_MIN, Math.min(INTENSITY_MAX, percent));
    }

    private static boolean validController(int controllerNumber) {
        return controllerNumber >= 0 && controllerNumber < CONTROLLERS;
    }

    /** Records the host's latest raw strength for a channel. */
    public synchronized void setRaw(int controllerNumber, int channel, short value) {
        if (validController(controllerNumber)) {
            raw[controllerNumber][channel] = value;
        }
    }

    public synchronized short getRaw(int controllerNumber, int channel) {
        return validController(controllerNumber) ? raw[controllerNumber][channel] : 0;
    }

    /**
     * Applies the feel to the channel's latest raw value at nowMs and advances its history.
     * Returns the felt strength, unsigned 16-bit in a short, before the intensity gain.
     */
    public synchronized short feel(int controllerNumber, int channel, long nowMs) {
        if (!validController(controllerNumber)) {
            return 0;
        }
        int value = raw[controllerNumber][channel] & 0xFFFF;
        if (!haptic) {
            return (short) value;
        }
        if (value == 0) {
            previousInput[controllerNumber][channel] = 0;
            kickUntilMs[controllerNumber][channel] = 0;
            return 0;
        }
        double input = value / 65535.0;
        if (input - previousInput[controllerNumber][channel] > HAPTIC_KICK_RISE) {
            kickUntilMs[controllerNumber][channel] = nowMs + HAPTIC_KICK_MS;
        }
        previousInput[controllerNumber][channel] = input;
        double shaped = Math.pow(input, HAPTIC_CURVE);
        if (nowMs < kickUntilMs[controllerNumber][channel]) {
            shaped *= HAPTIC_KICK_GAIN;
        }
        return (short) Math.max(1, Math.min(0xFFFF, (int) Math.round(shaped * 0xFFFF)));
    }

    /** The controller rumble intensity gain on an unsigned 16-bit strength. */
    public short scale(short felt) {
        if (intensity == INTENSITY_DEFAULT) {
            return felt;
        }
        return (short) Math.min(0xFFFF, (felt & 0xFFFF) * intensity / 100);
    }

    /** Milliseconds until the controller's next running boost ends, or -1 when none is running. */
    public synchronized long nextBoostEndMs(int controllerNumber, long nowMs) {
        if (!validController(controllerNumber)) {
            return -1;
        }
        long next = Long.MAX_VALUE;
        for (long kick : kickUntilMs[controllerNumber]) {
            if (kick > nowMs) {
                next = Math.min(next, kick);
            }
        }
        return next == Long.MAX_VALUE ? -1 : next - nowMs;
    }

    /** Whether a boost is running on the channel at nowMs. */
    public synchronized boolean isBoosting(int controllerNumber, int channel, long nowMs) {
        return validController(controllerNumber) && kickUntilMs[controllerNumber][channel] > nowMs;
    }
}
