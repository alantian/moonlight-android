package com.limelight.binding.audio;

import android.content.Context;
import android.os.SystemClock;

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

    // "Adaptive audio buffer" on the AAudio path (null when off): the native ring buffer is the
    // queue, and pausing makes the AAudio callback play silence without consuming it.
    private final boolean adaptiveAudioBuffer;
    private AdaptiveAudioBufferPolicy adaptiveBuffer; // created when AAudio is set up
    private int channelCount;

    public LowLatencyAudioRenderer(Context context, boolean enableAudioFx, AudioRendererOption rendererOption,
                                   boolean adaptiveAudioBuffer) {
        this.audioTrackRenderer = new AndroidAudioRenderer(context, enableAudioFx, adaptiveAudioBuffer);
        this.enableAudioFx = enableAudioFx;
        this.rendererOption = rendererOption != null ? rendererOption : AudioRendererOption.AUDIOTRACK;
        this.adaptiveAudioBuffer = adaptiveAudioBuffer;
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
                // Ring room for the adaptive buffer's 220 ms cap plus a packet
                int minRingFrames = adaptiveAudioBuffer ?
                        (int) ((long) sampleRate * AdaptiveAudioBufferPolicy.MAX_QUEUED_MS / 1000) + samplesPerFrame : 0;
                int result = NativeAAudioRenderer.setup(audioConfiguration, sampleRate, samplesPerFrame, minRingFrames);
                if (result == 0) {
                    useNativeAAudio = true;
                    if (adaptiveAudioBuffer) {
                        this.channelCount = audioConfiguration.channelCount;
                        // Each stream starts paused and primes the initial target first
                        adaptiveBuffer = new AdaptiveAudioBufferPolicy(true, sampleRate);
                        NativeAAudioRenderer.setPaused(adaptiveBuffer.isPaused());
                        LimeLog.info("Adaptive audio buffer enabled (AAudio)");
                    }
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
            if (adaptiveBuffer != null) {
                playDecodedAudioAdaptive(audioData);
                return;
            }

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

    // "Adaptive audio buffer": no pending-audio rule (writes into the ring never block, so
    // moonlight-common-c's queue doesn't build up); the policy bounds the ring at 220 ms instead.
    private void playDecodedAudioAdaptive(short[] audioData) {
        int frames = audioData.length / channelCount;
        long now = SystemClock.uptimeMillis();
        int queued = NativeAAudioRenderer.getQueuedFrames();
        int decision = adaptiveBuffer.onPacket(frames, queued, now);

        if ((decision & AdaptiveAudioBufferPolicy.PAUSE) != 0) {
            NativeAAudioRenderer.setPaused(true);
            AndroidAudioRenderer.logAdaptiveRefill("AAudio", adaptiveBuffer);
        }
        if ((decision & AdaptiveAudioBufferPolicy.QUEUE) != 0) {
            NativeAAudioRenderer.playDecodedAudio(adaptiveBuffer.preparePcm(audioData, channelCount, queued, now));
        }
        if ((decision & AdaptiveAudioBufferPolicy.RESUME) != 0) {
            NativeAAudioRenderer.setPaused(false);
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
