package com.limelight.utils;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

// "Wait through network dropouts": stored value, native timeout, error hint (same rules as Qt)
public class NetworkGraceTest {
    @Test
    public void offeredChoicesAreKept() {
        for (int choice : new int[] {0, 15, 20, 30, 60}) {
            assertEquals(choice, NetworkGrace.parseSeconds(Integer.toString(choice)));
        }
        assertEquals(30, NetworkGrace.parseSeconds(" 30 "));
    }

    @Test
    public void anythingElseIsOff() {
        assertEquals(0, NetworkGrace.parseSeconds(null));
        assertEquals(0, NetworkGrace.parseSeconds(""));
        assertEquals(0, NetworkGrace.parseSeconds("long"));
        assertEquals(0, NetworkGrace.parseSeconds("-30"));
        assertEquals(0, NetworkGrace.parseSeconds("10"));
        assertEquals(0, NetworkGrace.parseSeconds("45"));
        assertEquals(0, NetworkGrace.parseSeconds("3600"));
    }

    @Test
    public void nativeMilliseconds() {
        assertEquals(0, NetworkGrace.nativeMilliseconds(0));
        assertEquals(0, NetworkGrace.nativeMilliseconds(10));
        assertEquals(15000, NetworkGrace.nativeMilliseconds(15));
        assertEquals(20000, NetworkGrace.nativeMilliseconds(20));
        assertEquals(30000, NetworkGrace.nativeMilliseconds(30));
        assertEquals(60000, NetworkGrace.nativeMilliseconds(60));
    }

    @Test
    public void mayHaveGivenUpOnlyForTransportFailureWithTheSettingOn() {
        assertTrue(NetworkGrace.mayHaveGivenUp(30, -1));
        assertTrue(NetworkGrace.mayHaveGivenUp(15, -1));
        assertFalse(NetworkGrace.mayHaveGivenUp(0, -1));
        assertFalse(NetworkGrace.mayHaveGivenUp(30, 0));
        assertFalse(NetworkGrace.mayHaveGivenUp(30, -100));
        assertFalse(NetworkGrace.mayHaveGivenUp(30, -102));
        assertFalse(NetworkGrace.mayHaveGivenUp(30, 10054));
    }
}
