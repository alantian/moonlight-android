package com.limelight.utils;

import android.content.Context;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.NetworkInfo;
import android.os.Build;

import java.util.ArrayList;
import java.util.List;

public class NetHelper {
    public static boolean isActiveNetworkVpn(Context context) {
        ConnectivityManager connMgr = (ConnectivityManager) context.getSystemService(Context.CONNECTIVITY_SERVICE);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            Network activeNetwork = connMgr.getActiveNetwork();
            if (activeNetwork != null) {
                NetworkCapabilities netCaps = connMgr.getNetworkCapabilities(activeNetwork);
                if (netCaps != null) {
                    return netCaps.hasTransport(NetworkCapabilities.TRANSPORT_VPN) ||
                            !netCaps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN);
                }
            }
        }
        else {
            NetworkInfo activeNetworkInfo = connMgr.getActiveNetworkInfo();
            if (activeNetworkInfo != null) {
                return activeNetworkInfo.getType() == ConnectivityManager.TYPE_VPN;
            }
        }

        return false;
    }

    // The capabilities of a network that matter for the metered check
    static class NetworkFlags {
        final boolean vpn, wifi, ethernet, cellular;
        final boolean notVpn, internet, notMetered;

        NetworkFlags(boolean vpn, boolean wifi, boolean ethernet, boolean cellular,
                     boolean notVpn, boolean internet, boolean notMetered) {
            this.vpn = vpn;
            this.wifi = wifi;
            this.ethernet = ethernet;
            this.cellular = cellular;
            this.notVpn = notVpn;
            this.internet = internet;
            this.notMetered = notMetered;
        }

        static NetworkFlags from(NetworkCapabilities caps) {
            return new NetworkFlags(caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN),
                    caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI),
                    caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET),
                    caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR),
                    caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN),
                    caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET),
                    caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED));
        }

        boolean hasTransport(int transport) {
            switch (transport) {
                case NetworkCapabilities.TRANSPORT_WIFI:
                    return wifi;
                case NetworkCapabilities.TRANSPORT_ETHERNET:
                    return ethernet;
                default:
                    return false;
            }
        }
    }

    // Returns the transport (Wi-Fi or Ethernet) a VPN runs over, or -1 if the active
    // network isn't a VPN or its uplink is unknown, cellular or ambiguous.
    static int vpnUnderlyingTransport(NetworkFlags active, int legacyActiveType) {
        if (active == null || !active.vpn || active.cellular) {
            return -1;
        }
        else if (active.wifi && active.ethernet) {
            // A VPN over several networks has no single known uplink
            return -1;
        }
        else if (active.wifi) {
            return NetworkCapabilities.TRANSPORT_WIFI;
        }
        else if (active.ethernet) {
            return NetworkCapabilities.TRANSPORT_ETHERNET;
        }

        // Older VPNs may only report TRANSPORT_VPN, but the legacy
        // NetworkInfo of the active network is that of the underlying network.
        switch (legacyActiveType) {
            case ConnectivityManager.TYPE_WIFI:
                return NetworkCapabilities.TRANSPORT_WIFI;
            case ConnectivityManager.TYPE_ETHERNET:
                return NetworkCapabilities.TRANSPORT_ETHERNET;
            default:
                return -1;
        }
    }

    // Decides whether a metered active network is really metered. Since Android 10, a VPN
    // is metered unless the VPN app calls setMetered(false), even over unmetered Wi-Fi.
    // In that case the underlying networks decide. Anything ambiguous stays metered.
    static boolean isMetered(boolean activeMetered, NetworkFlags active, int legacyActiveType,
                             List<NetworkFlags> allNetworks) {
        if (!activeMetered) {
            return false;
        }

        int transport = vpnUnderlyingTransport(active, legacyActiveType);
        if (transport < 0) {
            return true;
        }

        boolean foundUnderlyingNetwork = false;
        for (NetworkFlags network : allNetworks) {
            if (network == null || !network.hasTransport(transport) || !network.notVpn || !network.internet) {
                continue;
            }

            // Another matching network (e.g. a second Wi-Fi connection) that is metered
            // could be the one the VPN uses, so we must assume it is.
            if (!network.notMetered) {
                return true;
            }
            foundUnderlyingNetwork = true;
        }

        return !foundUnderlyingNetwork;
    }

    // Like ConnectivityManager.isActiveNetworkMetered(), except that a VPN
    // running over an unmetered Wi-Fi or Ethernet network is not metered.
    @SuppressWarnings("deprecation")
    public static boolean isActiveNetworkMetered(Context context) {
        ConnectivityManager connMgr = (ConnectivityManager) context.getSystemService(Context.CONNECTIVITY_SERVICE);
        if (!connMgr.isActiveNetworkMetered()) {
            return false;
        }
        else if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) {
            return true;
        }

        Network activeNetwork = connMgr.getActiveNetwork();
        if (activeNetwork == null) {
            return true;
        }

        NetworkFlags active = getNetworkFlags(connMgr, activeNetwork);
        int legacyActiveType = getLegacyActiveType(connMgr);

        List<NetworkFlags> allNetworks = new ArrayList<>();
        for (Network network : connMgr.getAllNetworks()) {
            allNetworks.add(getNetworkFlags(connMgr, network));
        }

        if (isMetered(true, active, legacyActiveType, allNetworks)) {
            return true;
        }

        // Stay conservative if the VPN switched networks while we were looking
        return !activeNetwork.equals(connMgr.getActiveNetwork()) ||
                vpnUnderlyingTransport(getNetworkFlags(connMgr, activeNetwork), getLegacyActiveType(connMgr)) !=
                        vpnUnderlyingTransport(active, legacyActiveType);
    }

    private static NetworkFlags getNetworkFlags(ConnectivityManager connMgr, Network network) {
        NetworkCapabilities caps = connMgr.getNetworkCapabilities(network);
        return caps != null ? NetworkFlags.from(caps) : null;
    }

    @SuppressWarnings("deprecation")
    private static int getLegacyActiveType(ConnectivityManager connMgr) {
        NetworkInfo activeNetworkInfo = connMgr.getActiveNetworkInfo();
        if (activeNetworkInfo != null && activeNetworkInfo.isConnected()) {
            return activeNetworkInfo.getType();
        }
        return -1;
    }
}
