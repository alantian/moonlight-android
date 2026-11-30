package com.limelight.preferences;

import android.app.AlertDialog;
import android.content.Context;
import android.os.Build;
import android.os.Bundle;
import android.preference.DialogPreference;
import android.util.AttributeSet;
import android.util.Log;
import android.view.Gravity;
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
    private final int maxValue;
    private final int minValue;
    private final int stepSize;
    private final int keyStepSize;
    private final int divisor;
    private int currentValue;
    // Optional (the Video bitrate slider): the bar moves over an index into these values, one notch
    // per D-pad / key press or TalkBack scroll. currentValue need not be an entry: it is shown exactly,
    // with the bar on the nearest notch, and only replaced when the user moves the bar.
    private int[] valueTable;
    private boolean moved;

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
            public void onProgressChanged(SeekBar seekBar, int value, boolean fromUser) {
                if (valueTable != null) {
                    if (fromUser) {
                        moved = true;
                    }
                    showValue(shownValue(valueTable, value, currentValue, moved));
                    return;
                }

                if (value < minValue) {
                    seekBar.setProgress(minValue);
                    return;
                }

                int roundedValue = ((value + (stepSize - 1))/stepSize)*stepSize;
                if (roundedValue != value) {
                    seekBar.setProgress(roundedValue);
                    return;
                }

                showValue(value);
            }

            @Override
            public void onStartTrackingTouch(SeekBar seekBar) {}

            @Override
            public void onStopTrackingTouch(SeekBar seekBar) {}
        });

        // AbsSeekBar's keys (D-pad, +/-/=, numpad +/-) step by the key increment, one notch with a value
        // table; TalkBack's scroll forward/backward would step a twentieth of the range, so step one
        // notch here too. ACTION_SET_PROGRESS is unchanged.
        seekBar.setAccessibilityDelegate(new View.AccessibilityDelegate() {
            @Override
            public boolean performAccessibilityAction(View host, int action, Bundle args) {
                if (valueTable != null &&
                        (action == AccessibilityNodeInfo.ACTION_SCROLL_FORWARD ||
                         action == AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD)) {
                    int before = seekBar.getProgress();
                    int after = Math.max(0, Math.min(valueTable.length - 1,
                            before + (action == AccessibilityNodeInfo.ACTION_SCROLL_FORWARD ? 1 : -1)));
                    if (after == before) {
                        return false;
                    }
                    moved = true;
                    seekBar.setProgress(after);
                    return true;
                }
                return super.performAccessibilityAction(host, action, args);
            }
        });

        layout.addView(seekBar, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        if (shouldPersist()) {
            currentValue = getPersistedInt(defaultValue);
        }

        applyToSeekBar();

        return layout;
    }

    @Override
    protected void onBindDialogView(View v) {
        super.onBindDialogView(v);
        applyToSeekBar();
    }

    private void applyToSeekBar() {
        moved = false;
        if (valueTable != null) {
            seekBar.setMax(valueTable.length - 1);
            seekBar.setKeyProgressIncrement(1);
            seekBar.setProgress(nearestIndex(valueTable, currentValue));
            // setProgress doesn't call back when the bar is already there
            showValue(currentValue);
        }
        else {
            seekBar.setMax(maxValue);
            if (keyStepSize != 0) {
                seekBar.setKeyProgressIncrement(keyStepSize);
            }
            seekBar.setProgress(currentValue);
        }
    }

    private void showValue(int value) {
        String t;
        if (divisor != 1) {
            float floatValue = value / (float)divisor;
            t = String.format((Locale)null, "%.1f", floatValue);
        }
        else {
            t = String.valueOf(value);
        }
        t = suffix == null ? t : t.concat(suffix.length() > 1 ? " "+suffix : suffix);
        valueText.setText(t);
        if (valueTable != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            // TalkBack reads the value, not the notch index
            seekBar.setStateDescription(t);
        }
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

    // Makes the bar step over `table` (ascending), e.g. the Video bitrate slider's notches, which
    // differ while PyroWave is the codec; `value` is the stored value, which need not be an entry
    public void setValueTable(int[] table, int value) {
        valueTable = table;
        currentValue = value;
        if (seekBar != null) {
            applyToSeekBar();
        }
    }

    // Index of the entry nearest to value (ties go to the lower entry)
    static int nearestIndex(int[] table, int value) {
        int best = 0;
        for (int i = 1; i < table.length; i++) {
            if (Math.abs((long) table[i] - value) < Math.abs((long) table[best] - value)) {
                best = i;
            }
        }
        return best;
    }

    // The value the dialog shows and saves: the stored one until the user moves the bar, then the notch
    static int shownValue(int[] table, int index, int storedValue, boolean moved) {
        return moved ? table[index] : storedValue;
    }

    public void setProgress(int progress) {
        if (valueTable != null) {
            setValueTable(valueTable, progress);
            return;
        }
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
                if (valueTable != null) {
                    // An untouched bar keeps a stored value that isn't a notch
                    if (moved && shouldPersist()) {
                        int value = valueTable[seekBar.getProgress()];
                        currentValue = value;
                        persistInt(value);
                        callChangeListener(value);
                    }
                }
                else if (shouldPersist()) {
                    currentValue = seekBar.getProgress();
                    persistInt(seekBar.getProgress());
                    callChangeListener(seekBar.getProgress());
                }

                getDialog().dismiss();
            }
        });
    }
}
