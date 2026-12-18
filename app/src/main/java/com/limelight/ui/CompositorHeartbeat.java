package com.limelight.ui;

import android.annotation.TargetApi;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.PixelFormat;
import android.graphics.PorterDuff;
import android.graphics.drawable.ColorDrawable;
import android.os.Build;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Looper;
import android.view.Gravity;
import android.view.Surface;
import android.view.SurfaceControl;
import android.view.SurfaceView;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;

import com.limelight.LimeLog;

/**
 * Keeps the display compositor compositing a second layer next to the video surface while a
 * stream runs (Settings › TV display keepalive).
 *
 * <p>Some Android TV firmware takes an unstable direct-composition path when the video
 * SurfaceView is the only visible content: frame callbacks stall, the picture stutters, flashes,
 * freezes or the device restarts, unless something such as the performance overlay is drawn over
 * it.
 *
 * <ul>
 *   <li>Android 10+ (API 29+) with a valid {@link SurfaceControl} on the video
 *   {@link SurfaceView}: a 1x1 fully transparent child {@link SurfaceControl} above the video,
 *   cleared once a second on its own {@link HandlerThread}. Nothing is visible and the UI thread
 *   does no work.</li>
 *   <li>Older Android, or when that fails at runtime: a 1 px nearly transparent {@link View} in the
 *   top-left corner of the video's window whose colour changes every 100 ms.</li>
 * </ul>
 *
 * <p>Originally from derflacco/moonlight-android@784b4eca (a 1 dp black dot in the layout, colour
 * changing every 100 ms). The child SurfaceControl layer, the near-transparent fallback and
 * the dot being added and removed at runtime follow RamazanKara/nightjar@c2b02e8c5.
 *
 * <p>Main thread only, except the SurfaceControl ticks, which run on their own thread.
 */
public final class CompositorHeartbeat {
    static final long VIEW_INTERVAL_MS = 100L;
    static final long SURFACE_CONTROL_INTERVAL_MS = 1000L;
    // Near-zero alpha, so the fallback dot can't be seen on black or white
    static final int FALLBACK_COLOR_ONE = 0x02010101;
    static final int FALLBACK_COLOR_TWO = 0x03010101;

    private final ViewGroup holder;
    private final SurfaceView targetSurfaceView;
    private boolean useSurfaceControl;
    private boolean surfaceControlFailed;

    private View dot;
    private final ColorDrawable color = new ColorDrawable(FALLBACK_COLOR_ONE);
    private final Handler uiHandler = new Handler(Looper.getMainLooper());
    private Runnable removeDot;

    private HandlerThread scThread;
    private Handler scHandler;
    private SurfaceControl scLayer;
    private volatile Surface scSurface;

    private volatile boolean running;
    private volatile boolean surfaceControlFramePosted;
    private boolean alternatePhase;

    private final Runnable viewHeartbeat = new Runnable() {
        @Override
        public void run() {
            if (!running || dot == null) {
                return;
            }
            color.setColor(alternatePhase ? FALLBACK_COLOR_TWO : FALLBACK_COLOR_ONE);
            alternatePhase = !alternatePhase;
            uiHandler.postDelayed(this, VIEW_INTERVAL_MS);
        }
    };

    /**
     * A heartbeat for the stream in {@code surfaceView}, whose parent window view is
     * {@code holder}. Nothing happens until {@link #start()}.
     */
    public CompositorHeartbeat(ViewGroup holder, SurfaceView surfaceView) {
        if (holder == null) {
            throw new IllegalArgumentException("holder must not be null");
        }
        this.holder = holder;
        this.targetSurfaceView = surfaceView;
        this.useSurfaceControl = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && hasValidSurfaceControl(surfaceView);
    }

    @TargetApi(Build.VERSION_CODES.Q)
    private static boolean hasValidSurfaceControl(SurfaceView surfaceView) {
        if (surfaceView == null) {
            return false;
        }
        SurfaceControl sc = surfaceView.getSurfaceControl();
        return sc != null && sc.isValid();
    }

    public boolean running() {
        return running;
    }

    /** True when backed by the invisible child {@link SurfaceControl}. */
    public boolean usesSurfaceControl() {
        return useSurfaceControl;
    }

    /**
     * False when a new heartbeat should replace this one: the video's SurfaceControl was replaced
     * or became usable after this one fell back to the View.
     */
    public boolean isCurrent() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            return true;
        }
        boolean valid = hasValidSurfaceControl(targetSurfaceView);
        if (useSurfaceControl) {
            return valid;
        }
        return surfaceControlFailed || !valid;
    }

    /** Starts the keepalive. */
    public void start() {
        if (running) {
            return;
        }
        running = true;
        surfaceControlFramePosted = false;
        alternatePhase = false;
        if (useSurfaceControl && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            if (startSurfaceControl()) {
                return;
            }
            useSurfaceControl = false;
            surfaceControlFailed = true;
            LimeLog.warning("Compositor keepalive: SurfaceControl layer failed to start; using a view");
        }
        startViewHeartbeat();
    }

    /** Stops the keepalive and removes its layer or view. */
    public void stop() {
        running = false;
        if (useSurfaceControl && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            stopSurfaceControl();
            return;
        }
        uiHandler.removeCallbacks(viewHeartbeat);
        if (dot != null) {
            dot.setVisibility(View.GONE);
            if (dot.getParent() == holder) {
                uiHandler.removeCallbacks(removeDot);
                uiHandler.post(removeDot);
            }
        }
    }

    private void startViewHeartbeat() {
        if (dot == null) {
            final View view = new View(holder.getContext());
            view.setBackground(color);
            // Never takes focus, touch or accessibility focus: input goes to the views below
            view.setFocusable(false);
            view.setFocusableInTouchMode(false);
            view.setClickable(false);
            view.setLongClickable(false);
            view.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            dot = view;
            removeDot = () -> {
                if (!running && view.getParent() == holder) {
                    holder.removeView(view);
                }
            };
        }
        uiHandler.removeCallbacks(removeDot);
        dot.setVisibility(View.VISIBLE);
        if (dot.getParent() != holder) {
            holder.addView(dot, new FrameLayout.LayoutParams(1, 1, Gravity.TOP | Gravity.LEFT));
        }
        LimeLog.info("Compositor keepalive started: view (" + VIEW_INTERVAL_MS + " ms)");
        viewHeartbeat.run();
    }

    @TargetApi(Build.VERSION_CODES.Q)
    private boolean startSurfaceControl() {
        SurfaceControl parentSc = targetSurfaceView != null ? targetSurfaceView.getSurfaceControl() : null;
        if (parentSc == null || !parentSc.isValid()) {
            return false;
        }
        SurfaceControl child = null;
        Surface surface = null;
        try {
            child = new SurfaceControl.Builder()
                    .setName("MoonlightCompositorKeepalive")
                    .setParent(parentSc)
                    .setBufferSize(1, 1)
                    .setFormat(PixelFormat.RGBA_8888)
                    .setOpaque(false)
                    .build();
            try (SurfaceControl.Transaction tx = new SurfaceControl.Transaction()) {
                tx.setLayer(child, 1)
                        .setAlpha(child, 1.0f)
                        .setVisibility(child, true)
                        .apply();
            }
            surface = new Surface(child);
        } catch (RuntimeException e) {
            LimeLog.warning("Compositor keepalive: SurfaceControl start failed: " + e);
            releaseSurfaceControlResources(surface, child);
            return false;
        }

        final Surface tickSurface = surface;
        scLayer = child;
        scSurface = surface;
        scThread = new HandlerThread("CompositorKeepalive");
        scThread.start();
        final Handler handler = new Handler(scThread.getLooper());
        scHandler = handler;
        LimeLog.info("Compositor keepalive started: SurfaceControl layer (" + SURFACE_CONTROL_INTERVAL_MS + " ms)");
        handler.post(new Runnable() {
            @Override
            public void run() {
                if (!running || scSurface != tickSurface) {
                    return;
                }
                if (!postSurfaceControlTick(tickSurface) && !surfaceControlFramePosted) {
                    // Never managed a frame on this layer: use the view instead
                    uiHandler.post(() -> fallBackToView(tickSurface));
                    return;
                }
                handler.postDelayed(this, SURFACE_CONTROL_INTERVAL_MS);
            }
        });
        return true;
    }

    private boolean postSurfaceControlTick(Surface surface) {
        if (surface == null || !surface.isValid()) {
            return false;
        }
        try {
            Canvas canvas = surface.lockCanvas(null);
            if (canvas == null) {
                return false;
            }
            try {
                canvas.drawColor(Color.TRANSPARENT, PorterDuff.Mode.CLEAR);
            } finally {
                surface.unlockCanvasAndPost(canvas);
            }
            surfaceControlFramePosted = true;
            return true;
        } catch (RuntimeException e) {
            LimeLog.warning("Compositor keepalive tick failed: " + e);
            return false;
        }
    }

    @TargetApi(Build.VERSION_CODES.Q) // Only reached from startSurfaceControl()
    private void fallBackToView(Surface failedSurface) {
        if (!running || !useSurfaceControl || scSurface != failedSurface) {
            return;
        }
        stopSurfaceControl();
        useSurfaceControl = false;
        surfaceControlFailed = true;
        LimeLog.warning("Compositor keepalive: no frame on the SurfaceControl layer; using a view");
        startViewHeartbeat();
    }

    @TargetApi(Build.VERSION_CODES.Q)
    private void stopSurfaceControl() {
        final Handler handler = scHandler;
        final HandlerThread thread = scThread;
        final Surface surface = scSurface;
        final SurfaceControl layer = scLayer;
        scHandler = null;
        scThread = null;
        scSurface = null;
        scLayer = null;
        if (handler != null && thread != null) {
            // Released on the tick thread, so a tick in progress finishes with the surface first
            handler.removeCallbacksAndMessages(null);
            handler.post(() -> {
                releaseSurfaceControlResources(surface, layer);
                thread.quitSafely();
            });
        }
        else {
            releaseSurfaceControlResources(surface, layer);
            if (thread != null) {
                thread.quitSafely();
            }
        }
    }

    @TargetApi(Build.VERSION_CODES.Q)
    private static void releaseSurfaceControlResources(Surface surface, SurfaceControl layer) {
        if (surface != null) {
            try {
                surface.release();
            } catch (RuntimeException ignored) {
            }
        }
        if (layer != null) {
            try {
                if (layer.isValid()) {
                    try (SurfaceControl.Transaction tx = new SurfaceControl.Transaction()) {
                        tx.reparent(layer, null).apply();
                    }
                }
            } catch (RuntimeException ignored) {
            }
            try {
                layer.release();
            } catch (RuntimeException ignored) {
            }
        }
    }
}
