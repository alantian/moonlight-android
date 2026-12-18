package com.limelight.ui;

import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.SurfaceView;
import android.view.ViewGroup;

import com.limelight.LimeLog;
import com.limelight.binding.video.CompositorWatch;
import com.limelight.preferences.PreferenceConfiguration;

/**
 * Settings › TV display keepalive, for the stream activity: runs a {@link CompositorHeartbeat}
 * always ({@code always}), only while {@link CompositorWatch} finds the display's frame callbacks
 * dead or the picture juddering ({@code auto}), or never ({@code off}, stock behaviour: no watch,
 * no frame-rendered listener, no extra layer).
 *
 * <p>Main thread only. The decoder feeds {@link #watch()}.
 */
public final class CompositorKeepalive {
    /** Says whether something else already draws over the video (the performance overlay). */
    public interface OverlayState {
        boolean isOverlayVisible();
    }

    static final long POLL_INTERVAL_MS = 1000L;
    static final long PULSE_MS = 500L;

    private final ViewGroup holder;
    private final SurfaceView surfaceView;
    private final String mode;
    private final OverlayState overlayState;
    private final CompositorWatch watch;
    private final Handler handler = new Handler(Looper.getMainLooper());

    private CompositorHeartbeat heartbeat;
    private boolean active;
    private boolean autoKeepOn;
    private boolean pulse;

    private final Runnable endPulse = () -> {
        pulse = false;
        update();
    };

    private final Runnable pollWatch = new Runnable() {
        @Override
        public void run() {
            if (!active || watch == null) {
                return;
            }
            poll();
            handler.postDelayed(this, POLL_INTERVAL_MS);
        }
    };

    public CompositorKeepalive(ViewGroup holder, SurfaceView surfaceView, String mode, OverlayState overlayState) {
        this.holder = holder;
        this.surfaceView = surfaceView;
        this.mode = mode;
        this.overlayState = overlayState;
        this.watch = PreferenceConfiguration.TV_KEEPALIVE_AUTO.equals(mode) ? new CompositorWatch() : null;
        if (!PreferenceConfiguration.TV_KEEPALIVE_OFF.equals(mode)) {
            LimeLog.info("TV display keepalive: " + mode);
        }
    }

    /** The automatic mode's watch for the decoder to feed, or null when not in automatic mode. */
    public CompositorWatch watch() {
        return watch;
    }

    /**
     * Whether the stream is showing in the foreground window (connected, started, not in
     * picture-in-picture). The keepalive and the watch run only while it is.
     */
    public void setStreamActive(boolean streamActive) {
        if (active == streamActive) {
            return;
        }
        active = streamActive;
        handler.removeCallbacks(pollWatch);
        if (watch != null) {
            watch.resetWindow();
            if (!active && !watch.isLockedOn()) {
                autoKeepOn = false;
                pulse = false;
                handler.removeCallbacks(endPulse);
            }
            if (active) {
                handler.postDelayed(pollWatch, POLL_INTERVAL_MS);
            }
        }
        update();
    }

    /** Stops everything for good (activity destroyed). */
    public void release() {
        active = false;
        handler.removeCallbacksAndMessages(null);
        update();
    }

    private void poll() {
        int action = watch.poll(System.nanoTime(),
                overlayState != null && overlayState.isOverlayVisible(), false);
        String event;
        while ((event = watch.takeEvent()) != null) {
            LimeLog.info(event);
        }
        switch (action) {
            case CompositorWatch.ACTION_PULSE:
                pulse = true;
                handler.removeCallbacks(endPulse);
                handler.postAtTime(endPulse, SystemClock.uptimeMillis() + PULSE_MS);
                break;
            case CompositorWatch.ACTION_KEEP_ON:
                autoKeepOn = true;
                break;
            case CompositorWatch.ACTION_STOP:
                autoKeepOn = false;
                break;
            default:
                return;
        }
        update();
    }

    private void update() {
        boolean show = active && holder != null
                && (PreferenceConfiguration.TV_KEEPALIVE_ALWAYS.equals(mode) || autoKeepOn || pulse);
        if (heartbeat != null && (!show || !heartbeat.isCurrent())) {
            heartbeat.stop();
            heartbeat = null;
        }
        if (show && heartbeat == null) {
            heartbeat = new CompositorHeartbeat(holder, surfaceView);
            heartbeat.start();
        }
    }
}
