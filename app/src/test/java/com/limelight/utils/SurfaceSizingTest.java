package com.limelight.utils;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertNull;

import org.junit.Test;

public class SurfaceSizingTest {
    @Test
    public void streamFitsMode_usesStreamSize() {
        // 4K stream on a 4K mode (the Android TV case: view bounds are 1080p)
        assertArrayEquals(new int[] {3840, 2160}, SurfaceSizing.fitStreamToMode(3840, 2160, 3840, 2160));
        // Never larger than the stream
        assertArrayEquals(new int[] {1920, 1080}, SurfaceSizing.fitStreamToMode(1920, 1080, 3840, 2160));
    }

    @Test
    public void streamLargerThanMode_fitsKeepingAspect() {
        assertArrayEquals(new int[] {1920, 1080}, SurfaceSizing.fitStreamToMode(3840, 2160, 1920, 1080));
        // Wider stream on a 16:9 mode: width-limited
        assertArrayEquals(new int[] {1920, 823}, SurfaceSizing.fitStreamToMode(5120, 2194, 1920, 1080));
        // Narrower stream (4:3) on a 16:9 mode: height-limited
        assertArrayEquals(new int[] {1440, 1080}, SurfaceSizing.fitStreamToMode(2048, 1536, 1920, 1080));
    }

    @Test
    public void modeIsTurnedToStreamOrientation() {
        // Portrait-reported phone mode, landscape stream
        assertArrayEquals(new int[] {2400, 1080}, SurfaceSizing.fitStreamToMode(2400, 1080, 1080, 2400));
        assertArrayEquals(new int[] {2400, 1080}, SurfaceSizing.fitStreamToMode(3840, 1728, 1080, 2400));
        // Portrait stream on a landscape mode
        assertArrayEquals(new int[] {2160, 3840}, SurfaceSizing.fitStreamToMode(2160, 3840, 3840, 2160));
        assertArrayEquals(new int[] {1080, 1920}, SurfaceSizing.fitStreamToMode(2160, 3840, 1920, 1080));
    }

    @Test
    public void unknownSizes_returnNull() {
        assertNull(SurfaceSizing.fitStreamToMode(1920, 1080, 0, 0));
        assertNull(SurfaceSizing.fitStreamToMode(0, 1080, 1920, 1080));
    }
}
