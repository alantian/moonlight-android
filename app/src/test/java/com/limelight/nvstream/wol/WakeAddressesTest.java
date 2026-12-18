package com.limelight.nvstream.wol;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

// "Other wake addresses": same vectors as Qt's tst_wakeaddresses and iOS's WakeAddressesTests.
public class WakeAddressesTest {
    @Test
    public void typedMacsAreReadInEveryUsualFormOnce() {
        assertEquals(Arrays.asList("00:11:22:33:44:55", "0a:1b:2c:3d:4e:5f", "aa:bb:cc:dd:ee:ff"),
                WakeAddresses.parse(" 00:11:22:33:44:55\n0A-1B-2C-3D-4E-5F, AABBCCDDEEFF;00-11-22-33-44-55 "));
        assertEquals(Collections.emptyList(), WakeAddresses.parse("  \n "));
        assertEquals(Collections.emptyList(), WakeAddresses.parse(""));
    }

    @Test
    public void whatIsNotAMacIsRefused() {
        for (String text : new String[] {"00:11:22:33:44", "00:11-22:33:44:55", "00:00:00:00:00:00",
                "000000000000", "the PC", "00:11:22:33:44:5g", "00:11:22:33:44:55 01:02", "0011.2233.4455"}) {
            assertNull(text, WakeAddresses.parse(text));
        }
    }

    @Test
    public void atMostEight() {
        StringBuilder eight = new StringBuilder();
        for (int i = 0; i < WakeAddresses.MAX_MACS; i++) eight.append("02:00:00:00:00:0").append(i).append('\n');
        assertEquals(WakeAddresses.MAX_MACS, WakeAddresses.parse(eight.toString()).size());
        assertNull(WakeAddresses.parse(eight + "02:00:00:00:00:08"));
        // A repeat does not count towards the limit
        assertEquals(WakeAddresses.MAX_MACS, WakeAddresses.parse(eight + "02:00:00:00:00:00").size());
    }

    @Test
    public void storedFormRoundTripsAndSkipsDamage() {
        List<String> macs = Arrays.asList("0a:00:27:00:00:05", "02:7c:16:b4:13:4f");
        assertEquals("0a:00:27:00:00:05,02:7c:16:b4:13:4f", WakeAddresses.encode(macs));
        assertEquals(macs, WakeAddresses.decode(WakeAddresses.encode(macs)));
        assertEquals(Collections.singletonList("0a:00:27:00:00:05"),
                WakeAddresses.decode("junk,0A-00-27-00-00-05,0a:00:27:00:00:05,a b"));
        assertEquals(Collections.emptyList(), WakeAddresses.decode(null));
        assertEquals(Collections.emptyList(), WakeAddresses.decode(""));
    }

    @Test
    public void theHostMacWakesFirstThenTheUsersOnce() {
        List<String> none = new ArrayList<>();
        assertEquals(Collections.singletonList("02:e0:4c:68:00:01"), WakeAddresses.allMacs("02:E0:4C:68:00:01", none));
        assertEquals(Collections.singletonList("0a:00:27:00:00:05"),
                WakeAddresses.allMacs(null, Collections.singletonList("0a:00:27:00:00:05")));
        assertEquals(Arrays.asList("02:e0:4c:68:00:01", "0a:00:27:00:00:05"),
                WakeAddresses.allMacs("02:e0:4c:68:00:01", Arrays.asList("0a:00:27:00:00:05", "02:e0:4c:68:00:01")));
        // A host that could not tell its MAC reports zeros: that wakes nothing
        assertEquals(none, WakeAddresses.allMacs("00:00:00:00:00:00", none));
        assertEquals(none, WakeAddresses.allMacs(null, none));
    }

    @Test
    public void magicPacket() {
        byte[] packet = WakeOnLanSender.createWolPayload("00:11:22:33:44:55");
        assertEquals(102, packet.length);
        for (int i = 0; i < 6; i++) assertEquals((byte) 0xff, packet[i]);
        byte[] mac = {0x00, 0x11, 0x22, 0x33, 0x44, 0x55};
        for (int i = 0; i < 16; i++) {
            assertArrayEquals(mac, Arrays.copyOfRange(packet, 6 + i * 6, 12 + i * 6));
        }
    }
}
