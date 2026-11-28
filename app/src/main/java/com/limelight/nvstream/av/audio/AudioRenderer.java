package com.limelight.nvstream.av.audio;

import com.limelight.nvstream.jni.MoonBridge;

public interface AudioRenderer {
    int setup(MoonBridge.AudioConfiguration audioConfiguration, int sampleRate, int samplesPerFrame);

    void start();

    void stop();
    
    void playDecodedAudio(short[] audioData);
    
    void cleanup();

    // Called instead of setup() when the host sends compressed AC-3/E-AC-3 frames
    // (MoonBridge.AUDIO_CODEC_*). Only happens if the renderer's codecs were offered
    // via StreamConfiguration.setSupportedAudioCodecs().
    default int setupPassthrough(MoonBridge.AudioConfiguration audioConfiguration, int audioCodec) {
        return -1;
    }

    // One complete AC-3/E-AC-3 frame (1536 samples per channel at 48 kHz)
    default void playEncodedAudio(byte[] frame, int length) {
    }
}
