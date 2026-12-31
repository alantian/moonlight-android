package com.limelight.nvstream;

import android.net.ConnectivityManager;
import android.net.IpPrefix;
import android.net.LinkProperties;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.os.Build;

import java.io.IOException;
import java.net.DatagramSocket;
import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.InterfaceAddress;
import java.net.NetworkInterface;

public final class HostRoute {
    // Some routers announce 1492 (PPPoE) on a plain LAN, and a 1392-byte video packet with its headers still fits.
    private static final int FULL_MTU = 1492;

    private HostRoute() {}

    public static final class Path {
        public final NetworkInterface device;
        private final InetAddress local;

        private Path(NetworkInterface device, InetAddress local) {
            this.device = device;
            this.local = local;
        }

        public boolean isOnLink(InetAddress host) {
            for (InterfaceAddress address : device.getInterfaceAddresses()) {
                if (local.equals(address.getAddress()) && sameSubnet(local, address.getNetworkPrefixLength(), host)) {
                    return true;
                }
            }
            return false;
        }
    }

    // Connecting a datagram socket selects the route without sending a packet.
    public static Path to(InetAddress host, int port) {
        try (DatagramSocket socket = new DatagramSocket()) {
            socket.connect(new InetSocketAddress(host, port));
            InetAddress local = socket.getLocalAddress();
            if (local == null || local.isAnyLocalAddress()) return null;
            NetworkInterface device = NetworkInterface.getByInetAddress(local);
            return device == null ? null : new Path(device, local);
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }

    // null asks the caller to retain its previous active-network fallback. AUTO is
    // different: the selected interface is known, so ignore unrelated VPNs.
    public static Integer selectedLocation(ConnectivityManager manager, InetAddress host, int port) {
        if (isNat64(host)) return StreamConfiguration.STREAM_CFG_REMOTE;
        Path path = to(host, port);
        if (path == null) return null;
        try {
            String name = path.device.getName();
            if (isTunnelName(name) || path.device.isPointToPoint()) {
                return StreamConfiguration.STREAM_CFG_REMOTE;
            }
            int mtu = path.device.getMTU();
            if (mtu > 0 && mtu < FULL_MTU) return StreamConfiguration.STREAM_CFG_REMOTE;
            if (manager != null) {
                for (Network network : manager.getAllNetworks()) {
                    LinkProperties link = manager.getLinkProperties(network);
                    if (link == null || !name.equals(link.getInterfaceName())) continue;
                    NetworkCapabilities caps = manager.getNetworkCapabilities(network);
                    if (caps != null && (caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN) ||
                            caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) ||
                            !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN))) {
                        return StreamConfiguration.STREAM_CFG_REMOTE;
                    }
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                        IpPrefix nat64 = link.getNat64Prefix();
                        if (nat64 != null && nat64.contains(host)) return StreamConfiguration.STREAM_CFG_REMOTE;
                    }
                }
            }
            return location(host, true, mtu, false, path.isOnLink(host));
        } catch (IOException | RuntimeException ignored) {
            return null;
        }
    }

    // Unlike a stream, the probe never enters common-c. Mirror its AUTO address caps.
    public static int probePacketSize(InetAddress host, int location) {
        if (isNat64(host) || location == StreamConfiguration.STREAM_CFG_REMOTE) return 1024;
        if (location == StreamConfiguration.STREAM_CFG_LOCAL || host == null ||
                host.isSiteLocalAddress() || host.isLinkLocalAddress()) return 1392;
        if (host instanceof Inet6Address) {
            return (host.getAddress()[0] & 0xfe) == 0xfc ? 1392 : 1184;
        }
        return 1024;
    }

    public static int location(InetAddress host, boolean routeKnown, int mtu, boolean remoteInterface, boolean onLink) {
        if (isNat64(host)) return StreamConfiguration.STREAM_CFG_REMOTE;
        if (!routeKnown) return StreamConfiguration.STREAM_CFG_AUTO;
        if (remoteInterface || (mtu > 0 && mtu < FULL_MTU)) return StreamConfiguration.STREAM_CFG_REMOTE;
        return onLink ? StreamConfiguration.STREAM_CFG_LOCAL : StreamConfiguration.STREAM_CFG_AUTO;
    }

    public static int packetSize(int location, int defaultSize) {
        return location == StreamConfiguration.STREAM_CFG_REMOTE ? 1024 : defaultSize;
    }

    public static boolean isTunnelName(String name) {
        return name.startsWith("utun") || name.startsWith("tun") || name.startsWith("tap") || name.startsWith("wg") ||
                name.startsWith("zt") || name.startsWith("ipsec") || name.startsWith("ppp");
    }

    private static boolean isNat64(InetAddress host) {
        if (!(host instanceof Inet6Address)) return false;
        byte[] address = host.getAddress();
        if (address[0] != 0 || address[1] != 0x64 || address[2] != (byte) 0xff || address[3] != (byte) 0x9b) return false;
        for (int i = 4; i < 12; i++) if (address[i] != 0) return false;
        return true;
    }

    static boolean sameSubnet(InetAddress own, int prefix, InetAddress host) {
        byte[] a = own.getAddress(), b = host.getAddress();
        if (a.length != b.length || prefix <= 0 || prefix > a.length * 8) return false;
        int bytes = prefix / 8;
        for (int i = 0; i < bytes; i++) if (a[i] != b[i]) return false;
        int remaining = prefix % 8;
        return remaining == 0 || ((a[bytes] ^ b[bytes]) & (0xff << (8 - remaining))) == 0;
    }
}
