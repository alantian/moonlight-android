package com.limelight;

import com.limelight.nvstream.http.ComputerDetails.State;
import com.limelight.nvstream.http.PairingManager.PairState;
import org.junit.Test;
import static org.junit.Assert.*;

public class StartupPcSelectionTest {
    private final StartupPcSelection selection = new StartupPcSelection();

    @Test public void onlyOnceOnTheLastPairedOnlineLibrary() {
        assertFalse(selection.take("pc", State.ONLINE, PairState.PAIRED, true, 1));
        selection.arm("PC", 0);
        assertFalse(selection.take("other", State.ONLINE, PairState.PAIRED, true, 1));
        assertFalse(selection.take("pc", State.UNKNOWN, null, false, 2));
        assertTrue(selection.take("pc", State.ONLINE, PairState.PAIRED, true, 3));
        assertFalse(selection.take("pc", State.ONLINE, PairState.PAIRED, true, 4));
    }

    @Test public void offlineUnpairedAndLateHostsCannotRedirect() {
        selection.arm("pc", 0);
        assertFalse(selection.take("pc", State.OFFLINE, PairState.PAIRED, false, 1));
        assertFalse(selection.take("pc", State.ONLINE, PairState.PAIRED, true, 2));
        selection.arm("pc", 0);
        assertFalse(selection.take("pc", State.ONLINE, PairState.NOT_PAIRED, true, 1));
        selection.arm("pc", 0);
        assertFalse(selection.take("pc", State.ONLINE, PairState.PAIRED, true, 6000));
        selection.arm("pc", 0);
        selection.cancel();
        assertFalse(selection.take("pc", State.ONLINE, PairState.PAIRED, true, 1));
    }
}
