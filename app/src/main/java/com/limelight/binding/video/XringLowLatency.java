package com.limelight.binding.video;

import java.util.Locale;

final class XringLowLatency {
    static final String BOOST = "vendor.xiaomi-hyperos.codec.boost.value";
    static final String IMMEDIATE_IDR = "vendor.x.vdec.idr-output-immediately.value";
    static final String DISABLE_VPP = "vendor.x.ext.vdec.vpp.disabled.value";

    private XringLowLatency() {}

    static boolean matches(int sdk, String name) {
        if (sdk < 30 || name == null) return false;
        String lower = name.toLowerCase(Locale.ROOT);
        return lower.startsWith("c2.xring.") && lower.endsWith(".decoder") &&
                lower.length() > "c2.xring..decoder".length();
    }

    static boolean useHints(boolean enabled, boolean vendorKeys, int attempt) {
        return enabled && vendorKeys && attempt == 0;
    }
}
