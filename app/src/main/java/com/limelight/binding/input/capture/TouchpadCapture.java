package com.limelight.binding.input.capture;

import android.view.InputDevice;
import android.view.MotionEvent;

// Pointer capture applies to the entire window, including any attached controller.
final class TouchpadCapture {
    private static boolean supports(int sources, int source) {
        return (sources & source) == source;
    }

    static boolean isKeyboardTouchpad(int sources) {
        // Some detachable keyboards also advertise a touchscreen and joystick.
        // Require an actual touchpad to exclude Samsung's sec_touchpad device.
        return supports(sources, InputDevice.SOURCE_KEYBOARD) &&
                (supports(sources, InputDevice.SOURCE_TOUCHPAD) ||
                        supports(sources, InputDevice.SOURCE_MOUSE_RELATIVE));
    }

    static boolean needsRawContacts(int sources, boolean hasStick, boolean playStation) {
        // Before capture, a controller touchpad can appear as a mouse. Some
        // PlayStation controllers expose it as a separate input device.
        if (supports(sources, InputDevice.SOURCE_TOUCHPAD)) {
            return supports(sources, InputDevice.SOURCE_GAMEPAD) || hasStick || playStation;
        }
        return playStation && (supports(sources, InputDevice.SOURCE_MOUSE) ||
                supports(sources, InputDevice.SOURCE_MOUSE_RELATIVE));
    }

    static boolean hasRelativeAxes(int sdk, int source, int tool, boolean captured) {
        if (source == InputDevice.SOURCE_MOUSE_RELATIVE) {
            return tool == MotionEvent.TOOL_TYPE_MOUSE ||
                    (sdk >= 37 && captured && tool == MotionEvent.TOOL_TYPE_FINGER);
        }
        return source == InputDevice.SOURCE_TOUCHPAD && captured;
    }
}
