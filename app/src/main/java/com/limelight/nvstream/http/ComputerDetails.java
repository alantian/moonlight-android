package com.limelight.nvstream.http;

import java.math.BigDecimal;
import com.limelight.nvstream.jni.MoonBridge;

import java.security.cert.X509Certificate;
import java.util.Locale;
import java.util.Objects;


public class ComputerDetails {
    public enum State {
        ONLINE, OFFLINE, UNKNOWN
    }

    public static class AddressTuple {
        public String address;
        public int port;

        public AddressTuple(String address, int port) {
            if (address == null) {
                throw new IllegalArgumentException("Address cannot be null");
            }
            if (port <= 0 || port > 65535) {
                throw new IllegalArgumentException("Invalid port");
            }

            // If this was an escaped IPv6 address, remove the brackets
            if (address.startsWith("[") && address.endsWith("]")) {
                address = address.substring(1, address.length() - 1);
            }

            this.address = address;
            this.port = port;
        }

        @Override
        public int hashCode() {
            return Objects.hash(address, port);
        }

        @Override
        public boolean equals(Object obj) {
            if (!(obj instanceof AddressTuple)) {
                return false;
            }

            AddressTuple that = (AddressTuple) obj;
            return address.equals(that.address) && port == that.port;
        }

        public String toString() {
            if (address.contains(":")) {
                // IPv6
                return "[" + address + "]:" + port;
            }
            else {
                // IPv4 and hostnames
                return address + ":" + port;
            }
        }
    }

    // Persistent attributes
    public String uuid;
    public String serverId;
    public String name;
    public AddressTuple localAddress;
    public AddressTuple remoteAddress;
    public AddressTuple manualAddress;
    public AddressTuple ipv6Address;
    public String macAddress;
    public X509Certificate serverCert;

    // Transient attributes
    public State state;
    public AddressTuple activeAddress;
    public int httpsPort;
    public int externalPort;
    public PairingManager.PairState pairState;
    public int runningGameId;
    public String rawAppList;
    public boolean nvidiaServer;
    public String legacyUniqueId;

    public static boolean isCaTrustedServerId(String id) {
        return id != null && id.startsWith(MoonBridge.LI_SID_PREFIX_CA);
    }

    public boolean isCaTrustedIdentity() {
        return isCaTrustedServerId(serverId);
    }

    // VDisplay info
    public boolean vDisplaySupported = false;
    public boolean vDisplayDriverReady = false;
    public boolean vDisplayHdrCapable = false;

    // Vibeshine host extensions (serverinfo, paired HTTPS only)
    public int powerActionVersion = 0;
    public boolean sleepSupported = false;
    public boolean sleepAllowed = false;
    public int hardwareMetricsVersion = 0;
    // Frame limiter integration (informational only)
    public boolean frameLimiterSupported = false;
    public boolean frameLimiterEnabled = false;
    public boolean virtualDisplayFrameLimiterEnabled = false;
    public long frameLimiterFpsLimitMilliHz = 0;
    // Vibeshine HostPlatform: "windows", "linux", "macos" or "freebsd"; null means unknown
    // (stock Sunshine, GFE, Vibeshine master and unrecognised values). Informational only.
    public String hostPlatform = null;
    // PyroWave advertised unambiguously, and the UDP probe + wire budget v1 (PyroWave link calibration)
    public boolean pyroWaveAdvertised = false;
    public boolean pyroWaveCalibrationSupported = false;

    public ComputerDetails() {
        // Use defaults
        state = State.UNKNOWN;
    }

    public ComputerDetails(ComputerDetails details) {
        // Copy details from the other computer
        update(details);
    }

    public int guessExternalPort() {
        if (externalPort != 0) {
            return externalPort;
        }
        else if (remoteAddress != null) {
            return remoteAddress.port;
        }
        else if (activeAddress != null) {
            return activeAddress.port;
        }
        else if (ipv6Address != null) {
            return ipv6Address.port;
        }
        else if (localAddress != null) {
            return localAddress.port;
        }
        else {
            return NvHTTP.DEFAULT_HTTP_PORT;
        }
    }

    public void update(ComputerDetails details) {
        this.state = details.state;
        this.name = details.name;
        if (this.uuid == null && details.uuid != null) {
            this.uuid = details.uuid;
        }
        if (details.serverId != null && !details.serverId.isEmpty()) {
            this.serverId = details.serverId;
        }
        if (details.legacyUniqueId != null) {
            this.legacyUniqueId = details.legacyUniqueId;
        }
        if (details.activeAddress != null) {
            this.activeAddress = details.activeAddress;
        }
        // We can get IPv4 loopback addresses with GS IPv6 Forwarder
        if (details.localAddress != null && !details.localAddress.address.startsWith("127.")) {
            this.localAddress = details.localAddress;
        }
        if (details.remoteAddress != null) {
            this.remoteAddress = details.remoteAddress;
        }
        else if (this.remoteAddress != null && details.externalPort != 0) {
            // If we have a remote address already (perhaps via STUN) but our updated details
            // don't have a new one (because GFE doesn't send one), propagate the external
            // port to the current remote address. We may have tried to guess it previously.
            this.remoteAddress.port = details.externalPort;
        }
        if (details.manualAddress != null) {
            this.manualAddress = details.manualAddress;
        }
        if (details.ipv6Address != null) {
            this.ipv6Address = details.ipv6Address;
        }
        if (details.macAddress != null && !details.macAddress.equals("00:00:00:00:00:00")) {
            this.macAddress = details.macAddress;
        }
        if (this.isCaTrustedIdentity()) {
            this.serverCert = null;
        }
        else if (details.serverCert != null) {
            this.serverCert = details.serverCert;
        }
        this.externalPort = details.externalPort;
        this.httpsPort = details.httpsPort;
        this.pairState = details.pairState;
        this.runningGameId = details.runningGameId;
        this.nvidiaServer = details.nvidiaServer;
        if (details.rawAppList != null) {
            this.rawAppList = details.rawAppList;
        }

        this.vDisplayDriverReady = details.vDisplayDriverReady;
        this.vDisplaySupported = details.vDisplaySupported;
        this.vDisplayHdrCapable = details.vDisplayHdrCapable;

        this.powerActionVersion = details.powerActionVersion;
        this.sleepSupported = details.sleepSupported;
        this.sleepAllowed = details.sleepAllowed;
        this.hardwareMetricsVersion = details.hardwareMetricsVersion;
        this.frameLimiterSupported = details.frameLimiterSupported;
        this.frameLimiterEnabled = details.frameLimiterEnabled;
        this.virtualDisplayFrameLimiterEnabled = details.virtualDisplayFrameLimiterEnabled;
        this.frameLimiterFpsLimitMilliHz = details.frameLimiterFpsLimitMilliHz;
        this.pyroWaveAdvertised = details.pyroWaveAdvertised;
        this.pyroWaveCalibrationSupported = details.pyroWaveCalibrationSupported;
        this.hostPlatform = details.hostPlatform;
    }

    // Vibeshine power action v1: the host advertised that this paired client may put it to sleep
    public boolean canRequestHostSleep() {
        return powerActionVersion == 1 && sleepSupported && sleepAllowed;
    }

    // Canonical lowercase HostPlatform value, or null if absent or unrecognised.
    // Vibeshine sends its build platform; compare case-insensitively (rule HP-1).
    public static String parseHostPlatform(String value) {
        if (value == null) {
            return null;
        }
        String platform = value.trim().toLowerCase(Locale.ROOT);
        switch (platform) {
            case "windows":
            case "linux":
            case "macos":
            case "freebsd":
                return platform;
            default:
                return null;
        }
    }

    // Display name of hostPlatform ("Windows", "Linux", "macOS", "FreeBSD"), or null if unknown
    public String hostPlatformDisplayName() {
        if (hostPlatform == null) {
            return null;
        }
        switch (hostPlatform) {
            case "windows":
                return "Windows";
            case "linux":
                return "Linux";
            case "macos":
                return "macOS";
            case "freebsd":
                return "FreeBSD";
            default:
                return null;
        }
    }

    // Human-readable frame limiter state, or null if the host doesn't report one.
    // This reflects host configuration, not proof that a game is being limited.
    // A zero limit means the host follows the stream frame rate.
    public String frameLimiterDescription() {
        if (!frameLimiterSupported) {
            return null;
        }

        String limit = frameLimiterFpsLimitMilliHz != 0 ?
                new BigDecimal(frameLimiterFpsLimitMilliHz).movePointLeft(3).stripTrailingZeros().toPlainString() + " FPS" :
                "stream FPS";
        if (frameLimiterEnabled) {
            return "On (" + limit + ")";
        }
        else if (virtualDisplayFrameLimiterEnabled) {
            return "On for virtual displays (" + limit + ")";
        }
        else {
            return "Off";
        }
    }

    // Online, paired, idle and advertising PyroWave plus the calibration protocol, as Moonlight Qt's
    // NvComputer::canCalibratePyroWave() (the calibrator re-checks a fresh serverinfo)
    public boolean canCalibratePyroWave() {
        return state == State.ONLINE && pairState == PairingManager.PairState.PAIRED &&
                pyroWaveCalibrationSupported && runningGameId == 0;
    }

    @Override
    public String toString() {
        StringBuilder str = new StringBuilder();
        str.append("Name: ").append(name).append("\n");
        str.append("State: ").append(state).append("\n");
        str.append("Active Address: ").append(activeAddress).append("\n");
        str.append("UUID: ").append(serverId != null && !serverId.isEmpty() ? serverId : uuid).append("\n");
        str.append("Local Address: ").append(localAddress).append("\n");
        str.append("Remote Address: ").append(remoteAddress).append("\n");
        str.append("IPv6 Address: ").append(ipv6Address).append("\n");
        str.append("Manual Address: ").append(manualAddress).append("\n");
        str.append("MAC Address: ").append(macAddress).append("\n");
        str.append("Pair State: ").append(pairState).append("\n");
        str.append("Running Game ID: ").append(runningGameId).append("\n");
        str.append("HTTPS Port: ").append(httpsPort).append("\n");
        if (frameLimiterSupported) {
            str.append("Host Frame Limiter: ").append(frameLimiterDescription()).append("\n");
        }
        if (hostPlatform != null) {
            str.append("Host OS: ").append(hostPlatformDisplayName()).append("\n");
        }
        return str.toString();
    }
}
