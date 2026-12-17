package com.limelight.preferences;

import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.os.Build;
import android.preference.PreferenceManager;
import android.provider.Settings;
import android.view.Display;

import com.limelight.LimeLog;
import com.limelight.binding.input.RumbleShaper;
import com.limelight.nvstream.StreamConfiguration;
import com.limelight.nvstream.jni.MoonBridge;
import com.limelight.nvstream.jni.PyroWaveLinkPolicy;

public class PreferenceConfiguration {
    public enum FormatOption {
        AUTO,
        FORCE_AV1,
        FORCE_HEVC,
        FORCE_H264,
        FORCE_PYROWAVE,
    };

    public enum VideoRendererOption {
        AUTO,
        DIRECT,
        VULKAN,
    }

    public enum SpatialDitheringOption {
        OFF,
        LOW,
        HIGH,
    }

    public enum AnalogStickForScrolling {
        NONE,
        RIGHT,
        LEFT
    }

    private static final String LEGACY_RES_FPS_PREF_STRING = "list_resolution_fps";
    private static final String LEGACY_ENABLE_51_SURROUND_PREF_STRING = "checkbox_51_surround";

    static final String RESOLUTION_PREF_STRING = "list_resolution";
    static final String FPS_PREF_STRING = "list_fps";
    static final String BITRATE_PREF_STRING = "seekbar_bitrate_kbps";
    // "Separate bitrate on metered networks" + "Metered network bitrate" (idea from
    // qiin2333/moonlight-vplus@1d271029): a second stock-codec bitrate used for a stream started
    // while the active network is metered (mobile data, a metered hotspot). Off by default.
    static final String METERED_BITRATE_ENABLED_PREF_STRING = "checkbox_metered_bitrate";
    static final String METERED_BITRATE_PREF_STRING = "seekbar_metered_bitrate_kbps";
    public static final int DEFAULT_METERED_BITRATE_KBPS = 5000;
    private static final String ENABLE_ULTRA_LOW_LATENCY_PREF_STRING = "checkbox_ultra_low_latency";
    private static final String BITRATE_PREF_OLD_STRING = "seekbar_bitrate";
    private static final String STRETCH_PREF_STRING = "checkbox_stretch_video";
    // "Use a virtual display on the host": Automatic / Always / Never, as Qt (virtualdisplay) and
    // iOS (virtualDisplayMode). Replaces the checkbox below (on = Always, off = Automatic).
    static final String VIRTUAL_DISPLAY_PREF_STRING = "list_virtual_display";
    static final String LEGACY_USE_VIRTUAL_DISPLAY_PREF_STRING = "checkbox_use_virtual_display";
    static final String VIRTUAL_DISPLAY_AUTOMATIC = "auto";
    static final String VIRTUAL_DISPLAY_ALWAYS = "always";
    static final String VIRTUAL_DISPLAY_NEVER = "never";
    // "Host display scale": 50-300% in 25% steps (list), as Qt and iOS. Replaces the 20-200% slider
    // (an int under the old key; the list stores a string, hence the new key).
    static final String HOST_DISPLAY_SCALE_PREF_STRING = "list_host_display_scale";
    static final String LEGACY_RESOLUTION_SCALE_FACTOR_PREF_STRING = "seekbar_resolution_scale_factor";
    static final int MIN_HOST_DISPLAY_SCALE = 50;
    static final int MAX_HOST_DISPLAY_SCALE = 300;
    static final int HOST_DISPLAY_SCALE_STEP = 25;
    private static final String CLIENT_NAME_PREF_STRING = "edit_client_name";
    private static final String CLIENT_VRR_PREF_STRING = "checkbox_client_vrr";
    private static final String SOPS_PREF_STRING = "checkbox_enable_sops";
    private static final String DISABLE_TOASTS_PREF_STRING = "checkbox_disable_warnings";
    private static final String HOST_AUDIO_PREF_STRING = "checkbox_host_audio";
    private static final String DEADZONE_PREF_STRING = "seekbar_deadzone";
    static final String STICK_OUTER_DEADZONE_PREF_STRING = "seekbar_stick_outer_deadzone";
    static final String TRIGGER_DEADZONE_PREF_STRING = "list_trigger_deadzone";
    public static final int MAX_STICK_OUTER_DEADZONE = 50, MAX_TRIGGER_DEADZONE = 30;
    // "Trigger dead zone" Automatic: the controller's own (flat or 13%, 30% on quirk pads)
    public static final int TRIGGER_DEADZONE_AUTO = -1;
    private static final String OSC_OPACITY_PREF_STRING = "seekbar_osc_opacity";
    private static final String LANGUAGE_PREF_STRING = "list_languages";
    private static final String SMALL_ICONS_PREF_STRING = "checkbox_small_icon_mode";
    private static final String MULTI_CONTROLLER_PREF_STRING = "checkbox_multi_controller";
    static final String AUDIO_CONFIG_PREF_STRING = "list_audio_config";
    private static final String USB_DRIVER_PREF_SRING = "checkbox_usb_driver";
    private static final String STEAM_CONTROLLER_BLE_PREF_STRING = "checkbox_steam_controller_ble";
    private static final String STEAM_CONTROLLER_MOTION_PREF_STRING = "checkbox_steam_controller_motion";
    private static final String STEAM_CONTROLLER_SPLIT_PADS_PREF_STRING = "checkbox_steam_controller_split_pads";
    private static final String STEAM_CONTROLLER_GRIPS_PREF_STRING = "steam_controller_grips";
    private static final String STEAM_CONTROLLER_RUMBLE_HOLD_PREF_STRING = "steam_controller_rumble_hold";
    private static final String STEAM_CONTROLLER_RUMBLE_METHOD_PREF_STRING = "steam_controller_rumble_method";
    private static final String STEAM_CONTROLLER_HAPTIC_BOOST_PREF_STRING = "steam_controller_haptic_boost";
    private static final String STEAM_CONTROLLER_HAPTIC_PULSE_SCALE_PREF_STRING = "steam_controller_haptic_pulse_scale";
    private static final String STEAM_CONTROLLER_HAPTIC_MASTER_GAIN_PREF_STRING = "steam_controller_haptic_master_gain";
    private static final String STEAM_CONTROLLER_HAPTIC_SELF_TEST_PREF_STRING = "checkbox_steam_controller_haptic_self_test";
    private static final String STEAM_CONTROLLER_STICK_RIM_PREF_STRING = "checkbox_steam_controller_stick_stretch";
    private static final String STEAM_CONTROLLER_PAD_SMOOTHING_PREF_STRING = "checkbox_steam_controller_pad_smoothing";
    static final String VIDEO_FORMAT_PREF_STRING = "video_format";
    private static final String ONSCREEN_CONTROLLER_PREF_STRING = "checkbox_show_onscreen_controls";
    private static final String ONLY_L3_R3_PREF_STRING = "checkbox_only_show_L3R3";
    private static final String SHOW_GUIDE_BUTTON_PREF_STRING = "checkbox_show_guide_button";
    private static final String LEGACY_DISABLE_FRAME_DROP_PREF_STRING = "checkbox_disable_frame_drop";
    private static final String ENABLE_HDR_PREF_STRING = "checkbox_enable_hdr";
    private static final String ENABLE_PIP_PREF_STRING = "checkbox_enable_pip";
    private static final String ENABLE_PERF_OVERLAY_STRING = "checkbox_enable_perf_overlay";
    // TV display keepalive (backlog and-tv-compositor-keepalive): off / auto / always
    static final String TV_KEEPALIVE_PREF_STRING = "list_tv_display_keepalive";
    public static final String TV_KEEPALIVE_OFF = "off";
    public static final String TV_KEEPALIVE_AUTO = "auto";
    public static final String TV_KEEPALIVE_ALWAYS = "always";
    private static final String BIND_ALL_USB_STRING = "checkbox_usb_bind_all";
    private static final String MOUSE_EMULATION_STRING = "checkbox_mouse_emulation";
    private static final String ANALOG_SCROLLING_PREF_STRING = "analog_scrolling";
    private static final String MOUSE_NAV_BUTTONS_STRING = "checkbox_mouse_nav_buttons";
    private static final String BACK_STREAM_MENU_STRING = "checkbox_back_stream_menu";
    // Same name and default (on) as our Qt (autoreconnect) and iOS (autoReconnect) clients
    private static final String AUTO_RECONNECT_STRING = "checkbox_auto_reconnect";
    // "Wait through network dropouts" in seconds (Qt networkdropgrace), see utils/NetworkGrace
    private static final String NETWORK_GRACE_PREF_STRING = "list_network_grace";
    static final String UNLOCK_FPS_STRING = "checkbox_unlock_fps";
    private static final String VIBRATE_OSC_PREF_STRING = "checkbox_vibrate_osc";
    private static final String VIBRATE_FALLBACK_PREF_STRING = "checkbox_vibrate_fallback";
    static final String DUALSENSE_HAPTICS_PREF_STRING = "checkbox_dualsense_haptics";
    // The default became off on 2026-11-30: a value stored before that (mostly the old default,
    // which the first start stores) is dropped once, as Qt (dualsensehapticsrevision)
    static final String DUALSENSE_HAPTICS_REVISION_PREF_STRING = "dualsense_haptics_revision";
    static final int CURRENT_DUALSENSE_HAPTICS_REVISION = 1;
    private static final String VIBRATE_FALLBACK_STRENGTH_PREF_STRING = "seekbar_vibrate_fallback_strength";
    // Same keys and values as DELOS-STREAM/DELOS-android (and DELOS for Apple)
    private static final String RUMBLE_FEEL_PREF_STRING = "list_rumble_feel";
    private static final String CONTROLLER_RUMBLE_INTENSITY_PREF_STRING = "controller_rumble_intensity";
    private static final String FLIP_FACE_BUTTONS_PREF_STRING = "checkbox_flip_face_buttons";
    private static final String TOUCHSCREEN_TRACKPAD_PREF_STRING = "checkbox_touchscreen_trackpad";
    private static final String LATENCY_TOAST_PREF_STRING = "checkbox_enable_post_stream_toast";
    private static final String FRAME_PACING_PREF_STRING = "frame_pacing";
    static final String FRACTIONAL_VSYNC_PREF_STRING = "checkbox_fractional_vsync";
    static final boolean DEFAULT_FRACTIONAL_VSYNC = false;
    private static final String ABSOLUTE_MOUSE_MODE_PREF_STRING = "checkbox_absolute_mouse_mode";
    private static final String ENABLE_AUDIO_FX_PREF_STRING = "checkbox_enable_audiofx";
    static final String DOLBY_PASSTHROUGH_PREF_STRING = "checkbox_dolby_passthrough";
    // "High-quality Dolby audio" (Vibeshine client-selected AudioQuality), default off
    private static final String DOLBY_HIGH_QUALITY_PREF_STRING = "checkbox_dolby_high_quality";
    static final String AUDIO_RENDERER_PREF_STRING = "list_audio_renderer";
    // "Adaptive audio buffer" (alantian/moonlight-ios PR #1 idea, same name on Qt), default off
    private static final String ADAPTIVE_AUDIO_BUFFER_PREF_STRING = "checkbox_adaptive_audio_buffer";
    private static final String REDUCE_REFRESH_RATE_PREF_STRING = "checkbox_reduce_refresh_rate";
    private static final String FULL_RANGE_PREF_STRING = "checkbox_full_range";
    private static final String GAMEPAD_TOUCHPAD_AS_MOUSE_PREF_STRING = "checkbox_gamepad_touchpad_as_mouse";
    private static final String GAMEPAD_MOTION_SENSORS_PREF_STRING = "checkbox_gamepad_motion_sensors";
    private static final String GAMEPAD_MOTION_FALLBACK_PREF_STRING = "checkbox_gamepad_motion_fallback";
    private static final String VIDEO_RENDERER_PREF_STRING = "video_renderer";
    private static final String SPATIAL_DITHERING_PREF_STRING = "spatial_dithering";
    private static final String JITTER_BUFFER_PREF_STRING = "jitter_buffer";
    private static final String PYROWAVE_LATE_FRAMES_PREF_STRING = "pyrowave_late_frames";
    private static final String PYROWAVE_GPU_BOOST_PREF_STRING = "checkbox_pyrowave_gpu_boost";
    // "YUV 4:4:4 (PyroWave)": default off, as Moonlight Qt's "Enable YUV 4:4:4" and iOS's
    // "YUV 4:4:4 (PyroWave)". Only PyroWave offers 4:4:4 on Android.
    private static final String PYROWAVE_YUV444_PREF_STRING = "checkbox_enable_yuv444";
    private static final boolean DEFAULT_PYROWAVE_YUV444 = false;
    // Same key, label and default (off) as Moonlight Qt and iOS (moonlight-pyrowave
    // core/pyrowaveholdlastframe.h, PyroWaveHoldLastFrame::SettingKey)
    static final String PYROWAVE_HOLD_LAST_FRAME_PREF_STRING = "pyroWaveHoldLastFrame";
    static final boolean DEFAULT_PYROWAVE_HOLD_LAST_FRAME = false;
    // One bitrate setting for every codec, as Moonlight Qt: while PyroWave is the chosen codec the
    // Video bitrate slider widens to 5-3000 Mbps and its value is the PyroWave bitrate. The old
    // separate PyroWave bitrate (a Kbps string under this key, as iOS; default 150 Mbps) is
    // migrated into it once, which the "merged" key records (as iOS's key of the same name): the
    // old key alone can't tell, since an install from before the setting existed never stored it.
    static final String LEGACY_PYROWAVE_BITRATE_PREF_STRING = "pyroWaveBitrate";
    static final int LEGACY_DEFAULT_PYROWAVE_BITRATE_KBPS = 150000;
    static final String PYROWAVE_BITRATE_MERGED_PREF_STRING = "pyroWaveBitrateMerged";
    public static final int PYROWAVE_MIN_BITRATE_KBPS = 5000;
    public static final int PYROWAVE_MAX_BITRATE_KBPS = 3000000;
    // The Video bitrate slider's notches (the same on Moonlight Qt and iOS): fine steps at low bitrates,
    // coarser above, so touch precision stays useful at the common 10-80 Mbps. Touch, D-pad, keys and
    // TalkBack move one notch. The setting stays plain kbps; a value between notches is kept.
    static final int[] STOCK_BITRATE_TABLE_KBPS = {
            500, 1000, 1500, 2000, 2500, 3000, 4000, 5000, 6000, 7000, 8000, 9000,
            10000, 12000, 15000, 18000, 20000, 25000, 30000, 40000, 50000, 60000,
            70000, 80000, 100000, 120000, 150000, 200000, 250000, 300000, 350000,
            400000, 450000, 500000, 600000, 700000, 800000, 900000, 1000000,
            1250000, 1500000, 1750000, 2000000,
    };
    // PyroWave: 5-3000 Mbps, the same notches where the ranges overlap
    static final int[] PYROWAVE_BITRATE_TABLE_KBPS = {
            5000, 6000, 7000, 8000, 9000, 10000, 12000, 15000, 18000, 20000, 25000,
            30000, 40000, 50000, 60000, 70000, 80000, 100000, 120000, 150000,
            200000, 250000, 300000, 350000, 400000, 450000, 500000, 600000, 700000,
            800000, 900000, 1000000, 1250000, 1500000, 1750000, 2000000, 2500000,
            3000000,
    };
    // Below this PyroWave looks poor at common resolutions: the settings and the stream start warn
    public static final int PYROWAVE_LOW_BITRATE_KBPS = 200000;
    // The other codecs (owner decision 10): no client-side cap below what hosts can encode. Sunshine and
    // Vibeshine convert their encoder bitrate to bps in an int, which overflows above ~2147 Mbps, so
    // they stop at 2000 Mbps (PyroWave's host path has no such conversion). The host may still apply
    // less. Their minimum stays 0.5 Mbps.
    public static final int STOCK_MAX_BITRATE_KBPS = 2000000;

    static final String DEFAULT_RESOLUTION = "1280x720";
    static final String DEFAULT_FPS = "60";
    private static final boolean DEFAULT_ENABLE_ULTRA_LOW_LATENCY = false;
    private static final boolean DEFAULT_PYROWAVE_GPU_BOOST = false;
    private static final boolean DEFAULT_STRETCH = false;
    private static final int DEFAULT_RESOLUTION_SCALE_FACTOR = 100;
    private static final boolean DEFAULT_SOPS = true;
    private static final boolean DEFAULT_DISABLE_TOASTS = false;
    private static final boolean DEFAULT_HOST_AUDIO = false;
    private static final int DEFAULT_DEADZONE = 7;
    private static final int DEFAULT_OPACITY = 90;
    public static final String DEFAULT_LANGUAGE = "default";
    private static final boolean DEFAULT_MULTI_CONTROLLER = true;
    private static final boolean DEFAULT_USB_DRIVER = true;
    private static final String DEFAULT_VIDEO_FORMAT = "auto";
    private static final String DEFAULT_VIDEO_RENDERER = "auto";
    private static final String DEFAULT_SPATIAL_DITHERING = "off";
    private static final String DEFAULT_JITTER_BUFFER = "balanced";
    private static final String DEFAULT_PYROWAVE_LATE_FRAMES = "balanced";

    private static final boolean ONSCREEN_CONTROLLER_DEFAULT = false;
    private static final boolean ONLY_L3_R3_DEFAULT = false;
    private static final boolean SHOW_GUIDE_BUTTON_DEFAULT = true;
    private static final boolean DEFAULT_ENABLE_HDR = false;
    private static final boolean DEFAULT_ENABLE_PIP = false;
    private static final boolean DEFAULT_ENABLE_PERF_OVERLAY = false;
    private static final boolean DEFAULT_BIND_ALL_USB = false;
    private static final boolean DEFAULT_MOUSE_EMULATION = true;
    private static final String DEFAULT_ANALOG_STICK_FOR_SCROLLING = "right";
    private static final boolean DEFAULT_MOUSE_NAV_BUTTONS = false;
    private static final boolean DEFAULT_BACK_STREAM_MENU = true;
    private static final boolean DEFAULT_AUTO_RECONNECT = true;
    private static final boolean DEFAULT_UNLOCK_FPS = false;
    private static final boolean DEFAULT_VIBRATE_OSC = true;
    private static final boolean DEFAULT_VIBRATE_FALLBACK = false;
    private static final int DEFAULT_VIBRATE_FALLBACK_STRENGTH = 100;
    private static final boolean DEFAULT_FLIP_FACE_BUTTONS = false;
    private static final boolean DEFAULT_TOUCHSCREEN_TRACKPAD = true;
    private static final String DEFAULT_AUDIO_CONFIG = "2"; // Stereo
    public static final String AUDIO_CONFIG_AUTO = "auto";
    private static final boolean DEFAULT_LATENCY_TOAST = false;
    private static final String DEFAULT_FRAME_PACING = "latency";
    private static final boolean DEFAULT_ABSOLUTE_MOUSE_MODE = false;
    private static final boolean DEFAULT_ENABLE_AUDIO_FX = false;
    private static final boolean DEFAULT_REDUCE_REFRESH_RATE = false;
    private static final boolean DEFAULT_FULL_RANGE = false;
    private static final boolean DEFAULT_GAMEPAD_TOUCHPAD_AS_MOUSE = false;
    private static final boolean DEFAULT_GAMEPAD_MOTION_SENSORS = true;
    private static final boolean DEFAULT_GAMEPAD_MOTION_FALLBACK = false;

    public static final int FRAME_PACING_MIN_LATENCY = 0;
    public static final int FRAME_PACING_BALANCED = 1;
    public static final int FRAME_PACING_CAP_FPS = 2;
    public static final int FRAME_PACING_MAX_SMOOTHNESS = 3;
    public static final int FRAME_PACING_HOST_TIMED = 4;

    // Delay added to ride out network jitter in the host frame timing pacing mode
    public static final int JITTER_BUFFER_LOW_LATENCY = 0;
    public static final int JITTER_BUFFER_BALANCED = 1;
    public static final int JITTER_BUFFER_SMOOTH = 2;

    // What to do with a PyroWave frame still arriving when it should be ready to show: show it
    // late, or cut it short then and show it with what arrived, missing some fine detail. The
    // presets trade blur for fewer late frames (see VulkanRenderer's constructor).
    public static final int PYROWAVE_LATE_FRAMES_OFF = 0;
    public static final int PYROWAVE_LATE_FRAMES_SHARP = 1;
    public static final int PYROWAVE_LATE_FRAMES_BALANCED = 2;
    public static final int PYROWAVE_LATE_FRAMES_SMOOTH = 3;

    public static final String RES_360P = "640x360";
    public static final String RES_480P = "854x480";
    public static final String RES_720P = "1280x720";
    public static final String RES_1080P = "1920x1080";
    public static final String RES_1440P = "2560x1440";
    public static final String RES_4K = "3840x2160";
    public static final String RES_NATIVE = "Native";

    public int width, height, fps;
    public int bitrate;
    public boolean meteredBitrateEnabled;
    public int meteredBitrate;
    public boolean enableUltraLowLatency;
    public FormatOption videoFormat;
    public VideoRendererOption videoRenderer;
    public SpatialDitheringOption spatialDithering;
    public int deadzonePercentage;
    // "Stick outer dead zone" 0-50 (0 = off); "Trigger dead zone" 0-30 or TRIGGER_DEADZONE_AUTO
    public int stickOuterDeadzonePercentage;
    public int triggerDeadzonePercentage = TRIGGER_DEADZONE_AUTO;
    public int oscOpacity;
    public boolean stretchVideo, useVirtualDisplay, enableSops, playHostAudio, disableWarnings;
    // StreamConfiguration.VIRTUAL_DISPLAY_DEFAULT (Automatic), _ON (Always) or _OFF (Never)
    public int virtualDisplayMode;
    public int resolutionScaleFactor;
    public String clientNameOverride;
    public boolean clientVrrRequested;
    public String language;
    public boolean smallIconMode, multiController, usbDriver, flipFaceButtons;
    public boolean steamControllerBle;      // 2026 Steam Controller over Bluetooth LE (in-app driver)
    public boolean steamControllerMotion;   // forward its gyro/accel to the host
    public boolean steamControllerSplitPads; // both pads as halves of one DualShock-style touchpad
    public String steamControllerGrips;      // paddles | ds4 | off
    public String steamControllerRumbleHold; // milliseconds, "0" = until the host says stop
    public String steamControllerRumbleMethod; // "rumble" (firmware rumble command) or "pulse" (pulse trains)
    public String steamControllerHapticBoost;      // dB added to Steam's pad click/tick gain, "0" = as sent
    public String steamControllerHapticPulseScale; // percent of Steam's pad slide pulse on-time, "100" = as sent
    public String steamControllerHapticMasterGain; // dB written as the firmware's haptic master gain, "off" = not written
    public boolean steamControllerHapticSelfTest;  // play clicks, ticks and pulses on each pad after connect (diagnostic)
    public boolean steamControllerStickRim;  // rescale the BLE sticks so a full push reaches the rim
    public boolean steamControllerPadSmoothing;  // re-time the BLE trackpad samples to the wired cadence
    public boolean onscreenController;
    public boolean onlyL3R3;
    public boolean showGuideButton;
    public boolean enableHdr;
    public boolean enablePip;
    public boolean enablePerfOverlay;
    // TV_KEEPALIVE_OFF, _AUTO or _ALWAYS
    public String tvDisplayKeepalive;
    public boolean enableLatencyToast;
    public boolean bindAllUsb;
    public boolean mouseEmulation;
    public AnalogStickForScrolling analogStickForScrolling;
    public boolean mouseNavButtons;
    public boolean backOpensStreamMenu;
    public boolean autoReconnect;
    /** Seconds a stream waits for a silent network; 0 is off (see NetworkGrace). */
    public int networkGraceSeconds;
    public boolean unlockFps;
    public boolean vibrateOsc;
    public boolean vibrateFallbackToDevice;
    public boolean dualSenseHaptics;
    public int vibrateFallbackToDeviceStrength;
    public String rumbleFeel; // RumbleShaper.FEEL_ORIGINAL (stock) or FEEL_HAPTIC
    public int controllerRumbleIntensity; // percent, 0-200; 100 = stock
    public boolean touchscreenTrackpad;
    public MoonBridge.AudioConfiguration audioConfiguration;
    // Surround sound "Auto": Game resolves audioConfiguration from the device's output at stream
    // start (SurroundAuto); until then audioConfiguration is stereo.
    public boolean audioConfigAuto;
    public int framePacing;
    // Fractional V-Sync: hold each frame for a whole number of refreshes on a display at 2-4x the
    // stream's rate (FractionalVsync). Off by default.
    public boolean fractionalVsync;
    public int jitterBuffer;
    public int pyrowaveLateFrames;
    public boolean pyrowaveHoldLastFrame;
    public boolean absoluteMouseMode;
    public boolean enableAudioFx;
    public boolean dolbyPassthrough;
    public boolean dolbyHighQuality;
    public AudioRendererOption audioRenderer;
    public boolean adaptiveAudioBuffer;

    // Which PCM (Opus) audio sink to use. AC-3/E-AC-3 passthrough always uses its own
    // AudioTrack regardless of this setting.
    public enum AudioRendererOption {
        AUTO,       // AAudio when the system equalizer option is off, else AudioTrack (Artemide default)
        AUDIOTRACK, // stock AudioTrack renderer
        AAUDIO,     // always try AAudio first (falls back to AudioTrack if it can't be opened)
    }
    public boolean reduceRefreshRate;
    public boolean fullRange;
    // PyroWave: keep the GPU's clock up between decodes, for faster and steadier ones
    public boolean pyrowaveGpuBoost;
    // PyroWave: offer 4:4:4 (falls back to 4:2:0 where the host or this device can't)
    public boolean enableYuv444;
    public boolean gamepadMotionSensors;
    public boolean gamepadTouchpadAsMouse;
    public boolean gamepadMotionSensorsFallbackToDevice;

    public static boolean isNativeResolution(int width, int height) {
        // It's not a native resolution if it matches an existing resolution option
        if (width == 640 && height == 360) {
            return false;
        }
        else if (width == 854 && height == 480) {
            return false;
        }
        else if (width == 1280 && height == 720) {
            return false;
        }
        else if (width == 1920 && height == 1080) {
            return false;
        }
        else if (width == 2560 && height == 1440) {
            return false;
        }
        else if (width == 3840 && height == 2160) {
            return false;
        }

        return true;
    }

    // If we have a screen that has semi-square dimensions, we may want to change our behavior
    // to allow any orientation and vertical+horizontal resolutions.
    public static boolean isSquarishScreen(int width, int height) {
        float longDim = Math.max(width, height);
        float shortDim = Math.min(width, height);

        // We just put the arbitrary cutoff for a square-ish screen at 1.3
        return longDim / shortDim < 1.3f;
    }

    public static boolean isSquarishScreen(Display display) {
        int width, height;

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            width = display.getMode().getPhysicalWidth();
            height = display.getMode().getPhysicalHeight();
        }
        else {
            width = display.getWidth();
            height = display.getHeight();
        }

        return isSquarishScreen(width, height);
    }

    private static String convertFromLegacyResolutionString(String resString) {
        if (resString.equalsIgnoreCase("360p")) {
            return RES_360P;
        }
        else if (resString.equalsIgnoreCase("480p")) {
            return RES_480P;
        }
        else if (resString.equalsIgnoreCase("720p")) {
            return RES_720P;
        }
        else if (resString.equalsIgnoreCase("1080p")) {
            return RES_1080P;
        }
        else if (resString.equalsIgnoreCase("1440p")) {
            return RES_1440P;
        }
        else if (resString.equalsIgnoreCase("4K")) {
            return RES_4K;
        }
        else {
            // Should be unreachable
            return RES_720P;
        }
    }

    private static int getWidthFromResolutionString(String resString) {
        return Integer.parseInt(resString.split("x")[0]);
    }

    private static int getHeightFromResolutionString(String resString) {
        return Integer.parseInt(resString.split("x")[1]);
    }

    private static String getResolutionString(int width, int height) {
        switch (height) {
            case 360:
                return RES_360P;
            case 480:
                return RES_480P;
            default:
            case 720:
                return RES_720P;
            case 1080:
                return RES_1080P;
            case 1440:
                return RES_1440P;
            case 2160:
                return RES_4K;
        }
    }

    public static int getDefaultBitrate(String resString, String fpsString) {
        return getDefaultBitrate(getWidthFromResolutionString(resString),
                getHeightFromResolutionString(resString), Integer.parseInt(fpsString));
    }

    public static int getDefaultBitrate(int width, int height, int fps) {
        // This logic is shamelessly stolen from Moonlight Qt:
        // https://github.com/moonlight-stream/moonlight-qt/blob/master/app/settings/streamingpreferences.cpp

        // Don't scale bitrate linearly beyond 60 FPS. It's definitely not a linear
        // bitrate increase for frame rate once we get to values that high.
        double frameRateFactor = (fps <= 60 ? fps : (Math.sqrt(fps / 60.f) * 60.f)) / 30.f;

        // TODO: Collect some empirical data to see if these defaults make sense.
        // We're just using the values that the Shield used, as we have for years.
        int[] pixelVals = {
            640 * 360,
            854 * 480,
            1280 * 720,
            1920 * 1080,
            2560 * 1440,
            3840 * 2160,
            -1,
        };
        int[] factorVals = {
            1,
            2,
            5,
            10,
            20,
            40,
            -1
        };

        // Calculate the resolution factor by linear interpolation of the resolution table
        float resolutionFactor;
        int pixels = width * height;
        for (int i = 0; ; i++) {
            if (pixels == pixelVals[i]) {
                // We can bail immediately for exact matches
                resolutionFactor = factorVals[i];
                break;
            }
            else if (pixels < pixelVals[i]) {
                if (i == 0) {
                    // Never go below the lowest resolution entry
                    resolutionFactor = factorVals[i];
                }
                else {
                    // Interpolate between the entry greater than the chosen resolution (i) and the entry less than the chosen resolution (i-1)
                    resolutionFactor = ((float)(pixels - pixelVals[i-1]) / (pixelVals[i] - pixelVals[i-1])) * (factorVals[i] - factorVals[i-1]) + factorVals[i-1];
                }
                break;
            }
            else if (pixelVals[i] == -1) {
                // Never go above the highest resolution entry
                resolutionFactor = factorVals[i-1];
                break;
            }
        }

        return (int)Math.round(resolutionFactor * frameRateFactor) * 1000;
    }

    // TV display keepalive defaults to Automatic on TVs (it only acts when the display's frame
    // callbacks die or the picture judders) and Off elsewhere
    public static String getDefaultTvKeepalive(Context context) {
        return isTelevision(context) ? TV_KEEPALIVE_AUTO : TV_KEEPALIVE_OFF;
    }

    static String normalizeTvKeepalive(String value) {
        if (TV_KEEPALIVE_AUTO.equals(value) || TV_KEEPALIVE_ALWAYS.equals(value)) {
            return value;
        }
        return TV_KEEPALIVE_OFF;
    }

    private static boolean isTelevision(Context context) {
        PackageManager manager = context.getPackageManager();
        if (manager == null) {
            return false;
        }
        // API 21 uses LEANBACK instead of TELEVISION
        return manager.hasSystemFeature(PackageManager.FEATURE_TELEVISION) ||
                (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP_MR1 &&
                        manager.hasSystemFeature(PackageManager.FEATURE_LEANBACK));
    }

    public static boolean getDefaultSmallMode(Context context) {
        PackageManager manager = context.getPackageManager();
        if (manager != null) {
            // TVs shouldn't use small mode by default
            if (manager.hasSystemFeature(PackageManager.FEATURE_TELEVISION)) {
                return false;
            }

            // API 21 uses LEANBACK instead of TELEVISION
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP_MR1) {
                if (manager.hasSystemFeature(PackageManager.FEATURE_LEANBACK)) {
                    return false;
                }
            }
        }

        // Use small mode on anything smaller than a 7" tablet
        return context.getResources().getConfiguration().smallestScreenWidthDp < 500;
    }

    public static int getDefaultBitrate(Context context) {
        SharedPreferences prefs = PreferenceManager.getDefaultSharedPreferences(context);
        return getDefaultBitrate(
                prefs.getString(RESOLUTION_PREF_STRING, DEFAULT_RESOLUTION),
                prefs.getString(FPS_PREF_STRING, DEFAULT_FPS));
    }

    private static FormatOption getVideoFormatValue(Context context) {
        SharedPreferences prefs = PreferenceManager.getDefaultSharedPreferences(context);

        String str = prefs.getString(VIDEO_FORMAT_PREF_STRING, DEFAULT_VIDEO_FORMAT);
        if (str.equals("auto")) {
            return FormatOption.AUTO;
        }
        else if (str.equals("forceav1")) {
            return FormatOption.FORCE_AV1;
        }
        else if (str.equals("forceh265")) {
            return FormatOption.FORCE_HEVC;
        }
        else if (str.equals("neverh265")) {
            return FormatOption.FORCE_H264;
        }
        else if (str.equals("forcepyrowave")) {
            return FormatOption.FORCE_PYROWAVE;
        }
        else {
            // Should never get here
            return FormatOption.AUTO;
        }
    }

    private static VideoRendererOption getVideoRendererValue(Context context) {
        SharedPreferences prefs = PreferenceManager.getDefaultSharedPreferences(context);

        String str = prefs.getString(VIDEO_RENDERER_PREF_STRING, DEFAULT_VIDEO_RENDERER);
        if (str.equals("direct")) {
            return VideoRendererOption.DIRECT;
        }
        else if (str.equals("vulkan")) {
            return VideoRendererOption.VULKAN;
        }
        else {
            return VideoRendererOption.AUTO;
        }
    }

    private static SpatialDitheringOption getSpatialDitheringValue(Context context) {
        SharedPreferences prefs = PreferenceManager.getDefaultSharedPreferences(context);

        String str = prefs.getString(SPATIAL_DITHERING_PREF_STRING, DEFAULT_SPATIAL_DITHERING);
        if (str.equals("low")) {
            return SpatialDitheringOption.LOW;
        }
        else if (str.equals("high")) {
            return SpatialDitheringOption.HIGH;
        }
        else {
            return SpatialDitheringOption.OFF;
        }
    }

    // The bitrate a PyroWave stream would use: the Video bitrate while PyroWave is the chosen
    // codec, otherwise the warning threshold (for calibrating before switching codec)
    public int getPyroWaveBitrate() {
        return videoFormat == FormatOption.FORCE_PYROWAVE ? bitrate : PYROWAVE_LOW_BITRATE_KBPS;
    }

    // The stock-codec bitrate a launch asks for. PyroWave chosen: the Video bitrate is PyroWave's,
    // so a stock codec gets the default for the streamed mode. A stream started on a metered
    // network with the metered bitrate enabled uses that instead (never the PyroWave bitrate:
    // PyroWave keeps the Video bitrate). Chosen once per stream; reconnects keep it.
    public static int stockLaunchBitrate(boolean pyroWaveChosen, int videoBitrateKbps, int modeDefaultKbps,
                                         boolean meteredBitrateEnabled, int meteredBitrateKbps,
                                         boolean networkMetered) {
        if (useMeteredBitrate(meteredBitrateEnabled, networkMetered)) {
            return meteredBitrateKbps;
        }
        return pyroWaveChosen ? modeDefaultKbps : videoBitrateKbps;
    }

    public static boolean useMeteredBitrate(boolean meteredBitrateEnabled, boolean networkMetered) {
        return meteredBitrateEnabled && networkMetered;
    }

    // "Stick outer dead zone": 0-50 %, anything else stored reads as the nearest end
    static int readStickOuterDeadzone(SharedPreferences prefs) {
        int v;
        try {
            v = prefs.getInt(STICK_OUTER_DEADZONE_PREF_STRING, 0);
        } catch (ClassCastException e) {
            v = 0;
        }
        return Math.max(0, Math.min(MAX_STICK_OUTER_DEADZONE, v));
    }

    // "Trigger dead zone": Automatic (-1, the default) or 0-30 %; garbage reads as Automatic
    static int readTriggerDeadzone(SharedPreferences prefs) {
        try {
            int v = Integer.parseInt(prefs.getString(TRIGGER_DEADZONE_PREF_STRING,
                    String.valueOf(TRIGGER_DEADZONE_AUTO)));
            if (v < 0) {
                return TRIGGER_DEADZONE_AUTO;
            }
            return Math.min(MAX_TRIGGER_DEADZONE, v);
        } catch (NumberFormatException | ClassCastException e) {
            return TRIGGER_DEADZONE_AUTO;
        }
    }

    // Any stored metered bitrate, within the stock codecs' range (0 or unset: the default)
    static int normalizeMeteredBitrate(int kbps) {
        if (kbps <= 0) {
            return DEFAULT_METERED_BITRATE_KBPS;
        }
        return Math.max(STOCK_BITRATE_TABLE_KBPS[0], Math.min(STOCK_MAX_BITRATE_KBPS, kbps));
    }

    // The PyroWave default for the chosen resolution, frame rate, 4:4:4 and HDR, as Moonlight Qt's
    // automatic PyroWave bitrate: the codec author's image recommendation converted to the total
    // wire budget (moonlight-pyrowave PyroWaveCalibration::defaultWireKbps; 1080p60 285 Mbps,
    // 1440p60 360, 4K60 365), never below the 200 Mbps warning threshold. Choosing PyroWave raises
    // the bitrate to at least this.
    public static int getDefaultPyroWaveBitrate(SharedPreferences prefs) {
        int wireKbps = 0;
        try {
            String resStr = prefs.getString(RESOLUTION_PREF_STRING, DEFAULT_RESOLUTION);
            if (!resStr.contains("x")) {
                resStr = convertFromLegacyResolutionString(resStr);
            }
            wireKbps = PyroWaveLinkPolicy.defaultWireKbps(
                    getWidthFromResolutionString(resStr), getHeightFromResolutionString(resStr),
                    Integer.parseInt(prefs.getString(FPS_PREF_STRING, DEFAULT_FPS)),
                    prefs.getBoolean(PYROWAVE_YUV444_PREF_STRING, DEFAULT_PYROWAVE_YUV444),
                    prefs.getBoolean(ENABLE_HDR_PREF_STRING, DEFAULT_ENABLE_HDR));
        } catch (RuntimeException | LinkageError e) {
            // Unparsable stored mode or no native policy library: the warning threshold. LinkageError,
            // not only UnsatisfiedLinkError: after a failed static load, PyroWaveLinkPolicy throws
            // NoClassDefFoundError on every later use.
            LimeLog.warning("PyroWave default bitrate unavailable: " + e);
        }
        return pyroWaveDefaultAtLeastThreshold(wireKbps);
    }

    static int pyroWaveDefaultAtLeastThreshold(int wireKbps) {
        return Math.max(wireKbps, PYROWAVE_LOW_BITRATE_KBPS);
    }

    public static boolean isPyroWaveBitrateLow(int bitrateKbps) {
        return bitrateKbps < PYROWAVE_LOW_BITRATE_KBPS;
    }

    // Host display scale from any stored value: 50-300%, rounded to the nearest 25%
    static int normalizeHostDisplayScale(int percent) {
        int rounded = Math.round(percent / (float) HOST_DISPLAY_SCALE_STEP) * HOST_DISPLAY_SCALE_STEP;
        return Math.max(MIN_HOST_DISPLAY_SCALE, Math.min(MAX_HOST_DISPLAY_SCALE, rounded));
    }

    // One-time migrations of the 2026-11-30 settings changes. Only older versions write the old
    // keys, so a present old key always wins; it is removed once read, so later calls do nothing
    // (the PyroWave bitrate has a "merged" key instead, see above; the DualSense haptics reset a
    // revision key).
    // Must run before the settings screen binds (it would store the new keys' defaults).
    public static void migrateOwnerSettings(SharedPreferences prefs) {
        SharedPreferences.Editor editor = null;

        if (prefs.contains(LEGACY_USE_VIRTUAL_DISPLAY_PREF_STRING)) {
            boolean on = false;
            try {
                on = prefs.getBoolean(LEGACY_USE_VIRTUAL_DISPLAY_PREF_STRING, false);
            } catch (ClassCastException ignored) {
            }
            editor = prefs.edit();
            editor.putString(VIRTUAL_DISPLAY_PREF_STRING, on ? VIRTUAL_DISPLAY_ALWAYS : VIRTUAL_DISPLAY_AUTOMATIC);
            editor.remove(LEGACY_USE_VIRTUAL_DISPLAY_PREF_STRING);
        }

        if (prefs.contains(LEGACY_RESOLUTION_SCALE_FACTOR_PREF_STRING)) {
            int percent = DEFAULT_RESOLUTION_SCALE_FACTOR;
            try {
                percent = prefs.getInt(LEGACY_RESOLUTION_SCALE_FACTOR_PREF_STRING, DEFAULT_RESOLUTION_SCALE_FACTOR);
            } catch (ClassCastException ignored) {
            }
            if (editor == null) {
                editor = prefs.edit();
            }
            editor.putString(HOST_DISPLAY_SCALE_PREF_STRING,
                    Integer.toString(normalizeHostDisplayScale(percent)));
            editor.remove(LEGACY_RESOLUTION_SCALE_FACTOR_PREF_STRING);
        }

        if (!prefs.getBoolean(PYROWAVE_BITRATE_MERGED_PREF_STRING, false)) {
            if (editor == null) {
                editor = prefs.edit();
            }
            // Only a PyroWave user's PyroWave bitrate becomes the Video bitrate; for anyone else
            // the Video bitrate already is what they stream with. The old default (150 Mbps:
            // unset, unreadable, or stored as the default by the first start) was not a choice
            // and is below the low-bitrate warning, so the bitrate becomes at least 200 Mbps,
            // keeping a Video bitrate that is already higher (as iOS). Any other value is kept,
            // also below 200 Mbps (which then warns).
            if ("forcepyrowave".equals(prefs.getString(VIDEO_FORMAT_PREF_STRING, DEFAULT_VIDEO_FORMAT))) {
                int kbps = 0;
                try {
                    int stored = Integer.parseInt(prefs.getString(LEGACY_PYROWAVE_BITRATE_PREF_STRING, ""));
                    if (stored > 0 && stored != LEGACY_DEFAULT_PYROWAVE_BITRATE_KBPS) {
                        kbps = stored;
                    }
                } catch (NumberFormatException | ClassCastException ignored) {
                }
                if (kbps == 0) {
                    kbps = Math.max(currentVideoBitrate(prefs), PYROWAVE_LOW_BITRATE_KBPS);
                }
                editor.putInt(BITRATE_PREF_STRING, Math.max(PYROWAVE_MIN_BITRATE_KBPS,
                        Math.min(PYROWAVE_MAX_BITRATE_KBPS, kbps)));
            }
            editor.remove(LEGACY_PYROWAVE_BITRATE_PREF_STRING);
            editor.putBoolean(PYROWAVE_BITRATE_MERGED_PREF_STRING, true);
        }

        int hapticsRevision = 0;
        try {
            hapticsRevision = prefs.getInt(DUALSENSE_HAPTICS_REVISION_PREF_STRING, 0);
        } catch (ClassCastException ignored) {
        }
        if (hapticsRevision < CURRENT_DUALSENSE_HAPTICS_REVISION) {
            if (editor == null) {
                editor = prefs.edit();
            }
            // One-time reset to the new default (off); later choices stick
            editor.remove(DUALSENSE_HAPTICS_PREF_STRING);
            editor.putInt(DUALSENSE_HAPTICS_REVISION_PREF_STRING, CURRENT_DUALSENSE_HAPTICS_REVISION);
        }

        if (editor != null) {
            editor.apply();
        }
    }

    // The Video bitrate the stream would use before the migration, as readPreferences computes it:
    // the stored value (or the pre-kbps one), else the resolution and frame rate default
    private static int currentVideoBitrate(SharedPreferences prefs) {
        try {
            int kbps = prefs.getInt(BITRATE_PREF_STRING, prefs.getInt(BITRATE_PREF_OLD_STRING, 0) * 1000);
            if (kbps > 0) {
                return kbps;
            }
        } catch (ClassCastException ignored) {
        }
        try {
            return getDefaultBitrate(prefs.getString(RESOLUTION_PREF_STRING, DEFAULT_RESOLUTION),
                    prefs.getString(FPS_PREF_STRING, DEFAULT_FPS));
        } catch (RuntimeException ignored) {
            // Unparsable resolution or frame rate: the caller's floor applies
            return 0;
        }
    }

    private static int getPyrowaveLateFramesValue(Context context) {
        SharedPreferences prefs = PreferenceManager.getDefaultSharedPreferences(context);

        String str = prefs.getString(PYROWAVE_LATE_FRAMES_PREF_STRING, DEFAULT_PYROWAVE_LATE_FRAMES);
        if (str.equals("off")) {
            return PYROWAVE_LATE_FRAMES_OFF;
        }
        else if (str.equals("sharp")) {
            return PYROWAVE_LATE_FRAMES_SHARP;
        }
        else if (str.equals("smooth")) {
            return PYROWAVE_LATE_FRAMES_SMOOTH;
        }
        else {
            return PYROWAVE_LATE_FRAMES_BALANCED;
        }
    }

    private static int getJitterBufferValue(Context context) {
        SharedPreferences prefs = PreferenceManager.getDefaultSharedPreferences(context);

        String str = prefs.getString(JITTER_BUFFER_PREF_STRING, DEFAULT_JITTER_BUFFER);
        if (str.equals("low-latency")) {
            return JITTER_BUFFER_LOW_LATENCY;
        }
        else if (str.equals("smooth")) {
            return JITTER_BUFFER_SMOOTH;
        }
        else {
            return JITTER_BUFFER_BALANCED;
        }
    }

    private static int getFramePacingValue(Context context) {
        SharedPreferences prefs = PreferenceManager.getDefaultSharedPreferences(context);

        // Migrate legacy never drop frames option to the new location
        if (prefs.contains(LEGACY_DISABLE_FRAME_DROP_PREF_STRING)) {
            boolean legacyNeverDropFrames = prefs.getBoolean(LEGACY_DISABLE_FRAME_DROP_PREF_STRING, false);
            prefs.edit()
                    .remove(LEGACY_DISABLE_FRAME_DROP_PREF_STRING)
                    .putString(FRAME_PACING_PREF_STRING, legacyNeverDropFrames ? "balanced" : "latency")
                    .apply();
        }

        String str = prefs.getString(FRAME_PACING_PREF_STRING, DEFAULT_FRAME_PACING);
        if (str.equals("latency")) {
            return FRAME_PACING_MIN_LATENCY;
        }
        else if (str.equals("balanced")) {
            return FRAME_PACING_BALANCED;
        }
        else if (str.equals("cap-fps")) {
            return FRAME_PACING_CAP_FPS;
        }
        else if (str.equals("smoothness")) {
            return FRAME_PACING_MAX_SMOOTHNESS;
        }
        else if (str.equals("host-timed")) {
            return FRAME_PACING_HOST_TIMED;
        }
        else {
            // Should never get here
            return FRAME_PACING_MIN_LATENCY;
        }
    }

    private static AnalogStickForScrolling getAnalogStickForScrollingValue(Context context) {
        SharedPreferences prefs = PreferenceManager.getDefaultSharedPreferences(context);

        String str = prefs.getString(ANALOG_SCROLLING_PREF_STRING, DEFAULT_ANALOG_STICK_FOR_SCROLLING);
        if (str.equals("right")) {
            return AnalogStickForScrolling.RIGHT;
        }
        else if (str.equals("left")) {
            return AnalogStickForScrolling.LEFT;
        }
        else {
            return AnalogStickForScrolling.NONE;
        }
    }

    public static void resetStreamingSettings(Context context) {
        // We consider resolution, FPS, bitrate, HDR, and video format as "streaming settings" here
        SharedPreferences prefs = PreferenceManager.getDefaultSharedPreferences(context);
        prefs.edit()
                .remove(BITRATE_PREF_STRING)
                .remove(BITRATE_PREF_OLD_STRING)
                .remove(LEGACY_RES_FPS_PREF_STRING)
                .remove(RESOLUTION_PREF_STRING)
                .remove(FPS_PREF_STRING)
                .remove(VIDEO_FORMAT_PREF_STRING)
                .remove(ENABLE_HDR_PREF_STRING)
                .remove(UNLOCK_FPS_STRING)
                .remove(FULL_RANGE_PREF_STRING)
                .apply();
    }

    public static void completeLanguagePreferenceMigration(Context context) {
        // Put our language option back to default which tells us that we've already migrated it
        SharedPreferences prefs = PreferenceManager.getDefaultSharedPreferences(context);
        prefs.edit().putString(LANGUAGE_PREF_STRING, DEFAULT_LANGUAGE).apply();
    }

    public static boolean isShieldAtvFirmwareWithBrokenHdr() {
        // This particular Shield TV firmware crashes when using HDR
        // https://www.nvidia.com/en-us/geforce/forums/notifications/comment/155192/
        return Build.MANUFACTURER.equalsIgnoreCase("NVIDIA") &&
                Build.FINGERPRINT.contains("PPR1.180610.011/4079208_2235.1395");
    }

    // Name sent to the host as clientName: the user's override, or this device's name
    public static String getClientName(Context context, PreferenceConfiguration prefConfig) {
        if (prefConfig.clientNameOverride != null && !prefConfig.clientNameOverride.isEmpty()) {
            return prefConfig.clientNameOverride;
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N_MR1) {
            try {
                String deviceName = Settings.Global.getString(context.getContentResolver(), Settings.Global.DEVICE_NAME);
                if (deviceName != null && !deviceName.trim().isEmpty()) {
                    return deviceName.trim();
                }
            } catch (SecurityException e) {
                // Fall through to the model name
            }
        }

        String manufacturer = Build.MANUFACTURER != null ? Build.MANUFACTURER.trim() : "";
        String model = Build.MODEL != null ? Build.MODEL.trim() : "";
        if (manufacturer.isEmpty() || model.toLowerCase().startsWith(manufacturer.toLowerCase())) {
            return model;
        }
        return manufacturer + " " + model;
    }

    public static PreferenceConfiguration readPreferences(Context context) {
        SharedPreferences prefs = PreferenceManager.getDefaultSharedPreferences(context);
        PreferenceConfiguration config = new PreferenceConfiguration();

        // Migrate legacy preferences to the new locations
        if (prefs.contains(LEGACY_ENABLE_51_SURROUND_PREF_STRING)) {
            if (prefs.getBoolean(LEGACY_ENABLE_51_SURROUND_PREF_STRING, false)) {
                prefs.edit()
                        .remove(LEGACY_ENABLE_51_SURROUND_PREF_STRING)
                        .putString(AUDIO_CONFIG_PREF_STRING, "51")
                        .apply();
            }
        }

        String str = prefs.getString(LEGACY_RES_FPS_PREF_STRING, null);
        if (str != null) {
            if (str.equals("360p30")) {
                config.width = 640;
                config.height = 360;
                config.fps = 30;
            }
            else if (str.equals("360p60")) {
                config.width = 640;
                config.height = 360;
                config.fps = 60;
            }
            else if (str.equals("720p30")) {
                config.width = 1280;
                config.height = 720;
                config.fps = 30;
            }
            else if (str.equals("720p60")) {
                config.width = 1280;
                config.height = 720;
                config.fps = 60;
            }
            else if (str.equals("1080p30")) {
                config.width = 1920;
                config.height = 1080;
                config.fps = 30;
            }
            else if (str.equals("1080p60")) {
                config.width = 1920;
                config.height = 1080;
                config.fps = 60;
            }
            else if (str.equals("4K30")) {
                config.width = 3840;
                config.height = 2160;
                config.fps = 30;
            }
            else if (str.equals("4K60")) {
                config.width = 3840;
                config.height = 2160;
                config.fps = 60;
            }
            else {
                // Should never get here
                config.width = 1280;
                config.height = 720;
                config.fps = 60;
            }

            prefs.edit()
                    .remove(LEGACY_RES_FPS_PREF_STRING)
                    .putString(RESOLUTION_PREF_STRING, getResolutionString(config.width, config.height))
                    .putString(FPS_PREF_STRING, ""+config.fps)
                    .apply();
        }
        else {
            // Use the new preference location
            String resStr = prefs.getString(RESOLUTION_PREF_STRING, PreferenceConfiguration.DEFAULT_RESOLUTION);

            // Convert legacy resolution strings to the new style
            if (!resStr.contains("x")) {
                resStr = PreferenceConfiguration.convertFromLegacyResolutionString(resStr);
                prefs.edit().putString(RESOLUTION_PREF_STRING, resStr).apply();
            }

            config.width = PreferenceConfiguration.getWidthFromResolutionString(resStr);
            config.height = PreferenceConfiguration.getHeightFromResolutionString(resStr);
            config.fps = Integer.parseInt(prefs.getString(FPS_PREF_STRING, PreferenceConfiguration.DEFAULT_FPS));
        }

        if (!prefs.contains(TV_KEEPALIVE_PREF_STRING)) {
            // Like small icon mode, the device-dependent default is stored for the settings page
            prefs.edit().putString(TV_KEEPALIVE_PREF_STRING, getDefaultTvKeepalive(context)).apply();
        }

        if (!prefs.contains(SMALL_ICONS_PREF_STRING)) {
            // We need to write small icon mode's default to disk for the settings page to display
            // the current state of the option properly
            prefs.edit().putBoolean(SMALL_ICONS_PREF_STRING, getDefaultSmallMode(context)).apply();
        }

        if (!prefs.contains(GAMEPAD_MOTION_SENSORS_PREF_STRING) && Build.VERSION.SDK_INT == Build.VERSION_CODES.S) {
            // Android 12 has a nasty bug that causes crashes when the app touches the InputDevice's
            // associated InputDeviceSensorManager (just calling getSensorManager() is enough).
            // As a workaround, we will override the default value for the gamepad motion sensor
            // option to disabled on Android 12 to reduce the impact of this bug.
            // https://cs.android.com/android/_/android/platform/frameworks/base/+/8970010a5e9f3dc5c069f56b4147552accfcbbeb
            prefs.edit().putBoolean(GAMEPAD_MOTION_SENSORS_PREF_STRING, false).apply();
        }

        migrateOwnerSettings(prefs);

        // This must happen after the preferences migration to ensure the preferences are populated
        config.bitrate = prefs.getInt(BITRATE_PREF_STRING, prefs.getInt(BITRATE_PREF_OLD_STRING, 0) * 1000);
        if (config.bitrate == 0) {
            config.bitrate = getDefaultBitrate(context);
        }
        config.meteredBitrateEnabled = prefs.getBoolean(METERED_BITRATE_ENABLED_PREF_STRING, false);
        config.meteredBitrate = normalizeMeteredBitrate(
                prefs.getInt(METERED_BITRATE_PREF_STRING, DEFAULT_METERED_BITRATE_KBPS));

        String audioConfig = prefs.getString(AUDIO_CONFIG_PREF_STRING, DEFAULT_AUDIO_CONFIG);
        config.audioConfigAuto = audioConfig.equals(AUDIO_CONFIG_AUTO);
        if (audioConfig.equals("71")) {
            config.audioConfiguration = MoonBridge.AUDIO_CONFIGURATION_71_SURROUND;
        }
        else if (audioConfig.equals("51")) {
            config.audioConfiguration = MoonBridge.AUDIO_CONFIGURATION_51_SURROUND;
        }
        else /* if (audioConfig.equals("2")) */ {
            config.audioConfiguration = MoonBridge.AUDIO_CONFIGURATION_STEREO;
        }

        config.videoFormat = getVideoFormatValue(context);
        config.videoRenderer = getVideoRendererValue(context);
        config.spatialDithering = getSpatialDitheringValue(context);
        config.framePacing = getFramePacingValue(context);
        config.fractionalVsync = prefs.getBoolean(FRACTIONAL_VSYNC_PREF_STRING, DEFAULT_FRACTIONAL_VSYNC);
        config.jitterBuffer = getJitterBufferValue(context);
        config.pyrowaveLateFrames = getPyrowaveLateFramesValue(context);
        config.pyrowaveHoldLastFrame = prefs.getBoolean(PYROWAVE_HOLD_LAST_FRAME_PREF_STRING,
                DEFAULT_PYROWAVE_HOLD_LAST_FRAME);

        config.analogStickForScrolling = getAnalogStickForScrollingValue(context);

        config.deadzonePercentage = prefs.getInt(DEADZONE_PREF_STRING, DEFAULT_DEADZONE);
        config.stickOuterDeadzonePercentage = readStickOuterDeadzone(prefs);
        config.triggerDeadzonePercentage = readTriggerDeadzone(prefs);

        config.oscOpacity = prefs.getInt(OSC_OPACITY_PREF_STRING, DEFAULT_OPACITY);

        config.language = prefs.getString(LANGUAGE_PREF_STRING, DEFAULT_LANGUAGE);

        // Checkbox preferences
        config.disableWarnings = prefs.getBoolean(DISABLE_TOASTS_PREF_STRING, DEFAULT_DISABLE_TOASTS);
        switch (prefs.getString(VIRTUAL_DISPLAY_PREF_STRING, VIRTUAL_DISPLAY_AUTOMATIC)) {
            case VIRTUAL_DISPLAY_ALWAYS:
                config.virtualDisplayMode = StreamConfiguration.VIRTUAL_DISPLAY_ON;
                break;
            case VIRTUAL_DISPLAY_NEVER:
                config.virtualDisplayMode = StreamConfiguration.VIRTUAL_DISPLAY_OFF;
                break;
            default:
                config.virtualDisplayMode = StreamConfiguration.VIRTUAL_DISPLAY_DEFAULT;
                break;
        }
        config.useVirtualDisplay = config.virtualDisplayMode == StreamConfiguration.VIRTUAL_DISPLAY_ON;
        try {
            config.resolutionScaleFactor = normalizeHostDisplayScale(Integer.parseInt(
                    prefs.getString(HOST_DISPLAY_SCALE_PREF_STRING, Integer.toString(DEFAULT_RESOLUTION_SCALE_FACTOR))));
        } catch (NumberFormatException e) {
            config.resolutionScaleFactor = DEFAULT_RESOLUTION_SCALE_FACTOR;
        }
        config.enableUltraLowLatency = prefs.getBoolean(ENABLE_ULTRA_LOW_LATENCY_PREF_STRING, DEFAULT_ENABLE_ULTRA_LOW_LATENCY);
        config.enableSops = prefs.getBoolean(SOPS_PREF_STRING, DEFAULT_SOPS);
        config.clientNameOverride = prefs.getString(CLIENT_NAME_PREF_STRING, "").trim();
        config.clientVrrRequested = prefs.getBoolean(CLIENT_VRR_PREF_STRING, false);
        config.stretchVideo = prefs.getBoolean(STRETCH_PREF_STRING, DEFAULT_STRETCH);
        config.playHostAudio = prefs.getBoolean(HOST_AUDIO_PREF_STRING, DEFAULT_HOST_AUDIO);
        config.smallIconMode = prefs.getBoolean(SMALL_ICONS_PREF_STRING, getDefaultSmallMode(context));
        config.multiController = prefs.getBoolean(MULTI_CONTROLLER_PREF_STRING, DEFAULT_MULTI_CONTROLLER);
        config.usbDriver = prefs.getBoolean(USB_DRIVER_PREF_SRING, DEFAULT_USB_DRIVER);
        config.steamControllerBle = prefs.getBoolean(STEAM_CONTROLLER_BLE_PREF_STRING, false);
        config.steamControllerMotion = prefs.getBoolean(STEAM_CONTROLLER_MOTION_PREF_STRING, true);
        config.steamControllerSplitPads = prefs.getBoolean(STEAM_CONTROLLER_SPLIT_PADS_PREF_STRING, true);
        config.steamControllerGrips = prefs.getString(STEAM_CONTROLLER_GRIPS_PREF_STRING, "paddles");
        config.steamControllerRumbleHold = prefs.getString(STEAM_CONTROLLER_RUMBLE_HOLD_PREF_STRING, "500");
        config.steamControllerRumbleMethod = prefs.getString(STEAM_CONTROLLER_RUMBLE_METHOD_PREF_STRING, "rumble");
        config.steamControllerHapticBoost = prefs.getString(STEAM_CONTROLLER_HAPTIC_BOOST_PREF_STRING, "0");
        config.steamControllerHapticPulseScale = prefs.getString(STEAM_CONTROLLER_HAPTIC_PULSE_SCALE_PREF_STRING, "100");
        config.steamControllerHapticMasterGain = prefs.getString(STEAM_CONTROLLER_HAPTIC_MASTER_GAIN_PREF_STRING, "off");
        config.steamControllerHapticSelfTest = prefs.getBoolean(STEAM_CONTROLLER_HAPTIC_SELF_TEST_PREF_STRING, false);
        config.steamControllerStickRim = prefs.getBoolean(STEAM_CONTROLLER_STICK_RIM_PREF_STRING, false);
        config.steamControllerPadSmoothing = prefs.getBoolean(STEAM_CONTROLLER_PAD_SMOOTHING_PREF_STRING, false);
        config.onscreenController = prefs.getBoolean(ONSCREEN_CONTROLLER_PREF_STRING, ONSCREEN_CONTROLLER_DEFAULT);
        config.onlyL3R3 = prefs.getBoolean(ONLY_L3_R3_PREF_STRING, ONLY_L3_R3_DEFAULT);
        config.showGuideButton = prefs.getBoolean(SHOW_GUIDE_BUTTON_PREF_STRING, SHOW_GUIDE_BUTTON_DEFAULT);
        config.enableHdr = prefs.getBoolean(ENABLE_HDR_PREF_STRING, DEFAULT_ENABLE_HDR) && !isShieldAtvFirmwareWithBrokenHdr();
        config.enablePip = prefs.getBoolean(ENABLE_PIP_PREF_STRING, DEFAULT_ENABLE_PIP);
        config.enablePerfOverlay = prefs.getBoolean(ENABLE_PERF_OVERLAY_STRING, DEFAULT_ENABLE_PERF_OVERLAY);
        config.tvDisplayKeepalive = normalizeTvKeepalive(
                prefs.getString(TV_KEEPALIVE_PREF_STRING, getDefaultTvKeepalive(context)));
        config.bindAllUsb = prefs.getBoolean(BIND_ALL_USB_STRING, DEFAULT_BIND_ALL_USB);
        config.mouseEmulation = prefs.getBoolean(MOUSE_EMULATION_STRING, DEFAULT_MOUSE_EMULATION);
        config.mouseNavButtons = prefs.getBoolean(MOUSE_NAV_BUTTONS_STRING, DEFAULT_MOUSE_NAV_BUTTONS);
        config.backOpensStreamMenu = prefs.getBoolean(BACK_STREAM_MENU_STRING, DEFAULT_BACK_STREAM_MENU);
        config.autoReconnect = prefs.getBoolean(AUTO_RECONNECT_STRING, DEFAULT_AUTO_RECONNECT);
        config.networkGraceSeconds = com.limelight.utils.NetworkGrace.parseSeconds(
                prefs.getString(NETWORK_GRACE_PREF_STRING, "0"));
        config.unlockFps = prefs.getBoolean(UNLOCK_FPS_STRING, DEFAULT_UNLOCK_FPS);
        config.vibrateOsc = prefs.getBoolean(VIBRATE_OSC_PREF_STRING, DEFAULT_VIBRATE_OSC);
        config.vibrateFallbackToDevice = prefs.getBoolean(VIBRATE_FALLBACK_PREF_STRING, DEFAULT_VIBRATE_FALLBACK);
        // Default off (owner decision 2026-11-30, as Qt): behaviour-changing features are opt-in
        config.dualSenseHaptics = prefs.getBoolean(DUALSENSE_HAPTICS_PREF_STRING, false);
        config.vibrateFallbackToDeviceStrength = prefs.getInt(VIBRATE_FALLBACK_STRENGTH_PREF_STRING, DEFAULT_VIBRATE_FALLBACK_STRENGTH);
        config.rumbleFeel = prefs.getString(RUMBLE_FEEL_PREF_STRING, RumbleShaper.FEEL_ORIGINAL);
        config.controllerRumbleIntensity = RumbleShaper.clampIntensity(
                prefs.getInt(CONTROLLER_RUMBLE_INTENSITY_PREF_STRING, RumbleShaper.INTENSITY_DEFAULT));
        config.flipFaceButtons = prefs.getBoolean(FLIP_FACE_BUTTONS_PREF_STRING, DEFAULT_FLIP_FACE_BUTTONS);
        config.touchscreenTrackpad = prefs.getBoolean(TOUCHSCREEN_TRACKPAD_PREF_STRING, DEFAULT_TOUCHSCREEN_TRACKPAD);
        config.enableLatencyToast = prefs.getBoolean(LATENCY_TOAST_PREF_STRING, DEFAULT_LATENCY_TOAST);
        config.absoluteMouseMode = prefs.getBoolean(ABSOLUTE_MOUSE_MODE_PREF_STRING, DEFAULT_ABSOLUTE_MOUSE_MODE);
        config.enableAudioFx = prefs.getBoolean(ENABLE_AUDIO_FX_PREF_STRING, DEFAULT_ENABLE_AUDIO_FX);
        config.dolbyPassthrough = prefs.getBoolean(DOLBY_PASSTHROUGH_PREF_STRING, false);
        config.dolbyHighQuality = prefs.getBoolean(DOLBY_HIGH_QUALITY_PREF_STRING, false);
        config.adaptiveAudioBuffer = prefs.getBoolean(ADAPTIVE_AUDIO_BUFFER_PREF_STRING, false);
        switch (prefs.getString(AUDIO_RENDERER_PREF_STRING, "audiotrack")) {
            case "auto":
                config.audioRenderer = AudioRendererOption.AUTO;
                break;
            case "aaudio":
                config.audioRenderer = AudioRendererOption.AAUDIO;
                break;
            default:
                config.audioRenderer = AudioRendererOption.AUDIOTRACK;
                break;
        }
        config.reduceRefreshRate = prefs.getBoolean(REDUCE_REFRESH_RATE_PREF_STRING, DEFAULT_REDUCE_REFRESH_RATE);
        config.fullRange = prefs.getBoolean(FULL_RANGE_PREF_STRING, DEFAULT_FULL_RANGE);
        config.pyrowaveGpuBoost = prefs.getBoolean(PYROWAVE_GPU_BOOST_PREF_STRING, DEFAULT_PYROWAVE_GPU_BOOST);
        config.enableYuv444 = prefs.getBoolean(PYROWAVE_YUV444_PREF_STRING, DEFAULT_PYROWAVE_YUV444);
        config.gamepadTouchpadAsMouse = prefs.getBoolean(GAMEPAD_TOUCHPAD_AS_MOUSE_PREF_STRING, DEFAULT_GAMEPAD_TOUCHPAD_AS_MOUSE);
        config.gamepadMotionSensors = prefs.getBoolean(GAMEPAD_MOTION_SENSORS_PREF_STRING, DEFAULT_GAMEPAD_MOTION_SENSORS);
        config.gamepadMotionSensorsFallbackToDevice = prefs.getBoolean(GAMEPAD_MOTION_FALLBACK_PREF_STRING, DEFAULT_GAMEPAD_MOTION_FALLBACK);

        return config;
    }
    private static final String OPEN_LAST_PC_PREF_STRING = "checkbox_open_last_pc";
    private static final String LAST_PC_UUID_PREF_STRING = "last_pc_uuid";

    // Remembers the PC whose apps are being shown or streamed
    public static void setLastPcUuid(Context context, String uuid) {
        if (uuid != null) {
            PreferenceManager.getDefaultSharedPreferences(context)
                    .edit()
                    .putString(LAST_PC_UUID_PREF_STRING, uuid)
                    .apply();
        }
    }

    // The PC whose apps to show when the app starts, or null to show the PC list
    public static String getPcUuidToOpen(Context context) {
        SharedPreferences prefs = PreferenceManager.getDefaultSharedPreferences(context);
        return prefs.getBoolean(OPEN_LAST_PC_PREF_STRING, false) ?
                prefs.getString(LAST_PC_UUID_PREF_STRING, null) : null;
    }
}
