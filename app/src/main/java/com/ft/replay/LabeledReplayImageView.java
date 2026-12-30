package com.ft.replay;

import android.content.Context;
import android.util.AttributeSet;

import androidx.annotation.Nullable;
import androidx.appcompat.widget.AppCompatImageView;

/**
 * Sample image that displays normally in the app but is always a labeled placeholder in replay.
 * Register LabeledReplayImageMapper in the replay config before recording.
 */
public class LabeledReplayImageView extends AppCompatImageView {
    private String replayPlaceholderLabel = "Content Image";

    public LabeledReplayImageView(Context context) {
        super(context);
    }

    public LabeledReplayImageView(Context context, @Nullable AttributeSet attrs) {
        super(context, attrs);
    }

    public LabeledReplayImageView(Context context, @Nullable AttributeSet attrs, int defStyleAttr) {
        super(context, attrs, defStyleAttr);
    }

    /** Sets the replay label only; use a non-sensitive business marker such as A, B or C. */
    public void setReplayPlaceholderLabel(@Nullable String label) {
        replayPlaceholderLabel = label == null || label.trim().isEmpty() ? "Content Image" : label;
        invalidate();
    }

    public String getReplayPlaceholderLabel() {
        return replayPlaceholderLabel;
    }
}
