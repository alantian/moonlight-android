package com.limelight.binding.audio;

/**
 * Turns ordinary two-motor rumble into voice-coil waveforms for a wired DualSense (the Haptic
 * rumble feel, after DELOS-STREAM/DELOS-android RumbleVoiceCoilWaveform): the low-frequency
 * (strong) motor drives the left actuator with an 80 Hz sine, the high-frequency (weak) motor the
 * right actuator with a 160 Hz sine, at 48 kHz.
 * <p>
 * The input is the motor strength after the rumble feel and intensity (unsigned 16 bit), so the
 * Haptic envelope and the intensity setting carry over. Phases run on across calls and level
 * changes, and every level change ramps over 1 ms, so there are no clicks. Not thread-safe; the
 * owner serializes access.
 */
public final class VoiceCoilRumbleSynth {
    static final int RATE = 48000;
    static final double LEFT_HZ = 80;
    static final double RIGHT_HZ = 160;
    // 1 ms ramp per level change
    static final int RAMP_FRAMES = RATE / 1000;

    private static final double TWO_PI = 2 * Math.PI;
    private static final double LEFT_STEP = TWO_PI * LEFT_HZ / RATE;
    private static final double RIGHT_STEP = TWO_PI * RIGHT_HZ / RATE;

    private double leftPhase;
    private double rightPhase;
    private double leftLevel;
    private double rightLevel;
    private double leftTarget;
    private double rightTarget;
    private double leftStep;
    private double rightStep;
    private int rampLeft;

    /** New motor strengths (unsigned 16 bit in a short); takes effect over the next 1 ms. */
    public void setLevels(short lowFreqMotor, short highFreqMotor) {
        double left = (lowFreqMotor & 0xFFFF) / 65535.0;
        double right = (highFreqMotor & 0xFFFF) / 65535.0;
        if (left == leftTarget && right == rightTarget) {
            return;
        }
        leftTarget = left;
        rightTarget = right;
        leftStep = (leftTarget - leftLevel) / RAMP_FRAMES;
        rightStep = (rightTarget - rightLevel) / RAMP_FRAMES;
        rampLeft = RAMP_FRAMES;
    }

    /** True while there is something to play (a nonzero target, or a ramp down still running). */
    public boolean isActive() {
        return leftTarget != 0 || rightTarget != 0 || leftLevel != 0 || rightLevel != 0;
    }

    /** Silences at once (no ramp) and forgets the levels; the next level change starts at zero. */
    public void reset() {
        leftLevel = rightLevel = leftTarget = rightTarget = 0;
        leftStep = rightStep = 0;
        rampLeft = 0;
        leftPhase = rightPhase = 0;
    }

    /**
     * Writes {@code frames} frames of the left and right actuator signal into {@code out} at
     * {@code offset + frame * stride} (left) and the sample after it (right), leaving the other
     * channels alone. Returns the peak absolute sample.
     */
    public int render(short[] out, int offset, int stride, int frames) {
        int peak = 0;
        for (int f = 0; f < frames; f++) {
            if (rampLeft > 0) {
                if (--rampLeft == 0) {
                    leftLevel = leftTarget;
                    rightLevel = rightTarget;
                }
                else {
                    leftLevel += leftStep;
                    rightLevel += rightStep;
                }
            }
            int left = (int) Math.round(Math.sin(leftPhase) * leftLevel * 32767);
            int right = (int) Math.round(Math.sin(rightPhase) * rightLevel * 32767);
            int o = offset + f * stride;
            out[o] = (short) left;
            out[o + 1] = (short) right;
            peak = Math.max(peak, Math.max(Math.abs(left), Math.abs(right)));
            leftPhase += LEFT_STEP;
            if (leftPhase >= TWO_PI) {
                leftPhase -= TWO_PI;
            }
            rightPhase += RIGHT_STEP;
            if (rightPhase >= TWO_PI) {
                rightPhase -= TWO_PI;
            }
        }
        return peak;
    }
}
