package com.limelight.binding.input.capture;

import android.view.InputDevice;
import android.view.MotionEvent;

import org.junit.Test;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class TouchpadCaptureTest {
    private static final int TABLET = InputDevice.SOURCE_TOUCHSCREEN | InputDevice.SOURCE_KEYBOARD |
            InputDevice.SOURCE_JOYSTICK | InputDevice.SOURCE_MOUSE | InputDevice.SOURCE_TOUCHPAD;

    @Test
    public void compositeTabletSurvivesCaptureSourceChange() {
        assertTrue(TouchpadCapture.isKeyboardTouchpad(TABLET));
        assertFalse(TouchpadCapture.needsRawContacts(TABLET, false, false));
        assertTrue(TouchpadCapture.isKeyboardTouchpad(InputDevice.SOURCE_TOUCHSCREEN |
                InputDevice.SOURCE_KEYBOARD | InputDevice.SOURCE_MOUSE_RELATIVE));
        assertFalse(TouchpadCapture.isKeyboardTouchpad(InputDevice.SOURCE_TOUCHSCREEN |
                InputDevice.SOURCE_KEYBOARD | InputDevice.SOURCE_MOUSE));
    }

    @Test
    public void unrelatedControllersAndMiceDoNotDisableGestures() {
        int pad = InputDevice.SOURCE_GAMEPAD | InputDevice.SOURCE_JOYSTICK;
        assertFalse(TouchpadCapture.needsRawContacts(pad, true, false));
        assertFalse(TouchpadCapture.needsRawContacts(pad | InputDevice.SOURCE_MOUSE, true, false));
        assertFalse(TouchpadCapture.needsRawContacts(InputDevice.SOURCE_MOUSE, false, false));
        assertFalse(TouchpadCapture.needsRawContacts(pad, true, true));
    }

    @Test
    public void rawContactsPreserveControllerTouchpadsAcrossModeChanges() {
        assertTrue(TouchpadCapture.needsRawContacts(TABLET, true, false));
        assertTrue(TouchpadCapture.needsRawContacts(TABLET | InputDevice.SOURCE_GAMEPAD, false, false));
        assertTrue(TouchpadCapture.needsRawContacts(InputDevice.SOURCE_MOUSE, false, true));
        assertTrue(TouchpadCapture.needsRawContacts(InputDevice.SOURCE_MOUSE_RELATIVE, false, true));
        assertTrue(TouchpadCapture.needsRawContacts(InputDevice.SOURCE_TOUCHPAD, false, true));
    }

    @Test
    public void capturedFingerUsesTheMousePathOnlyOnAndroid17() {
        int relative = InputDevice.SOURCE_MOUSE_RELATIVE;
        int finger = MotionEvent.TOOL_TYPE_FINGER;
        assertTrue(TouchpadCapture.hasRelativeAxes(37, relative, finger, true));
        assertFalse(TouchpadCapture.hasRelativeAxes(36, relative, finger, true));
        assertFalse(TouchpadCapture.hasRelativeAxes(37, relative, finger, false));
        assertFalse(TouchpadCapture.hasRelativeAxes(37, InputDevice.SOURCE_TOUCHSCREEN, finger, true));
        assertTrue(TouchpadCapture.hasRelativeAxes(36, relative, MotionEvent.TOOL_TYPE_MOUSE, true));
        assertTrue(TouchpadCapture.hasRelativeAxes(36, InputDevice.SOURCE_TOUCHPAD, finger, true));
    }
}
