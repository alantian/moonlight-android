package com.limelight.binding.input;

import android.view.InputDevice;
import android.view.MotionEvent;
import com.limelight.nvstream.jni.MoonBridge;
import org.junit.Test;
import static org.junit.Assert.*;

public class TouchpadLifecycleTest {
    @Test
    public void touchpadTracksContactsByIdAcrossMultiFingerGestures() {
        int pointers = ControllerHandler.updateTouchpadPointers(0, MoonBridge.LI_TOUCH_EVENT_DOWN, 3, 0);
        pointers = ControllerHandler.updateTouchpadPointers(pointers, MoonBridge.LI_TOUCH_EVENT_DOWN, 31, 0);
        assertEquals((1 << 3) | (1 << 31), pointers);
        pointers = ControllerHandler.updateTouchpadPointers(pointers, MoonBridge.LI_TOUCH_EVENT_UP, 3, 0);
        assertEquals(1 << 31, pointers);
        pointers = ControllerHandler.updateTouchpadPointers(pointers, MoonBridge.LI_TOUCH_EVENT_CANCEL, 31, 0);
        assertEquals(0, pointers);
    }

    @Test
    public void touchpadCancelClearsAllContactsAndLateMovesCannotReactivateThem() {
        int pointers = ControllerHandler.updateTouchpadPointers(3, MoonBridge.LI_TOUCH_EVENT_CANCEL_ALL, 0, 0);
        assertEquals(0, pointers);
        assertEquals(0, ControllerHandler.updateTouchpadPointers(pointers, MoonBridge.LI_TOUCH_EVENT_MOVE, 1, 0));
        assertEquals(0, ControllerHandler.updateTouchpadPointers(pointers, MoonBridge.LI_TOUCH_EVENT_UP, 1, 0));
    }

    @Test
    public void failedTouchPacketsDoNotChangeTrackedContacts() {
        assertEquals(0, ControllerHandler.updateTouchpadPointers(0, MoonBridge.LI_TOUCH_EVENT_DOWN,
                1, MoonBridge.LI_ERR_UNSUPPORTED));
        assertEquals(3, ControllerHandler.updateTouchpadPointers(3, MoonBridge.LI_TOUCH_EVENT_UP, 1, -1));
        assertEquals(3, ControllerHandler.updateTouchpadPointers(3, MoonBridge.LI_TOUCH_EVENT_CANCEL_ALL, 0, -1));
    }

    @Test
    public void firstTouchCanRegisterGamepadUnlessSwipesControlMouse() {
        assertTrue(ControllerHandler.canStartGamepadFromTouchpad(
                InputDevice.SOURCE_TOUCHPAD, MotionEvent.ACTION_DOWN, false));
        assertFalse(ControllerHandler.canStartGamepadFromTouchpad(
                InputDevice.SOURCE_TOUCHPAD, MotionEvent.ACTION_DOWN, true));
        assertTrue(ControllerHandler.canStartGamepadFromTouchpad(
                InputDevice.SOURCE_TOUCHPAD, MotionEvent.ACTION_BUTTON_PRESS, true));
    }

    @Test
    public void mouseAndStaleTouchEventsCannotCreateGamepads() {
        assertFalse(ControllerHandler.canStartGamepadFromTouchpad(
                InputDevice.SOURCE_MOUSE, MotionEvent.ACTION_DOWN, false));
        assertFalse(ControllerHandler.canStartGamepadFromTouchpad(
                InputDevice.SOURCE_MOUSE_RELATIVE, MotionEvent.ACTION_MOVE, false));
        assertFalse(ControllerHandler.canStartGamepadFromTouchpad(
                InputDevice.SOURCE_TOUCHPAD, MotionEvent.ACTION_CANCEL, false));
    }
}
