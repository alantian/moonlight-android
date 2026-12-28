package com.limelight.nvstream;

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
        } catch (IOException | SecurityException e) {
            return null;
        }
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
        return name.startsWith("tun") || name.startsWith("tap") || name.startsWith("wg") ||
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
