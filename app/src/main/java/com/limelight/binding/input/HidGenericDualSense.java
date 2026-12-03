package com.limelight.binding.input;

import android.view.KeyEvent;

/**
 * DualSense bound to hid-generic while the hid-playstation key layout is installed
 * (some Android 11 devices). The layout then mislabels the hid-generic axes and buttons:
 * the right stick arrives on LTRIGGER/RTRIGGER (0..1, centred at 0.5), the triggers on
 * Z/RZ (-1..1, idle -1) and the buttons on BTN_TRIGGER..BTN_BASE6 scan codes.
 * Pure helpers so the mapping can be unit tested; ControllerHandler applies them.
 */
final class HidGenericDualSense {
    static final int SONY_VID = 0x054c;
    static final int DUALSENSE_PID = 0x0ce6;
    // Detection is limited to Android 11 and older (Build.VERSION_CODES.S - 1), as in the source fix
    static final int LAST_AFFECTED_SDK = 30;

    private HidGenericDualSense() {}

    /**
     * hid-playstation sets no flat on its trigger axes and reports BTN_THUMBR; hid-generic
     * reports a flat on the axes the layout calls LTRIGGER/RTRIGGER and has no BTN_THUMBR.
     * Only the DualSense (054c:0ce6) is known to be affected; it must also expose Z and RZ.
     */
    static boolean matches(int sdkInt, int vendorId, int productId,
                           boolean hasTriggerAxes, float leftTriggerFlat,
                           boolean hasThumbR, boolean hasZAndRz) {
        return sdkInt <= LAST_AFFECTED_SDK &&
                vendorId == SONY_VID && productId == DUALSENSE_PID &&
                hasTriggerAxes && leftTriggerFlat != 0 &&
                !hasThumbR && hasZAndRz;
    }

    /** Android key code for a hid-generic DualSense button scan code, or -1 if none. */
    static int keyCodeForScanCode(int scanCode) {
        switch (scanCode) {
            case 0x130: return KeyEvent.KEYCODE_BUTTON_X;      // Square
            case 0x131: return KeyEvent.KEYCODE_BUTTON_A;      // Cross
            case 0x132: return KeyEvent.KEYCODE_BUTTON_B;      // Circle
            case 0x133: return KeyEvent.KEYCODE_BUTTON_Y;      // Triangle
            case 0x134: return KeyEvent.KEYCODE_BUTTON_L1;
            case 0x135: return KeyEvent.KEYCODE_BUTTON_R1;
            case 0x136: return KeyEvent.KEYCODE_BUTTON_L2;
            case 0x137: return KeyEvent.KEYCODE_BUTTON_R2;
            case 0x138: return KeyEvent.KEYCODE_BUTTON_SELECT; // Create
            case 0x139: return KeyEvent.KEYCODE_BUTTON_START;  // Options
            case 0x13A: return KeyEvent.KEYCODE_BUTTON_THUMBL;
            case 0x13B: return KeyEvent.KEYCODE_BUTTON_THUMBR;
            case 0x13C: return KeyEvent.KEYCODE_BUTTON_MODE;   // PS
            case 0x13D: return KeyEvent.KEYCODE_BUTTON_1;      // touchpad click
            default: return -1;
        }
    }

    /**
     * Right stick value from a 0..1 "trigger" axis. Android reports 0 until the axis is first
     * reported, while the stick rests at 0.5, so an axis that was never reported is centred.
     */
    static float stickValue(float raw, boolean axisReported) {
        return axisReported ? raw * 2 - 1 : 0;
    }
}
