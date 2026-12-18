package com.limelight.nvstream;

import com.limelight.nvstream.http.NvApp;
import com.limelight.nvstream.jni.MoonBridge;

public class StreamConfiguration {
    // virtualDisplay launch parameter (Apollo/Vibeshine). DEFAULT omits the parameter so the
    // host applies its own per-client policy; OFF/ON are sent verbatim as 0/1.
    public static final int VIRTUAL_DISPLAY_DEFAULT = -1;
    public static final int VIRTUAL_DISPLAY_OFF = 0;
    public static final int VIRTUAL_DISPLAY_ON = 1;

    public static final int INVALID_APP_ID = 0;

    public static final int STREAM_CFG_LOCAL = 0;
    public static final int STREAM_CFG_REMOTE = 1;
    public static final int STREAM_CFG_AUTO = 2;
    
    private NvApp app;
    private int width, height;
    private int refreshRate;
    private int launchRefreshRate;
    private int virtualDisplayMode;
    private int resolutionScaleFactor;
    private int clientRefreshRateX100;
    private int bitrate;
    private boolean sops;
    private boolean enableAdaptiveResolution;
    private boolean playLocalAudio;
    private int maxPacketSize;
    private int remote;
    private MoonBridge.AudioConfiguration audioConfiguration;
    private int supportedVideoFormats;
    private int attachedGamepadMask;
    private int attachedPlayStationGamepadMask;
    private int encryptionFlags;
    private int colorRange;
    private int colorSpace;
    private boolean persistGamepadsAfterDisconnect;
    private String clientName;
    private boolean clientVrrRequested;
    private int supportedAudioCodecs;
    private boolean enableUltraLowLatency;
    private boolean controllerHapticsPcm;
    private int pyrowavePaceMbps;
    private int pyrowaveBitrate;
    private int pyrowaveFallbackBitrate;
    private int networkGracePeriodMs;

    public static class Builder {
        private StreamConfiguration config = new StreamConfiguration();
        
        public StreamConfiguration.Builder setApp(NvApp app) {
            config.app = app;
            return this;
        }
        
        public StreamConfiguration.Builder setRemoteConfiguration(int remote) {
            config.remote = remote;
            return this;
        }
        
        public StreamConfiguration.Builder setResolution(int width, int height) {
            config.width = width;
            config.height = height;
            return this;
        }
        
        public StreamConfiguration.Builder setRefreshRate(int refreshRate) {
            config.refreshRate = refreshRate;
            return this;
        }

        public StreamConfiguration.Builder setLaunchRefreshRate(int refreshRate) {
            config.launchRefreshRate = refreshRate;
            return this;
        }

        public StreamConfiguration.Builder setVirtualDisplayMode(int mode) {
            config.virtualDisplayMode = mode;
            return this;
        }

        public StreamConfiguration.Builder setResolutionScaleFactor(int scaleFactor) {
            config.resolutionScaleFactor = scaleFactor;
            return this;
        }
        
        public StreamConfiguration.Builder setBitrate(int bitrate) {
            config.bitrate = bitrate;
            return this;
        }
        
        public StreamConfiguration.Builder setEnableSops(boolean enable) {
            config.sops = enable;
            return this;
        }
        
        public StreamConfiguration.Builder enableAdaptiveResolution(boolean enable) {
            config.enableAdaptiveResolution = enable;
            return this;
        }
        
        public StreamConfiguration.Builder enableLocalAudioPlayback(boolean enable) {
            config.playLocalAudio = enable;
            return this;
        }
        
        public StreamConfiguration.Builder setMaxPacketSize(int maxPacketSize) {
            config.maxPacketSize = maxPacketSize;
            return this;
        }

        public StreamConfiguration.Builder setAttachedGamepadMask(int attachedGamepadMask) {
            config.attachedGamepadMask = attachedGamepadMask;
            return this;
        }

        public StreamConfiguration.Builder setAttachedGamepadMaskByCount(int gamepadCount) {
            config.attachedGamepadMask = 0;
            for (int i = 0; i < 4; i++) {
                if (gamepadCount > i) {
                    config.attachedGamepadMask |= 1 << i;
                }
            }
            return this;
        }

        public StreamConfiguration.Builder setPersistGamepadsAfterDisconnect(boolean value) {
            config.persistGamepadsAfterDisconnect = value;
            return this;
        }

        public StreamConfiguration.Builder setAttachedPlayStationGamepadMask(int mask) {
            config.attachedPlayStationGamepadMask = mask;
            return this;
        }

        public StreamConfiguration.Builder setClientName(String clientName) {
            config.clientName = clientName;
            return this;
        }

        public StreamConfiguration.Builder setClientVrrRequested(boolean requested) {
            config.clientVrrRequested = requested;
            return this;
        }

        public StreamConfiguration.Builder setClientRefreshRateX100(int refreshRateX100) {
            config.clientRefreshRateX100 = refreshRateX100;
            return this;
        }

        public StreamConfiguration.Builder setAudioConfiguration(MoonBridge.AudioConfiguration audioConfig) {
            config.audioConfiguration = audioConfig;
            return this;
        }
        
        public StreamConfiguration.Builder setSupportedVideoFormats(int supportedVideoFormats) {
            config.supportedVideoFormats = supportedVideoFormats;
            return this;
        }

        public StreamConfiguration.Builder setSupportedAudioCodecs(int supportedAudioCodecs) {
            config.supportedAudioCodecs = supportedAudioCodecs;
            return this;
        }

        public StreamConfiguration.Builder setColorRange(int colorRange) {
            config.colorRange = colorRange;
            return this;
        }

        public StreamConfiguration.Builder setColorSpace(int colorSpace) {
            config.colorSpace = colorSpace;
            return this;
        }

        public StreamConfiguration.Builder setEnableUltraLowLatency(boolean enable) {
            config.enableUltraLowLatency = enable;
            return this;
        }

        // Registers the controller haptic PCM callback (ML_FF_HAPTICS_PCM) for this session
        public StreamConfiguration.Builder setControllerHapticsPcm(boolean enable) {
            config.controllerHapticsPcm = enable;
            return this;
        }

        // PyroWave bitrate in Kbps (the "PyroWave bitrate" setting); 0 = use the stock bitrate.
        // NvConnection applies it only once the host advertises PyroWave.
        public StreamConfiguration.Builder setPyrowaveBitrate(int bitrateKbps) {
            config.pyrowaveBitrate = Math.max(0, bitrateKbps);
            return this;
        }

        // Calibrated PyroWave frame pace for this host (x-ss-video[0].pyrowavePaceMbps); 0 = not sent
        public StreamConfiguration.Builder setPyrowavePaceMbps(int paceMbps) {
            config.pyrowavePaceMbps = Math.max(0, paceMbps);
            return this;
        }

        // "Wait through network dropouts": control peer timeout in ms for LiSetNetworkGracePeriodMs();
        // 0 keeps moonlight-common-c's 10 s default
        public StreamConfiguration.Builder setNetworkGracePeriodMs(int gracePeriodMs) {
            config.networkGracePeriodMs = Math.max(0, gracePeriodMs);
            return this;
        }

        public StreamConfiguration build() {
            return config;
        }
    }
    
    private StreamConfiguration() {
        // Set default attributes
        this.app = new NvApp("Steam");
        this.width = 1280;
        this.height = 720;
        this.refreshRate = 60;
        this.launchRefreshRate = 60;
        this.virtualDisplayMode = VIRTUAL_DISPLAY_DEFAULT;
        this.resolutionScaleFactor = 100;
        this.bitrate = 10000;
        this.maxPacketSize = 1024;
        this.remote = STREAM_CFG_AUTO;
        this.sops = true;
        this.enableAdaptiveResolution = false;
        this.audioConfiguration = MoonBridge.AUDIO_CONFIGURATION_STEREO;
        this.supportedVideoFormats = MoonBridge.VIDEO_FORMAT_H264;
        this.attachedGamepadMask = 0;
        this.enableUltraLowLatency = false;
    }
    
    public int getWidth() {
        return width;
    }
    
    public int getHeight() {
        return height;
    }
    
    public int getRefreshRate() {
        return refreshRate;
    }

    public int getLaunchRefreshRate() {
        return launchRefreshRate;
    }

    public int getVirtualDisplayMode() { return virtualDisplayMode; }

    public int getResolutionScaleFactor() { return resolutionScaleFactor; }
    
    public int getBitrate() {
        return bitrate;
    }
    
    public int getMaxPacketSize() {
        return maxPacketSize;
    }

    public NvApp getApp() {
        return app;
    }
    
    public boolean getSops() {
        return sops;
    }
    
    public boolean getAdaptiveResolutionEnabled() {
        return enableAdaptiveResolution;
    }
    
    public boolean getPlayLocalAudio() {
        return playLocalAudio;
    }
    
    public int getRemote() {
        return remote;
    }

    public MoonBridge.AudioConfiguration getAudioConfiguration() {
        return audioConfiguration;
    }
    
    public boolean getControllerHapticsPcm() {
        return controllerHapticsPcm;
    }

    public int getPyrowaveBitrate() {
        return pyrowaveBitrate;
    }

    /**
     * PyroWave only: switches the stream to the PyroWave bitrate and keeps the stock bitrate
     * as the standard-codec fallback (see getPyrowaveFallbackBitrate()). Safe to call again on
     * a reconnect attempt.
     */
    void usePyrowaveBitrate() {
        if (pyrowaveBitrate > 0 && pyrowaveFallbackBitrate == 0) {
            pyrowaveFallbackBitrate = bitrate;
            bitrate = pyrowaveBitrate;
        }
    }

    /**
     * In-stream resolution / frame rate change: the next start() (a reconnect) requests these.
     */
    void setStreamSettings(int width, int height, int launchRefreshRate, int refreshRate,
                           int clientRefreshRateX100) {
        this.width = width;
        this.height = height;
        this.launchRefreshRate = launchRefreshRate;
        this.refreshRate = refreshRate;
        this.clientRefreshRateX100 = clientRefreshRateX100;
    }

    /**
     * PyroWave was dropped before the launch (the host stopped advertising it): go back to the
     * stock bitrate that usePyrowaveBitrate() set aside.
     */
    void useStockBitrate() {
        if (pyrowaveFallbackBitrate > 0) {
            bitrate = pyrowaveFallbackBitrate;
            pyrowaveFallbackBitrate = 0;
        }
    }

    /**
     * moonlight-common-c pyrowaveFallbackBitrate: the stock bitrate, used if PyroWave is offered
     * together with standard formats and the host negotiates one of those; 0 otherwise.
     */
    public int getPyrowaveFallbackBitrate() {
        if ((supportedVideoFormats & MoonBridge.VIDEO_FORMAT_MASK_PYROWAVE) == 0 ||
                (supportedVideoFormats & ~MoonBridge.VIDEO_FORMAT_MASK_PYROWAVE) == 0) {
            return 0;
        }
        return pyrowaveFallbackBitrate;
    }

    public int getPyrowavePaceMbps() {
        return pyrowavePaceMbps;
    }

    public int getNetworkGracePeriodMs() {
        return networkGracePeriodMs;
    }

    public int getSupportedVideoFormats() {
        return supportedVideoFormats;
    }

    // For codecs the host turns out not to support
    public void removeSupportedVideoFormats(int videoFormats) {
        supportedVideoFormats &= ~videoFormats;
    }

    public int getAttachedGamepadMask() {
        return attachedGamepadMask;
    }

    public boolean getPersistGamepadsAfterDisconnect() {
        return persistGamepadsAfterDisconnect;
    }

    public int getAttachedPlayStationGamepadMask() {
        return attachedPlayStationGamepadMask;
    }

    public String getClientName() {
        return clientName;
    }

    public boolean getClientVrrRequested() {
        return clientVrrRequested;
    }

    public int getClientRefreshRateX100() {
        return clientRefreshRateX100;
    }

    public int getSupportedAudioCodecs() {
        return supportedAudioCodecs;
    }

    public int getColorRange() {
        return colorRange;
    }

    public int getColorSpace() {
        return colorSpace;
    }

    public boolean getEnableUltraLowLatency() {
        return enableUltraLowLatency;
    }
}
