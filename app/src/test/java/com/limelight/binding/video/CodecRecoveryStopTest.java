package com.limelight.binding.video;

import org.junit.Test;
import static org.junit.Assert.*;

public class CodecRecoveryStopTest {
    @Test public void stopWinsOverALateHdrRestartOrReset() {
        // A waiter was quiescing when prepareForStop cleared recovery and notified it.
        assertTrue(MediaCodecDecoderRenderer.recoveryPending(false, 2));
        assertFalse(MediaCodecDecoderRenderer.recoveryPending(true, 0));
        // A callback publishes a new type before the waiter reacquires the monitor.
        for (int type = 1; type <= 4; type++) {
            assertFalse(MediaCodecDecoderRenderer.recoveryPending(true, type));
            assertTrue(MediaCodecDecoderRenderer.recoveryPending(false, type));
        }
        assertFalse(MediaCodecDecoderRenderer.recoveryPending(false, 0));
    }
}
