package com.limelight.binding.audio;

import android.annotation.TargetApi;
import android.content.Context;
import android.media.AudioAttributes;
import android.media.AudioDeviceInfo;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.Spatializer;
import android.os.Build;

import com.limelight.LimeLog;
import com.limelight.nvstream.jni.MoonBridge;

/**
 * The "Auto" surround sound choice (list_audio_config = "auto"): at stream start ask the host for as many
 * channels as the device can play. 7.1 when the output game sound goes to has at least eight channels (HDMI,
 * USB, a receiver) or Android 13's spatializer can render 7.1 (spatial audio on headphones or built-in
 * speakers), 5.1 for six, stereo otherwise. The rule itself is {@link SurroundAutoPolicy}.
 */
public final class SurroundAuto {
    private SurroundAuto() {}

    /** Same attributes as the PCM renderers (AudioTrack and AAudio both use USAGE_GAME). */
    private static final AudioAttributes GAME_ATTRIBUTES = new AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_GAME)
            .build();

    // AudioFormat.CHANNEL_OUT_7POINT1_SURROUND, as hardcoded in AndroidAudioRenderer
    private static final int MASK_71 = 0x000018fc;

    /** What Auto gives on the device's current output; used at stream start and by the settings preview. */
    public static SurroundAutoPolicy.Result current(Context context) {
        AudioManager am = (AudioManager) context.getSystemService(Context.AUDIO_SERVICE);
        int route = routeChannels(am);
        boolean sp71 = spatializes(am, MASK_71);
        boolean sp51 = spatializes(am, AudioFormat.CHANNEL_OUT_5POINT1);
        SurroundAutoPolicy.Result result = SurroundAutoPolicy.decide(route, sp71, sp51);
        LimeLog.info("Auto surround: output channels " + route + ", spatializes 7.1 " + sp71 +
                " / 5.1 " + sp51 + " -> " + result);
        return result;
    }

    /**
     * The audio configuration to request at stream start. With Dolby passthrough on, 7.1 becomes 5.1 when the
     * output can take AC-3/E-AC-3 at 5.1 (the host only encodes Dolby for stereo and 5.1).
     */
    public static MoonBridge.AudioConfiguration configuration(Context context, boolean dolbyPassthrough) {
        SurroundAutoPolicy.Result result = current(context);
        if (dolbyPassthrough && result.channels == 8) {
            boolean dolbyAt51 = AndroidAudioRenderer.getSupportedPassthroughCodecs(
                    MoonBridge.AUDIO_CONFIGURATION_51_SURROUND) != 0;
            result = SurroundAutoPolicy.preferDolby(result, dolbyAt51);
            if (dolbyAt51) {
                LimeLog.info("Auto surround: Dolby passthrough available at 5.1; asking for 5.1");
            }
        }
        switch (result.channels) {
            case 8:
                return MoonBridge.AUDIO_CONFIGURATION_71_SURROUND;
            case 6:
                return MoonBridge.AUDIO_CONFIGURATION_51_SURROUND;
            default:
                return MoonBridge.AUDIO_CONFIGURATION_STEREO;
        }
    }

    /** Whether the system spatializes this channel mask for game audio now (false before Android 13). */
    static boolean spatializes(AudioManager am, int channelMask) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
            return false;
        }
        return spatializesT(am, channelMask);
    }

    @TargetApi(Build.VERSION_CODES.TIRAMISU)
    private static boolean spatializesT(AudioManager am, int channelMask) {
        try {
            Spatializer s = am.getSpatializer();
            if (s.getImmersiveAudioLevel() == Spatializer.SPATIALIZER_IMMERSIVE_LEVEL_NONE ||
                    !s.isAvailable() || !s.isEnabled()) {
                return false;
            }
            AudioFormat format = new AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(48000)
                    .setChannelMask(channelMask)
                    .build();
            return s.canBeSpatialized(GAME_ATTRIBUTES, format);
        } catch (RuntimeException e) {
            LimeLog.warning("Auto surround: spatializer query failed: " + e);
            return false;
        }
    }

    /** The most channels the output game sound goes to accepts; 0 when it does not say. */
    private static int routeChannels(AudioManager am) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) {
            return 0;
        }
        try {
            AudioDeviceInfo[] outputs = am.getDevices(AudioManager.GET_DEVICES_OUTPUTS);
            int max = 0;
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                // The routed devices may come without their channel counts: look each up in the output list
                for (AudioDeviceInfo routed : am.getAudioDevicesForAttributes(GAME_ATTRIBUTES)) {
                    for (AudioDeviceInfo d : outputs) {
                        if (d.getType() == routed.getType() && d.getAddress().equals(routed.getAddress())) {
                            max = Math.max(max, maxChannels(d));
                        }
                    }
                }
            }
            else {
                // No routing query: a connected multichannel output (HDMI, USB, digital line) is where
                // Android sends the sound
                for (AudioDeviceInfo d : outputs) {
                    if (isMultichannelType(d.getType())) {
                        max = Math.max(max, maxChannels(d));
                    }
                }
            }
            return max;
        } catch (RuntimeException e) {
            LimeLog.warning("Auto surround: output query failed: " + e);
            return 0;
        }
    }

    @TargetApi(Build.VERSION_CODES.M)
    private static int maxChannels(AudioDeviceInfo d) {
        // An empty array means "any count": treated as unknown
        int max = 0;
        for (int c : d.getChannelCounts()) {
            max = Math.max(max, c);
        }
        return max;
    }

    private static boolean isMultichannelType(int type) {
        switch (type) {
            case AudioDeviceInfo.TYPE_HDMI:
            case AudioDeviceInfo.TYPE_HDMI_ARC:
            case AudioDeviceInfo.TYPE_USB_DEVICE:
            case AudioDeviceInfo.TYPE_USB_HEADSET:
            case AudioDeviceInfo.TYPE_LINE_DIGITAL:
                return true;
            default:
                return false;
        }
    }
}
