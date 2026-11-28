package com.limelight.nvstream.http;

import com.limelight.LimeLog;

public class NvApp {
    private String appName = "";
    private int appId;
    private boolean initialized;
    private boolean hdrSupported;
    // Vibeshine extensions (absent on stock hosts)
    private String uuid;
    private String artVersion;
    
    public NvApp() {}
    
    public NvApp(String appName) {
        this.appName = appName;
    }
    
    public NvApp(String appName, int appId, boolean hdrSupported) {
        this.appName = appName;
        this.appId = appId;
        this.hdrSupported = hdrSupported;
        this.initialized = true;
    }
    
    public void setAppName(String appName) {
        this.appName = appName;
    }
    
    public void setAppId(String appId) {
        try {
            this.appId = Integer.parseInt(appId);
            this.initialized = true;
        } catch (NumberFormatException e) {
            LimeLog.warning("Malformed app ID: "+appId);
        }
    }
    
    public void setAppId(int appId) {
        this.appId = appId;
        this.initialized = true;
    }

    public void setHdrSupported(boolean hdrSupported) {
        this.hdrSupported = hdrSupported;
    }
    
    public void setUuid(String uuid) {
        this.uuid = uuid;
    }

    public String getUuid() {
        return this.uuid;
    }

    // Vibeshine remote-session host controls (Remote Monitor / Remote Input,
    // src/remote_session.cpp). The host synthesises them per caller as app entries
    // whose UUID is 9a1c5a25-58fe-40e0-b9aa-7d3f0000000N, N = the constant below.
    // Recognised by that UUID only: stock Sunshine/GFE never send it.
    public static final int HOST_CONTROL_NONE = 0;
    public static final int HOST_CONTROL_RESUME = 1;
    public static final int HOST_CONTROL_DISCONNECT_MONITOR = 2;
    public static final int HOST_CONTROL_DISCONNECT_INPUT = 3;
    public static final int HOST_CONTROL_TERMINATE = 4;
    public static final int HOST_CONTROL_REMOTE_MONITOR = 5;
    public static final int HOST_CONTROL_REMOTE_INPUT = 6;
    public static final int HOST_CONTROL_RUNNING_GAME = 7;

    private static final String HOST_CONTROL_UUID_PREFIX = "9a1c5a25-58fe-40e0-b9aa-7d3f0000000";

    public int getHostControl() {
        if (uuid == null || uuid.length() != HOST_CONTROL_UUID_PREFIX.length() + 1 ||
                !uuid.regionMatches(true, 0, HOST_CONTROL_UUID_PREFIX, 0, HOST_CONTROL_UUID_PREFIX.length())) {
            return HOST_CONTROL_NONE;
        }
        char last = uuid.charAt(HOST_CONTROL_UUID_PREFIX.length());
        return (last >= '1' && last <= '7') ? last - '0' : HOST_CONTROL_NONE;
    }

    public boolean isHostControl() {
        return getHostControl() != HOST_CONTROL_NONE;
    }

    // Controls the host performs and answers with HTTP 410 + a message
    // instead of starting a stream.
    public boolean isHostAction() {
        int control = getHostControl();
        return control == HOST_CONTROL_DISCONNECT_MONITOR ||
                control == HOST_CONTROL_DISCONNECT_INPUT ||
                control == HOST_CONTROL_TERMINATE;
    }

    // App grid order: regular apps (0) first, then the host controls in a fixed order.
    public int getHostControlSortRank() {
        switch (getHostControl()) {
            case HOST_CONTROL_RUNNING_GAME: return 1;
            case HOST_CONTROL_RESUME: return 2;
            case HOST_CONTROL_REMOTE_MONITOR: return 3;
            case HOST_CONTROL_REMOTE_INPUT: return 4;
            case HOST_CONTROL_DISCONNECT_MONITOR: return 5;
            case HOST_CONTROL_DISCONNECT_INPUT: return 6;
            case HOST_CONTROL_TERMINATE: return 7;
            default: return 0;
        }
    }

    public void setArtVersion(String artVersion) {
        this.artVersion = artVersion;
    }

    // Changes whenever the host's cover art changes; null if the host doesn't report it
    public String getArtVersion() {
        return this.artVersion;
    }

    public String getAppName() {
        return this.appName;
    }
    
    public int getAppId() {
        return this.appId;
    }

    public boolean isHdrSupported() {
        return this.hdrSupported;
    }
    
    public boolean isInitialized() {
        return this.initialized;
    }

    @Override
    public String toString() {
        StringBuilder str = new StringBuilder();
        str.append("Name: ").append(appName).append("\n");
        str.append("HDR Supported: ").append(hdrSupported ? "Yes" : "Unknown").append("\n");
        str.append("ID: ").append(appId).append("\n");
        return str.toString();
    }
}
