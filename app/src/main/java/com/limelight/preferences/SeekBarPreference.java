package com.limelight.preferences;

import android.app.AlertDialog;
import android.content.Context;
import android.os.Bundle;
import android.preference.DialogPreference;
import android.util.AttributeSet;
import android.util.Log;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.View.OnClickListener;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.SeekBar;
import android.widget.TextView;

import java.util.Locale;

// Based on a Stack Overflow example: http://stackoverflow.com/questions/1974193/slider-on-my-preferencescreen
public class SeekBarPreference extends DialogPreference
{
    private static final String ANDROID_SCHEMA_URL = "http://schemas.android.com/apk/res/android";
    private static final String SEEKBAR_SCHEMA_URL = "http://schemas.moonlight-stream.com/apk/res/seekbar";

    private SeekBar seekBar;
    private TextView valueText;
    private final Context context;

    private final String dialogMessage;
    private final String suffix;
    private final int defaultValue;
    private int maxValue;
    private int minValue;
    private int stepSize;
    private int keyStepSize;
    // Optional: below fineKeyStepBelow a D-pad / arrow press moves fineKeyStep instead of keyStepSize
    private int fineKeyStep;
    private int fineKeyStepBelow;
    private final int divisor;
    private int currentValue;

    public SeekBarPreference(Context context, AttributeSet attrs) {
        super(context, attrs);
        this.context = context;

        // Read the message from XML
        int dialogMessageId = attrs.getAttributeResourceValue(ANDROID_SCHEMA_URL, "dialogMessage", 0);
        if (dialogMessageId == 0) {
            dialogMessage = attrs.getAttributeValue(ANDROID_SCHEMA_URL, "dialogMessage");
        }
        else {
            dialogMessage = context.getString(dialogMessageId);
        }

        // Get the suffix for the number displayed in the dialog
        int suffixId = attrs.getAttributeResourceValue(ANDROID_SCHEMA_URL, "text", 0);
        if (suffixId == 0) {
            suffix = attrs.getAttributeValue(ANDROID_SCHEMA_URL, "text");
        }
        else {
            suffix = context.getString(suffixId);
        }

        // Get default, min, and max seekbar values
        defaultValue = attrs.getAttributeIntValue(ANDROID_SCHEMA_URL, "defaultValue", PreferenceConfiguration.getDefaultBitrate(context));
        maxValue = attrs.getAttributeIntValue(ANDROID_SCHEMA_URL, "max", 100);
        minValue = attrs.getAttributeIntValue(SEEKBAR_SCHEMA_URL, "min", 1);
        stepSize = attrs.getAttributeIntValue(SEEKBAR_SCHEMA_URL, "step", 1);
        divisor = attrs.getAttributeIntValue(SEEKBAR_SCHEMA_URL, "divisor", 1);
        keyStepSize = attrs.getAttributeIntValue(SEEKBAR_SCHEMA_URL, "keyStep", 0);
    }

    @Override
    protected View onCreateDialogView() {

        LinearLayout.LayoutParams params;
        LinearLayout layout = new LinearLayout(context);
        layout.setOrientation(LinearLayout.VERTICAL);
        layout.setPadding(6, 6, 6, 6);

        TextView splashText = new TextView(context);
        splashText.setPadding(30, 10, 30, 10);
        if (dialogMessage != null) {
            splashText.setText(dialogMessage);
        }
        layout.addView(splashText);

        valueText = new TextView(context);
        valueText.setGravity(Gravity.CENTER_HORIZONTAL);
        valueText.setTextSize(32);
        // Default text for value; hides bug where OnSeekBarChangeListener isn't called when opacity is 0%
        valueText.setText("0%");
        params = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
        layout.addView(valueText, params);

        seekBar = new SeekBar(context);
        seekBar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar seekBar, int value, boolean b) {
                if (value < minValue) {
                    seekBar.setProgress(minValue);
                    return;
                }

                int roundedValue = ((value + (stepSize - 1))/stepSize)*stepSize;
                if (roundedValue != value) {
                    seekBar.setProgress(roundedValue);
                    return;
                }

                String t;
                if (divisor != 1) {
                    float floatValue = roundedValue / (float)divisor;
                    t = String.format((Locale)null, "%.1f", floatValue);
                }
                else {
                    t = String.valueOf(value);
                }
                valueText.setText(suffix == null ? t : t.concat(suffix.length() > 1 ? " "+suffix : suffix));
            }

            @Override
            public void onStartTrackingTouch(SeekBar seekBar) {}

            @Override
            public void onStopTrackingTouch(SeekBar seekBar) {}
        });

        // With fine key steps, every key AbsSeekBar steps with (D-pad, +/-/=, numpad +/-: KEYCODE_NUMPAD_ADD/SUBTRACT) and
        // TalkBack's scroll forward/backward go through keyStepTarget; ACTION_SET_PROGRESS is unchanged
        seekBar.setOnKeyListener((v, keyCode, event) -> {
            int direction = fineKeyStep == 0 || keyStepSize == 0 ? 0 :
                    keyStepDirection(keyCode, seekBar.getLayoutDirection() == View.LAYOUT_DIRECTION_RTL);
            if (direction == 0) {
                return false;
            }
            if (event.getAction() == KeyEvent.ACTION_DOWN) {
                stepProgress(direction > 0);
            }
            return true;
        });
        seekBar.setAccessibilityDelegate(new View.AccessibilityDelegate() {
            @Override
            public boolean performAccessibilityAction(View host, int action, Bundle args) {
                if (fineKeyStep != 0 && keyStepSize != 0 &&
                        (action == AccessibilityNodeInfo.ACTION_SCROLL_FORWARD ||
                         action == AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD)) {
                    int before = seekBar.getProgress();
                    stepProgress(action == AccessibilityNodeInfo.ACTION_SCROLL_FORWARD);
                    return seekBar.getProgress() != before;
                }
                return super.performAccessibilityAction(host, action, args);
            }
        });

        layout.addView(seekBar, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        if (shouldPersist()) {
            currentValue = getPersistedInt(defaultValue);
        }

        seekBar.setMax(maxValue);
        if (keyStepSize != 0) {
            seekBar.setKeyProgressIncrement(keyStepSize);
        }
        seekBar.setProgress(currentValue);

        return layout;
    }

    @Override
    protected void onBindDialogView(View v) {
        super.onBindDialogView(v);
        seekBar.setMax(maxValue);
        if (keyStepSize != 0) {
            seekBar.setKeyProgressIncrement(keyStepSize);
        }
        seekBar.setProgress(currentValue);
    }

    @Override
    protected void onSetInitialValue(boolean restore, Object defaultValue)
    {
        super.onSetInitialValue(restore, defaultValue);
        if (restore) {
            currentValue = shouldPersist() ? getPersistedInt(this.defaultValue) : 0;
        }
        else {
            currentValue = (Integer) defaultValue;
        }
    }

    // Changes the range, e.g. the Video bitrate slider while PyroWave is the codec (5-3000 Mbps)
    public void setRange(int min, int max, int step, int keyStep) {
        minValue = min;
        maxValue = max;
        stepSize = step;
        keyStepSize = keyStep;
        currentValue = Math.max(min, Math.min(max, currentValue));
        if (seekBar != null) {
            seekBar.setMax(maxValue);
            seekBar.setKeyProgressIncrement(keyStepSize != 0 ? keyStepSize : 1);
            seekBar.setProgress(currentValue);
        }
    }

    private void stepProgress(boolean up) {
        seekBar.setProgress(keyStepTarget(seekBar.getProgress(), up, minValue, maxValue,
                Math.max(stepSize, fineKeyStep), keyStepSize, fineKeyStepBelow));
    }

    // +1 / -1 for the keys AbsSeekBar steps with (D-pad left/right mirrored in RTL), 0 for others
    static int keyStepDirection(int keyCode, boolean rtl) {
        switch (keyCode) {
            case KeyEvent.KEYCODE_DPAD_RIGHT:
                return rtl ? -1 : 1;
            case KeyEvent.KEYCODE_DPAD_LEFT:
                return rtl ? 1 : -1;
            case KeyEvent.KEYCODE_PLUS:
            case KeyEvent.KEYCODE_EQUALS:
            case KeyEvent.KEYCODE_NUMPAD_ADD:
                return 1;
            case KeyEvent.KEYCODE_MINUS:
            case KeyEvent.KEYCODE_NUMPAD_SUBTRACT:
                return -1;
            default:
                return 0;
        }
    }

    // Below `below`, a D-pad / arrow press moves `fine` (at least the step size) instead of the key step
    public void setFineKeyStep(int fine, int below) {
        fineKeyStep = fine;
        fineKeyStepBelow = below;
    }

    // The value one D-pad / arrow press moves to: `fine` steps below `below`, `coarse` steps above it,
    // never jumping across `below`, within [min, max]
    static int keyStepTarget(int value, boolean up, int min, int max, int fine, int coarse, int below) {
        int next;
        if (up) {
            next = value < below ? Math.min(value + fine, below) : value + coarse;
        }
        else {
            next = value <= below ? value - fine : Math.max(value - coarse, below);
        }
        return Math.max(min, Math.min(max, next));
    }

    public void setProgress(int progress) {
        this.currentValue = progress;
        if (seekBar != null) {
            seekBar.setProgress(progress);
        }
    }
    public int getProgress() {
        return currentValue;
    }

    @Override
    public void showDialog(Bundle state) {
        super.showDialog(state);

        Button positiveButton = ((AlertDialog) getDialog()).getButton(AlertDialog.BUTTON_POSITIVE);
        positiveButton.setOnClickListener(new OnClickListener() {
            @Override
            public void onClick(View view) {
                if (shouldPersist()) {
                    currentValue = seekBar.getProgress();
                    persistInt(seekBar.getProgress());
                    callChangeListener(seekBar.getProgress());
                }

                getDialog().dismiss();
            }
        });
    }
}
