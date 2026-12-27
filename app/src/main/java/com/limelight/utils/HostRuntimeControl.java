package com.limelight.utils;

import android.os.Handler;
import android.os.HandlerThread;
import android.os.SystemClock;

import com.limelight.LimeLog;
import com.limelight.nvstream.http.ComputerDetails;
import com.limelight.nvstream.http.HostHttpResponseException;
import com.limelight.nvstream.http.LimelightCryptoProvider;
import com.limelight.nvstream.http.NvHTTP;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.security.cert.X509Certificate;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Vibeshine in-stream host controls, all feature-detected and all off the UI thread:
 * <ul>
 * <li>Runtime bitrate (GET /bitrate?bitrate=kbps), enabled only if GET /api/abr/capabilities
 *     lists "runtime_bitrate". Never probed on GFE.</li>
 * <li>Hardware metrics (GET /api/hardware-metrics), polled only if serverinfo advertises
 *     HardwareMetricsVersion=1 and the caller wants them (performance overlay shown).</li>
 * <li>The host's frame-limiter configuration (serverinfo FrameLimiter*), as a read-only
 *     performance overlay line.</li>
 * </ul>
 * Stock Sunshine/GFE hosts end up with both features disabled and nothing new shown.
 * Listener callbacks arrive on worker threads.
 */
public class HostRuntimeControl {
    public interface Listener {
        // Runtime bitrate became available (called at most once)
        void onRuntimeBitrateAvailable();
        // Result of a bitrate change: applied bitrate in kbps, or 0 with an error message
        void onBitrateChangeResult(int requestedKbps, int appliedKbps, String error);
        // Formatted host metrics for the performance overlay, or null to clear them
        void onHostMetricsUpdate(String text);
        // Static host info line for the performance overlay (frame limiter configuration).
        // Called at most once, and only if the host reports it.
        void onHostInfoUpdate(String text);
    }

    public static final int MIN_BITRATE_KBPS = 500;
    // Vibeshine master (and older) clamp GET /bitrate at 500 Mbps. Canary (019f6add4) lifts
    // that clamp; we only go above it once the host has shown it applies more.
    public static final int LEGACY_MAX_BITRATE_KBPS = 500000;
    // Stock-codec maximum of the Video bitrate (a host's int bps conversion overflows above ~2147 Mbps)
    public static final int EXTENDED_MAX_BITRATE_KBPS = 2000000;

    // Hardware metrics: low poll rate, never faster than the host's interval_ms
    private static final long METRICS_MIN_POLL_INTERVAL_MS = 2000;
    private static final long METRICS_MAX_BACKOFF_MS = 30000;
    // The host answers 409 until our video transport is RUNNING
    private static final long METRICS_STARTUP_GRACE_MS = 15000;

    private final Listener listener;
    private final ComputerDetails.AddressTuple address;
    private final int httpsPort;
    private final String uniqueId;
    private final X509Certificate serverCert;
    private final boolean preferHttps;
    private final LimelightCryptoProvider cryptoProvider;
    private final boolean wantMetrics;
    private final int initialBitrateKbps;

    private HandlerThread controlThread;
    private Handler controlHandler;
    private HandlerThread metricsThread;
    private Handler metricsHandler;

    private volatile boolean stopped;
    private volatile boolean runtimeBitrateSupported;

    // Bitrate requested by the user (coalesces rapid changes) and the last one the host applied
    private final AtomicInteger desiredBitrateKbps;
    private volatile int currentBitrateKbps;

    // Highest bitrate the user may select. Raised above 500 Mbps only if /api/abr/capabilities
    // advertises "max_bitrate_kbps" or the host applied a request above 500 Mbps unclamped.
    private volatile int maxBitrateKbps = LEGACY_MAX_BITRATE_KBPS;
    // null = unknown, TRUE = host lifts the legacy clamp, FALSE = it doesn't
    private volatile Boolean uncapped;

    // Metrics thread only
    private NvHTTP metricsHttp;
    private long metricsStartTime;
    private long metricsBackoffMs = METRICS_MIN_POLL_INTERVAL_MS;

    public HostRuntimeControl(Listener listener, ComputerDetails.AddressTuple address, int httpsPort,
                              String uniqueId, X509Certificate serverCert, boolean preferHttps,
                              LimelightCryptoProvider cryptoProvider,
                              int initialBitrateKbps, boolean wantMetrics) {
        this.listener = listener;
        this.address = address;
        this.httpsPort = httpsPort;
        this.uniqueId = uniqueId;
        this.serverCert = serverCert;
        this.preferHttps = preferHttps;
        this.cryptoProvider = cryptoProvider;
        this.wantMetrics = wantMetrics;
        this.initialBitrateKbps = initialBitrateKbps;
        this.currentBitrateKbps = initialBitrateKbps;
        this.desiredBitrateKbps = new AtomicInteger(initialBitrateKbps);
    }

    private NvHTTP newHttp() throws java.io.IOException {
        return new NvHTTP(address, httpsPort, uniqueId, serverCert, cryptoProvider, preferHttps);
    }

    /**
     * A fresh, not yet started instance for a new host session of the same stream (auto-reconnect).
     * The host restarts a reconnected stream at the launch bitrate, so runtime bitrate steps from
     * before the drop no longer apply, and detection and the host-metrics 409 grace window start
     * over (as in our Qt client, 0593f902).
     */
    public HostRuntimeControl newSession() {
        return new HostRuntimeControl(listener, address, httpsPort, uniqueId, serverCert, preferHttps,
                cryptoProvider, initialBitrateKbps, wantMetrics);
    }

    /**
     * This instance if it already starts at the given launch bitrate, otherwise a fresh, not yet
     * started one that does (the PyroWave bitrate replaces the stock one once PyroWave is offered).
     * Call before start().
     */
    public HostRuntimeControl withLaunchBitrate(int launchBitrateKbps) {
        if (launchBitrateKbps <= 0 || launchBitrateKbps == initialBitrateKbps) {
            return this;
        }
        return new HostRuntimeControl(listener, address, httpsPort, uniqueId, serverCert, preferHttps,
                cryptoProvider, launchBitrateKbps, wantMetrics);
    }

    /** Call once the stream has started. Detection happens in the background. */
    public synchronized void start() {
        if (controlThread != null || stopped) {
            return;
        }

        // Paired CA-trusted hosts have no stored certificate pin.
        if (serverCert == null && !preferHttps) {
            return;
        }

        controlThread = new HandlerThread("HostRuntimeControl");
        controlThread.start();
        controlHandler = new Handler(controlThread.getLooper());
        controlHandler.post(this::detect);
    }

    public synchronized void stop() {
        stopped = true;
        if (controlThread != null) {
            controlThread.quit();
            controlThread = null;
        }
        if (metricsThread != null) {
            metricsThread.quit();
            metricsThread = null;
        }
    }

    public boolean isRuntimeBitrateSupported() {
        return runtimeBitrateSupported && !stopped;
    }

    public int getCurrentBitrateKbps() {
        return currentBitrateKbps;
    }

    /**
     * Highest runtime bitrate the host accepts: 500 Mbps until it advertises
     * "max_bitrate_kbps" or applies a request above 500 Mbps unclamped.
     */
    public int getMaxBitrateKbps() {
        return maxBitrateKbps;
    }

    /** Step the bitrate by ~10% (at least 1 Mbps) up or down. */
    public void stepBitrate(boolean up) {
        int base = desiredBitrateKbps.get();
        int step = Math.max(1000, base / 10);
        int next = up ? base + step : base - step;
        int ceiling = maxBitrateKbps;
        if (up && uncapped == null && base >= LEGACY_MAX_BITRATE_KBPS) {
            // At the legacy cap without knowing whether the host lifts it: send one step
            // above 500 Mbps and learn from the applied value (master answers 500 Mbps).
            ceiling = EXTENDED_MAX_BITRATE_KBPS;
        }
        if (up) {
            next = Math.min(next, Math.max(ceiling, base));
        }
        setBitrateInternal(next, Math.max(ceiling, base));
    }

    public void setBitrate(int kbps) {
        // As Qt requestBitrateKbps: never below the current bitrate, so picking the current
        // preset (e.g. an 800 Mbps PyroWave launch on a 500 Mbps-cap host) keeps it
        setBitrateInternal(kbps, Math.max(maxBitrateKbps, currentBitrateKbps));
    }

    private void setBitrateInternal(int kbps, int ceiling) {
        if (!isRuntimeBitrateSupported()) {
            return;
        }
        desiredBitrateKbps.set(Math.max(MIN_BITRATE_KBPS, Math.min(ceiling, kbps)));
        synchronized (this) {
            if (controlHandler != null && !stopped) {
                controlHandler.post(this::applyBitrate);
            }
        }
    }

    // Control thread
    private void detect() {
        ComputerDetails details;
        NvHTTP http;
        try {
            http = newHttp();
            details = http.getComputerDetails(http.getAuthenticatedServerInfo(true));
        } catch (Exception e) {
            LimeLog.warning("HostRuntimeControl: serverinfo failed: " + e);
            return;
        }

        if (stopped) {
            return;
        }

        String limiter = details.frameLimiterDescription();
        if (limiter != null) {
            listener.onHostInfoUpdate("Host frame limiter: " + limiter);
        }

        if (wantMetrics && details.hardwareMetricsVersion == 1) {
            startMetrics();
        }

        // GFE never had these endpoints, so don't even probe it
        if (details.nvidiaServer) {
            return;
        }

        try {
            NvHTTP.HttpsResponse resp = http.getHttpsApi("api/abr/capabilities");
            if (!isAbrCapabilitiesBody(resp.code, resp.body)) {
                // Stock Sunshine: 404, or HTTP 200 with its XML <root status_code="404"/>
                // for unknown paths. Unsupported, nothing worth logging.
                return;
            }
            JSONArray features = new JSONObject(resp.body).optJSONArray("features");
            boolean supported = false;
            if (features != null) {
                for (int i = 0; i < features.length(); i++) {
                    if ("runtime_bitrate".equals(features.optString(i))) {
                        supported = true;
                        break;
                    }
                }
            }
            if (supported) {
                // Not sent by Vibeshine master or canary (as of 55001b69a); honoured if added
                JSONObject caps = new JSONObject(resp.body);
                long advertisedMax = caps.optLong("max_bitrate_kbps", 0);
                if (advertisedMax > LEGACY_MAX_BITRATE_KBPS) {
                    maxBitrateKbps = (int) Math.min(advertisedMax, EXTENDED_MAX_BITRATE_KBPS);
                    uncapped = Boolean.TRUE;
                }
            }
            if (supported && !stopped) {
                LimeLog.info("HostRuntimeControl: host supports runtime bitrate changes");
                runtimeBitrateSupported = true;
                listener.onRuntimeBitrateAvailable();
            }
        } catch (Exception e) {
            LimeLog.info("HostRuntimeControl: ABR capabilities probe failed: " + e);
        }
    }

    /**
     * Whether an /api/abr/capabilities reply can be a Vibeshine capabilities document: HTTP 200
     * with a JSON object body. Stock Sunshine answers unknown paths with HTTP 200 and an XML
     * {@code <root status_code="404"/>}, which (like any non-JSON reply) means "not supported".
     */
    static boolean isAbrCapabilitiesBody(int httpCode, String body) {
        if (httpCode != 200 || body == null) {
            return false;
        }
        for (int i = 0; i < body.length(); i++) {
            char c = body.charAt(i);
            if (c == '\uFEFF' || Character.isWhitespace(c)) {
                continue;
            }
            return c == '{';
        }
        return false;
    }

    // Control thread
    private void applyBitrate() {
        int target = desiredBitrateKbps.get();
        if (stopped || target == currentBitrateKbps) {
            // Already applied, or coalesced into an earlier request
            return;
        }

        try {
            int applied = newHttp().setRuntimeBitrate(target);
            currentBitrateKbps = applied;
            if (target > LEGACY_MAX_BITRATE_KBPS && uncapped == null) {
                // A host that applies more than 500 Mbps has lifted the legacy clamp (canary);
                // anything else (master clamps to 500 Mbps, or the host's own maximum is
                // lower) keeps the legacy cap for this session.
                uncapped = applied > LEGACY_MAX_BITRATE_KBPS;
                if (uncapped) {
                    maxBitrateKbps = EXTENDED_MAX_BITRATE_KBPS;
                }
                LimeLog.info("HostRuntimeControl: runtime bitrate above " + LEGACY_MAX_BITRATE_KBPS +
                        " kbps " + (uncapped ? "allowed" : "clamped by host"));
            }
            // Keep stepping from what the host actually applied (it clamps to its maximum)
            desiredBitrateKbps.compareAndSet(target, applied);
            if (!stopped) {
                listener.onBitrateChangeResult(target, applied, null);
            }
        } catch (HostHttpResponseException e) {
            desiredBitrateKbps.compareAndSet(target, currentBitrateKbps);
            if (!stopped) {
                listener.onBitrateChangeResult(target, 0, e.getErrorCode() + ": " + e.getErrorMessage());
            }
        } catch (Exception e) {
            desiredBitrateKbps.compareAndSet(target, currentBitrateKbps);
            if (!stopped) {
                listener.onBitrateChangeResult(target, 0, e.getMessage() != null ? e.getMessage() : e.toString());
            }
        }
    }

    private synchronized void startMetrics() {
        if (stopped || metricsThread != null) {
            return;
        }
        metricsThread = new HandlerThread("HostMetrics");
        metricsThread.start();
        metricsHandler = new Handler(metricsThread.getLooper());
        metricsStartTime = SystemClock.uptimeMillis();
        metricsHandler.post(this::pollMetrics);
    }

    private synchronized void scheduleMetrics(long delayMs) {
        if (!stopped && metricsThread != null) {
            metricsHandler.postDelayed(this::pollMetrics, delayMs);
        }
    }

    // Metrics thread. Requests are sequential, so at most one is ever in flight.
    private void pollMetrics() {
        if (stopped) {
            return;
        }

        int status;
        String body;
        try {
            if (metricsHttp == null) {
                metricsHttp = newHttp();
            }
            NvHTTP.HttpsResponse resp = metricsHttp.getHttpsApi("api/hardware-metrics");
            status = resp.code;
            body = resp.body;
        } catch (Exception e) {
            status = 0;
            body = null;
        }

        if (stopped) {
            return;
        }

        if (status == 200) {
            long interval = METRICS_MIN_POLL_INTERVAL_MS;
            String text = null;
            try {
                JSONObject root = new JSONObject(body);
                if (root.optInt("version") == 1) {
                    text = formatMetrics(root);
                    interval = Math.max(interval, root.optLong("interval_ms", 0));
                }
            } catch (JSONException e) {
                LimeLog.warning("HostRuntimeControl: bad hardware metrics JSON: " + e);
            }
            listener.onHostMetricsUpdate(text);
            metricsBackoffMs = METRICS_MIN_POLL_INTERVAL_MS;
            scheduleMetrics(interval);
        }
        else if (status == 403 || status == 404 ||
                (status == 409 && SystemClock.uptimeMillis() - metricsStartTime > METRICS_STARTUP_GRACE_MS)) {
            // Disabled/not authorized, or we don't own a running stream: stop polling
            LimeLog.info("HostRuntimeControl: hardware metrics unavailable (HTTP " + status + "), stopping");
            listener.onHostMetricsUpdate(null);
        }
        else {
            // 409 during stream startup, 503 busy, or a transport error: back off
            listener.onHostMetricsUpdate(null);
            scheduleMetrics(metricsBackoffMs);
            metricsBackoffMs = Math.min(metricsBackoffMs * 2, METRICS_MAX_BACKOFF_MS);
        }
    }

    private static String pct(JSONObject o, String key) {
        return String.format(Locale.ROOT, "%.0f%%", o.optDouble(key));
    }

    static String formatMetrics(JSONObject root) {
        StringBuilder sb = new StringBuilder();

        JSONObject cpu = root.optJSONObject("cpu");
        if (cpu != null && cpu.has("cpu_usage_percent")) {
            sb.append("Host CPU usage: ").append(pct(cpu, "cpu_usage_percent"));
        }

        JSONArray gpus = root.optJSONArray("gpus");
        if (gpus != null) {
            for (int i = 0; i < gpus.length(); i++) {
                JSONObject gpu = gpus.optJSONObject(i);
                if (gpu == null) {
                    continue;
                }
                JSONObject m = gpu.optJSONObject("metrics");
                if (m == null) {
                    continue;
                }

                StringBuilder parts = new StringBuilder();
                if (m.has("gpu_usage_percent")) {
                    appendPart(parts, pct(m, "gpu_usage_percent") + " load");
                }
                if (m.has("gpu_encoder_percent")) {
                    appendPart(parts, pct(m, "gpu_encoder_percent") + " encoder");
                }
                if (m.has("gpu_temperature_c")) {
                    appendPart(parts, String.format(Locale.ROOT, "%.0f °C", m.optDouble("gpu_temperature_c")));
                }
                if (m.has("gpu_vram_used_mb")) {
                    String vram = String.format(Locale.ROOT, "VRAM %.0f MB", m.optDouble("gpu_vram_used_mb"));
                    if (m.has("gpu_vram_usage_percent")) {
                        vram += " (" + pct(m, "gpu_vram_usage_percent") + ")";
                    }
                    appendPart(parts, vram);
                }
                else if (m.has("gpu_vram_usage_percent")) {
                    appendPart(parts, "VRAM " + pct(m, "gpu_vram_usage_percent"));
                }
                if (parts.length() == 0) {
                    continue;
                }

                String name = gpu.optString("name", "");
                if (name.length() > 40) {
                    name = name.substring(0, 40);
                }
                if (sb.length() > 0) {
                    sb.append('\n');
                }
                sb.append("Host GPU").append(name.isEmpty() ? "" : " (" + name + ")")
                        .append(": ").append(parts);
            }
        }

        return sb.length() > 0 ? sb.toString() : null;
    }

    private static void appendPart(StringBuilder sb, String part) {
        if (sb.length() > 0) {
            sb.append(", ");
        }
        sb.append(part);
    }
}
