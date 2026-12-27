package com.limelight;

import android.net.wifi.ScanResult;
import org.junit.Test;
import static org.junit.Assert.*;

public class WifiLockPolicyTest {
    @Test public void onlySkipLowLatencyForConfirmedWifi7() {
        assertTrue(WifiLockPolicy.isWifi7Standard(ScanResult.WIFI_STANDARD_11BE));
        assertFalse(WifiLockPolicy.isWifi7Standard(ScanResult.WIFI_STANDARD_11AX));
        assertFalse(WifiLockPolicy.isWifi7Standard(ScanResult.WIFI_STANDARD_UNKNOWN));
        assertFalse(WifiLockPolicy.isWifi7Standard(Integer.MAX_VALUE));
    }
}
