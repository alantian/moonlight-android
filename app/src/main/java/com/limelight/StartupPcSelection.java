package com.limelight;

import com.limelight.nvstream.http.ComputerDetails;
import com.limelight.nvstream.http.PairingManager;

// Main thread only. Never redirect a user who has begun navigating.
final class StartupPcSelection {
    private String uuid;
    private long expires;

    void arm(String lastUuid, long now) {
        uuid = lastUuid;
        expires = now + 6000;
    }

    void cancel() {
        uuid = null;
    }

    boolean matches(String candidate) {
        return uuid != null && !uuid.isEmpty() && uuid.equalsIgnoreCase(candidate);
    }

    boolean take(String candidate, ComputerDetails.State state, PairingManager.PairState pairing,
                 boolean reachable, long now) {
        if (!matches(candidate) || state == ComputerDetails.State.UNKNOWN) return false;
        cancel();
        return now < expires && state == ComputerDetails.State.ONLINE && reachable &&
                pairing == PairingManager.PairState.PAIRED;
    }
}
