package com.limelight.nvstream.wol;

import android.content.Context;
import android.content.SharedPreferences;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * "Other wake addresses": MAC addresses the user adds for a PC (the PC's other network adapters),
 * woken along with the MAC the host reports in serverinfo. Client-side only, kept in their own
 * preferences file keyed by the PC's UUID. Same rules as Qt (wakeaddresses.h) and iOS (WakeAddresses.m).
 */
public final class WakeAddresses {
    static final String PREFS = "wake_addresses";
    /** A PC has a few adapters; more than this is a typing mistake. */
    public static final int MAX_MACS = 8;

    private static final Pattern SEPARATORS = Pattern.compile("[\\s,;]+");
    private static final Pattern SEPARATED = Pattern.compile("(?i)[0-9a-f]{2}([:-])[0-9a-f]{2}(\\1[0-9a-f]{2}){4}");
    private static final Pattern BARE = Pattern.compile("(?i)[0-9a-f]{12}");
    private static final String ZERO = "00:00:00:00:00:00";

    private final SharedPreferences prefs;

    public WakeAddresses(Context context) {
        this(context.getSharedPreferences(PREFS, Context.MODE_PRIVATE));
    }

    WakeAddresses(SharedPreferences prefs) {
        this.prefs = prefs;
    }

    /** The MACs the user added for the PC, lowercase and colon-separated. */
    public synchronized List<String> load(String uuid) {
        if (uuid == null) {
            return new ArrayList<>();
        }
        return decode(prefs.getString(uuid, null));
    }

    /** Keeps the user's MACs for the PC (already checked by {@link #parse}); an empty list removes them. */
    public synchronized void store(String uuid, List<String> macs) {
        if (macs.isEmpty()) {
            prefs.edit().remove(uuid).apply();
        }
        else {
            prefs.edit().putString(uuid, encode(macs)).apply();
        }
    }

    /** Drops the MACs of a removed PC. */
    public synchronized void forget(String uuid) {
        prefs.edit().remove(uuid).apply();
    }

    /**
     * The MACs typed for a PC, separated by spaces, lines, commas or semicolons, as
     * {@code 00:11:22:33:44:55}, {@code 00-11-22-33-44-55} or {@code 001122334455}; each once.
     * Null when one of them is not a MAC address, is all zeros, or there are more than {@link #MAX_MACS}.
     */
    public static List<String> parse(String text) {
        List<String> macs = new ArrayList<>();
        for (String token : SEPARATORS.split(text.trim())) {
            if (token.isEmpty()) {
                continue;
            }
            String mac;
            if (SEPARATED.matcher(token).matches()) {
                mac = token.replace('-', ':').toLowerCase(Locale.ROOT);
            }
            else if (BARE.matcher(token).matches()) {
                mac = token.replaceAll("(..)(?!$)", "$1:").toLowerCase(Locale.ROOT);
            }
            else {
                return null;
            }
            if (mac.equals(ZERO)) {
                return null;
            }
            if (macs.contains(mac)) {
                continue;
            }
            if (macs.size() >= MAX_MACS) {
                return null;
            }
            macs.add(mac);
        }
        return macs;
    }

    /** Every MAC to wake: the host-reported one first (if any), then the user's own, each once. */
    public static List<String> allMacs(String hostMac, List<String> extra) {
        List<String> macs = new ArrayList<>();
        if (hostMac != null) {
            List<String> host = parse(hostMac);
            if (host != null && host.size() == 1) {
                macs.add(host.get(0));
            }
        }
        for (String mac : extra) {
            if (!macs.contains(mac)) {
                macs.add(mac);
            }
        }
        return macs;
    }

    static String encode(List<String> macs) {
        return toText(macs, ",");
    }

    /** The stored form back; a damaged value is read as far as it is valid, never thrown on. */
    static List<String> decode(String stored) {
        if (stored == null) {
            return new ArrayList<>();
        }
        List<String> macs = new ArrayList<>();
        for (String entry : stored.split(",")) {
            List<String> parsed = parse(entry);
            if (parsed != null && parsed.size() == 1 && !macs.contains(parsed.get(0)) && macs.size() < MAX_MACS) {
                macs.add(parsed.get(0));
            }
        }
        return macs;
    }

    /** The MACs joined by a separator, for the edit box and the details text. */
    public static String toText(List<String> macs, String separator) {
        StringBuilder sb = new StringBuilder();
        for (String mac : macs) {
            if (sb.length() > 0) {
                sb.append(separator);
            }
            sb.append(mac);
        }
        return sb.toString();
    }
}
