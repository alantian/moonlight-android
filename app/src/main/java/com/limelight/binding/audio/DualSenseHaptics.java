package com.limelight.binding.audio;

import android.content.Context;
import android.hardware.usb.UsbDevice;
import android.hardware.usb.UsbManager;
import android.media.AudioAttributes;
import android.media.AudioDeviceInfo;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioTrack;
import android.os.Build;

import com.limelight.LimeLog;

import java.util.Locale;

/**
 * Voice-coil haptics of a wired DualSense (Vibepollo/Vibeshine 0x5601 controller haptic PCM).
 * <p>
 * A DualSense on USB exposes a USB audio interface with four output channels at 48 kHz:
 * channels 1-2 are the speaker / headset jack, 3-4 the left and right actuators. The host sends
 * the actuator PCM a game wrote to its virtual DualSense as 48 kHz S16LE stereo; it is written
 * as-is to channels 3-4, channels 1-2 stay silent.
 * <p>
 * Only for a USB DualSense (054c:0ce6, 054c:0df2 Edge) whose audio output reports four channels;
 * Bluetooth DualSenses have no USB audio interface. {@link #open} returns null on any failure so
 * the caller keeps plain rumble. Every write is non-blocking: a full buffer drops the packet
 * rather than stall the control receive thread.
 */
public final class DualSenseHaptics {
    private static final int SONY_VID = 0x054c;
    private static final int DUALSENSE_PID = 0x0ce6;
    private static final int DUALSENSE_EDGE_PID = 0x0df2;

    private static final int RATE = 48000;
    private static final int CHANNELS = 4;
    // Two 40 ms periods of 4-channel 16-bit frames
    private static final int BUFFER_BYTES = RATE / 1000 * 40 * CHANNELS * 2 * 2;
    // Re-check the route about every 0.5 s of 5 ms packets
    private static final int ROUTE_CHECK_PACKETS = 100;

    private final AudioTrack track;
    private final int deviceId;
    private short[] buffer = new short[0];
    private int packets;
    private boolean closed;

    private DualSenseHaptics(AudioTrack track, int deviceId) {
        this.track = track;
        this.deviceId = deviceId;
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

    /** Opens the actuator track on the DualSense's audio output; null (logged) on any failure. */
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
            LimeLog.info("DualSense haptics playing on " + device.getProductName() +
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

    /**
     * False once the track is known to play somewhere other than the DualSense (unplugged,
     * policy reroute): actuator PCM must never reach the phone's speaker. An unknown route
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
     * Plays {@code frames} 48 kHz S16LE stereo actuator frames from {@code pcm} on channels 3-4.
     * Never blocks. Returns false once the track was closed (rerouted or failed); the caller
     * should then drop it.
     */
    public boolean play(byte[] pcm, int frames) {
        if (closed || Build.VERSION.SDK_INT < Build.VERSION_CODES.M) {
            return false;
        }
        if (frames <= 0 || pcm == null || pcm.length < frames * 4) {
            return true;
        }

        if (++packets % ROUTE_CHECK_PACKETS == 0 && !routedToController()) {
            LimeLog.warning("DualSense haptics: output rerouted away from the controller; stopping");
            close();
            return false;
        }

        int samples = frames * CHANNELS;
        if (buffer.length < samples) {
            // Channels 1-2 are never written and stay zero
            buffer = new short[samples];
        }
        short[] out = buffer;
        for (int f = 0, i = 0, o = 0; f < frames; f++, i += 4, o += CHANNELS) {
            out[o + 2] = (short) ((pcm[i] & 0xFF) | (pcm[i + 1] << 8));
            out[o + 3] = (short) ((pcm[i + 2] & 0xFF) | (pcm[i + 3] << 8));
        }

        try {
            int written = track.write(out, 0, samples, AudioTrack.WRITE_NON_BLOCKING);
            if (written < 0) {
                LimeLog.warning("DualSense haptics: write failed (" + written + "); stopping");
                close();
                return false;
            }
        } catch (RuntimeException e) {
            LimeLog.warning("DualSense haptics: write failed: " + e);
            close();
            return false;
        }
        return true;
    }

    public void close() {
        if (closed) {
            return;
        }
        closed = true;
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
}
