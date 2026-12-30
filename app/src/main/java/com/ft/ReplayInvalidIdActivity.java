package com.ft;

import android.os.Bundle;
import android.util.Log;
import android.view.MotionEvent;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import androidx.annotation.Nullable;

import com.ft.sdk.FTRUMConfig;
import com.ft.sdk.FTRUMConfigManager;

import java.util.ArrayList;
import java.util.List;

/** Interactive reproduction using normal rendering; never invokes a replay resolver directly. */
public class ReplayInvalidIdActivity extends NameTitleActivity {
    private static final String TAG = "FTInvalidIdSample";
    private static final int ROW_COUNT = 40;

    private final List<Button> rows = new ArrayList<>();
    private ScrollView scroll;
    private LinearLayout content;
    private LinearLayout group;
    private TextView status;
    private boolean dynamicIds;
    private FTRUMConfig rumConfig;
    private boolean originalTraceUserAction;

    @Override
    protected void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setTitle(R.string.replay_invalid_id_entry);
        setContentView(R.layout.activity_replay_invalid_id);
        rumConfig = FTRUMConfigManager.get().getConfig();
        originalTraceUserAction = rumConfig.isEnableTraceUserAction();
        rumConfig.setEnableTraceUserAction(false);

        scroll = findViewById(R.id.replay_invalid_scroll);
        content = findViewById(R.id.replay_invalid_content);
        group = findViewById(R.id.replay_invalid_group);
        status = findViewById(R.id.replay_invalid_status);
        int rowHeight = Math.round(56 * getResources().getDisplayMetrics().density);
        for (int i = 0; i < ROW_COUNT; i++) {
            final int number = i + 1;
            final int[] clicks = {0};
            Button row = new Button(this);
            row.setSaveEnabled(false);
            row.setText(getString(R.string.replay_invalid_id_row, number, 0));
            row.setOnClickListener(view -> {
                clicks[0]++;
                row.setText(getString(R.string.replay_invalid_id_row, number, clicks[0]));
                Log.i(TAG, "CLICK mode=" + mode() + " row=" + number + " count=" + clicks[0]);
            });
            group.addView(row, new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, rowHeight));
            rows.add(row);
        }

        findViewById(R.id.replay_invalid_dynamic_btn).setOnClickListener(view -> setMode(true));
        findViewById(R.id.replay_invalid_resource_btn).setOnClickListener(view -> setMode(false));
        scroll.setOnTouchListener((view, event) -> {
            if (event.getActionMasked() == MotionEvent.ACTION_DOWN) {
                Log.i(TAG, "SCROLL_TOUCH mode=" + mode());
            }
            return false;
        });
        setMode(false);
    }

    private void setMode(boolean useDynamicIds) {
        dynamicIds = useDynamicIds;
        // Small runtime IDs are legal View identifiers, but have no resource-table entry.
        // Keep references because findViewById(resourceId) no longer works in dynamic mode.
        scroll.setId(useDynamicIds ? 1 : R.id.replay_invalid_scroll);
        content.setId(useDynamicIds ? 2 : R.id.replay_invalid_content);
        group.setId(useDynamicIds ? 3 : R.id.replay_invalid_group);
        for (Button row : rows) {
            row.setId(useDynamicIds ? 4 : R.id.replay_invalid_row);
        }
        status.setText(getString(R.string.replay_invalid_id_status,
                getString(useDynamicIds ? R.string.replay_invalid_id_dynamic
                        : R.string.replay_invalid_id_resource)));
        Log.i(TAG, "MODE " + mode() + " autoAction=" + rumConfig.isEnableTraceUserAction());
        scroll.invalidate();
    }

    private String mode() {
        return dynamicIds ? "dynamic" : "resource";
    }

    @Override
    protected void onDestroy() {
        if (rumConfig != null) {
            rumConfig.setEnableTraceUserAction(originalTraceUserAction);
        }
        Log.i(TAG, "LEAVE restoreAutoAction=" + originalTraceUserAction);
        super.onDestroy();
    }
}
