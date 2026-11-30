package com.limelight.binding.audio;

import android.annotation.TargetApi;
import android.content.Context;
import android.hardware.usb.UsbDevice;
import android.hardware.usb.UsbManager;
import android.media.AudioAttributes;
import android.media.AudioDeviceInfo;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioRouting;
import android.media.AudioTrack;
import android.os.Build;

import com.limelight.LimeLog;

import java.util.Locale;

/**
 * Voice-coil haptics and speaker audio of a wired DualSense (Vibepollo/Vibeshine 0x5601
 * controller haptic PCM and 0x5602 controller speaker PCM).
 * <p>
 * A DualSense on USB exposes a USB audio interface with four output channels at 48 kHz:
 * channels 1-2 are the speaker / headset jack, 3-4 the left and right actuators. The host sends
 * the actuator PCM and the speaker PCM a game wrote to its virtual DualSense as two independent
 * 48 kHz S16LE stereo streams. Each goes into its own small FIFO (10 ms prebuffer, 40 ms bound);
 * a writer thread mixes them into one 4-channel track like Moonlight Qt's UsbPlayback (speaker
 * to channels 1-2, actuators to 3-4, silence where a stream has nothing) and keeps at most
 * 30 ms queued in the track.
 * <p>
 * With the Haptic rumble feel the same output also plays ordinary rumble as voice-coil waveforms
 * ({@link #setRumble}, {@link VoiceCoilRumbleSynth}) on channels 3-4 whenever no host actuator
 * PCM is playing; the caller stops it ({@link #stopRumble}) before native PCM takes the coils.
 * <p>
 * Only for a USB DualSense (054c:0ce6, 054c:0df2 Edge) whose audio output reports four channels;
 * Bluetooth DualSenses have no USB audio interface. {@link #open} returns null on any failure so
 * the caller keeps plain rumble. The play methods never block the control receive thread.
 */
public final class DualSenseHaptics {
    private static final int SONY_VID = 0x054c;
    private static final int DUALSENSE_PID = 0x0ce6;
    private static final int DUALSENSE_EDGE_PID = 0x0df2;

    private static final int RATE = 48000;
    private static final int CHANNELS = 4;
    // Two 40 ms periods of 4-channel 16-bit frames
    private static final int BUFFER_BYTES = RATE / 1000 * 40 * CHANNELS * 2 * 2;
    // Host packets carry at most 240 frames (ML_HAPTICS_MAX_FRAMES / ML_SPEAKER_PCM_MAX_FRAMES)
    private static final int MAX_PACKET_FRAMES = 240;
    // Per-stream jitter prebuffer (10 ms or 10 ms of waiting) and FIFO bound (40 ms), as in Qt
    private static final int PREBUFFER_FRAMES = RATE / 1000 * 10;
    private static final long PREBUFFER_TIMEOUT_NS = 10_000_000L;
    private static final int MAX_FIFO_FRAMES = RATE / 1000 * 40;
    // A stream with no packet for this long prebuffers again on its next audio
    private static final long IDLE_TIMEOUT_NS = 60_000_000L;
    // At most this much mixed audio waits in the track
    private static final int TARGET_QUEUED_FRAMES = RATE / 1000 * 30;
    private static final int SLICE_FRAMES = MAX_PACKET_FRAMES;
    // Re-check the route about every 0.5 s of 5 ms slices
    private static final int ROUTE_CHECK_SLICES = 100;

    public static final int SPEAKER_FLAG_DISCONTINUITY = 0x0001; // ML_SPEAKER_PCM_FLAG_DISCONTINUITY

    private final AudioTrack track;
    private final int deviceId;
    private final Thread writer;
    // AudioRouting.OnRoutingChangedListener on API 24+ (Object so older APIs never load it)
    private Object routingListener;

    // Guarded by lock
    private final Object lock = new Object();
    private final StereoFifo actuators = new StereoFifo();
    private final StereoFifo speaker = new StereoFifo();
    private final VoiceCoilRumbleSynth rumble = new VoiceCoilRumbleSynth();
    // Synthesized rumble reached the track since the last flush
    private boolean rumbleWritten;
    // The writer should drop what the track still holds (stale synthesized rumble)
    private boolean flushRequested;
    private volatile boolean closed;
    private long speakerOwner;
    private int speakerGeneration;
    private int speakerLatestSequence;
    private long speakerNextPosition;
    private boolean haveSpeakerSequence;
    private boolean haveSpeakerPosition;

    private DualSenseHaptics(AudioTrack track, int deviceId) {
        this.track = track;
        this.deviceId = deviceId;
        this.writer = new Thread(this::runWriter, "DualSense audio");
        this.writer.setPriority(Thread.MAX_PRIORITY);
    }

    public static boolean isDualSense(int vendorId, int productId) {
        return vendorId == SONY_VID && (productId == DUALSENSE_PID || productId == DUALSENSE_EDGE_PID);
    }

    /** Number of DualSenses attached over USB (listing devices needs no USB permission). */
    public static int countUsbDualSenses(Context context) {
        try {
            UsbManager usbManager = (UsbManager) context.getSystemService(Context.USB_SERVICE);
            if (usbManager == null) {
                return 0;
            }
            int count = 0;
            for (UsbDevice device : usbManager.getDeviceList().values()) {
                if (isDualSense(device.getVendorId(), device.getProductId())) {
                    count++;
                }
            }
            return count;
        } catch (RuntimeException e) {
            return 0;
        }
    }

    /** The DualSense's USB audio output if it reports four output channels, otherwise null. */
    private static AudioDeviceInfo findOutput(Context context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) {
            return null;
        }
        try {
            AudioManager audioManager = (AudioManager) context.getSystemService(Context.AUDIO_SERVICE);
            if (audioManager == null) {
                return null;
            }
            for (AudioDeviceInfo device : audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS)) {
                if (device.getType() != AudioDeviceInfo.TYPE_USB_DEVICE &&
                        device.getType() != AudioDeviceInfo.TYPE_USB_HEADSET) {
                    continue;
                }
                CharSequence name = device.getProductName();
                if (name == null || !name.toString().toLowerCase(Locale.ROOT).contains("dualsense")) {
                    continue;
                }
                for (int count : device.getChannelCounts()) {
                    if (count >= CHANNELS) {
                        return device;
                    }
                }
                LimeLog.info("DualSense audio output has no 4-channel configuration");
            }
        } catch (RuntimeException e) {
            LimeLog.warning("DualSense audio lookup failed: " + e);
        }
        return null;
    }

    /**
     * True when exactly one USB DualSense is attached and its 4-channel audio output exists.
     * With two USB DualSenses the audio output can't be matched to an input device.
     */
    public static boolean isAvailable(Context context) {
        return Build.VERSION.SDK_INT >= Build.VERSION_CODES.M &&
                countUsbDualSenses(context) == 1 &&
                findOutput(context) != null;
    }

    /**
     * Opens the 4-channel track on the DualSense's audio output and starts its writer thread;
     * null (logged) on any failure.
     */
    public static DualSenseHaptics open(Context context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) {
            return null;
        }
        AudioDeviceInfo device = findOutput(context);
        if (device == null) {
            LimeLog.info("DualSense haptics: no 4-channel DualSense audio output");
            return null;
        }

        AudioTrack track = null;
        try {
            AudioTrack.Builder builder = new AudioTrack.Builder()
                    .setAudioAttributes(new AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_GAME)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                            .build())
                    .setAudioFormat(new AudioFormat.Builder()
                            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                            .setSampleRate(RATE)
                            .setChannelIndexMask((1 << CHANNELS) - 1)
                            .build())
                    .setTransferMode(AudioTrack.MODE_STREAM)
                    .setBufferSizeInBytes(BUFFER_BYTES);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                builder.setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY);
            }
            track = builder.build();
            if (track.getState() != AudioTrack.STATE_INITIALIZED) {
                throw new IllegalStateException("AudioTrack not initialized");
            }
            if (!track.setPreferredDevice(device)) {
                throw new IllegalStateException("setPreferredDevice rejected");
            }
            track.play();

            DualSenseHaptics haptics = new DualSenseHaptics(track, device.getId());
            if (!haptics.routedToController()) {
                throw new IllegalStateException("routed away from the DualSense");
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                // Stop as soon as the route leaves the controller, not only on the periodic check
                AudioRouting.OnRoutingChangedListener listener = router -> {
                    if (!haptics.routedToController()) {
                        LimeLog.warning("DualSense haptics: output rerouted away from the controller; stopping");
                        haptics.close();
                    }
                };
                haptics.routingListener = listener;
                track.addOnRoutingChangedListener(listener, null);
            }
            haptics.writer.start();
            LimeLog.info("DualSense haptics/speaker output open on " + device.getProductName() +
                    " (device " + device.getId() + ")");
            return haptics;
        } catch (RuntimeException e) {
            LimeLog.warning("DualSense haptics unavailable: " + e);
            if (track != null) {
                try {
                    track.release();
                } catch (RuntimeException ignored) {
                }
            }
            return null;
        }
    }

    /** True when {@code frames} S16LE stereo frames of {@code pcm} are all zero. */
    public static boolean isSilent(byte[] pcm, int frames) {
        int bytes = Math.min(pcm.length, frames * 4);
        for (int i = 0; i < bytes; i++) {
            if (pcm[i] != 0) {
                return false;
            }
        }
        return true;
    }

    /**
     * False once the track is known to play somewhere other than the DualSense (unplugged,
     * policy reroute): controller PCM must never reach the phone's speaker. An unknown route
     * (null, before the first period) counts as fine.
     */
    private boolean routedToController() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N) {
            return true;
        }
        AudioDeviceInfo routed = track.getRoutedDevice();
        return routed == null || routed.getId() == deviceId;
    }

    /**
     * Queues {@code frames} 48 kHz S16LE stereo actuator frames (0x5601) for channels 3-4.
     * Never blocks. Returns false once the output was closed (rerouted or failed); the caller
     * should then drop it.
     */
    public boolean play(byte[] pcm, int frames) {
        if (frames <= 0 || frames > MAX_PACKET_FRAMES || pcm == null || pcm.length < frames * 4) {
            return !closed;
        }
        synchronized (lock) {
            if (closed) {
                return false;
            }
            if (actuators.offer(pcm, frames)) {
                lock.notify();
            }
        }
        return true;
    }

    /**
     * Queues {@code frames} 48 kHz S16LE stereo speaker frames (0x5602) for channels 1-2, with
     * the session semantics of Moonlight Qt (Nonary) DualSenseHaptics::receiveSpeaker: only
     * the current nonzero owner, a nonzero generation that never goes backwards (a newer one
     * restarts the stream), increasing sequence numbers, and sample positions that never go
     * back except across a host discontinuity; a gap or discontinuity drops the queued
     * pre-gap samples. Never blocks. Returns false once the output was closed.
     */
    public boolean playSpeaker(long owner, int generation, int sequence, long samplePosition,
                               int flags, byte[] pcm, int frames) {
        if (owner == 0 || generation == 0 || (flags & ~SPEAKER_FLAG_DISCONTINUITY) != 0 ||
                frames <= 0 || frames > MAX_PACKET_FRAMES || pcm == null || pcm.length < frames * 4) {
            return !closed;
        }
        synchronized (lock) {
            if (closed) {
                return false;
            }
            if (owner != speakerOwner) {
                // A new arrival (attach or reconnect) owns the speaker now
                speakerOwner = owner;
                speakerGeneration = 0;
                speaker.clear();
            }
            boolean generationChanged = speakerGeneration != generation;
            if (generationChanged) {
                if (speakerGeneration != 0 && generation - speakerGeneration <= 0) {
                    return true;
                }
                speakerGeneration = generation;
                haveSpeakerSequence = false;
                haveSpeakerPosition = false;
                speaker.clear();
            }
            if (haveSpeakerSequence && sequence - speakerLatestSequence <= 0) {
                return true;
            }
            boolean discontinuity = (flags & SPEAKER_FLAG_DISCONTINUITY) != 0;
            // Unsigned 64-bit compare, as the wire field
            if (haveSpeakerPosition && (samplePosition ^ Long.MIN_VALUE) < (speakerNextPosition ^ Long.MIN_VALUE) &&
                    !discontinuity) {
                return true;
            }
            speakerLatestSequence = sequence;
            haveSpeakerSequence = true;
            boolean gap = haveSpeakerPosition && samplePosition != speakerNextPosition;
            speakerNextPosition = samplePosition + frames;
            haveSpeakerPosition = true;

            if (generationChanged || discontinuity || gap) {
                // Keep the new packet, drop queued pre-gap samples and prebuffer again
                speaker.clear();
            }
            // Idle silence still advanced the ingress position above
            if (speaker.offer(pcm, frames)) {
                lock.notify();
            }
        }
        return true;
    }

    /**
     * Plays ordinary rumble on the voice coils: the motor strengths after the rumble feel and
     * intensity (unsigned 16 bit), low motor on the left actuator (80 Hz), high motor on the right
     * (160 Hz), until the next call. Never blocks. Returns false once the output was closed.
     */
    public boolean setRumble(short lowFreqMotor, short highFreqMotor) {
        synchronized (lock) {
            if (closed) {
                return false;
            }
            rumble.setLevels(lowFreqMotor, highFreqMotor);
            lock.notify();
        }
        return true;
    }

    /**
     * Stops synthesized rumble at once and drops what of it the track still holds, so native
     * actuator PCM (or nothing) follows without a tail of stale rumble.
     */
    public void stopRumble() {
        synchronized (lock) {
            if (closed) {
                return;
            }
            rumble.reset();
            if (rumbleWritten) {
                rumbleWritten = false;
                flushRequested = true;
                lock.notify();
            }
        }
    }

    /** Stops output; the writer thread drains nothing more and releases the track. */
    public void close() {
        synchronized (lock) {
            closed = true;
            lock.notify();
        }
    }

    /** Mixes both FIFOs into the 4-channel track, keeping at most TARGET_QUEUED_FRAMES queued. */
    // Only started by open(), which requires API 23 (USB audio device lookup)
    @TargetApi(Build.VERSION_CODES.M)
    private void runWriter() {
        short[] out = new short[SLICE_FRAMES * CHANNELS];
        int writtenFrames = 0;
        int slices = 0;
        // Set after an idle wait: the route may have changed meanwhile, so check it before the
        // first slice of the next burst instead of up to ROUTE_CHECK_SLICES slices later
        boolean recheckRoute = false;
        try {
            while (true) {
                int frames;
                boolean flush;
                synchronized (lock) {
                    while (!closed && !flushRequested && actuators.size == 0 && speaker.size == 0 &&
                            !rumble.isActive()) {
                        recheckRoute = true;
                        lock.wait();
                    }
                    if (closed) {
                        break;
                    }
                    flush = flushRequested;
                    flushRequested = false;
                    frames = 0;
                    if (!flush) {
                        long now = System.nanoTime();
                        actuators.updateStarted(now);
                        speaker.updateStarted(now);
                        int queued = writtenFrames - track.getPlaybackHeadPosition();
                        if (queued > BUFFER_BYTES / (CHANNELS * 2)) {
                            // More than the track can hold: the head was reset under us, rebase
                            writtenFrames = track.getPlaybackHeadPosition();
                            queued = 0;
                        }
                        boolean synth = !actuators.started && rumble.isActive();
                        int ready = Math.max(actuators.started ? actuators.size : 0,
                                speaker.started ? speaker.size : 0);
                        if (synth) {
                            // Synthesized rumble has no backlog: it is always ready for a slice.
                            // With speaker audio playing it follows the speaker's pace while the
                            // track still holds a cushion, so packet jitter doesn't cut silent
                            // gaps into the speaker audio; it fills in only when the track
                            // would otherwise run low.
                            if (!speaker.started || speaker.size >= SLICE_FRAMES ||
                                    queued < PREBUFFER_FRAMES) {
                                ready = SLICE_FRAMES;
                            }
                        }
                        int room = TARGET_QUEUED_FRAMES - Math.max(queued, 0);
                        if (ready == 0 || room <= 0) {
                            // Prebuffering, or the track holds enough: wait about a packet
                            lock.wait(2);
                            continue;
                        }
                        frames = Math.min(Math.min(ready, room), SLICE_FRAMES);
                        java.util.Arrays.fill(out, 0, frames * CHANNELS, (short) 0);
                        if (speaker.started) {
                            speaker.pop(out, 0, frames);
                        }
                        if (actuators.started) {
                            actuators.pop(out, 2, frames);
                        }
                        else if (synth) {
                            rumble.render(out, 2, CHANNELS, frames);
                            rumbleWritten = true;
                        }
                    }
                }

                if (flush) {
                    // Drops the queued synthesized rumble (and up to 30 ms of speaker audio
                    // with it); the head position restarts from zero
                    track.pause();
                    track.flush();
                    track.play();
                    writtenFrames = track.getPlaybackHeadPosition();
                    continue;
                }

                boolean checkRoute = recheckRoute || ++slices % ROUTE_CHECK_SLICES == 0;
                recheckRoute = false;
                if (checkRoute && !routedToController()) {
                    LimeLog.warning("DualSense haptics: output rerouted away from the controller; stopping");
                    break;
                }
                int written = track.write(out, 0, frames * CHANNELS, AudioTrack.WRITE_NON_BLOCKING);
                if (written < 0) {
                    LimeLog.warning("DualSense haptics: write failed (" + written + "); stopping");
                    break;
                }
                writtenFrames += written / CHANNELS;
            }
        } catch (InterruptedException ignored) {
        } catch (RuntimeException e) {
            LimeLog.warning("DualSense haptics: write failed: " + e);
        }

        synchronized (lock) {
            closed = true;
            actuators.clear();
            speaker.clear();
            rumble.reset();
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N && routingListener != null) {
            try {
                track.removeOnRoutingChangedListener((AudioRouting.OnRoutingChangedListener) routingListener);
            } catch (RuntimeException ignored) {
            }
        }
        try {
            track.pause();
            track.flush();
            track.stop();
        } catch (RuntimeException ignored) {
        }
        try {
            track.release();
        } catch (RuntimeException ignored) {
        }
    }

    /** Bounded stereo S16 FIFO with a small jitter prebuffer, guarded by {@link #lock}. */
    private static final class StereoFifo {
        private final short[] samples = new short[MAX_FIFO_FRAMES * 2];
        private int head; // frame index of the oldest frame
        int size;         // frames
        boolean active;   // audible PCM within IDLE_TIMEOUT_NS
        boolean started;  // prebuffer filled (or timed out): frames are rendered
        private long startByNs;
        private long lastAudibleNs;

        /**
         * Queues a packet. Idle silence (nothing audible for IDLE_TIMEOUT_NS) is dropped so an
         * endpoint the host keeps feeding zeros doesn't keep the writer busy. Returns whether
         * the packet was queued.
         */
        boolean offer(byte[] pcm, int frames) {
            long now = System.nanoTime();
            boolean silent = isSilent(pcm, frames);
            if (active && now - lastAudibleNs > IDLE_TIMEOUT_NS) {
                clear();
            }
            if (!active) {
                if (silent) {
                    return false;
                }
                active = true;
                started = false;
                startByNs = now + PREBUFFER_TIMEOUT_NS;
            }
            if (!silent) {
                lastAudibleNs = now;
            }
            if (size + frames > MAX_FIFO_FRAMES) {
                // Bound playout latency: keep only the newest prebuffer's worth
                int keep = Math.max(0, Math.min(size, PREBUFFER_FRAMES - frames));
                head = (head + size - keep) % MAX_FIFO_FRAMES;
                size = keep;
            }
            int tail = (head + size) % MAX_FIFO_FRAMES;
            for (int f = 0, i = 0; f < frames; f++, i += 4) {
                int o = tail * 2;
                samples[o] = (short) ((pcm[i] & 0xFF) | (pcm[i + 1] << 8));
                samples[o + 1] = (short) ((pcm[i + 2] & 0xFF) | (pcm[i + 3] << 8));
                tail = (tail + 1) % MAX_FIFO_FRAMES;
            }
            size += frames;
            return true;
        }

        void updateStarted(long now) {
            if (active && !started && (size >= PREBUFFER_FRAMES || now - startByNs >= 0)) {
                started = true;
            }
        }

        /** Moves up to {@code frames} frames to channels channelOffset and channelOffset + 1. */
        void pop(short[] out, int channelOffset, int frames) {
            int n = Math.min(frames, size);
            for (int f = 0; f < n; f++) {
                int s = head * 2;
                int o = f * CHANNELS + channelOffset;
                out[o] = samples[s];
                out[o + 1] = samples[s + 1];
                head = (head + 1) % MAX_FIFO_FRAMES;
            }
            size -= n;
        }

        void clear() {
            head = 0;
            size = 0;
            active = false;
            started = false;
        }
    }
}
