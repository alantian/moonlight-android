package com.limelight.binding.audio;

import static org.junit.Assert.assertEquals;

import com.limelight.binding.audio.SurroundAutoPolicy.Result;

import org.junit.Test;

public class SurroundAutoPolicyTest {
    @Test
    public void multichannelOutputGetsItsChannels() {
        assertEquals(new Result(8, false), SurroundAutoPolicy.decide(8, false, false));
        assertEquals(new Result(8, false), SurroundAutoPolicy.decide(12, false, false));
        assertEquals(new Result(6, false), SurroundAutoPolicy.decide(6, false, false));
        assertEquals(new Result(6, false), SurroundAutoPolicy.decide(7, false, false));
    }

    @Test
    public void spatialAudioGetsSurroundOnStereoOutput() {
        assertEquals(new Result(8, true), SurroundAutoPolicy.decide(2, true, true));
        // A spatializer that takes only 5.1 gets 5.1, not 7.1
        assertEquals(new Result(6, true), SurroundAutoPolicy.decide(2, false, true));
        // A 6-channel output with a 7.1-capable spatializer still gets 7.1 (the system renders it)
        assertEquals(new Result(8, true), SurroundAutoPolicy.decide(6, true, true));
        // An 8-channel output whose spatializer only takes 5.1 plays 7.1 directly, not spatialized
        assertEquals(new Result(8, false), SurroundAutoPolicy.decide(8, false, true));
    }

    @Test
    public void anythingElseStaysStereo() {
        assertEquals(new Result(2, false), SurroundAutoPolicy.decide(2, false, false));
        // Output that does not report its channels, no spatializer
        assertEquals(new Result(2, false), SurroundAutoPolicy.decide(0, false, false));
        assertEquals(new Result(2, false), SurroundAutoPolicy.decide(4, false, false));
    }

    @Test
    public void dolbyPassthroughCapsAutoAt51() {
        assertEquals(new Result(6, false), SurroundAutoPolicy.preferDolby(new Result(8, false), true));
        assertEquals(new Result(6, false), SurroundAutoPolicy.preferDolby(new Result(8, true), true));
        // No Dolby at 5.1 on this output: 7.1 PCM stays
        assertEquals(new Result(8, false), SurroundAutoPolicy.preferDolby(new Result(8, false), false));
        // 5.1 and stereo are already Dolby-capable layouts
        assertEquals(new Result(6, true), SurroundAutoPolicy.preferDolby(new Result(6, true), true));
        assertEquals(new Result(2, false), SurroundAutoPolicy.preferDolby(new Result(2, false), true));
    }

    @Test
    public void previewSaysWhatAutoGivesNow() {
        assertEquals("7.1 · spatial audio",
                SurroundAutoPolicy.preview(SurroundAutoPolicy.decide(2, true, true), "spatial audio", "stereo"));
        assertEquals("5.1", SurroundAutoPolicy.preview(SurroundAutoPolicy.decide(6, false, false), "spatial audio", "stereo"));
        assertEquals("7.1", SurroundAutoPolicy.preview(SurroundAutoPolicy.decide(8, false, false), "spatial audio", "stereo"));
        assertEquals("stereo", SurroundAutoPolicy.preview(SurroundAutoPolicy.decide(2, false, false), "spatial audio", "stereo"));
    }
}
