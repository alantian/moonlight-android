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

    @Test public void newRecoveryRequiresFreshQuiescence() {
        assertTrue(MediaCodecDecoderRenderer.awaitingRecovery(false, 2, 3, 1));
        assertFalse(MediaCodecDecoderRenderer.awaitingRecovery(false, 2, 0, 1));
        assertFalse(MediaCodecDecoderRenderer.awaitingRecovery(false, 2, 2, 1));
        assertFalse(MediaCodecDecoderRenderer.awaitingRecovery(true, 2, 3, 1));
    }

    @Test public void changesAfterSnapshotAreCoalescedWithoutWaitingForTheCodec() {
        MediaCodecDecoderRenderer.HdrState hdr = new MediaCodecDecoderRenderer.HdrState();
        byte[] input = {1};
        assertTrue(hdr.update(true, input));
        input[0] = 2;
        assertArrayEquals(new byte[]{1}, hdr.snapshot(true));
        assertFalse(hdr.needsRestart());
        assertTrue(hdr.update(true, input));
        assertTrue(hdr.update(false, null));
        assertFalse(hdr.update(false, null));
        assertNull(hdr.snapshot(false));
        assertTrue(hdr.needsRestart());
        assertNull(hdr.snapshot(true));
        assertFalse(hdr.needsRestart());
    }
}
