package com.limelight.binding.input;

import com.limelight.nvstream.jni.MoonBridge;

/**
 * Controller model in the arrival event (SunshineStream/Sunshine#6251): a host that advertises
 * LI_FF_CONTROLLER_MODEL emulates the matching model in automatic mode. moonlight-common-c strips
 * the model again for every other host, so the packed type is safe to send unconditionally.
 * Pure helper (no JNI), unit-tested in ControllerModelTest.
 */
public final class ControllerModel {
    private ControllerModel() {}

    /**
     * The arrival type byte: family (LI_CTYPE_*) in the low nibble, model (LI_CMODEL_*) in the high
     * nibble. The host matches a model only together with its family, so a model that contradicts the
     * family (e.g. an Xbox pad reported as LI_CTYPE_UNKNOWN for emulated motion) is left out.
     */
    public static byte pack(byte family, byte model) {
        boolean matches;
        switch (model) {
            case MoonBridge.LI_CMODEL_XBOX_360:
            case MoonBridge.LI_CMODEL_XBOX_ONE:
            case MoonBridge.LI_CMODEL_XBOX_SERIES:
                matches = family == MoonBridge.LI_CTYPE_XBOX;
                break;
            case MoonBridge.LI_CMODEL_DUALSHOCK4:
            case MoonBridge.LI_CMODEL_DUALSENSE:
                matches = family == MoonBridge.LI_CTYPE_PS;
                break;
            case MoonBridge.LI_CMODEL_SWITCH_PRO:
                matches = family == MoonBridge.LI_CTYPE_NINTENDO;
                break;
            default:
                matches = false;
                break;
        }
        return matches ? (byte) ((family & 0x0F) | (model << 4)) : family;
    }

    /** LI_CMODEL_* carried by a packed arrival type. */
    public static int modelOf(byte arrivalType) {
        return (arrivalType >> 4) & 0x0F;
    }
}
