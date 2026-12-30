package com.ft.sdk.sessionreplay.internal.recorder.callback;

import android.graphics.Rect;
import android.view.MotionEvent;
import android.view.View;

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
import com.ft.sdk.sessionreplay.model.MobileRecord;
import com.ft.sdk.sessionreplay.model.PointerInteractionData;
import com.ft.sdk.sessionreplay.recorder.MappingContext;
import com.ft.sdk.sessionreplay.utils.NoOpInternalLogger;
import com.ft.sdk.sessionreplay.utils.SessionReplayRumContext;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

import java.lang.reflect.Method;
import java.util.Collections;
import java.util.Queue;
import java.util.concurrent.ConcurrentLinkedQueue;

import static com.ft.sdk.sessionreplay.TouchPrivacy.HIDE;
import static com.ft.sdk.sessionreplay.TouchPrivacy.SHOW;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(manifest = Config.NONE, sdk = {28, 31})
public class TouchPrivacyDispatchTest {
    private final Queue<RecordedDataQueueItem> queue = new ConcurrentLinkedQueue<>();
    private final NoOpInternalLogger log = new NoOpInternalLogger();
    private final TouchPrivacyManager privacy = new TouchPrivacyManager(HIDE);
    private MotionEvent expected;
    private int forwarded;

    private RecorderWindowCallback callback(TouchPrivacyManager manager, long threshold) {
        RumContextDataHandler context = new RumContextDataHandler(
                () -> new SessionReplayRumContext("app", "session", "view"), () -> 100L, null);
        RecordedDataQueueHandler handler = new RecordedDataQueueHandler(null, context, log, null, queue) {
            @Override public void tryToConsumeItems() { /* Inspect queued records directly. */ }
        };
        NoOpWindowCallback app = new NoOpWindowCallback() {
            @Override public boolean dispatchTouchEvent(MotionEvent event) {
                assertSame(expected, event);
                forwarded++;
                return true;
            }
        };
        return new RecorderWindowCallback(RuntimeEnvironment.getApplication(), handler, app,
                () -> 100L, null, log, TextAndInputPrivacy.MASK_ALL, ImagePrivacy.MASK_ALL,
                manager, threshold, Long.MAX_VALUE, null);
    }

    private void dispatch(RecorderWindowCallback callback, int action, int screen, int offset) {
        MotionEvent event = MotionEvent.obtain(100, 101, action, screen, screen, 0);
        try {
            event.offsetLocation(-offset, -offset);
            expected = event;
            assertTrue(callback.dispatchTouchEvent(event));
            assertEquals(screen - offset, event.getX(), 0.01f);
            assertEquals(screen, event.getRawY(), 0.01f);
            assertEquals(action, event.getAction());
        } finally {
            event.recycle();
        }
    }

    private int records(TouchPrivacy global, TouchPrivacy override, int screen, int offset) throws Exception {
        TouchPrivacyManager manager = new TouchPrivacyManager(global);
        View view = new View(RuntimeEnvironment.getApplication()) {
            @Override public void getLocationOnScreen(int[] xy) {
                xy[0] = 100;
                xy[1] = 100;
            }
        };
        view.layout(0, 0, 40, 40);
        PrivacyOverrideExtensions.setSessionReplayTouchPrivacy(view, override);
        MappingContext mapping = new MappingContext(null, null, false,
                TextAndInputPrivacy.MASK_ALL, ImagePrivacy.MASK_ALL, manager, null);
        TreeViewTraversal traversal = new TreeViewTraversal(Collections.emptyList(), null, null, null, null, log);
        Method register = TreeViewTraversal.class.getDeclaredMethod("updateTouchOverrideAreas",
                View.class, MappingContext.class);
        register.setAccessible(true);
        register.invoke(traversal, view, mapping);
        manager.updateCurrentTouchOverrideAreas();
        RecorderWindowCallback cb = callback(manager, 0);
        dispatch(cb, MotionEvent.ACTION_DOWN, screen, offset);
        dispatch(cb, MotionEvent.ACTION_UP, screen, offset);
        return queue.isEmpty() ? 0 : ((TouchEventRecordedDataQueueItem) queue.remove()).getTouchData().size();
    }

    @Test public void touchOverridesUseScreenCoordinatesAndHostKeepsWindowCoordinates() throws Exception {
        assertEquals(0, records(SHOW, HIDE, 110, 100));
        assertEquals(2, records(HIDE, SHOW, 110, 100));
        assertEquals(0, records(HIDE, SHOW, 210, 100));
        assertEquals(2, records(SHOW, HIDE, 210, 100));
        assertEquals(0, records(SHOW, HIDE, 110, 0));
        assertEquals(2, records(HIDE, SHOW, 110, 0));
        assertEquals(0, records(HIDE, null, 110, 100));
        assertEquals(2, records(SHOW, null, 110, 100));
        assertEquals(16, forwarded);
    }

    @Test public void hideWinsOverlapAndCancelEndsGesture() {
        privacy.addTouchOverrideArea(new Rect(100, 100, 200, 200), SHOW);
        privacy.addTouchOverrideArea(new Rect(120, 120, 160, 160), HIDE);
        privacy.addTouchOverrideArea(new Rect(120, 120, 160, 160), SHOW);
        privacy.updateCurrentTouchOverrideAreas();
        RecorderWindowCallback cb = callback(privacy, Long.MAX_VALUE);
        dispatch(cb, MotionEvent.ACTION_DOWN, 125, 100);
        dispatch(cb, MotionEvent.ACTION_CANCEL, 125, 100);
        assertTrue(queue.isEmpty());
        dispatch(cb, MotionEvent.ACTION_DOWN, 110, 100);
        dispatch(cb, MotionEvent.ACTION_MOVE, 114, 100);
        dispatch(cb, MotionEvent.ACTION_CANCEL, 114, 100);
        dispatch(cb, MotionEvent.ACTION_UP, 114, 100);
        assertEquals(6, forwarded);
        assertEquals(1, queue.size());
        assertEquals(2, ((TouchEventRecordedDataQueueItem) queue.remove()).getTouchData().size());
    }

    @Test public void multiPointerMoveAndCancellationStoreOnlyValuesBeforeHostRecyclesEvent() {
        RecorderWindowCallback cb = callback(new TouchPrivacyManager(SHOW), 0);
        dispatch(cb, MotionEvent.ACTION_DOWN, 110, 100);
        MotionEvent.PointerProperties[] props = new MotionEvent.PointerProperties[2];
        MotionEvent.PointerCoords[] coords = new MotionEvent.PointerCoords[2];
        for (int i = 0; i < 2; i++) {
            props[i] = new MotionEvent.PointerProperties();
            props[i].id = i;
            props[i].toolType = MotionEvent.TOOL_TYPE_FINGER;
            coords[i] = new MotionEvent.PointerCoords();
            coords[i].x = 110 + i * 30;
            coords[i].y = 110;
        }
        for (int action : new int[]{MotionEvent.ACTION_POINTER_DOWN | (1 << MotionEvent.ACTION_POINTER_INDEX_SHIFT),
                MotionEvent.ACTION_MOVE, MotionEvent.ACTION_CANCEL}) {
            MotionEvent motion = MotionEvent.obtain(100, 102, action, 2, props, coords, 0, 0, 1, 1, 0, 0, 0, 0);
            try {
                expected = motion;
                motion.offsetLocation(-100, -100);
                assertTrue(cb.dispatchTouchEvent(motion));
                assertEquals(40, motion.getX(1), 0.01f);
                assertEquals(action, motion.getAction());
            } finally {
                motion.recycle();
            }
        }
        assertEquals(4, forwarded);
        java.util.List<MobileRecord> data = ((TouchEventRecordedDataQueueItem) queue.remove()).getTouchData();
        assertEquals(6, data.size());
        for (int i = 0; i < data.size(); i++) {
            MobileRecord.MobileIncrementalSnapshotRecord event = (MobileRecord.MobileIncrementalSnapshotRecord) data.get(i);
            assertEquals(i % 2, ((PointerInteractionData) event.data).pointerId.intValue());
        }
    }
}
