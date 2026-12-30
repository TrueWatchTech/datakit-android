package com.ft.sdk;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.Message;
import android.view.View;

import androidx.annotation.NonNull;

import com.ft.sdk.garble.utils.AopUtils;
import com.ft.sdk.garble.utils.FirstDrawDoneListener;
import com.ft.sdk.garble.utils.Utils;

import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.TimeUnit;


/**
 * create: by huangDianHua
 * time: 2020/6/17 17:50:45
 * description: Separate Activity creation on a background return from reuse of an existing Activity.
 */
class LifeCircleTraceCallback {
    private static final long WARM_START_CANDIDATE_TIMEOUT_NS = TimeUnit.SECONDS.toNanos(60);
    /**
     * Message channel
     */
    public static final int MSG_CHECK_SLEEP_STATUS = 1;
    /**
     * Sleep delay time
     */
    public static final int DELAY_SLEEP_MILLIS = 10000;//10 seconds
    /**
     * Whether already in sleep state, here going to background for 10 seconds is considered as sleep
     */
    private boolean alreadySleep = true;
    /**
     * Determine if the first page is created for the first time
     */
    private boolean mInited = false;//
    private PendingHotStart pendingHotStart;

    private static final class PendingHotStart {
        Activity activity;
        final long startTime = Utils.getCurrentNanoTime();
        final long startClock = System.nanoTime();
        boolean interrupted;
        FirstDrawDoneListener drawListener;

        PendingHotStart(Activity activity) {
            this.activity = activity;
        }

        void cancelDraw() {
            if (drawListener != null) {
                drawListener.cancel();
                drawListener = null;
            }
        }
    }

    /**
     * Cache creation time point
     */
    private final LinkedHashMap<Context, long[]> mCreateMap = new LinkedHashMap<>();
    private final Map<Context, LaunchActivityState> launchActivities = new IdentityHashMap<>();
    private final Map<Context, Boolean> warmCandidateActivities = new IdentityHashMap<>();
    private final Map<Activity, FirstDrawDoneListener> warmDrawListeners = new IdentityHashMap<>();
    private boolean backgroundSinceResume;
    private LaunchActivityState backgroundSource;
    private LaunchActivityState resultTarget;
    private boolean warmInterruptedByBackground;
    private long warmStartClockTimeNano;
    private long warmStartTimeNano;

    private static final class LaunchActivityState {
        final long createdNanoTime;
        final long createdTime;
        boolean resumed;

        LaunchActivityState(long createdNanoTime, long createdTime) {
            this.createdNanoTime = createdNanoTime;
            this.createdTime = createdTime;
        }
    }

    /**
     * Used to send delayed messages, execute sleep {@link #alreadySleep} = true operation after 10 seconds
     */
    private final Handler handler = new Handler(Looper.getMainLooper()) {
        @Override
        public void handleMessage(@NonNull Message msg) {
            super.handleMessage(msg);
            if (msg.what == MSG_CHECK_SLEEP_STATUS) {
                checkLongTimeSleep();
            }
        }
    };

    void release() {
        handler.removeCallbacksAndMessages(null);
        for (Context context : mCreateMap.keySet()) {
            if (context instanceof Activity) FTAppStartCounter.get().cancelFirstFrame((Activity) context);
        }
        mCreateMap.clear();
        launchActivities.clear();
        clearBackgroundReturn();
        clearWarmStart();
        clearHotStart();
    }

    void onForegroundRestored(java.util.List<Activity> startedActivities,
                              java.util.List<Activity> resumedActivities) {
        long now = System.nanoTime();
        long time = Utils.getCurrentNanoTime();
        if (startedActivities != null) {
            for (Activity activity : startedActivities) {
                if (activity != null && !launchActivities.containsKey(activity)) {
                    LaunchActivityState state = new LaunchActivityState(now, time);
                    state.resumed = true;
                    launchActivities.put(activity, state);
                }
            }
        }
        if (resumedActivities != null) {
            for (Activity activity : resumedActivities) {
                if (activity != null) {
                    LaunchActivityState state = launchActivities.get(activity);
                    if (state == null) {
                        state = new LaunchActivityState(now, time);
                        launchActivities.put(activity, state);
                    }
                    state.resumed = true;
                }
            }
        }
        mInited = true;
        alreadySleep = false;
        clearBackgroundReturn();
        clearHotStart();
    }

    /**
     * Before {@link Activity#onStart()}
     */
    public void onPreStart() {
        onPreStart(null);
    }

    public void onPreStart(Activity activity) {
        expireWarmStartIfNeeded();
        if (activity != null) {
            clearStaleWarmStartForExistingActivity(activity);
        }
        PendingHotStart hot = pendingHotStart;
        if (hot != null && warmStartClockTimeNano == 0) {
            // A return interrupted by the background can only resume on its original Activity.
            if (hot.interrupted && hot.activity == activity) return;
            // PostResume consumed the return and Pause cancelled the undrawn page's listener.
            // Keep the original clocks when the next page takes over in the same foreground task.
            if (!hot.interrupted && !backgroundSinceResume && hot.drawListener == null
                    && hot.activity != null && activity != null && sameTask(hot.activity, activity)) {
                hot.activity = activity;
                return;
            }
        }
        clearHotStart();
        if (resultTarget != null && (activity == null || launchActivities.get(activity) == resultTarget)) return;
        if (alreadySleep && mInited && FTAppStartCounter.get().hasCompletedFirstDraw()
                && warmStartClockTimeNano == 0) {
            pendingHotStart = new PendingHotStart(activity);
        }
    }

    /**
     * Before {@link Activity#onCreate(Bundle)}
     *
     * @param context
     */
    public void onPreOnCreate(Context context) {
        long now = System.nanoTime();
        long time = Utils.getCurrentNanoTime();
        mCreateMap.put(context, new long[]{now, time});
        recordLaunchActivity(context, now, time);
        FTAppStartCounter.get().checkFirstActivityPreCreate(now);
    }

    void onLegacyCreated(Activity activity) {
        // Track ownership without inventing an onCreate entry timestamp.
        mCreateMap.put(activity, new long[]{0, 0});
        recordLaunchActivity(activity, System.nanoTime(), Utils.getCurrentNanoTime());
        FTAppStartCounter.get().onLegacyActivityCreated();
    }

    private void recordLaunchActivity(Context context, long now, long time) {
        LaunchActivityState state = new LaunchActivityState(now, time);
        launchActivities.put(context, state);
        if (backgroundSource != null) {
            // Only the first creation after Stop can take over from the previous Activity.
            if (warmStartClockTimeNano == 0 && context instanceof Activity
                    && continuesInAppNavigation((Activity) context)) {
                resultTarget = state;
            }
            backgroundSource = null;
        }
        maybeStartWarm(context);
    }

    private static boolean sameTask(Activity source, Activity target) {
        try {
            int task = source.getTaskId();
            return task >= 0 && task == target.getTaskId();
        } catch (RuntimeException ignored) {
            return false;
        }
    }

    // A result callback can open an editor and finish the stopped caller before it resumes.
    // Lifecycle callbacks don't expose the result itself, so require a same-task, in-app handoff.
    private boolean continuesInAppNavigation(Activity target) {
        Activity source = FTActivityManager.get().curentActivity();
        if (source == null || launchActivities.get(source) != backgroundSource
                || !source.isFinishing() || source.isDestroyed()) return false;
        try {
            Intent intent = target.getIntent();
            if (intent == null || (intent.getFlags() & (Intent.FLAG_ACTIVITY_NEW_TASK
                    | Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY)) != 0
                    || Intent.ACTION_MAIN.equals(intent.getAction())
                    || Intent.ACTION_VIEW.equals(intent.getAction())) return false;
            if (!sameTask(source, target)) return false;
            if (Build.VERSION.SDK_INT < 22) {
                // API 21 has no getReferrer(). Limit this case to a plain local component.
                return intent.getComponent() != null && intent.getAction() == null && intent.getData() == null
                        && source.getPackageName().equals(intent.getComponent().getPackageName());
            }
            Uri referrer = target.getReferrer();
            return referrer != null && "android-app".equals(referrer.getScheme())
                    && source.getPackageName().equals(referrer.getAuthority());
        } catch (RuntimeException ignored) {
            // Unavailable task information or unreadable Intent extras must not hide a launch.
            return false;
        }
    }

    private void clearBackgroundReturn() {
        backgroundSinceResume = false;
        backgroundSource = null;
        resultTarget = null;
    }

    private void maybeStartWarm(Context context) {
        expireWarmStartIfNeeded();
        if (!backgroundSinceResume || !FTAppStartCounter.get().hasCompletedFirstDraw()) return;
        clearStaleWarmStartForExistingActivity(context);
        LaunchActivityState state = launchActivities.get(context);
        if (state == null || state.resumed || state == resultTarget) return;
        warmCandidateActivities.put(context, Boolean.TRUE);
        if (warmStartClockTimeNano == 0) {
            warmStartClockTimeNano = state.createdNanoTime;
            warmStartTimeNano = state.createdTime;
            warmInterruptedByBackground = false;
        }
    }

    private void expireWarmStartIfNeeded() {
        // Expire stale candidates so a later Activity can be classified independently.
        // If the first draw completes the active candidate after 60 seconds, report its full
        // duration. The Studio viewer keeps the raw event. Only the analytics dashboard
        // filters out launches longer than 60 seconds.
        if (warmStartClockTimeNano > 0
                && System.nanoTime() - warmStartClockTimeNano > WARM_START_CANDIDATE_TIMEOUT_NS) {
            clearWarmStart();
        }
    }

    private void clearStaleWarmStartForExistingActivity(Context context) {
        if (warmStartClockTimeNano == 0 || !warmInterruptedByBackground) return;
        if (warmCandidateActivities.containsKey(context)) return;
        LaunchActivityState state = launchActivities.get(context);
        if (state != null && state.resumed) {
            clearWarmStart();
        }
    }

    /**
     * After {@link Activity#onCreate(Bundle)}
     *
     * @param context
     */
    public void onPostOnCreate(Context context) {
        FTRUMConfigManager manager = FTRUMConfigManager.get();
        FTRUMConfig config = manager.getConfig();

        if (manager.isRumEnable()) {
            if (config.isEnableTraceUserView()) {
                long[] startTime = mCreateMap.get(context);
                if (startTime != null) {
                    long durationNS = System.nanoTime() - startTime[0];
                    String viewName = AopUtils.getClassName(context);
                    FTViewActivityTrackingHandler handler = config.getViewActivityTrackingHandler();
                    if (handler != null) {
                        HandlerView handlerView = config.getViewActivityTrackingHandler()
                                .resolveHandlerView((Activity) context);
                        if (handlerView != null) {
                            FTRUMInnerManager.get().onCreateView(handlerView.getViewName(), durationNS, startTime[1]);
                        }
                    } else {
                        FTRUMInnerManager.get().onCreateView(viewName, durationNS, startTime[1]);
                    }

                }
            }
        }
    }

    /**
     * @param context
     */
    public void onPostOnStart(Context context) {

    }

    /**
     * see <a href="https://developer.android.com/topic/performance/vitals/launch-time?hl=zh-cn#warm">Launch time calculation rules</a>
     * After {@link Activity#onResume() }
     *
     * @param activity
     */
    public void onPostResume(Activity activity) {
        maybeStartWarm(activity);
        registerFirstFrame(activity);
        // Legacy callbacks can retry here after super.onResume(). Do not keep an
        // unregistered start for a later, unrelated resume.
        if (pendingHotStart != null && pendingHotStart.drawListener == null) clearHotStart();

        // Already sleeping
        if (alreadySleep) {
            if (mInited) {
                FTSdk.updateRemoteConfig();
            }
            alreadySleep = false;
        }
        // Avoid duplicate calculation of page startup statistics
        if (!mInited) {
            mInited = true;
        }
        LaunchActivityState state = launchActivities.get(activity);
        if (state != null) state.resumed = true;
        clearBackgroundReturn();
    }

    void registerFirstFrame(Activity activity) {
        expireWarmStartIfNeeded();
        clearStaleWarmStartForExistingActivity(activity);
        if (warmStartClockTimeNano > 0) {
            clearHotStart();
            registerWarmFirstFrame(activity);
            return;
        }
        if (pendingHotStart != null) {
            registerHotFirstFrame(activity, pendingHotStart);
            return;
        }
        FTAppStartCounter.get().checkFirstFrameStart(activity, new Runnable() {
            @Override
            public void run() {
                FTAppStartCounter.get().coldStart(System.nanoTime());
                // RUM may have been initialized after this Activity resumed.
                FTRUMConfigManager currentManager = FTRUMConfigManager.get();
                if (currentManager.isRumEnable()
                        && currentManager.getConfig().isEnableTraceUserAction()) {
                    FTAppStartCounter.get().coldStartUpload();
                }
            }
        });

    }

    private void registerHotFirstFrame(Activity activity, PendingHotStart hot) {
        if (hot.activity != null && hot.activity != activity) {
            clearHotStart();
            return;
        }
        if (hot.drawListener != null) return;
        FTRUMConfig config = FTRUMConfigManager.get().getConfig();
        if (!config.isRumEnable() || !config.isEnableTraceUserAction()) return;
        View root = activity.findViewById(android.R.id.content);
        if (root == null) return;
        hot.activity = activity;
        hot.drawListener = FirstDrawDoneListener.registerForNextDrawCancellable(root, () -> {
            // A draw already queued on the main thread can outlive its launch.
            if (pendingHotStart != hot || hot.activity != activity) return;
            long duration = System.nanoTime() - hot.startClock;
            clearHotStart();
            FTRUMConfig current = FTRUMConfigManager.get().getConfig();
            if (current.isRumEnable() && current.isEnableTraceUserAction()) {
                FTAppStartCounter.get().hotStart(duration, hot.startTime, hot.interrupted);
            }
        });
    }

    private void clearHotStart() {
        if (pendingHotStart != null) pendingHotStart.cancelDraw();
        pendingHotStart = null;
    }

    private void registerWarmFirstFrame(Activity activity) {
        if (warmDrawListeners.containsKey(activity)) return;
        View root = activity.findViewById(android.R.id.content);
        if (root == null) return;
        long origin = warmStartClockTimeNano;
        warmDrawListeners.put(activity, FirstDrawDoneListener.registerForNextDrawCancellable(root, () -> {
            if (origin != warmStartClockTimeNano) return;
            long duration = System.nanoTime() - origin;
            long startTime = warmStartTimeNano;
            boolean interrupted = warmInterruptedByBackground;
            clearWarmStart();
            FTRUMConfig config = FTRUMConfigManager.get().getConfig();
            if (config.isRumEnable() && config.isEnableTraceUserAction()) {
                FTAppStartCounter.get().warmStart(duration, startTime, interrupted);
            }
        }));
    }

    void cancelFirstFrame(Activity activity) {
        FTAppStartCounter.get().cancelFirstFrame(activity);
        if (pendingHotStart != null && pendingHotStart.activity == activity) {
            pendingHotStart.cancelDraw();
        }
        FirstDrawDoneListener listener = warmDrawListeners.remove(activity);
        if (listener != null) listener.cancel();
    }

    private void clearWarmStart() {
        warmStartClockTimeNano = 0;
        warmStartTimeNano = 0;
        warmInterruptedByBackground = false;
        warmCandidateActivities.clear();
        for (FirstDrawDoneListener listener : warmDrawListeners.values()) listener.cancel();
        warmDrawListeners.clear();
    }

    public void onPreResume(Activity activity) {
        maybeStartWarm(activity);
        FTActivityManager.get().setCurrentActivity(activity);
    }

    /**
     * Triggered when all Activities are onStop
     */
    public void onEnterBackground() {
        backgroundSinceResume = true;
        resultTarget = null;
        Activity current = FTActivityManager.get().curentActivity();
        LaunchActivityState state = launchActivities.get(current);
        backgroundSource = current != null && state != null && state.resumed
                && !current.isFinishing() && !current.isChangingConfigurations() ? state : null;
        if (pendingHotStart != null) {
            pendingHotStart.interrupted = true;
            pendingHotStart.cancelDraw();
        }
        if (warmStartClockTimeNano > 0) {
            if (warmCandidateActivities.isEmpty()) {
                clearWarmStart();
            } else {
                warmInterruptedByBackground = true;
            }
        }
        if (FTSdk.checkInstallState()) {
            handler.removeMessages(MSG_CHECK_SLEEP_STATUS);
            // Execute after sleeping for a while to distinguish short-term wake-up behaviors
            handler.sendEmptyMessageDelayed(MSG_CHECK_SLEEP_STATUS, DELAY_SLEEP_MILLIS);
        }
    }

    /**
     * {@link Activity#onDestroy() }
     *
     * @param context
     */
    public void onPostDestroy(Context context) {
        if (pendingHotStart != null && pendingHotStart.activity == context) clearHotStart();
        if (context instanceof Activity) {
            cancelFirstFrame((Activity) context);
        }
        mCreateMap.remove(context);
        launchActivities.remove(context);
        warmCandidateActivities.remove(context);
        if (warmStartClockTimeNano > 0 && warmInterruptedByBackground && warmCandidateActivities.isEmpty()) {
            clearWarmStart();
        }
    }

    /**
     * Check if long-term sleep
     */
    private void checkLongTimeSleep() {
        boolean appForeground = FTActivityLifecycleCallbacks.isAppInForeground();
        if (!appForeground) {
            alreadySleep = true;
        }
    }

}
