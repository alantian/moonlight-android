package com.limelight.preferences;

import android.content.Context;
import android.preference.ListPreference;
import android.util.AttributeSet;

import com.limelight.R;
import com.limelight.utils.UiHelper;

// The Video frame rate list. Its title shows the display's refresh rate when the chosen
// frame rate doesn't fit it (neither is a whole multiple of the other), which judders.
public class FpsListPreference extends ListPreference {
    public FpsListPreference(Context context, AttributeSet attrs) {
        super(context, attrs);
    }

    // The title, with the display's refresh rate when the chosen frame rate doesn't fit it.
    // The list dialog keeps the plain title, since it's taken when this is created, before a
    // value.
    @Override
    public CharSequence getTitle() {
        CharSequence title = super.getTitle();
        String value = getValue();
        if (title == null || value == null || getContext() == null) {
            return title;
        }
        int fps;
        try {
            fps = Integer.parseInt(value);
        } catch (NumberFormatException e) {
            return title;
        }
        float refreshHz = UiHelper.getDisplayRefreshRate(getContext());
        if (UiHelper.isFrameRateMatched(fps, refreshHz)) {
            return title;
        }
        return getContext().getString(R.string.fps_title_display_mismatch, title,
                UiHelper.formatRefreshRate(refreshHz));
    }
}
