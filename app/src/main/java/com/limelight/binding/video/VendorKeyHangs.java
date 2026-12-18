package com.limelight.binding.video;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Build;

import com.limelight.BuildConfig;
import com.limelight.LimeLog;

/**
 * Decoders that took no input with their vendor low-latency keys, also after a reset, and then ran
 * well without them: later streams start such a decoder without the keys (ported from
 * RamazanKara/nightjar). One record per decoder name and MIME type, in a preferences file of its
 * own, for one app version on one system build: an update of either drops every record, so the
 * keys are tried again once the keys we send or the decoder may have changed.
 */
final class VendorKeyHangs {
    static final String PREFS = "vendor-key-hangs";
    static final String STAMP = "stamp";

    private VendorKeyHangs() {}

    /** The record's name: the decoder and the MIME type it decodes. */
    static String key(String decoderName, String mimeType) {
        return decoderName + "|" + mimeType;
    }

    /** What the records hold for: this app version on this system build. */
    static String stamp() {
        return BuildConfig.VERSION_CODE + "|" + Build.FINGERPRINT;
    }

    /** The keys the decoder of this key took no input with in an earlier stream, or null without a record. */
    static String recorded(Context context, String key) {
        try {
            return prefs(context).getString(key, null);
        } catch (RuntimeException e) {
            // A record is only an optimization: start with the keys
            LimeLog.warning("Vendor key hang records unreadable: " + e);
            return null;
        }
    }

    /** Records that the decoder of this key took no input with these keys and ran well without them. */
    static void record(Context context, String key, String keys) {
        try {
            prefs(context).edit().putString(key, keys).apply();
        } catch (RuntimeException e) {
            LimeLog.warning("Vendor key hang record not saved: " + e);
        }
    }

    private static SharedPreferences prefs(Context context) {
        SharedPreferences prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        String stamp = stamp();
        String stored = prefs.getString(STAMP, null);
        if (!stamp.equals(stored)) {
            if (prefs.getAll().size() > (stored == null ? 0 : 1)) {
                LimeLog.info("Decoders that took no input with their vendor low-latency keys get them again" +
                        " after an app or system update");
            }
            prefs.edit().clear().putString(STAMP, stamp).apply();
        }
        return prefs;
    }
}
