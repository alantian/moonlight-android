package com.limelight.binding.input.driver;

import com.limelight.nvstream.jni.MoonBridge;
import org.junit.Test;
import java.nio.ByteBuffer;
import static org.junit.Assert.*;

public class ReceiverBatteryTest {
    private static ByteBuffer status(int status) {
        return ByteBuffer.wrap(new byte[]{3, 0, 42, 1, (byte)status}, 1, 4);
    }

    @Test public void onlyComplete8BitDoReceiverReportsAreAccepted() {
        XboxOneController.ReceiverBattery b = new XboxOneController.ReceiverBattery();
        assertFalse(b.update(0x045e, status(0x94)));
        assertFalse(b.update(0x2dc8, ByteBuffer.allocate(3)));
        assertFalse(b.update(0x2dc8, ByteBuffer.wrap(new byte[]{0,0,2,(byte)0x94})));
        assertFalse(b.update(0x2dc8, status(0x80)));
        assertTrue(b.update(0x2dc8, status(0x94)));
        assertEquals(MoonBridge.LI_BATTERY_STATE_CHARGING, b.state);
        assertEquals(10, b.percentage);
        assertFalse(b.update(0x2dc8, status(0x94)));
        assertFalse(b.update(0x2dc8, status(0x14)));
        assertTrue(b.update(0x2dc8, status(0x94)));
        assertTrue(b.update(0x2dc8, status(0x87)));
        assertEquals(MoonBridge.LI_BATTERY_STATE_DISCHARGING, b.state);
        assertEquals(100, b.percentage);
    }
}
