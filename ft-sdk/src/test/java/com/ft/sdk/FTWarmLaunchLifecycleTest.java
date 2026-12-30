package com.ft.sdk;

import android.app.Activity;
import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import android.os.Looper;
import android.view.View;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.powermock.reflect.Whitebox;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.Shadows;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.LooperMode;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(manifest = Config.NONE, sdk = {23, 31})
@LooperMode(LooperMode.Mode.PAUSED)
public class FTWarmLaunchLifecycleTest {
    private FTAppStartCounter counter;
    private LifeCircleTraceCallback life;
    private final List<ActionSourceType> actions = new ArrayList<>();
    private final List<ActivityController<? extends Activity>> controllers = new ArrayList<>();

    @Before public void setup() {
        counter = FTAppStartCounter.get();
        counter.appStateMonitor.stop();
        for (String field : new String[]{"coldStartDuration", "applicationOnCreateTimeLine",
                "applicationOnCreateCompletedTimeLine", "firstActivityPreOnActivityTimeline",
                "firstActivityObservedTimeline", "processStartTimeline", "legacyStartTime"}) {
            Whitebox.setInternalState(counter, field, 0L);
        }
        ((AtomicBoolean) Whitebox.getInternalState(counter, "firstDrawDone")).set(true);
        Whitebox.setInternalState(FTRUMConfigManager.get(), "config", new FTRUMConfig()
                .setRumAppId("warm-test").setEnableTraceUserAction(true)
                .setActionTrackingHandler(event -> { actions.add(event.getSourceType()); return null; }));
        life = new LifeCircleTraceCallback();
    }

    @After public void cleanup() {
        life.release();
        for (ActivityController<? extends Activity> controller : controllers) controller.pause().stop().destroy();
        counter.appStateMonitor.stop();
        Whitebox.setInternalState(FTRUMConfigManager.get(), "config", (Object) null);
    }

    private Activity create() {
        return create(Activity.class, new Intent());
    }

    private <T extends Activity> T create(Class<T> type, Intent intent) {
        ActivityController<T> controller = Robolectric.buildActivity(type, intent).create().start().resume().visible();
        controllers.add(controller);
        T activity = controller.get();
        activity.setContentView(new View(activity));
        if (Build.VERSION.SDK_INT >= 29) life.onPreOnCreate(activity);
        else life.onLegacyCreated(activity);
        return activity;
    }

    private void resume(Activity activity) {
        life.onPreStart();
        life.onPreResume(activity);
        life.onPostResume(activity);
    }

    private void draw(Activity activity) {
        Shadows.shadowOf(Looper.getMainLooper()).idleFor(20, TimeUnit.MILLISECONDS);
        activity.findViewById(android.R.id.content).getViewTreeObserver().dispatchOnDraw();
        Shadows.shadowOf(Looper.getMainLooper()).idle();
    }

    private void background(boolean longSleep) {
        life.onEnterBackground();
        Whitebox.setInternalState(life, "alreadySleep", longSleep);
    }

    @Test public void existingActivityReturnReportsHotOnceAfterFirstDraw() {
        Activity page = create();
        resume(page);
        background(true);
        Shadows.shadowOf(Looper.getMainLooper()).idleFor(20, TimeUnit.MILLISECONDS);
        resume(page);
        assertTrue(actions.isEmpty());
        draw(page);
        draw(page);
        assertEquals(Arrays.asList(ActionSourceType.LAUNCH_HOT), actions);
    }

    @Test public void hotDrawBeforeLegacyPostResumeIsCountedOnlyOnce() {
        Activity page = create();
        resume(page);
        background(true);
        life.onPreStart(page);
        life.onPreResume(page);
        life.registerFirstFrame(page);
        draw(page);
        assertEquals(Arrays.asList(ActionSourceType.LAUNCH_HOT), actions);
        life.onPostResume(page);
        draw(page);
        assertEquals(1, actions.size());
    }

    @Test public void legacyHotReturnCanRegisterAtPostResumeAndRespectsTrackingAtDraw() {
        Activity page = create();
        resume(page);
        FTRUMConfig config = FTRUMConfigManager.get().getConfig();
        background(true);
        life.onPreStart(page);
        config.setEnableTraceUserAction(false);
        life.registerFirstFrame(page);
        config.setEnableTraceUserAction(true);
        life.onPostResume(page);
        draw(page);
        assertEquals(Arrays.asList(ActionSourceType.LAUNCH_HOT), actions);

        background(true);
        resume(page);
        config.setEnableTraceUserAction(false);
        draw(page);
        config.setEnableTraceUserAction(true);
        draw(page);
        assertEquals(1, actions.size());
    }

    @Test public void interruptedHotReturnCanOnlyFinishOnItsOwnActivity() {
        Activity page = create();
        resume(page);
        background(true);
        life.onPreStart(page);
        life.onPostResume(page);
        life.cancelFirstFrame(page);
        background(false);
        draw(page);
        assertTrue(actions.isEmpty());

        Activity replacement = create();
        resume(replacement);
        draw(page);
        draw(replacement);
        assertEquals(Arrays.asList(ActionSourceType.LAUNCH_WARM), actions);
    }

    @Test public void destroyedActivityCannotFinishHotReturn() {
        Activity page = create();
        resume(page);
        background(true);
        life.onPreStart(page);
        life.onPostResume(page);
        life.onPostDestroy(page);
        draw(page);
        assertTrue(actions.isEmpty());
    }

    @Test public void releaseInvalidatesAlreadyQueuedHotDraw() {
        Activity page = create();
        resume(page);
        background(true);
        resume(page);
        page.findViewById(android.R.id.content).getViewTreeObserver().dispatchOnDraw();
        life.release();
        Shadows.shadowOf(Looper.getMainLooper()).idle();
        assertTrue(actions.isEmpty());
    }

    @Test public void shortReturnToExistingActivityDoesNotProduceLaunch() {
        Activity page = create();
        resume(page);
        background(false);
        resume(page);
        draw(page);
        assertTrue(actions.isEmpty());
    }

    @Test public void recreatedActivityReportsWarmAfterFirstDrawWithoutHotDuplicate() {
        Activity old = create();
        resume(old);
        background(true);
        life.onPostDestroy(old);
        Activity replacement = create();
        resume(replacement);
        assertTrue(actions.isEmpty());
        draw(replacement);
        draw(replacement);
        assertEquals(Arrays.asList(ActionSourceType.LAUNCH_WARM), actions);
    }

    @Test public void newActivityOnShortBackgroundReturnIsWarmWhileOldActivityExists() {
        Activity old = create();
        resume(old);
        background(false);
        Activity replacement = create();
        resume(replacement);
        assertTrue(actions.isEmpty());
        draw(replacement);
        assertEquals(Arrays.asList(ActionSourceType.LAUNCH_WARM), actions);
    }

    public static class TaskActivity extends Activity {
        @Override public int getTaskId() { return getIntent().getIntExtra("task", 12); }
    }

    @Test public void hotReturnRedirectedBeforeDrawKeepsOriginAndFinishesOnceOnTarget() {
        TaskActivity source = create(TaskActivity.class, new Intent());
        resume(source);
        background(true);
        life.onPreStart(source);
        life.onPreResume(source);
        life.onPostResume(source);
        Object original = Whitebox.getInternalState(life, "pendingHotStart");
        assertNotNull(original);
        life.cancelFirstFrame(source);

        TaskActivity target = create(TaskActivity.class, editorIntent(source));
        life.onPreStart(target);
        life.onPreResume(target);
        life.onPostResume(target);
        assertSame(original, Whitebox.getInternalState(life, "pendingHotStart"));
        life.onPostDestroy(source);
        draw(source);
        assertTrue(actions.isEmpty());
        draw(target);
        draw(target);
        assertEquals(Arrays.asList(ActionSourceType.LAUNCH_HOT), actions);
    }

    @Test public void queuedDrawFromPreviousActivityCannotFinishRedirectedHotReturn() {
        TaskActivity source = create(TaskActivity.class, new Intent());
        TaskActivity target = create(TaskActivity.class, editorIntent(source));
        resume(source);
        background(true);
        life.onPreStart(source);
        life.onPostResume(source);
        source.findViewById(android.R.id.content).getViewTreeObserver().dispatchOnDraw();
        life.cancelFirstFrame(source);
        life.onPreStart(target);
        Shadows.shadowOf(Looper.getMainLooper()).idle();
        assertTrue(actions.isEmpty());
        life.onPostResume(target);
        draw(target);
        assertEquals(Arrays.asList(ActionSourceType.LAUNCH_HOT), actions);
    }

    @Test public void pausedHotReturnDoesNotTransferToAnotherTask() {
        TaskActivity source = create(TaskActivity.class, new Intent());
        resume(source);
        background(true);
        life.onPreStart(source);
        life.onPostResume(source);
        life.cancelFirstFrame(source);
        openEditor(editorIntent(source).putExtra("task", 34));
        draw(source);
        assertTrue(actions.isEmpty());
    }

    private Intent editorIntent(Activity host) {
        return new Intent(host, TaskActivity.class)
                .putExtra(Intent.EXTRA_REFERRER, Uri.parse("android-app://" + host.getPackageName()));
    }

    private TaskActivity openEditor(Intent intent) {
        TaskActivity editor = create(TaskActivity.class, intent);
        life.onPreStart(editor);
        life.onPreResume(editor);
        if (Build.VERSION.SDK_INT < 29) life.registerFirstFrame(editor);
        life.onPostResume(editor);
        draw(editor);
        return editor;
    }

    @Test @Config(sdk = {21, 23, 28, 31})
    public void resultNavigationFinishingHostBeforeResumeDoesNotReportWarmOrHot() {
        for (boolean longSleep : new boolean[]{false, true}) {
            TaskActivity host = create(TaskActivity.class, new Intent());
            resume(host);
            background(longSleep);
            host.finish();
            TaskActivity editor = openEditor(editorIntent(host));
            life.onPostDestroy(host);
            draw(editor);
            assertTrue(actions.isEmpty());
            life.onPostDestroy(editor);
        }
    }

    @Test public void resultNavigationDoesNotSuppressNextWarmOrHotReturn() {
        TaskActivity host = create(TaskActivity.class, new Intent());
        resume(host);
        background(true);
        host.finish();
        TaskActivity editor = openEditor(editorIntent(host));
        life.onPostDestroy(host);
        background(true);
        life.onPreStart(editor);
        life.onPreResume(editor);
        life.onPostResume(editor);
        draw(editor);
        background(false);
        openEditor(editorIntent(editor));
        assertEquals(Arrays.asList(ActionSourceType.LAUNCH_HOT, ActionSourceType.LAUNCH_WARM), actions);
    }

    @Test public void otherEntriesRemainWarmWhileHostFinishes() {
        TaskActivity host = create(TaskActivity.class, new Intent());
        resume(host);
        Intent[] entries = {
                editorIntent(host).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                editorIntent(host).addFlags(Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY),
                editorIntent(host).setAction(Intent.ACTION_MAIN),
                editorIntent(host).setAction(Intent.ACTION_VIEW),
                editorIntent(host).putExtra(Intent.EXTRA_REFERRER, Uri.parse("android-app://other.app")),
                new Intent(host, TaskActivity.class),
                editorIntent(host).putExtra("task", 34)
        };
        for (Intent entry : entries) {
            background(true);
            host.finish();
            TaskActivity next = openEditor(entry);
            life.onPostDestroy(host);
            host = next;
        }
        assertEquals(java.util.Collections.nCopies(entries.length, ActionSourceType.LAUNCH_WARM), actions);
    }

    @Test public void onlyTheFirstNewActivityCanContinueTheFinishingHost() {
        TaskActivity host = create(TaskActivity.class, new Intent());
        resume(host);
        background(true);
        host.finish();
        TaskActivity abandoned = create(TaskActivity.class, editorIntent(host));
        life.onPostDestroy(abandoned);
        openEditor(editorIntent(host));
        assertEquals(Arrays.asList(ActionSourceType.LAUNCH_WARM), actions);
    }

    @Test @Config(sdk = 21)
    public void legacyLinkWithDataRemainsWarmWhenSourceCannotBeVerified() {
        TaskActivity host = create(TaskActivity.class, new Intent());
        resume(host);
        background(false);
        host.finish();
        openEditor(editorIntent(host).setData(Uri.parse("example://details")));
        assertEquals(Arrays.asList(ActionSourceType.LAUNCH_WARM), actions);
    }

    @Test public void alreadyFinishingOrDestroyedHostDoesNotSuppressWarmReturn() {
        TaskActivity host = create(TaskActivity.class, new Intent());
        resume(host);
        host.finish();
        background(false);
        TaskActivity next = openEditor(editorIntent(host));
        background(true);
        next.finish();
        life.onPostDestroy(next);
        openEditor(editorIntent(next));
        assertEquals(Arrays.asList(ActionSourceType.LAUNCH_WARM, ActionSourceType.LAUNCH_WARM), actions);
    }

    @Test public void foregroundNavigationAndConfigurationRecreationDoNotProduceLaunch() {
        Activity first = create();
        resume(first);
        Activity second = create();
        resume(second);
        draw(second);
        life.onPostDestroy(first);
        life.onPostDestroy(second);
        Activity recreated = create();
        resume(recreated);
        draw(recreated);
        assertTrue(actions.isEmpty());
    }

    @Test public void undrawnWarmRouterTransfersMeasurementToTargetOnce() {
        Activity old = create();
        resume(old);
        background(true);
        life.onPostDestroy(old);
        Activity router = create();
        Activity target = create();
        life.onPostDestroy(router);
        resume(target);
        draw(target);
        assertEquals(Arrays.asList(ActionSourceType.LAUNCH_WARM), actions);
    }

    @Test public void pausedWarmCandidateCanResumeAndCompleteOnce() {
        Activity old = create();
        resume(old);
        background(true);
        Activity target = create();
        resume(target);
        life.cancelFirstFrame(target);
        draw(target);
        assertTrue(actions.isEmpty());
        background(true);
        resume(target);
        draw(target);
        assertEquals(Arrays.asList(ActionSourceType.LAUNCH_WARM), actions);
    }

    @Test public void releaseCancelsWarmListenersAndPendingMeasurement() {
        Activity old = create();
        resume(old);
        background(true);
        Activity target = create();
        resume(target);
        life.release();
        draw(target);
        assertTrue(actions.isEmpty());
        assertTrue(((Map<?, ?>) Whitebox.getInternalState(life, "warmDrawListeners")).isEmpty());
        assertEquals(0L, (long) Whitebox.getInternalState(life, "warmStartClockTimeNano"));
    }

    @Test public void warmDrawBeforePostResumeCannotFallThroughToHot() {
        Activity old = create();
        resume(old);
        background(true);
        Activity target = create();
        life.onPreStart();
        life.onPreResume(target);
        life.registerFirstFrame(target);
        draw(target);
        life.onPostResume(target);
        assertEquals(Arrays.asList(ActionSourceType.LAUNCH_WARM), actions);
    }

    @Test public void delayedRumRetainsWarmClassificationAndRebasedOrigin() {
        Whitebox.setInternalState(FTRUMConfigManager.get(), "config", (Object) null);
        long origin = System.nanoTime();
        ((AtomicBoolean) Whitebox.getInternalState(counter, "firstDrawDone")).set(false);
        Whitebox.setInternalState(counter, "processStartTimeline", origin);
        counter.checkFirstActivityPreCreate(origin + TimeUnit.SECONDS.toNanos(30));
        counter.coldStart(origin + TimeUnit.SECONDS.toNanos(32));
        assertEquals(TimeUnit.SECONDS.toNanos(2),
                (long) Whitebox.getInternalState(counter, "coldStartDuration"));
        assertEquals(origin + TimeUnit.SECONDS.toNanos(30),
                (long) Whitebox.getInternalState(counter, "coldStartTimeLineForNanoDuration"));
        Whitebox.setInternalState(FTRUMConfigManager.get(), "config", new FTRUMConfig()
                .setRumAppId("warm-test").setEnableTraceUserAction(true)
                .setActionTrackingHandler(event -> { actions.add(event.getSourceType()); return null; }));
        counter.onAppBackground();
        counter.checkToReUpload();
        counter.checkToReUpload();
        assertEquals(Arrays.asList(ActionSourceType.LAUNCH_WARM), actions);
    }

    @Test public void firstActivityGapUsesExclusiveTenSecondBoundaryAndRebasesWarmDuration() {
        long origin = System.nanoTime();
        for (long gap : new long[]{TimeUnit.SECONDS.toNanos(10), TimeUnit.SECONDS.toNanos(10) + 1}) {
            ((AtomicBoolean) Whitebox.getInternalState(counter, "firstDrawDone")).set(false);
            Whitebox.setInternalState(counter, "processStartTimeline", origin);
            Whitebox.setInternalState(counter, "applicationOnCreateTimeLine", origin);
            Whitebox.setInternalState(counter, "firstActivityPreOnActivityTimeline", 0L);
            Whitebox.setInternalState(counter, "firstActivityObservedTimeline", 0L);
            counter.checkFirstActivityPreCreate(origin + gap);
            counter.coldStart(origin + gap + TimeUnit.SECONDS.toNanos(1));
            long duration = Whitebox.getInternalState(counter, "coldStartDuration");
            assertEquals(gap == TimeUnit.SECONDS.toNanos(10)
                    ? TimeUnit.SECONDS.toNanos(11) : TimeUnit.SECONDS.toNanos(1), duration);
            counter.checkToReUpload();
            counter.checkToReUpload();
        }
        assertEquals(Arrays.asList(ActionSourceType.LAUNCH_COLD, ActionSourceType.LAUNCH_WARM), actions);
    }

    @Test public void longWarmAndHotLaunchesAreReportedAndNonPositiveDurationsAreSkipped() {
        long origin = System.nanoTime();
        long slowDuration = TimeUnit.SECONDS.toNanos(61);
        counter.warmStart(slowDuration, origin, false);
        counter.hotStart(slowDuration, origin, false);
        counter.warmStart(0, origin, false);
        counter.hotStart(0, origin, false);
        counter.hotStart(-1, origin, false);
        assertEquals(Arrays.asList(ActionSourceType.LAUNCH_WARM, ActionSourceType.LAUNCH_HOT), actions);
    }

    @Test public void pendingFirstDrawDoesNotEmitAnAdditionalHotOnReturn() {
        ((AtomicBoolean) Whitebox.getInternalState(counter, "firstDrawDone")).set(false);
        Whitebox.setInternalState(counter, "processStartTimeline", System.nanoTime());
        Activity page = create();
        resume(page);
        background(true);
        resume(page);
        assertTrue(actions.isEmpty());
        draw(page);
        assertEquals(Arrays.asList(ActionSourceType.LAUNCH_COLD), actions);
    }

    @Test public void destroyedUndrawnRouterFollowedByBackgroundDoesNotPolluteLaterHotReturn() {
        Activity existing = create();
        resume(existing);
        background(true);

        Activity router = create();
        life.onPostDestroy(router);
        background(true);

        life.onPreStart(existing);
        life.onPreResume(existing);
        life.onPostResume(existing);
        draw(existing);
        assertEquals(Arrays.asList(ActionSourceType.LAUNCH_HOT), actions);
    }

    @Test public void backgroundInterruptedWarmCandidateDoesNotHijackExistingActivityHotReturn() {
        Activity existing = create();
        resume(existing);
        background(true);

        Activity pendingNew = create();
        life.onPreStart(pendingNew);
        life.onPreResume(pendingNew);
        life.cancelFirstFrame(pendingNew);
        background(true);

        life.onPreStart(existing);
        life.onPreResume(existing);
        life.onPostResume(existing);
        draw(existing);
        assertEquals(Arrays.asList(ActionSourceType.LAUNCH_HOT), actions);
    }

    @Test public void expiredWarmCandidateExpiresEvenWhenReturningToAlreadyResumedActivity() {
        Activity existing = create();
        resume(existing);
        background(true);

        create();
        Whitebox.setInternalState(life, "warmStartClockTimeNano",
                System.nanoTime() - TimeUnit.SECONDS.toNanos(61));

        life.onPreStart(existing);
        life.onPreResume(existing);
        life.onPostResume(existing);
        draw(existing);
        assertEquals(Arrays.asList(ActionSourceType.LAUNCH_HOT), actions);
    }

    @Test public void undrawnRouterOpeningExistingActivityWithoutBackgroundRemainsWarm() {
        Activity existing = create();
        resume(existing);
        background(true);

        Activity router = create();
        life.onPostDestroy(router);

        life.onPreStart(existing);
        life.onPreResume(existing);
        life.onPostResume(existing);
        draw(existing);
        assertEquals(Arrays.asList(ActionSourceType.LAUNCH_WARM), actions);
    }
}
