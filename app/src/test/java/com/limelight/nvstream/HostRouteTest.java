package com.limelight.nvstream;

import org.junit.Test;

import java.net.InetAddress;
import java.net.UnknownHostException;

import static com.limelight.nvstream.StreamConfiguration.STREAM_CFG_AUTO;
import static com.limelight.nvstream.StreamConfiguration.STREAM_CFG_LOCAL;
import static com.limelight.nvstream.StreamConfiguration.STREAM_CFG_REMOTE;
import static org.junit.Assert.assertEquals;

public class HostRouteTest {
    private static InetAddress ip(String address) throws UnknownHostException {
        return InetAddress.getByName(address);
    }

    @Test public void lanRouteStaysLocalEvenWhenAnotherInterfaceIsATunnel() throws Exception {
        InetAddress host = ip("192.168.1.30");
        boolean onLink = HostRoute.sameSubnet(ip("192.168.1.20"), 24, host);
        assertEquals(STREAM_CFG_LOCAL, HostRoute.location(host, true, 1500, false, onLink));
        assertEquals(1392, HostRoute.packetSize(HostRoute.location(host, true, 1500, false, onLink), 1392));
        assertEquals(STREAM_CFG_REMOTE, HostRoute.location(host, true, 1420, true, onLink));
        assertEquals("a PPPoE router's MTU is still a LAN", STREAM_CFG_LOCAL, HostRoute.location(host, true, 1492, false, onLink));
    }

    @Test public void lowMtuMakesPrivateRoutesRemoteWithoutATunnelName() throws Exception {
        InetAddress host = ip("192.168.50.10");
        for (int mtu : new int[]{1420, 1280}) {
            int location = HostRoute.location(host, true, mtu, false, false);
            assertEquals(STREAM_CFG_REMOTE, location);
            assertEquals(1024, HostRoute.packetSize(location, 1392));
        }
    }

    @Test public void zeroTierAndMobileStayRemoteAtFullMtuOrAbove() throws Exception {
        InetAddress host = ip("10.147.17.10");
        assertEquals(STREAM_CFG_REMOTE, HostRoute.location(host, true, 2800, HostRoute.isTunnelName("ztabc"), true));
        assertEquals(STREAM_CFG_REMOTE, HostRoute.location(host, true, 1500, true, false));
    }

    @Test public void ipv6UsesTheSelectedPrefixAndDetectsNat64() throws Exception {
        InetAddress host = ip("2001:db8:0:1:7fff::9");
        InetAddress local = ip("2001:db8:0:1::5");
        assertEquals(STREAM_CFG_LOCAL, HostRoute.location(host, true, 1500, false, HostRoute.sameSubnet(local, 65, host)));
        assertEquals(STREAM_CFG_AUTO, HostRoute.location(host, true, 1500, false, HostRoute.sameSubnet(local, 66, host)));
        assertEquals(STREAM_CFG_REMOTE, HostRoute.location(host, true, 1280, false, false));
        assertEquals(STREAM_CFG_REMOTE, HostRoute.location(ip("64:ff9b::c000:221"), true, 1500, false, false));
    }

    @Test public void lookupFailureAndUnknownMtuKeepAutomaticPacketSizing() throws Exception {
        InetAddress host = ip("192.168.50.10");
        assertEquals(STREAM_CFG_AUTO, HostRoute.location(host, false, 0, false, false));
        assertEquals(STREAM_CFG_AUTO, HostRoute.location(host, true, 0, false, false));
        assertEquals(1392, HostRoute.packetSize(STREAM_CFG_AUTO, 1392));
    }

    @Test public void calibrationMirrorsCommonCAutomaticAddressCaps() throws Exception {
        assertEquals(1392, HostRoute.probePacketSize(ip("192.168.1.7"), STREAM_CFG_AUTO));
        assertEquals(1392, HostRoute.probePacketSize(ip("fd00::3"), STREAM_CFG_AUTO));
        assertEquals(1392, HostRoute.probePacketSize(ip("fe80::3"), STREAM_CFG_AUTO));
        assertEquals(1392, HostRoute.probePacketSize(ip("2001:db8::a"), STREAM_CFG_LOCAL));
        assertEquals(1184, HostRoute.probePacketSize(ip("2001:db8::a"), STREAM_CFG_AUTO));
        assertEquals(1024, HostRoute.probePacketSize(ip("192.0.2.3"), STREAM_CFG_AUTO));
        assertEquals(1024, HostRoute.probePacketSize(ip("64:ff9b::c000:221"), STREAM_CFG_AUTO));
        assertEquals(1024, HostRoute.probePacketSize(ip("10.0.0.1"), STREAM_CFG_REMOTE));
        assertEquals(1392, HostRoute.probePacketSize(null, STREAM_CFG_AUTO));
    }
}
