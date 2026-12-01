package com.limelight.binding.video;

import android.os.Handler;
import android.os.HandlerThread;
import android.os.SystemClock;

import com.limelight.LimeLog;
import com.limelight.utils.DebugLogs;

import java.util.Locale;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Settings > Debug logging only: a frame-flow heartbeat while streaming, one line every 5 s with
 * the frames received, decoded and rendered since the last line, so a black or frozen stream
 * can be triaged from the log (and tests can check the stream from logcat). Same wording as
 * Moonlight Qt's debug mode (app/diagnostics/debugmode.cpp), without its event-loop age.
 *
 * Like Qt, it costs nothing with debug logging off: the counters only count while the heartbeat
 * runs (it starts with a stream only if debug logging is on), and lines stop as soon as debug
 * logging is turned off. Turned on mid-stream, it starts with the next stream.
 */
final class StreamHeartbeat {
    static final int INTERVAL_MS = 5000;

    private final AtomicLong received = new AtomicLong();
    private final AtomicLong decoded = new AtomicLong();
    private final AtomicLong rendered = new AtomicLong();
    private final AtomicLong droppedNetwork = new AtomicLong();

    // True between start() and stop() of a heartbeat that runs; gates every count
    private volatile boolean active;

    private HandlerThread thread;
    private Handler handler;
    private long startMs;
    private long lastReceived, lastDecoded, lastRendered, lastDroppedNetwork;

    void countReceived() {
        if (active) {
            received.incrementAndGet();
        }
    }

    void countDecoded() {
        if (active) {
            decoded.incrementAndGet();
        }
    }

    void countRendered(long frames) {
        if (active && frames != 0) {
            rendered.addAndGet(frames);
        }
    }

    void countDroppedNetwork(long frames) {
        if (active && frames != 0) {
            droppedNetwork.addAndGet(frames);
        }
    }

    /** True while the heartbeat runs (counts are wanted). */
    boolean isActive() {
        return active;
    }

    private final Runnable tick = new Runnable() {
        @Override
        public void run() {
            synchronized (StreamHeartbeat.this) {
                if (handler == null) {
                    return;
                }
                // Debug logging turned off mid-stream: no more lines (the totals still end it)
                if (DebugLogs.isEnabled()) {
                    logTick();
                }
                handler.postDelayed(this, INTERVAL_MS);
            }
        }
    };

    /** Starts the heartbeat if debug logging is on (idempotent). */
    synchronized void start() {
        if (!DebugLogs.isEnabled() || thread != null) {
            return;
        }
        thread = new HandlerThread("Video - Heartbeat");
        thread.start();
        handler = new Handler(thread.getLooper());
        startMs = SystemClock.uptimeMillis();
        lastReceived = received.get();
        lastDecoded = decoded.get();
        lastRendered = rendered.get();
        lastDroppedNetwork = droppedNetwork.get();
        active = true;
        LimeLog.info("[debug] Streaming heartbeat started (every " + INTERVAL_MS + " ms)");
        handler.postDelayed(tick, INTERVAL_MS);
    }

    /** Stops the heartbeat and logs the totals (idempotent; no-op if it never started). */
    synchronized void stop() {
        if (thread == null) {
            return;
        }
        active = false;
        handler.removeCallbacksAndMessages(null);
        handler = null;
        thread.quitSafely();
        thread = null;
        LimeLog.info(String.format((Locale) null,
                "[debug] Streaming heartbeat stopped: received %d, decoded %d, rendered %d, dropped network %d (stream totals)",
                received.get(), decoded.get(), rendered.get(), droppedNetwork.get()));
    }

    private void logTick() {
        long nowReceived = received.get(), nowDecoded = decoded.get();
        long nowRendered = rendered.get(), nowDropped = droppedNetwork.get();
        long dReceived = nowReceived - lastReceived, dDecoded = nowDecoded - lastDecoded;
        long dRendered = nowRendered - lastRendered, dDropped = nowDropped - lastDroppedNetwork;
        lastReceived = nowReceived;
        lastDecoded = nowDecoded;
        lastRendered = nowRendered;
        lastDroppedNetwork = nowDropped;

        // Name the first stage where frames stop, as Qt does
        String verdict;
        if (dReceived == 0) {
            verdict = "no video from host";
        }
        else if (dDecoded == 0) {
            verdict = "decoder produces no frames";
        }
        else if (dRendered == 0) {
            verdict = "renderer presents no frames";
        }
        else {
            verdict = "ok";
        }

        LimeLog.info(String.format((Locale) null,
                "[debug] heartbeat t=%ds: received +%d (total %d), decoded +%d (total %d), rendered +%d (total %d), " +
                        "dropped network +%d; status: %s",
                (SystemClock.uptimeMillis() - startMs) / 1000,
                dReceived, nowReceived, dDecoded, nowDecoded, dRendered, nowRendered, dDropped, verdict));
    }
}
