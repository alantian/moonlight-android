package com.limelight.binding.audio;

import android.content.Context;

import com.limelight.LimeLog;
import com.limelight.nvstream.av.audio.AudioRenderer;
import com.limelight.nvstream.jni.MoonBridge;
import com.limelight.preferences.PreferenceConfiguration.AudioRendererOption;

public class LowLatencyAudioRenderer implements AudioRenderer {
    // Some Android TV devices deny AudioTrack's fast path even when low-latency
    // mode is requested. Prefer AAudio's callback path on Android O+ to avoid
    // those device-specific AudioTrack latency spikes, then fall back if needed.
    //
    // Only PCM (Opus) audio can go through AAudio. AC-3/E-AC-3 passthrough always
    // uses AndroidAudioRenderer's compressed AudioTrack.
    private final AndroidAudioRenderer audioTrackRenderer;
    private final boolean enableAudioFx;
    private final AudioRendererOption rendererOption;
    private boolean useNativeAAudio;

    public LowLatencyAudioRenderer(Context context, boolean enableAudioFx, AudioRendererOption rendererOption) {
        this.audioTrackRenderer = new AndroidAudioRenderer(context, enableAudioFx);
        this.enableAudioFx = enableAudioFx;
        this.rendererOption = rendererOption != null ? rendererOption : AudioRendererOption.AUDIOTRACK;
    }

    private boolean shouldTryAAudio() {
        switch (rendererOption) {
            case AAUDIO:
                return true;
            case AUTO:
                // AAudio bypasses the system equalizer session, so honor the equalizer option
                if (enableAudioFx) {
                    LimeLog.info("Audio effects enabled; using AudioTrack renderer");
                    return false;
                }
                return true;
            case AUDIOTRACK:
            default:
                return false;
        }
    }

    @Override
    public int setup(MoonBridge.AudioConfiguration audioConfiguration, int sampleRate, int samplesPerFrame) {
        if (shouldTryAAudio()) {
            if (NativeAAudioRenderer.isSupported()) {
                int result = NativeAAudioRenderer.setup(audioConfiguration, sampleRate, samplesPerFrame);
                if (result == 0) {
                    useNativeAAudio = true;
                    return 0;
                }

                LimeLog.info("Native AAudio renderer setup failed; falling back to AudioTrack: " + result);
                NativeAAudioRenderer.cleanup();
            }
            else {
                LimeLog.info("AAudio unavailable; using AudioTrack renderer");
            }
        }

        return audioTrackRenderer.setup(audioConfiguration, sampleRate, samplesPerFrame);
    }

    @Override
    public int setupPassthrough(MoonBridge.AudioConfiguration audioConfiguration, int audioCodec) {
        // Compressed bitstream: never AAudio
        useNativeAAudio = false;
        return audioTrackRenderer.setupPassthrough(audioConfiguration, audioCodec);
    }

    @Override
    public void playEncodedAudio(byte[] frame, int length) {
        audioTrackRenderer.playEncodedAudio(frame, length);
    }

    @Override
    public void start() {
        if (useNativeAAudio) {
            NativeAAudioRenderer.start();
        }
        else {
            audioTrackRenderer.start();
        }
    }

    @Override
    public void stop() {
        if (useNativeAAudio) {
            NativeAAudioRenderer.stop();
        }
        else {
            audioTrackRenderer.stop();
        }
    }

    @Override
    public void playDecodedAudio(short[] audioData) {
        if (useNativeAAudio) {
            // Same 40 ms bound on pending data that AndroidAudioRenderer applies
            if (MoonBridge.getPendingAudioDuration() >= 40) {
                LimeLog.info("Too much pending audio data: " + MoonBridge.getPendingAudioDuration() + " ms");
                return;
            }
            NativeAAudioRenderer.playDecodedAudio(audioData);
        }
        else {
            audioTrackRenderer.playDecodedAudio(audioData);
        }
    }

    @Override
    public void cleanup() {
        if (useNativeAAudio) {
            NativeAAudioRenderer.cleanup();
            useNativeAAudio = false;
        }
        else {
            audioTrackRenderer.cleanup();
        }
    }
}
