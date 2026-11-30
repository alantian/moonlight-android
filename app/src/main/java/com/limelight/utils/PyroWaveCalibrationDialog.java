package com.limelight.utils;

import android.app.Activity;
import android.app.AlertDialog;

import com.limelight.R;
import com.limelight.binding.PlatformBinding;
import com.limelight.nvstream.http.ComputerDetails;
import com.limelight.preferences.PreferenceConfiguration;

/**
 * "Calibrate PyroWave Link" host action (PC context menu), as the iOS host menu and Moonlight Qt:
 * explains why a PyroWave host can't be calibrated, or explains the test, then runs
 * PyroWaveLinkCalibrator with the streaming frame rate and PyroWave bitrate behind a progress dialog with
 * Stop, and shows the result. Nothing runs automatically.
 */
public final class PyroWaveCalibrationDialog {
    private PyroWaveCalibrationDialog() {}

    private static boolean usable(Activity activity) {
        return !activity.isFinishing() && !activity.isDestroyed();
    }

    private static void showMessage(Activity activity, String title, String message) {
        if (!usable(activity)) {
            return;
        }
        new AlertDialog.Builder(activity)
                .setTitle(title)
                .setMessage(message)
                .setPositiveButton(android.R.string.ok, null)
                .show();
    }

    public static void show(final Activity activity, final ComputerDetails host, final String uniqueId) {
        // Moonlight Qt's rules: a PyroWave host without the probe protocol gets an explanation instead
        // of a missing entry; the calibrator re-checks a fresh serverinfo
        String title = activity.getString(R.string.pcview_menu_calibrate_pyrowave);
        if (!host.pyroWaveCalibrationSupported) {
            showMessage(activity, title, activity.getString(R.string.pyrowave_calibration_unsupported, host.name));
            return;
        }
        if (!host.canCalibratePyroWave()) {
            showMessage(activity, title, activity.getString(R.string.pyrowave_calibration_busy));
            return;
        }

        PreferenceConfiguration prefs = PreferenceConfiguration.readPreferences(activity);
        final int fps = prefs.fps;
        // The Video bitrate while PyroWave is the codec (it's what PyroWave streams use), else 200 Mbps
        final int bitrateKbps = prefs.getPyroWaveBitrate();
        String saved = PyroWaveLinkCalibrator.calibrationSummary(activity, host.uuid);
        String message = activity.getString(R.string.pyrowave_calibration_intro, host.name, bitrateKbps / 1000, fps) +
                "\n\n" + activity.getString(prefs.videoFormat == PreferenceConfiguration.FormatOption.FORCE_PYROWAVE ?
                        R.string.pyrowave_calibration_bitrate_setting : R.string.pyrowave_calibration_bitrate_other_codec,
                        bitrateKbps / 1000) +
                (saved != null ? "\n\n" + saved : "");
        AlertDialog.Builder intro = new AlertDialog.Builder(activity)
                .setTitle(title)
                .setMessage(message)
                .setPositiveButton(R.string.pyrowave_calibration_start, (dialog, which) -> run(activity, host, uniqueId, fps, bitrateKbps))
                .setNegativeButton(android.R.string.cancel, null);
        if (saved != null) {
            intro.setNeutralButton(R.string.pyrowave_calibration_forget,
                    (dialog, which) -> PyroWaveLinkCalibrator.forgetCalibration(activity, host.uuid));
        }
        intro.show();
    }

    private static void run(final Activity activity, ComputerDetails host, String uniqueId, int fps, int bitrateKbps) {
        if (!usable(activity)) {
            return;
        }
        final PyroWaveLinkCalibrator calibrator = new PyroWaveLinkCalibrator(activity, host, uniqueId,
                PlatformBinding.getCryptoProvider(activity));
        final AlertDialog progress = new AlertDialog.Builder(activity)
                .setTitle(R.string.pyrowave_calibration_running)
                .setMessage(activity.getString(R.string.pyrowave_calibration_checking))
                .setCancelable(false)
                .setNegativeButton(R.string.pyrowave_calibration_stop, (dialog, which) -> calibrator.cancel())
                .show();
        calibrator.start(fps, bitrateKbps, new PyroWaveLinkCalibrator.Listener() {
            @Override
            public void onProgress(String message) {
                if (progress.isShowing()) {
                    progress.setMessage(message);
                }
            }

            @Override
            public void onComplete(boolean saved, String message) {
                if (progress.isShowing() && usable(activity)) {
                    progress.dismiss();
                }
                showMessage(activity, activity.getString(saved ? R.string.pyrowave_calibration_done :
                        R.string.pyrowave_calibration_result), message);
            }
        });
    }
}
