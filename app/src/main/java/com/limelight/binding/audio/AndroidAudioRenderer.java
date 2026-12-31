package com.limelight.binding.audio;

import android.annotation.TargetApi;
import android.content.Context;
import android.content.Intent;
import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioTrack;
import android.media.audiofx.AudioEffect;
import android.os.Build;
import android.os.Process;
import android.os.SystemClock;

import com.limelight.LimeLog;
import com.limelight.nvstream.av.audio.AudioRenderer;
import com.limelight.nvstream.jni.MoonBridge;
import com.limelight.utils.DebugLogs;

import java.nio.ByteBuffer;
import java.util.ArrayDeque;

public class AndroidAudioRenderer implements AudioRenderer {

    private final Context context;
    private final boolean enableAudioFx;

    private AudioTrack track;
    private boolean passthrough;
    private volatile boolean encodedStopping;
    private boolean encodedOutputFailed;
    private final Ac3WriteLoop.Clock encodedClock = new Ac3WriteLoop.Clock() {
        @Override public long millis() { return SystemClock.elapsedRealtime(); }
        @Override public void idle() { SystemClock.sleep(1); }
        @Override public boolean stopping() { return encodedStopping; }
    };

    // Settings > Audio Settings > "Adaptive audio buffer" (PCM only). Null when off: the PCM path
    // is then exactly the stock one (decoder thread writes straight into the track, 40 ms rule).
    // When on, decoded packets go into our own queue (like SDL_QueueAudio on iOS) and a writer
    // thread feeds the unchanged small, low-latency AudioTrack from it with blocking writes;
    // pausing just stops the writer, so the track itself never pauses and keeps its fast path.
    private final boolean adaptiveAudioBuffer;
    private AdaptiveAudioBufferPolicy adaptiveBuffer; // created in setup (needs the sample rate)
    private final Object adaptiveLock = new Object();
    private final ArrayDeque<short[]> adaptiveQueue = new ArrayDeque<>();
    private final ArrayDeque<short[]> adaptiveFreeBuffers = new ArrayDeque<>();
    // Queued or being written. Like Qt/iOS (SDL queue without the device buffer), the audio
    // already in the AudioTrack buffer is not counted: total delay = this queue (<= 220 ms) plus
    // the track buffer (2 packets on the low-latency path, the platform minimum otherwise).
    private long adaptiveQueuedFrames;
    private boolean adaptivePaused;
    private boolean adaptiveRunning;
    private Thread adaptiveWriter;
    private int channelCount;

    // Largest AC-3 frame Vibeshine produces (640 kbps, 1536 samples at 48 kHz)
    private static final int MAX_DOLBY_FRAME_BYTES = 2560;

    private static int getPassthroughChannelMask(int channelCount) {
        switch (channelCount) {
            case 2:
                return AudioFormat.CHANNEL_OUT_STEREO;
            case 6:
                return AudioFormat.CHANNEL_OUT_5POINT1;
            default:
                // Vibeshine only encodes AC-3/E-AC-3 for stereo and 5.1
                return 0;
        }
    }

    private static int getPassthroughEncoding(int audioCodec) {
        switch (audioCodec) {
            case MoonBridge.AUDIO_CODEC_AC3:
                return AudioFormat.ENCODING_AC3;
            case MoonBridge.AUDIO_CODEC_EAC3:
                return AudioFormat.ENCODING_E_AC3;
            default:
                return AudioFormat.ENCODING_INVALID;
        }
    }

    private static AudioAttributes getPassthroughAttributes() {
        return new AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_MOVIE)
                .build();
    }

    private static AudioFormat getPassthroughFormat(int encoding, int channelMask) {
        return new AudioFormat.Builder()
                .setEncoding(encoding)
                .setSampleRate(48000)
                .setChannelMask(channelMask)
                .build();
    }

    /**
     * Returns the MoonBridge.AUDIO_CODEC_* mask that the current audio output can play
     * as a compressed bitstream (e.g. HDMI/S/PDIF to an AV receiver), or 0 if none or
     * if the platform can't tell (before Android 10). Only then do we offer AC-3/E-AC-3
     * to the host; otherwise the stream stays on Opus.
     */
    public static int getSupportedPassthroughCodecs(MoonBridge.AudioConfiguration audioConfiguration) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            return 0;
        }

        int channelMask = getPassthroughChannelMask(audioConfiguration.channelCount);
        if (channelMask == 0) {
            return 0;
        }

        int codecs = 0;
        if (canOpenPassthroughTrack(AudioFormat.ENCODING_AC3, channelMask)) {
            codecs |= MoonBridge.AUDIO_CODEC_AC3;
        }
        if (canOpenPassthroughTrack(AudioFormat.ENCODING_E_AC3, channelMask)) {
            codecs |= MoonBridge.AUDIO_CODEC_EAC3;
        }

        LimeLog.info("Dolby passthrough codecs: " + String.format("0x%X", codecs));
        return codecs;
    }

    private static int getPassthroughBufferSize(int encoding, int channelMask) {
        // Keep roughly 4 frames (~128 ms) in the sink. Compressed sinks need some
        // headroom, and latency is bounded again in playEncodedAudio().
        int bufferSize = 4 * MAX_DOLBY_FRAME_BYTES;
        int minBufferSize = AudioTrack.getMinBufferSize(48000, channelMask, encoding);
        if (minBufferSize > 0) {
            bufferSize = Math.max(bufferSize, minBufferSize);
        }
        return bufferSize;
    }

    // Only reachable on Q+: passthrough is refused below Q in the probe and in setup.
    @TargetApi(Build.VERSION_CODES.Q)
    private static AudioTrack createPassthroughTrack(int encoding, int channelMask) {
        return new AudioTrack.Builder()
                .setAudioAttributes(getPassthroughAttributes())
                .setAudioFormat(getPassthroughFormat(encoding, channelMask))
                .setTransferMode(AudioTrack.MODE_STREAM)
                .setBufferSizeInBytes(getPassthroughBufferSize(encoding, channelMask))
                .build();
    }

    // Once the host has switched to AC-3/E-AC-3 we can't fall back to Opus, so only
    // offer a codec if the output reports direct playback for it AND a passthrough
    // track with the exact session parameters can actually be created right now.
    @TargetApi(Build.VERSION_CODES.Q)
    private static boolean canOpenPassthroughTrack(int encoding, int channelMask) {
        AudioTrack probe = null;
        try {
            if (!AudioTrack.isDirectPlaybackSupported(getPassthroughFormat(encoding, channelMask),
                    getPassthroughAttributes())) {
                return false;
            }

            probe = createPassthroughTrack(encoding, channelMask);
            if (probe.getState() != AudioTrack.STATE_INITIALIZED) {
                LimeLog.warning("Passthrough probe track not initialized for encoding " + encoding);
                return false;
            }
            return true;
        } catch (Exception e) {
            LimeLog.warning("Passthrough probe failed for encoding " + encoding + ": " + e);
            return false;
        } finally {
            if (probe != null) {
                try {
                    probe.release();
                } catch (Exception ignored) {}
            }
        }
    }

    public AndroidAudioRenderer(Context context, boolean enableAudioFx) {
        this(context, enableAudioFx, false);
    }

    public AndroidAudioRenderer(Context context, boolean enableAudioFx, boolean adaptiveAudioBuffer) {
        this.context = context;
        this.enableAudioFx = enableAudioFx;
        this.adaptiveAudioBuffer = adaptiveAudioBuffer;
    }

    static void logAdaptiveRefill(String renderer, AdaptiveAudioBufferPolicy policy) {
        if (DebugLogs.isEnabled()) {
            LimeLog.info("Adaptive audio buffer (" + renderer + "): refill after a " +
                    policy.getLastGapMs() + " ms gap, target " + policy.getTargetMs() + " ms");
        }
    }

    private AudioTrack createAudioTrack(int channelConfig, int sampleRate, int bufferSize, boolean lowLatency) {
        AudioAttributes.Builder attributesBuilder = new AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_GAME);
        AudioFormat format = new AudioFormat.Builder()
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .setSampleRate(sampleRate)
                .setChannelMask(channelConfig)
                .build();

        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) {
            // Use FLAG_LOW_LATENCY on L through N
            if (lowLatency) {
                attributesBuilder.setFlags(AudioAttributes.FLAG_LOW_LATENCY);
            }
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            AudioTrack.Builder trackBuilder = new AudioTrack.Builder()
                    .setAudioFormat(format)
                    .setAudioAttributes(attributesBuilder.build())
                    .setTransferMode(AudioTrack.MODE_STREAM)
                    .setBufferSizeInBytes(bufferSize);

            // Use PERFORMANCE_MODE_LOW_LATENCY on O and later
            if (lowLatency) {
                trackBuilder.setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY);
            }

            return trackBuilder.build();
        }
        else {
            return new AudioTrack(attributesBuilder.build(),
                    format,
                    bufferSize,
                    AudioTrack.MODE_STREAM,
                    AudioManager.AUDIO_SESSION_ID_GENERATE);
        }
    }

    @Override
    public int setup(MoonBridge.AudioConfiguration audioConfiguration, int sampleRate, int samplesPerFrame) {
        int channelConfig;
        int bytesPerFrame;

        switch (audioConfiguration.channelCount)
        {
            case 2:
                channelConfig = AudioFormat.CHANNEL_OUT_STEREO;
                break;
            case 4:
                channelConfig = AudioFormat.CHANNEL_OUT_QUAD;
                break;
            case 6:
                channelConfig = AudioFormat.CHANNEL_OUT_5POINT1;
                break;
            case 8:
                // AudioFormat.CHANNEL_OUT_7POINT1_SURROUND isn't available until Android 6.0,
                // yet the CHANNEL_OUT_SIDE_LEFT and CHANNEL_OUT_SIDE_RIGHT constants were added
                // in 5.0, so just hardcode the constant so we can work on Lollipop.
                channelConfig = 0x000018fc; // AudioFormat.CHANNEL_OUT_7POINT1_SURROUND
                break;
            default:
                LimeLog.severe("Decoder returned unhandled channel count");
                return -1;
        }

        LimeLog.info("Audio channel config: "+String.format("0x%X", channelConfig));

        bytesPerFrame = audioConfiguration.channelCount * samplesPerFrame * 2;

        // We're not supposed to request less than the minimum
        // buffer size for our buffer, but it appears that we can
        // do this on many devices and it lowers audio latency.
        // We'll try the small buffer size first and if it fails,
        // use the recommended larger buffer size.

        for (int i = 0; i < 4; i++) {
            boolean lowLatency;
            int bufferSize;

            // We will try:
            // 1) Small buffer, low latency mode
            // 2) Large buffer, low latency mode
            // 3) Small buffer, standard mode
            // 4) Large buffer, standard mode

            switch (i) {
                case 0:
                case 1:
                    lowLatency = true;
                    break;
                case 2:
                case 3:
                    lowLatency = false;
                    break;
                default:
                    // Unreachable
                    throw new IllegalStateException();
            }

            switch (i) {
                case 0:
                case 2:
                    bufferSize = bytesPerFrame * 2;
                    break;

                case 1:
                case 3:
                    // Try the larger buffer size
                    bufferSize = Math.max(AudioTrack.getMinBufferSize(sampleRate,
                            channelConfig,
                            AudioFormat.ENCODING_PCM_16BIT),
                            bytesPerFrame * 2);

                    // Round to next frame
                    bufferSize = (((bufferSize + (bytesPerFrame - 1)) / bytesPerFrame) * bytesPerFrame);
                    break;
                default:
                    // Unreachable
                    throw new IllegalStateException();
            }

            // Skip low latency options if hardware sample rate doesn't match the content
            if (AudioTrack.getNativeOutputSampleRate(AudioManager.STREAM_MUSIC) != sampleRate && lowLatency) {
                continue;
            }

            // Skip low latency options when using audio effects, since low latency mode
            // precludes the use of the audio effect pipeline (as of Android 13).
            if (enableAudioFx && lowLatency) {
                continue;
            }

            try {
                track = createAudioTrack(channelConfig, sampleRate, bufferSize, lowLatency);
                track.play();

                // Successfully created working AudioTrack. We're done here.
                LimeLog.info("Audio track configuration: "+bufferSize+" "+lowLatency);
                break;
            } catch (Exception e) {
                // Try to release the AudioTrack if we got far enough
                e.printStackTrace();
                try {
                    if (track != null) {
                        track.release();
                        track = null;
                    }
                } catch (Exception ignored) {}
            }
        }

        if (track == null) {
            // Couldn't create any audio track for playback
            return -2;
        }

        if (adaptiveAudioBuffer) {
            startAdaptiveWriter(sampleRate, audioConfiguration.channelCount);
        }

        return 0;
    }

    private void startAdaptiveWriter(int sampleRate, int channelCount) {
        this.channelCount = channelCount;

        synchronized (adaptiveLock) {
            // Each stream starts paused and primes the initial target first
            adaptiveBuffer = new AdaptiveAudioBufferPolicy(true, sampleRate);
            adaptiveQueue.clear();
            adaptiveQueuedFrames = 0;
            adaptivePaused = adaptiveBuffer.isPaused();
            adaptiveRunning = true;
        }

        final AudioTrack writerTrack = track;
        adaptiveWriter = new Thread(() -> {
            Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO);
            for (;;) {
                short[] packet;
                synchronized (adaptiveLock) {
                    while (adaptiveRunning && (adaptivePaused || adaptiveQueue.isEmpty())) {
                        try {
                            adaptiveLock.wait();
                        } catch (InterruptedException e) {
                            return;
                        }
                    }
                    if (!adaptiveRunning) {
                        return;
                    }
                    packet = adaptiveQueue.poll();
                }

                // Blocks while the track's (small) buffer is full, i.e. at the playback rate
                writerTrack.write(packet, 0, packet.length);

                synchronized (adaptiveLock) {
                    adaptiveQueuedFrames -= packet.length / channelCount;
                    adaptiveFreeBuffers.push(packet);
                }
            }
        }, "AdaptiveAudioWriter");
        adaptiveWriter.start();
        LimeLog.info("Adaptive audio buffer enabled (AudioTrack)");
    }

    private void stopAdaptiveWriter() {
        if (adaptiveWriter == null) {
            return;
        }
        synchronized (adaptiveLock) {
            adaptiveRunning = false;
            adaptiveLock.notifyAll();
        }
        // The track is still playing, so a blocked write returns within a buffer's worth of time
        try {
            adaptiveWriter.join(1000);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        if (adaptiveWriter.isAlive()) {
            adaptiveWriter.interrupt();
            LimeLog.warning("Adaptive audio buffer: writer thread did not stop");
        }
        adaptiveWriter = null;
    }

    @Override
    public int setupPassthrough(MoonBridge.AudioConfiguration audioConfiguration, int audioCodec) {
        int encoding = getPassthroughEncoding(audioCodec);
        int channelMask = getPassthroughChannelMask(audioConfiguration.channelCount);
        if (encoding == AudioFormat.ENCODING_INVALID || channelMask == 0 ||
                Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            LimeLog.severe("Unsupported passthrough configuration: codec " + audioCodec +
                    ", " + audioConfiguration.channelCount + " channels");
            return -1;
        }

        int bufferSize = getPassthroughBufferSize(encoding, channelMask);

        try {
            track = createPassthroughTrack(encoding, channelMask);
            if (track.getState() != AudioTrack.STATE_INITIALIZED) {
                throw new IllegalStateException("AudioTrack not initialized");
            }
            track.play();
        } catch (Exception e) {
            e.printStackTrace();
            if (track != null) {
                try {
                    track.release();
                } catch (Exception ignored) {}
                track = null;
            }
            // The host is already encoding Dolby audio for this session, so we
            // can't fall back to Opus here.
            LimeLog.severe("Failed to create passthrough AudioTrack");
            return -2;
        }

        encodedOutputFailed = false;
        encodedStopping = false;
        passthrough = true;
        LimeLog.info("Audio passthrough: " + (audioCodec == MoonBridge.AUDIO_CODEC_EAC3 ? "E-AC-3" : "AC-3") +
                ", " + audioConfiguration.channelCount + " channels, buffer " + bufferSize);
        return 0;
    }

    @Override
    public void playEncodedAudio(byte[] frame, int length) {
        // Frames are 32 ms each. Bound queued latency to ~3 frames beyond the AudioTrack buffer.
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            // Unreachable: passthrough setup refuses pre-Q devices.
            return;
        }
        if (MoonBridge.getPendingAudioDuration() < 96) {
            if (encodedStopping || encodedOutputFailed) return;
            ByteBuffer data = ByteBuffer.wrap(frame, 0, length);
            try {
                // One deadline for the entire frame, including partial writes. The native
                // audio decoder owns the byte array until this callback returns.
                Ac3WriteLoop.writeFully(data,
                        b -> track.write(b, b.remaining(), AudioTrack.WRITE_NON_BLOCKING),
                        encodedClock, 150);
            } catch (Ac3WriteLoop.CancelledException ignored) {
                // stop() runs before common-c joins the decoder and releases the track.
            } catch (IllegalStateException failure) {
                LimeLog.warning("Dolby output failed: " + failure.getMessage());
                if (!encodedStopping && data.position() > 0 && data.hasRemaining()) {
                    // Never append a new frame to an incomplete encoded access unit.
                    try {
                        track.pause();
                        track.flush();
                        track.play();
                    } catch (IllegalStateException resetFailure) {
                        encodedOutputFailed = true;
                        LimeLog.severe("Dolby output reset failed: " + resetFailure.getMessage());
                    }
                }
            }
        }
        else {
            LimeLog.info("Too much pending audio data: " + MoonBridge.getPendingAudioDuration() +" ms");
        }
    }

    @Override
    public void playDecodedAudio(short[] audioData) {
        if (adaptiveWriter != null) {
            playDecodedAudioAdaptive(audioData);
            return;
        }

        // Only queue up to 40 ms of pending audio data in addition to what AudioTrack is buffering for us.
        if (MoonBridge.getPendingAudioDuration() < 40) {
            // This will block until the write is completed. That can cause a backlog
            // of pending audio data, so we do the above check to be able to bound
            // latency at 40 ms in that situation.
            track.write(audioData, 0, audioData.length);
        }
        else {
            LimeLog.info("Too much pending audio data: " + MoonBridge.getPendingAudioDuration() +" ms");
        }
    }

    // "Adaptive audio buffer": no pending-audio rule (this never blocks the decoder thread, so
    // moonlight-common-c's queue doesn't build up); the policy bounds our queue at 220 ms instead.
    private void playDecodedAudioAdaptive(short[] audioData) {
        int frames = audioData.length / channelCount;
        boolean refill;

        synchronized (adaptiveLock) {
            long now = SystemClock.uptimeMillis();
            int decision = adaptiveBuffer.onPacket(frames, adaptiveQueuedFrames, now);

            refill = (decision & AdaptiveAudioBufferPolicy.PAUSE) != 0;
            if (refill) {
                adaptivePaused = true;
            }
            if ((decision & AdaptiveAudioBufferPolicy.QUEUE) != 0) {
                short[] packet = adaptiveBuffer.preparePcm(audioData, channelCount, adaptiveQueuedFrames, now);
                if (packet == audioData) {
                    // Only the unmodified buffer is reused by the decoder.
                    packet = adaptiveFreeBuffers.poll();
                    if (packet == null || packet.length != audioData.length) {
                        packet = new short[audioData.length];
                    }
                    System.arraycopy(audioData, 0, packet, 0, audioData.length);
                }
                adaptiveQueue.add(packet);
                adaptiveQueuedFrames += packet.length / channelCount;
            }
            if ((decision & AdaptiveAudioBufferPolicy.RESUME) != 0) {
                adaptivePaused = false;
            }
            adaptiveLock.notifyAll();
        }

        if (refill) {
            logAdaptiveRefill("AudioTrack", adaptiveBuffer);
        }
    }

    @Override
    public void start() {
        if (enableAudioFx && !passthrough) {
            // Open an audio effect control session to allow equalizers to apply audio effects
            Intent i = new Intent(AudioEffect.ACTION_OPEN_AUDIO_EFFECT_CONTROL_SESSION);
            i.putExtra(AudioEffect.EXTRA_AUDIO_SESSION, track.getAudioSessionId());
            i.putExtra(AudioEffect.EXTRA_PACKAGE_NAME, context.getPackageName());
            i.putExtra(AudioEffect.EXTRA_CONTENT_TYPE, AudioEffect.CONTENT_TYPE_GAME);
            context.sendBroadcast(i);
        }
    }

    @Override
    public void stop() {
        encodedStopping = true;
        if (enableAudioFx && !passthrough) {
            // Close our audio effect control session when we're stopping
            Intent i = new Intent(AudioEffect.ACTION_CLOSE_AUDIO_EFFECT_CONTROL_SESSION);
            i.putExtra(AudioEffect.EXTRA_AUDIO_SESSION, track.getAudioSessionId());
            i.putExtra(AudioEffect.EXTRA_PACKAGE_NAME, context.getPackageName());
            context.sendBroadcast(i);
        }
    }

    @Override
    public void cleanup() {
        stopAdaptiveWriter();

        // Immediately drop all pending data
        track.pause();
        track.flush();

        track.release();
    }
}
