package com.ft.sdk.sessionreplay.internal.recorder.callback;

import android.app.Dialog;
import android.app.Instrumentation;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.os.SystemClock;
import android.view.InputDevice;
import android.view.MotionEvent;
import android.view.View;
import android.view.Window;

import androidx.test.core.app.ActivityScenario;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import com.ft.sdk.sessionreplay.ImagePrivacy;
import com.ft.sdk.sessionreplay.PrivacyOverrideExtensions;
import com.ft.sdk.sessionreplay.TextAndInputPrivacy;
import com.ft.sdk.sessionreplay.TouchPrivacy;
import com.ft.sdk.sessionreplay.internal.TouchPrivacyManager;
import com.ft.sdk.sessionreplay.internal.async.RecordedDataQueueHandler;
import com.ft.sdk.sessionreplay.internal.async.RecordedDataQueueItem;
import com.ft.sdk.sessionreplay.internal.async.TouchEventRecordedDataQueueItem;
import com.ft.sdk.sessionreplay.internal.processor.RumContextDataHandler;
import com.ft.sdk.sessionreplay.internal.recorder.TreeViewTraversal;
import com.ft.sdk.sessionreplay.internal.recorder.ViewUtilsInternal;
import com.ft.sdk.sessionreplay.internal.recorder.WindowInspector;
import com.ft.sdk.sessionreplay.recorder.MappingContext;
import com.ft.sdk.sessionreplay.recorder.mapper.WireframeMapper;
import com.ft.sdk.sessionreplay.utils.InternalLogger;
import com.ft.sdk.sessionreplay.utils.NoOpInternalLogger;
import com.ft.sdk.sessionreplay.utils.SessionReplayRumContext;

import org.junit.Test;
import org.junit.runner.RunWith;

import java.util.Collections;
import java.util.List;
import java.util.Queue;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.*;

@RunWith(AndroidJUnit4.class)
public class OffsetWindowTouchTest {
    private final Instrumentation instrumentation = InstrumentationRegistry.getInstrumentation();
    private final Queue<RecordedDataQueueItem> queue = new ConcurrentLinkedQueue<>();
    private final AtomicInteger taps = new AtomicInteger();
    private final int[] screen = new int[2];
    private Dialog dialog;
    private View target;
    private Window.Callback host;

    @Test public void dialogReceivesBothTapsButOnlyAllowedTapIsRecorded() {
        try (ActivityScenario<OffsetWindowTestActivity> scenario = ActivityScenario.launch(OffsetWindowTestActivity.class)) {
            scenario.onActivity(activity -> {
                dialog = new Dialog(activity, android.R.style.Theme_Material_Light_Dialog_NoActionBar);
                Window window = dialog.getWindow();
                window.setBackgroundDrawable(new ColorDrawable(Color.WHITE));
                target = new View(activity);
                target.setOnClickListener(view -> taps.incrementAndGet());
                dialog.setContentView(target);
                dialog.show();
                window.setLayout(180, 180);
                host = window.getCallback();
            });
            try {
                instrumentation.waitForIdleSync();
                scenario.onActivity(activity -> install(TouchPrivacy.SHOW, TouchPrivacy.HIDE));
                tap();
                assertEquals(1, taps.get());
                assertTrue(queue.isEmpty());
                scenario.onActivity(activity -> install(TouchPrivacy.HIDE, TouchPrivacy.SHOW));
                tap();
                assertEquals(2, taps.get());
                assertEquals(1, queue.size());
                assertEquals(2, ((TouchEventRecordedDataQueueItem) queue.remove()).getTouchData().size());
            } finally {
                scenario.onActivity(activity -> {
                    dialog.getWindow().setCallback(host);
                    dialog.dismiss();
                });
            }
        }
    }

    private void install(TouchPrivacy global, TouchPrivacy local) {
        target.getLocationOnScreen(screen);
        int[] inWindow = new int[2];
        target.getLocationInWindow(inWindow);
        assertTrue(screen[0] - inWindow[0] > target.getWidth() / 2);
        screen[0] += target.getWidth() / 2;
        screen[1] += target.getHeight() / 2;
        TouchPrivacyManager manager = new TouchPrivacyManager(global);
        PrivacyOverrideExtensions.setSessionReplayTouchPrivacy(target, local);
        NoOpInternalLogger log = new NoOpInternalLogger();
        MappingContext context = new MappingContext(null, null, false,
                TextAndInputPrivacy.MASK_ALL, ImagePrivacy.MASK_ALL, manager, null);
        WireframeMapper<View> mapper = (view, capture, jobs, logger) -> Collections.emptyList();
        new TreeViewTraversal(Collections.emptyList(), mapper, mapper, new ViewUtilsInternal(), null, log)
                .traverse(target, context, null);
        manager.updateCurrentTouchOverrideAreas();
        RumContextDataHandler rum = new RumContextDataHandler(
                () -> new SessionReplayRumContext("app", "session", "view"), () -> 1L, null);
        RecordedDataQueueHandler handler = new RecordedDataQueueHandler(null, rum, log, null, queue) {
            @Override public void tryToConsumeItems() { /* Inspect the queue after dispatch. */ }
        };
        dialog.getWindow().setCallback(new RecorderWindowCallback(target.getContext(), handler, host,
                () -> 1L, null, log, TextAndInputPrivacy.MASK_ALL, ImagePrivacy.MASK_ALL, manager,
                0, Long.MAX_VALUE, new WindowInspector() {
                    @Override public List<View> getGlobalWindowViews(InternalLogger logger) {
                        return Collections.emptyList();
                    }
                }));
    }

    private void tap() {
        long down = SystemClock.uptimeMillis();
        for (int action : new int[]{MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP}) {
            MotionEvent event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, screen[0], screen[1], 0);
            try {
                event.setSource(InputDevice.SOURCE_TOUCHSCREEN);
                instrumentation.sendPointerSync(event);
            } finally {
                event.recycle();
            }
        }
        instrumentation.waitForIdleSync();
    }
}
