package com.limelight.binding.input;

import static org.junit.Assert.assertEquals;

import com.limelight.nvstream.jni.MoonBridge;

import org.junit.Test;

public class ControllerModelTest {
    @Test
    public void wireValuesMatchSunshine() {
        // platf::gamepad_model_t in SunshineStream/Sunshine src/platform/common.h
        assertEquals(0, MoonBridge.LI_CMODEL_UNSPECIFIED);
        assertEquals(1, MoonBridge.LI_CMODEL_XBOX_360);
        assertEquals(2, MoonBridge.LI_CMODEL_XBOX_ONE);
        assertEquals(3, MoonBridge.LI_CMODEL_XBOX_SERIES);
        assertEquals(4, MoonBridge.LI_CMODEL_DUALSHOCK4);
        assertEquals(5, MoonBridge.LI_CMODEL_DUALSENSE);
        assertEquals(6, MoonBridge.LI_CMODEL_SWITCH_PRO);
    }

    @Test
    public void packsMatchingModels() {
        assertEquals(0x11, ControllerModel.pack(MoonBridge.LI_CTYPE_XBOX, MoonBridge.LI_CMODEL_XBOX_360));
        assertEquals(0x21, ControllerModel.pack(MoonBridge.LI_CTYPE_XBOX, MoonBridge.LI_CMODEL_XBOX_ONE));
        assertEquals(0x31, ControllerModel.pack(MoonBridge.LI_CTYPE_XBOX, MoonBridge.LI_CMODEL_XBOX_SERIES));
        assertEquals(0x42, ControllerModel.pack(MoonBridge.LI_CTYPE_PS, MoonBridge.LI_CMODEL_DUALSHOCK4));
        assertEquals(0x52, ControllerModel.pack(MoonBridge.LI_CTYPE_PS, MoonBridge.LI_CMODEL_DUALSENSE));
        assertEquals(0x63, ControllerModel.pack(MoonBridge.LI_CTYPE_NINTENDO, MoonBridge.LI_CMODEL_SWITCH_PRO));
        assertEquals(5, ControllerModel.modelOf(ControllerModel.pack(MoonBridge.LI_CTYPE_PS, MoonBridge.LI_CMODEL_DUALSENSE)));
    }

    @Test
    public void unspecifiedOrContradictoryModelIsPlainFamily() {
        assertEquals(MoonBridge.LI_CTYPE_XBOX, ControllerModel.pack(MoonBridge.LI_CTYPE_XBOX, MoonBridge.LI_CMODEL_UNSPECIFIED));
        assertEquals(MoonBridge.LI_CTYPE_STEAM, ControllerModel.pack(MoonBridge.LI_CTYPE_STEAM, MoonBridge.LI_CMODEL_UNSPECIFIED));
        // An Xbox pad reported as unknown (emulated motion sensors) must not carry an Xbox model
        assertEquals(MoonBridge.LI_CTYPE_UNKNOWN, ControllerModel.pack(MoonBridge.LI_CTYPE_UNKNOWN, MoonBridge.LI_CMODEL_XBOX_SERIES));
        assertEquals(MoonBridge.LI_CTYPE_PS, ControllerModel.pack(MoonBridge.LI_CTYPE_PS, MoonBridge.LI_CMODEL_SWITCH_PRO));
        assertEquals(MoonBridge.LI_CTYPE_NINTENDO, ControllerModel.pack(MoonBridge.LI_CTYPE_NINTENDO, (byte) 7));
        assertEquals(0, ControllerModel.modelOf(MoonBridge.LI_CTYPE_PS));
    }
}
