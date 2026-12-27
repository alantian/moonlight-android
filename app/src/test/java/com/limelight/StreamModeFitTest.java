package com.limelight;

import org.junit.Test;
import static org.junit.Assert.*;

public class StreamModeFitTest {
    @Test public void comparesBothAxesRegardlessOfRotation() {
        assertTrue(StreamModeFit.fits(1080, 2410, 2410, 1080));
        assertTrue(StreamModeFit.fits(3840, 2160, 1920, 1080));
        assertFalse(StreamModeFit.fits(1920, 1080, 1920, 1200));
        assertFalse(StreamModeFit.fits(1080, 2410, 2560, 1080));
    }
}
