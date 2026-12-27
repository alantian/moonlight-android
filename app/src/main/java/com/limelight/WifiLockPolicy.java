package com.limelight;

import android.net.wifi.ScanResult;
import android.net.wifi.WifiInfo;
import android.net.wifi.WifiManager;
import android.os.Build;

final class WifiLockPolicy {
    private WifiLockPolicy() {}

    // On some Wi-Fi 7 multi-link connections, turning on low latency mode
    // interrupts traffic long enough for RTSP setup to time out.
    static boolean isWifi7(WifiManager manager) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
            return false;
        }
        try {
            WifiInfo info = manager.getConnectionInfo();
            return info != null && isWifi7Standard(info.getWifiStandard());
        } catch (SecurityException e) {
            // Keep the usual lock behavior if the current link type is unavailable.
            return false;
        }
    }

    static boolean isWifi7Standard(int standard) {
        return standard == ScanResult.WIFI_STANDARD_11BE;
    }
}
