package com.limelight.binding.input;

import static org.junit.Assert.assertEquals;

import com.limelight.utils.Vector2d;

import org.junit.Test;

// "Stick outer dead zone" and "Trigger dead zone": the same rules and vectors as the Qt client's
// tests/deadzone (and iOS ControllerSupport)
public class DeadzoneShapingTest {
    private static Vector2d outer(float x, float y, float outer) {
        Vector2d v = new Vector2d();
        v.initialize(x, y);
        ControllerHandler.applyStickOuterDeadzone(v, outer);
        return v;
    }

    @Test
    public void innerStickRadiusAllowsZero() {
        assertEquals(0, ControllerHandler.innerStickRadius(0), 0);
        assertEquals(0.07, ControllerHandler.innerStickRadius(7), 0);
        assertEquals(0, ControllerHandler.innerStickRadius(-1), 0);
    }

    @Test
    public void stickOffIsUnchanged() {
        Vector2d v = outer(0.3f, -0.4f, 0f);
        assertEquals(0.3f, v.getX(), 0);
        assertEquals(-0.4f, v.getY(), 0);
    }

    @Test
    public void stickSaturatesBeforeTheEdgeAndKeepsTheDirection() {
        Vector2d full = outer(0.8f, 0f, 0.2f);
        assertEquals(1f, full.getX(), 1e-5);
        Vector2d half = outer(0.4f, 0f, 0.2f);
        assertEquals(0.5f, half.getX(), 1e-5);
        Vector2d diag = outer(0.48f, -0.64f, 0.2f);
        assertEquals(0.6f, diag.getX(), 1e-5);
        assertEquals(-0.8f, diag.getY(), 1e-5);
    }

    @Test
    public void stickCentreAndFullTravelPassThrough() {
        Vector2d centre = outer(0f, 0f, 0.3f);
        assertEquals(0f, centre.getX(), 0);
        // Square gate corner: magnitude above 1 stays as it is
        Vector2d corner = outer(1f, 1f, 0.3f);
        assertEquals(1f, corner.getX(), 0);
        assertEquals(1f, corner.getY(), 0);
        // Clamped to 50 %
        Vector2d clamped = outer(0.5f, 0f, 0.8f);
        assertEquals(1f, clamped.getX(), 1e-5);
    }

    @Test
    public void automaticTriggerPassesRawAboveTheDeadzone() {
        assertEquals(0f, ControllerHandler.applyTriggerDeadzone(0.13f, 0.13f, false), 0);
        assertEquals(0.5f, ControllerHandler.applyTriggerDeadzone(0.5f, 0.13f, false), 0);
        assertEquals(1f, ControllerHandler.applyTriggerDeadzone(1f, 0.13f, false), 0);
    }

    @Test
    public void setTriggerDeadzoneRescales() {
        assertEquals(0f, ControllerHandler.applyTriggerDeadzone(0.1f, 0.1f, true), 0);
        assertEquals(0.5f, ControllerHandler.applyTriggerDeadzone(0.55f, 0.1f, true), 1e-5);
        assertEquals(1f, ControllerHandler.applyTriggerDeadzone(1f, 0.1f, true), 1e-6);
        // 0 % sends every press raw and drops negative noise
        assertEquals(0.004f, ControllerHandler.applyTriggerDeadzone(0.004f, 0f, true), 1e-7);
        assertEquals(0f, ControllerHandler.applyTriggerDeadzone(-0.01f, 0f, true), 0);
    }
}
