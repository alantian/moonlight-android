package com.limelight.binding.audio;

import org.junit.Test;
import static org.junit.Assert.*;

public class PcmCatchUpTest {
    private final short[] packet = new short[480];
    private final PcmCatchUp policy = new PcmCatchUp();

    @Test public void steadyAudioAndShortBurstsPassThrough() {
        for (int t = 0; t < 6000; t += 5) {
            assertSame(packet, policy.process(packet, 2, 48000, t % 1500 == 0 ? 0 : 960, false, t));
        }
    }

    @Test public void sustainedExcessFadesBothChannelsAndSpacesCuts() {
        for (int i = 0; i < packet.length; i += 2) {
            packet[i] = 1000;
            packet[i + 1] = -2000;
        }
        assertSame(packet, policy.process(packet, 2, 48000, 960, false, 0));
        short[] out = policy.process(packet, 2, 48000, 960, false, 2000);
        assertEquals(288, out.length);
        for (int i = 0; i < out.length; i += 2) {
            assertEquals(1000, out[i], 1);
            assertEquals(-2000, out[i + 1], 1);
        }
        assertSame(packet, policy.process(packet, 2, 48000, 960, false, 2079));
        assertSame(packet, policy.process(packet, 2, 48000, 95, false, 2080));
    }

    @Test public void repeatedUnderrunsBackOffThenStop() {
        long t = 0;
        for (int wait : new int[]{2000, 16000, 128000}) {
            assertSame(packet, policy.process(packet, 2, 48000, 960, false, t));
            assertSame(packet, policy.process(packet, 2, 48000, 960, false, t + wait - 1));
            assertNotSame(packet, policy.process(packet, 2, 48000, 960, false, t + wait));
            t += wait + 5;
            assertSame(packet, policy.process(packet, 2, 48000, 0, true, t));
        }
        assertSame(packet, policy.process(packet, 2, 48000, 960, false, t + 1));
        assertSame(packet, policy.process(packet, 2, 48000, 960, false, t + 2000000));
    }
}
