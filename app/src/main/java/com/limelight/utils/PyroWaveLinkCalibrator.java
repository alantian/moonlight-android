package com.limelight.utils;

import android.content.Context;
import android.content.SharedPreferences;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;

import com.limelight.LimeLog;
import com.limelight.nvstream.HostRoute;
import com.limelight.nvstream.StreamConfiguration;
import com.limelight.nvstream.WiredLinkSpeed;
import com.limelight.nvstream.http.ComputerDetails;
import com.limelight.nvstream.http.LimelightCryptoProvider;
import com.limelight.nvstream.http.NvHTTP;
import com.limelight.nvstream.http.PairingManager;
import com.limelight.nvstream.http.PyroWaveUdpProbe;
import com.limelight.nvstream.jni.PyroWaveLinkPolicy;

import org.json.JSONException;
import org.json.JSONObject;

import java.net.InetAddress;
import java.text.DateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * PyroWave link calibration (Vibeshine /pyrowave-udp-probe), the network step of Nonary Moonlight
 * Qt's PyroWaveCalibrator as the iOS port runs it: confirms a UDP budget for the selected bitrate,
 * then finds the fastest frame pace that delivers whole frames without loss. The pace is
 * remembered per host and sent as pyrowavePaceMbps. The Qt decoder sweep is not ported.
 */
public class PyroWaveLinkCalibrator {
    private static final String PREFS = "pyrowave_link_calibrations";
    private static final AtomicBoolean running = new AtomicBoolean(false);

    public interface Listener {
        void onProgress(String message);
        void onComplete(boolean saved, String message);
    }

    private final Context context;
    private final ComputerDetails host;
    private final String uniqueId;
    private final LimelightCryptoProvider cryptoProvider;
    private final AtomicBoolean cancelled = new AtomicBoolean(false);

    public PyroWaveLinkCalibrator(Context context, ComputerDetails host, String uniqueId,
                                  LimelightCryptoProvider cryptoProvider) {
        this.context = context.getApplicationContext();
        this.host = host;
        this.uniqueId = uniqueId;
        this.cryptoProvider = cryptoProvider;
    }

    private static JSONObject calibration(Context context, String hostUuid) {
        if (hostUuid == null || hostUuid.isEmpty()) {
            return null;
        }
        String saved = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(hostUuid, null);
        if (saved == null) {
            return null;
        }
        try {
            return new JSONObject(saved);
        } catch (JSONException e) {
            return null;
        }
    }

    /** Calibrated frame pace for this host in Mbps, or 0 when it was never calibrated. */
    public static int calibratedPaceMbps(Context context, String hostUuid) {
        JSONObject entry = calibration(context, hostUuid);
        return entry != null ? Math.max(0, entry.optInt("paceMbps", 0)) : 0;
    }

    /** One-line description of the saved result, or null. */
    public static String calibrationSummary(Context context, String hostUuid) {
        JSONObject entry = calibration(context, hostUuid);
        if (entry == null || calibratedPaceMbps(context, hostUuid) == 0) {
            return null;
        }
        long date = entry.optLong("date", 0);
        String when = date > 0 ?
                DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(new Date(date)) : "unknown date";
        return String.format(Locale.US, "Calibrated frame pace %d Mbps%s (budget %d Mbps at %d FPS, %s).",
                entry.optInt("paceMbps"), entry.optBoolean("qualified") ? "" : " (best available)",
                entry.optInt("budgetKbps") / 1000, entry.optInt("fps"), when);
    }

    public static void forgetCalibration(Context context, String hostUuid) {
        if (hostUuid != null && !hostUuid.isEmpty()) {
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().remove(hostUuid).apply();
        }
    }

    /** Stops after the current 2-second transfer. */
    public void cancel() {
        cancelled.set(true);
    }

    private static int roundUpKbps(double kbps) {
        return (int) Math.ceil(kbps / PyroWaveLinkPolicy.MINIMUM_KBPS) * PyroWaveLinkPolicy.MINIMUM_KBPS;
    }

    private static boolean versionIs1(String serverInfo, String tag) throws Exception {
        String value = NvHTTP.getServerInfoTag(serverInfo, tag);
        return value != null && value.trim().equals("1");
    }

    private boolean activeNetworkIsVpn() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) {
            return false;
        }
        ConnectivityManager connMgr = (ConnectivityManager) context.getSystemService(Context.CONNECTIVITY_SERVICE);
        Network network = connMgr != null ? connMgr.getActiveNetwork() : null;
        NetworkCapabilities caps = network != null ? connMgr.getNetworkCapabilities(network) : null;
        return caps != null && (caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN) ||
                !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN));
    }

    /**
     * Runs in the background (tens of seconds). Probes only a paired, idle host whose fresh
     * serverinfo advertises PyroWave, PyroWaveUdpProbeVersion=1, PyroWaveWireBudgetVersion=1 and
     * (for the frame-pace step) PyroWaveUdpProbeBurstVersion=1. The listener runs on the main
     * thread; saved is true when a pace was stored for the host.
     */
    public void start(final int fps, final int bitrateKbps, final Listener listener) {
        final Handler main = new Handler(Looper.getMainLooper());
        if (running.getAndSet(true)) {
            main.post(() -> listener.onComplete(false, "A PyroWave calibration is already running."));
            return;
        }
        new Thread(() -> {
            boolean saved = false;
            String message;
            try {
                message = run(fps, bitrateKbps, (progress) -> main.post(() -> listener.onProgress(progress)));
                saved = true;
            } catch (Exception | LinkageError e) {
                // LinkageError: libpyrowave_link.so missing for this ABI
                if (cancelled.get()) {
                    message = "Calibration stopped.";
                }
                else {
                    Throwable cause = e instanceof PyroWaveLinkPolicy.ProbeFailure && e.getCause() != null ? e.getCause() : e;
                    message = cause.getMessage() != null ? cause.getMessage() : "Calibration failed.";
                    if (!(cause instanceof PyroWaveUdpProbe.ProbeException)) {
                        LimeLog.warning("PyroWave calibration failed: " + cause);
                    }
                }
            }
            running.set(false);
            final boolean result = saved;
            final String text = message;
            main.post(() -> listener.onComplete(result, text));
        }, "PyroWave calibration").start();
    }

    private interface Progress {
        void report(String message);
    }

    private static Exception fail(String message) {
        return new PyroWaveUdpProbe.ProbeException(message);
    }

    private String run(int fps, int bitrateKbps, Progress report) throws Exception {
        final String hostUuid = host.uuid;
        final String hostName = host.name;
        if (host.pairState != PairingManager.PairState.PAIRED || (host.serverCert == null && !host.isCaTrustedIdentity()) ||
                hostUuid == null || hostUuid.isEmpty() || host.activeAddress == null) {
            throw fail("Choose an idle, online, paired host with PyroWave calibration support.");
        }
        if (fps < 10 || fps > 240) {
            throw fail("Choose a valid frame rate first.");
        }
        NvHTTP http = new NvHTTP(host.activeAddress, host.httpsPort, uniqueId, host.serverCert, cryptoProvider, host.isCaTrustedIdentity());
        String serverInfo;
        try {
            serverInfo = http.getAuthenticatedServerInfo(true);
            if (http.getPairState(serverInfo) != PairingManager.PairState.PAIRED) {
                throw fail("The host is no longer paired.");
            }
        } catch (Exception e) {
            throw fail(String.format(Locale.US, "Could not reach %s: %s", hostName,
                    e.getMessage() != null ? e.getMessage() : "no response"));
        }
        // A running stream would compete with the probe and skew every measurement
        if (http.getCurrentGame(serverInfo) != 0) {
            throw fail("The host is busy. Finish the active stream before calibrating.");
        }
        // Never probe a host that does not explicitly offer every feature used here
        long codecModes;
        try {
            codecModes = http.getServerCodecModeSupport(serverInfo);
        } catch (NumberFormatException e) {
            codecModes = 0;
        }
        if (!NvHTTP.isPyroWaveAdvertised(serverInfo, codecModes)) {
            throw fail("This host does not support PyroWave.");
        }
        if (!versionIs1(serverInfo, "PyroWaveUdpProbeVersion") ||
                !versionIs1(serverInfo, "PyroWaveWireBudgetVersion")) {
            throw fail("Update Vibeshine to support UDP loss testing and FEC-aware calibration.");
        }
        if (!versionIs1(serverInfo, "PyroWaveUdpProbeBurstVersion")) {
            throw fail("Update Vibeshine to support frame-shaped bandwidth tests before calibrating PyroWave.");
        }
        final boolean udpHandshake = versionIs1(serverInfo, "PyroWaveUdpHandshakeVersion");
        int hostLinkMbps = 0;
        String hostLink = NvHTTP.getServerInfoTag(serverInfo, "PyroWaveHostLinkMbps");
        if (hostLink != null) {
            try {
                hostLinkMbps = Integer.parseInt(hostLink.trim());
            } catch (NumberFormatException ignored) {
            }
            if (hostLinkMbps < 0 || hostLinkMbps > 400000) {
                hostLinkMbps = 0;
            }
        }
        // The probe prefers IPv4. Use exactly that destination for every sample, the
        // packet size decision and the link hint, retaining the host name for TLS.
        InetAddress target = PyroWaveUdpProbe.resolve(http.getHostName(), cancelled);
        ConnectivityManager manager = (ConnectivityManager) context.getSystemService(Context.CONNECTIVITY_SERVICE);
        Integer location = HostRoute.selectedLocation(manager, target, http.getHttpsPort());
        if (location == null) {
            location = activeNetworkIsVpn() ? StreamConfiguration.STREAM_CFG_REMOTE : StreamConfiguration.STREAM_CFG_AUTO;
        }
        int packetSize = HostRoute.probePacketSize(target, location);
        int localLinkMbps;
        try {
            localLinkMbps = WiredLinkSpeed.routedWiredLinkMbps(context, target);
        } catch (Exception e) {
            localLinkMbps = 0;
        }

        int capKbps = PyroWaveLinkPolicy.MAXIMUM_KBPS;
        if (hostLinkMbps > 0) capKbps = Math.min(capKbps, Math.min(hostLinkMbps, 3000) * 1000);
        if (localLinkMbps > 0) capKbps = Math.min(capKbps, Math.min(localLinkMbps, 3000) * 1000);
        // Adapt: Qt searches up to its quality targets' largest wire rate plus the 5% confirmation
        // margin. Here the target is the PyroWave bitrate setting, which Vibeshine (PyroWaveWireBudgetVersion=1)
        // treats as the total wire budget.
        if (bitrateKbps > 0) {
            capKbps = Math.min(capKbps, Math.max(PyroWaveLinkPolicy.MINIMUM_KBPS, roundUpKbps(bitrateKbps / 0.95)));
        }

        final PyroWaveLinkPolicy.Result link = PyroWaveLinkPolicy.search(capKbps, capKbps, false, new PyroWaveLinkPolicy.Probe() {
            @Override
            public PyroWaveLinkPolicy.Result probe(int kbps) throws Exception {
                report.report(String.format(Locale.US,
                        "Testing %d Mbps including FEC: measuring throughput, loss and delivery timing…", kbps / 1000));
                PyroWaveLinkPolicy.Result result = PyroWaveUdpProbe.probe(http, target, kbps, packetSize, cancelled, udpHandshake, 0, 0);
                LimeLog.info(String.format(Locale.US,
                        "PyroWave UDP probe: %d kbps, sent %d/%d, received %d, loss %.3f%%, worst 100ms %.3f%%, " +
                        "delay p99 %.2f ms, growth %.2f ms, host duration %.2f ms, " +
                        "host send retries %d, host send error %d: capacity %s, timing %s (%s)",
                        kbps, result.sent, result.expected, result.received, result.lossPercent, result.worstWindowLossPercent,
                        result.delayP99Ms, result.delayGrowthMs, result.senderMs,
                        result.hostSendRetries, result.hostLastSendError,
                        result.capacityQualified ? "pass" : "fail", result.stable ? "pass" : "fail", result.failureReason()));
                return result;
            }

            @Override
            public boolean cancelled() {
                return cancelled.get();
            }
        });
        if (cancelled.get()) throw fail("Calibration stopped.");
        if (!link.capacityQualified) {
            throw fail(String.format(Locale.US,
                    "No usable PyroWave network budget: %s. Last test %d Mbps: received %d/%d packets, " +
                    "loss %.3f%%, delivery variation p99 %.2f ms, delay growth %.2f ms, host duration %.2f ms.",
                    link.failureReason(), link.requestedKbps / 1000, link.received, link.expected, link.lossPercent,
                    link.delayP99Ms, link.delayGrowthMs, link.senderMs));
        }

        // The capacity probe spreads load evenly, but the stream sends each frame back-to-back.
        // Send the budget as frames at this frame rate and find the fastest pace passing
        // whole-frame and tail loss checks.
        int paceLinkMbps = 0;
        for (int known : new int[] {hostLinkMbps, localLinkMbps}) {
            if (known > 0) paceLinkMbps = paceLinkMbps != 0 ? Math.min(paceLinkMbps, known) : known;
        }
        paceLinkMbps = Math.min(paceLinkMbps, 9999);
        if (paceLinkMbps <= 0) {
            throw fail(String.format(Locale.US,
                    "Measured %d Mbps, but frame pacing cannot be calibrated because neither wired link speed is known " +
                    "(the host reports no PyroWaveHostLinkMbps and this device is not on Ethernet).", link.requestedKbps / 1000));
        }
        int budget = link.requestedKbps;
        if (bitrateKbps >= PyroWaveLinkPolicy.MINIMUM_KBPS) budget = Math.min(budget, bitrateKbps);
        final int budgetKbps = budget;
        final int burstFps = Math.max(10, Math.min(fps, 500));
        final PyroWaveLinkPolicy.PaceResult pace = PyroWaveLinkPolicy.searchPace(paceLinkMbps * 1000, budgetKbps / 4 * 5,
                new PyroWaveLinkPolicy.Probe() {
            @Override
            public PyroWaveLinkPolicy.Result probe(int paceKbps) throws Exception {
                report.report(String.format(Locale.US,
                        "Testing frame pacing at %d Mbps: sending %d Mbps as whole frames and measuring packet loss…",
                        paceKbps / 1000, budgetKbps / 1000));
                PyroWaveLinkPolicy.Result result = PyroWaveUdpProbe.probe(http, target, budgetKbps, packetSize, cancelled,
                        udpHandshake, burstFps, Math.max(paceKbps, budgetKbps));
                LimeLog.info(String.format(Locale.US,
                        "PyroWave pace probe: %d kbps as %d FPS frames paced at %d kbps: sent %d/%d, received %d, " +
                        "loss %.3f%%, worst 100ms %.3f%%, damaged frames %d/%d, frames losing more than 10%% %.3f%%, " +
                        "missing tails %.3f%%, worst frame loss %.3f%%, host duration %.2f ms: %s",
                        budgetKbps, burstFps, paceKbps, result.sent, result.expected, result.received, result.lossPercent,
                        result.worstWindowLossPercent, result.damagedFrames, result.frames, result.excessiveLossFramePercent,
                        result.missingTailFramePercent, result.worstFrameLossPercent, result.senderMs,
                        result.paceQualified ? "frame loss pass" : "frame loss fail"));
                return result;
            }

            @Override
            public boolean cancelled() {
                return cancelled.get();
            }
        });
        if (cancelled.get()) throw fail("Calibration stopped.");
        if (pace.paceKbps == 0) throw fail("No usable frame pacing measurement completed. Test again.");
        LimeLog.info(String.format(Locale.US, "PyroWave frame pace: %d kbps (%s, loss %.3f%%), link %d Mbps", pace.paceKbps,
                pace.qualified ? "frame loss confirmed" : "best available; loss limits not met", pace.probe.lossPercent, paceLinkMbps));

        JSONObject entry = new JSONObject();
        entry.put("paceMbps", pace.paceKbps / 1000);
        entry.put("qualified", pace.qualified);
        entry.put("capacityKbps", link.requestedKbps);
        entry.put("budgetKbps", budgetKbps);
        entry.put("fps", burstFps);
        entry.put("linkMbps", paceLinkMbps);
        entry.put("date", System.currentTimeMillis());
        SharedPreferences prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        if (!prefs.edit().putString(hostUuid, entry.toString()).commit()) {
            throw fail("Could not save the PyroWave calibration.");
        }

        StringBuilder message = new StringBuilder(String.format(Locale.US,
                "%s → this device: confirmed %d Mbps including FEC (capacity packet loss %.2f%%, worst 100 ms %.2f%%, delivery variation p99 %.1f ms).\n\n",
                hostName, link.requestedKbps / 1000, link.lossPercent, link.worstWindowLossPercent, link.delayP99Ms));
        message.append(String.format(Locale.US, pace.qualified ?
                "Frame pacing: %d Mbps confirmed on this %d Mbps path. Packet loss %.2f%%; frames losing more than 10%%: %.2f%%; missing frame tails: %.2f%%; worst frame loss: %.2f%%." :
                "Warning: no tested packet speed met all loss limits. Best available: %d Mbps on this %d Mbps path. Packet loss %.2f%%; frames losing more than 10%%: %.2f%%; missing frame tails: %.2f%%; worst frame loss: %.2f%%. Visible damage may remain.",
                pace.paceKbps / 1000, paceLinkMbps, pace.probe.lossPercent, pace.probe.excessiveLossFramePercent,
                pace.probe.missingTailFramePercent, pace.probe.worstFrameLossPercent));
        if (bitrateKbps > link.requestedKbps) {
            message.append(String.format(Locale.US,
                    "\n\nThe PyroWave bitrate setting (%d Mbps) is above the confirmed budget; lower it to %d Mbps or less.",
                    bitrateKbps / 1000, link.requestedKbps / 1000));
        }
        message.append("\n\nPyroWave streams to this host now ask it to pace frames at this speed.");
        return message.toString();
    }
}
