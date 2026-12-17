package com.limelight.utils;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import android.net.ConnectivityManager;
import android.net.NetworkCapabilities;

import org.junit.Test;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

// NetHelper.isActiveNetworkMetered(): a VPN over unmetered Wi-Fi/Ethernet is not metered
public class NetHelperMeteredTest {
    private static final int NO_LEGACY = -1;

    // VPN networks: metered (no setMetered(false)), no NOT_VPN capability
    private static NetHelper.NetworkFlags vpn(boolean wifi, boolean ethernet, boolean cellular) {
        return new NetHelper.NetworkFlags(true, wifi, ethernet, cellular, false, true, false);
    }

    private static NetHelper.NetworkFlags wifi(boolean notMetered) {
        return new NetHelper.NetworkFlags(false, true, false, false, true, true, notMetered);
    }

    private static NetHelper.NetworkFlags ethernet(boolean notMetered) {
        return new NetHelper.NetworkFlags(false, false, true, false, true, true, notMetered);
    }

    private static NetHelper.NetworkFlags cellular() {
        return new NetHelper.NetworkFlags(false, false, false, true, true, true, false);
    }

    private static boolean metered(NetHelper.NetworkFlags active, int legacyType, NetHelper.NetworkFlags... all) {
        return NetHelper.isMetered(true, active, legacyType, Arrays.asList(all));
    }

    @Test
    public void unmeteredActiveNetworkIsNeverMetered() {
        assertFalse(NetHelper.isMetered(false, null, NO_LEGACY, Collections.<NetHelper.NetworkFlags>emptyList()));
        assertFalse(NetHelper.isMetered(false, cellular(), NO_LEGACY, Collections.singletonList(cellular())));
    }

    @Test
    public void meteredNonVpnStaysMetered() {
        assertTrue(metered(cellular(), ConnectivityManager.TYPE_MOBILE, cellular(), wifi(true)));
        assertTrue(metered(wifi(false), ConnectivityManager.TYPE_WIFI, wifi(false)));
        assertTrue(metered(null, NO_LEGACY, wifi(true)));
    }

    @Test
    public void vpnOverUnmeteredWifiOrEthernetIsNotMetered() {
        NetHelper.NetworkFlags vpnWifi = vpn(true, false, false);
        assertFalse(metered(vpnWifi, NO_LEGACY, vpnWifi, wifi(true)));
        // A standby cellular network doesn't matter: the VPN runs over Wi-Fi
        assertFalse(metered(vpnWifi, NO_LEGACY, vpnWifi, wifi(true), cellular()));
        NetHelper.NetworkFlags vpnEthernet = vpn(false, true, false);
        assertFalse(metered(vpnEthernet, NO_LEGACY, vpnEthernet, ethernet(true), wifi(false)));
    }

    @Test
    public void vpnOverMeteredWifiStaysMetered() {
        NetHelper.NetworkFlags vpnWifi = vpn(true, false, false);
        assertTrue(metered(vpnWifi, NO_LEGACY, vpnWifi, wifi(false)));
        // A second, metered Wi-Fi network could be the VPN's uplink
        assertTrue(metered(vpnWifi, NO_LEGACY, vpnWifi, wifi(true), wifi(false)));
    }

    @Test
    public void ambiguousOrCellularVpnStaysMetered() {
        assertTrue(metered(vpn(false, false, true), NO_LEGACY, cellular(), wifi(true)));
        assertTrue(metered(vpn(true, false, true), NO_LEGACY, cellular(), wifi(true)));
        assertTrue(metered(vpn(true, true, false), NO_LEGACY, wifi(true), ethernet(true)));
        // No underlying network found
        assertTrue(metered(vpn(true, false, false), NO_LEGACY));
        assertTrue(metered(vpn(true, false, false), NO_LEGACY, ethernet(true), (NetHelper.NetworkFlags) null));
        // A VPN only reporting TRANSPORT_VPN without a legacy type
        assertTrue(metered(vpn(false, false, false), NO_LEGACY, wifi(true)));
        assertTrue(metered(vpn(false, false, false), ConnectivityManager.TYPE_MOBILE, wifi(true)));
    }

    @Test
    public void legacyTypeResolvesTransportOnlyVpn() {
        NetHelper.NetworkFlags bareVpn = vpn(false, false, false);
        assertFalse(metered(bareVpn, ConnectivityManager.TYPE_WIFI, bareVpn, wifi(true)));
        assertFalse(metered(bareVpn, ConnectivityManager.TYPE_ETHERNET, ethernet(true)));
        assertTrue(metered(bareVpn, ConnectivityManager.TYPE_WIFI, ethernet(true)));
    }

    @Test
    public void underlyingTransport() {
        assertEquals(NetworkCapabilities.TRANSPORT_WIFI, NetHelper.vpnUnderlyingTransport(vpn(true, false, false), NO_LEGACY));
        assertEquals(NetworkCapabilities.TRANSPORT_ETHERNET, NetHelper.vpnUnderlyingTransport(vpn(false, true, false), NO_LEGACY));
        assertEquals(-1, NetHelper.vpnUnderlyingTransport(wifi(true), ConnectivityManager.TYPE_WIFI));
        assertEquals(-1, NetHelper.vpnUnderlyingTransport(null, ConnectivityManager.TYPE_WIFI));
    }

    @Test
    public void nonInternetNetworksAreIgnored() {
        // e.g. a local-only Wi-Fi (no INTERNET capability) that is metered
        List<NetHelper.NetworkFlags> all = Arrays.asList(wifi(true),
                new NetHelper.NetworkFlags(false, true, false, false, true, false, false));
        assertFalse(NetHelper.isMetered(true, vpn(true, false, false), NO_LEGACY, all));
    }
}
