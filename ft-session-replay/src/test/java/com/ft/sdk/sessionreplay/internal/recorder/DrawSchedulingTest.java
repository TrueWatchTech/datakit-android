package com.ft.sdk.sessionreplay.internal.recorder;

import android.os.Handler;
import android.os.Looper;
import android.view.View;

import com.ft.sdk.sessionreplay.ImagePrivacy;
import com.ft.sdk.sessionreplay.TextAndInputPrivacy;
import com.ft.sdk.sessionreplay.TouchPrivacy;
import com.ft.sdk.sessionreplay.internal.TouchPrivacyManager;
import com.ft.sdk.sessionreplay.internal.recorder.listener.WindowsOnDrawListener;
import com.ft.sdk.sessionreplay.utils.NoOpInternalLogger;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.LooperMode;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.TimeUnit;

import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;

@RunWith(RobolectricTestRunner.class)
@Config(manifest = Config.NONE, sdk = 28)
@LooperMode(LooperMode.Mode.PAUSED)
public class DrawSchedulingTest {
    private final Looper main = Looper.getMainLooper();
    private final List<String> events = new ArrayList<>();

    @Test public void deadlineKeepsLatestDrawAndNeverCapturesInsideDraw() {
        Debouncer gate = new Debouncer(true);
        gate.debounce(() -> events.add("first"));
        assertTrue(events.isEmpty());
        shadowOf(main).idle();
        gate.debounce(() -> events.add("old"));
        shadowOf(main).idleFor(48, TimeUnit.MILLISECONDS);
        gate.debounce(() -> events.add("latest"));
        shadowOf(main).idleFor(15, TimeUnit.MILLISECONDS);
        assertEquals(Collections.singletonList("first"), events);
        shadowOf(main).idleFor(1, TimeUnit.MILLISECONDS);
        assertEquals(Arrays.asList("first", "latest"), events);
        shadowOf(main).idleFor(100, TimeUnit.MILLISECONDS);
        gate.debounce(() -> events.add("overdue"));
        assertEquals(2, events.size());
        shadowOf(main).idle();
        assertEquals(Arrays.asList("first", "latest", "overdue"), events);
    }

    @Test public void defaultStillWaitsAfterLastDrawAndSupportsInlineCapture() {
        Debouncer gate = new Debouncer(new Handler(main), Long.MAX_VALUE);
        gate.debounce(() -> events.add("old"));
        shadowOf(main).idleFor(48, TimeUnit.MILLISECONDS);
        gate.debounce(() -> events.add("latest"));
        shadowOf(main).idleFor(16, TimeUnit.MILLISECONDS);
        assertTrue(events.isEmpty());
        shadowOf(main).idleFor(48, TimeUnit.MILLISECONDS);
        assertEquals(Collections.singletonList("latest"), events);
        new Debouncer(new Handler(main), 0).debounce(() -> events.add("inline"));
        assertEquals(Arrays.asList("latest", "inline"), events);
    }

    @Test public void sharedListenerCancelsOnlyOnLastDetachAndCanStartFresh() {
        View first = new View(RuntimeEnvironment.getApplication());
        View second = new View(first.getContext());
        Debouncer gate = new Debouncer(true);
        TouchPrivacyManager privacy = new TouchPrivacyManager(TouchPrivacy.HIDE);
        NoOpInternalLogger log = new NoOpInternalLogger();
        ViewOnDrawInterceptor interceptor = new ViewOnDrawInterceptor(log,
                (roots, text, images, touches) -> new WindowsOnDrawListener(
                        roots, null, null, gate, null, log, 0, images, text, touches), privacy);
        interceptor.intercept(Arrays.asList(first, second), TextAndInputPrivacy.MASK_ALL, ImagePrivacy.MASK_ALL);
        gate.debounce(() -> events.add("remaining"));
        interceptor.stopIntercepting(Collections.singletonList(first));
        shadowOf(main).idle();
        assertEquals(Collections.singletonList("remaining"), events);
        gate.debounce(() -> events.add("stale"));
        interceptor.stopIntercepting();
        gate.debounce(() -> events.add("new"));
        shadowOf(main).idle();
        shadowOf(main).idleFor(100, TimeUnit.MILLISECONDS);
        assertEquals(Arrays.asList("remaining", "new"), events);
    }
}
