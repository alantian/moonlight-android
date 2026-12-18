package com.limelight.binding.video;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import com.limelight.binding.video.DecoderHangPolicy.Action;

import org.junit.Test;

public class DecoderHangPolicyTest {
    private static boolean runWell(DecoderHangPolicy p, long startMs) {
        boolean recorded = false;
        for (int i = 0; i < DecoderHangPolicy.RAN_WELL_FRAMES; i++) {
            long now = startMs + (DecoderHangPolicy.RAN_WELL_MS * i) / (DecoderHangPolicy.RAN_WELL_FRAMES - 1);
            recorded |= p.onFrameOut(now);
        }
        return recorded;
    }

    @Test
    public void firstHangResetsWithTheSameKeys() {
        DecoderHangPolicy p = new DecoderHangPolicy(0);
        assertEquals(Action.RESET, p.onHang(true, true));
        assertFalse(p.vendorKeysOff());
    }

    @Test
    public void secondHangBeforeRunningWellDropsTheVendorKeys() {
        DecoderHangPolicy p = new DecoderHangPolicy(0);
        assertEquals(Action.RESET, p.onHang(true, true));
        p.onRecovery(1000);
        assertEquals(Action.DROP_VENDOR_KEYS, p.onHang(true, true));
        assertTrue(p.vendorKeysOff());
    }

    @Test
    public void secondHangWithoutVendorKeysEndsTheStream() {
        DecoderHangPolicy p = new DecoderHangPolicy(0);
        assertEquals(Action.RESET, p.onHang(true, false));
        assertEquals(Action.END_STREAM, p.onHang(true, false));
    }

    @Test
    public void hangWithNoAttemptLeftDropsTheKeysAtOnce() {
        DecoderHangPolicy p = new DecoderHangPolicy(0);
        assertEquals(Action.DROP_VENDOR_KEYS, p.onHang(false, true));
    }

    @Test
    public void hangWithNoAttemptLeftAndNoKeysEndsTheStream() {
        DecoderHangPolicy p = new DecoderHangPolicy(0);
        assertEquals(Action.END_STREAM, p.onHang(false, false));
    }

    @Test
    public void hangAgainAfterDroppingTheKeysEndsTheStream() {
        DecoderHangPolicy p = new DecoderHangPolicy(0);
        p.onHang(true, true);
        p.onRecovery(100);
        assertEquals(Action.DROP_VENDOR_KEYS, p.onHang(true, true));
        p.onSetUpWithoutVendorKeys(200);
        // The keyless format carries none, and even a stale "has keys" does not drop twice
        assertEquals(Action.END_STREAM, p.onHang(true, true));
    }

    @Test
    public void runningWellAfterTheResetAllowsAnotherReset() {
        DecoderHangPolicy p = new DecoderHangPolicy(0);
        assertEquals(Action.RESET, p.onHang(true, true));
        p.onRecovery(1000);
        assertFalse(runWell(p, 1000));
        assertEquals(Action.RESET, p.onHang(true, true));
    }

    @Test
    public void runningWellNeedsBothFramesAndTime() {
        DecoderHangPolicy p = new DecoderHangPolicy(0);
        p.onHang(true, true);
        p.onRecovery(0);
        // Many frames in a short time are not enough
        for (int i = 0; i < DecoderHangPolicy.RAN_WELL_FRAMES * 2; i++) {
            p.onFrameOut(5000);
        }
        assertEquals(Action.DROP_VENDOR_KEYS, p.onHang(true, true));

        DecoderHangPolicy q = new DecoderHangPolicy(0);
        q.onHang(true, true);
        q.onRecovery(0);
        // A long time with few frames is not enough either
        for (int i = 0; i < DecoderHangPolicy.RAN_WELL_FRAMES - 1; i++) {
            q.onFrameOut(60_000);
        }
        assertEquals(Action.DROP_VENDOR_KEYS, q.onHang(true, true));
    }

    @Test
    public void recoveryRestartsTheRunWellWindow() {
        DecoderHangPolicy p = new DecoderHangPolicy(0);
        p.onHang(true, true);
        p.onRecovery(0);
        for (int i = 0; i < DecoderHangPolicy.RAN_WELL_FRAMES - 1; i++) {
            p.onFrameOut(20_000);
        }
        p.onRecovery(20_000);
        p.onFrameOut(20_001);
        assertEquals(Action.DROP_VENDOR_KEYS, p.onHang(true, true));
    }

    @Test
    public void keylessDecoderThatRunsWellIsRecordedOnce() {
        DecoderHangPolicy p = new DecoderHangPolicy(0);
        p.onHang(true, true);
        p.onRecovery(100);
        p.onHang(true, true);
        p.onSetUpWithoutVendorKeys(200);
        assertTrue(runWell(p, 200));
        assertFalse(runWell(p, 20_000));
        // It ran well, so a later hang gets a reset again, but never drops keys twice
        assertEquals(Action.RESET, p.onHang(true, true));
        p.onRecovery(40_000);
        assertEquals(Action.END_STREAM, p.onHang(true, true));
    }

    @Test
    public void keylessDecoderThatDidNotRunWellIsNotRecorded() {
        DecoderHangPolicy p = new DecoderHangPolicy(0);
        p.onHang(true, true);
        p.onHang(true, true);
        p.onSetUpWithoutVendorKeys(200);
        for (int i = 0; i < 10; i++) {
            assertFalse(p.onFrameOut(200 + i));
        }
    }

    @Test
    public void streamStartedFromARecordNeverDropsOrRecordsAgain() {
        DecoderHangPolicy p = new DecoderHangPolicy(0);
        p.startWithoutVendorKeys();
        assertTrue(p.vendorKeysOff());
        assertEquals(Action.RESET, p.onHang(true, false));
        assertEquals(Action.END_STREAM, p.onHang(true, false));
        assertFalse(runWell(p, 0));
    }

    @Test
    public void noFramesCountedWhileNothingIsPending() {
        DecoderHangPolicy p = new DecoderHangPolicy(0);
        assertFalse(runWell(p, 0));
        assertEquals(Action.RESET, p.onHang(true, true));
    }
}
