package com.limelight.nvstream;

import android.content.Context;
import android.net.ConnectivityManager;
import android.net.LinkAddress;
import android.net.LinkProperties;
import android.net.Network;
import android.net.NetworkCapabilities;

import java.io.BufferedReader;
import java.io.FileReader;
import java.io.IOException;
import java.net.DatagramSocket;
import java.net.InetAddress;

/**
 * The OS-reported speed of the wired (Ethernet) link this device routes to a host over, as
 * Moonlight Qt's NetworkBuffers::routedWiredLinkMbps(): sent to PyroWave hosts as the
 * pyrowaveLinkMbps pacing hint and used to bound link calibration.
 */
public final class WiredLinkSpeed {
    private WiredLinkSpeed() {}

    /**
     * Link speed in Mbps of the full-duplex Ethernet interface the route to host leaves from,
     * or 0 when it isn't Ethernet or the OS doesn't report its speed. Sends nothing, but reads
     * sysfs: call it off the main thread.
     */
    public static int routedWiredLinkMbps(Context context, InetAddress host) {
        if (host == null) {
            return 0;
        }
        InetAddress source;
        try (DatagramSocket route = new DatagramSocket()) {
            // Connecting a UDP socket only selects the route; nothing is sent
            route.connect(host, 9);
            source = route.getLocalAddress();
        } catch (IOException | RuntimeException e) {
            return 0;
        }
        if (source == null || source.isAnyLocalAddress()) {
            return 0;
        }

        ConnectivityManager connMgr = (ConnectivityManager) context.getSystemService(Context.CONNECTIVITY_SERVICE);
        if (connMgr == null) {
            return 0;
        }
        for (Network network : connMgr.getAllNetworks()) {
            LinkProperties properties = connMgr.getLinkProperties(network);
            if (properties == null || properties.getInterfaceName() == null) {
                continue;
            }
            boolean ownsSource = false;
            for (LinkAddress address : properties.getLinkAddresses()) {
                if (source.equals(address.getAddress())) {
                    ownsSource = true;
                    break;
                }
            }
            if (!ownsSource) {
                continue;
            }
            NetworkCapabilities capabilities = connMgr.getNetworkCapabilities(network);
            if (capabilities == null || !capabilities.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) ||
                    capabilities.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) {
                return 0;
            }
            String path = "/sys/class/net/" + properties.getInterfaceName();
            if (!"full".equals(readLine(path + "/duplex"))) {
                return 0;
            }
            try {
                int mbps = Integer.parseInt(readLine(path + "/speed"));
                return Math.max(mbps, 0);
            } catch (NumberFormatException e) {
                return 0;
            }
        }
        return 0;
    }

    private static String readLine(String path) {
        try (BufferedReader reader = new BufferedReader(new FileReader(path))) {
            String line = reader.readLine();
            return line != null ? line.trim() : "";
        } catch (IOException | SecurityException e) {
            // Unreadable (missing, or not allowed for apps): the speed stays unknown
            return "";
        }
    }
}
