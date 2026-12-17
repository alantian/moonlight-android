package com.limelight.binding.audio;

import android.annotation.TargetApi;
import android.content.Context;
import android.media.AudioDeviceCallback;
import android.media.AudioDeviceInfo;
import android.media.AudioManager;
import android.media.Spatializer;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;

/**
 * Reports {@link SurroundAuto#current} now and after every output or spatial audio change, on the main thread,
 * until {@link #close}. Used by the settings to show what "Auto" surround gives now.
 */
public final class AutoAudioWatch implements AutoCloseable {
    public interface Listener {
        void onAutoAudioChanged(SurroundAutoPolicy.Result result);
    }

    private final Context context;
    private final AudioManager am;
    private final Listener listener;
    private Object deviceCallback;   // AudioDeviceCallback (M+)
    private Object spatialListener;  // Spatializer.OnSpatializerStateChangedListener (T+)
    // AudioManager.getSpatializer() returns a new Spatializer on every call, and a listener can only be
    // removed from the instance it was added to: keep that one (else close() throws).
    private Object spatializer;
    private boolean closed;

    public AutoAudioWatch(Context context, Listener listener) {
        this.context = context.getApplicationContext();
        this.am = (AudioManager) this.context.getSystemService(Context.AUDIO_SERVICE);
        this.listener = listener;

        update();
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            registerDevices();
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerSpatializer();
        }
    }

    public void update() {
        if (!closed) {
            listener.onAutoAudioChanged(SurroundAuto.current(context));
        }
    }

    @TargetApi(Build.VERSION_CODES.M)
    private void registerDevices() {
        AudioDeviceCallback callback = new AudioDeviceCallback() {
            @Override
            public void onAudioDevicesAdded(AudioDeviceInfo[] addedDevices) {
                update();
            }

            @Override
            public void onAudioDevicesRemoved(AudioDeviceInfo[] removedDevices) {
                update();
            }
        };
        am.registerAudioDeviceCallback(callback, new Handler(Looper.getMainLooper()));
        deviceCallback = callback;
    }

    @TargetApi(Build.VERSION_CODES.TIRAMISU)
    private void registerSpatializer() {
        Spatializer.OnSpatializerStateChangedListener l = new Spatializer.OnSpatializerStateChangedListener() {
            @Override
            public void onSpatializerEnabledChanged(Spatializer spat, boolean enabled) {
                update();
            }

            @Override
            public void onSpatializerAvailableChanged(Spatializer spat, boolean available) {
                update();
            }
        };
        Spatializer s = am.getSpatializer();
        s.addOnSpatializerStateChangedListener(context.getMainExecutor(), l);
        spatializer = s;
        spatialListener = l;
    }

    @Override
    public void close() {
        if (closed) {
            return;
        }
        closed = true;
        if (deviceCallback != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            am.unregisterAudioDeviceCallback((AudioDeviceCallback) deviceCallback);
            deviceCallback = null;
        }
        if (spatialListener != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            unregisterSpatializer();
        }
    }

    @TargetApi(Build.VERSION_CODES.TIRAMISU)
    private void unregisterSpatializer() {
        ((Spatializer) spatializer).removeOnSpatializerStateChangedListener(
                (Spatializer.OnSpatializerStateChangedListener) spatialListener);
        spatializer = null;
        spatialListener = null;
    }
}
