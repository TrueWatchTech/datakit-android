package com.ft.sdk.sessionreplay.internal;

import android.app.Activity;
import android.os.Bundle;
import android.view.Window;

import androidx.annotation.MainThread;
import androidx.fragment.app.FragmentActivity;
import androidx.fragment.app.FragmentManager;

import com.ft.sdk.sessionreplay.internal.recorder.callback.OnWindowRefreshedCallback;
import com.ft.sdk.sessionreplay.internal.recorder.callback.RecorderFragmentLifecycleCallback;
import com.ft.sdk.sessionreplay.internal.utils.InvocationUtils;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;

public class SessionReplayLifecycleCallback implements LifecycleCallback, OnWindowRefreshedCallback {

    private static final Class<?> FRAGMENT_ACTIVITY =
            InvocationUtils.resolveOptionalClass(() -> FragmentActivity.class);

    private final OnWindowRefreshedCallback onWindowRefreshedCallback;
    private final WeakHashMap<Window, Object> currentActiveWindows = new WeakHashMap<>();
    private final Map<FragmentManager, RecorderFragmentLifecycleCallback> fragmentCallbacks = new WeakHashMap<>();
    private boolean released;

    public SessionReplayLifecycleCallback(OnWindowRefreshedCallback onWindowRefreshedCallback) {
        this.onWindowRefreshedCallback = onWindowRefreshedCallback;
    }

    public void setCurrentWindow(Activity activity) {
        Window window = activity.getWindow();
        if (window != null) {
            currentActiveWindows.put(window, null);
        }
    }

    private static boolean isFragmentActivity(Activity activity) {
        return FRAGMENT_ACTIVITY != null && FRAGMENT_ACTIVITY.isInstance(activity);
    }

    public synchronized void registerFragmentLifecycleCallbacks(Activity activity) {
        if (released || !isFragmentActivity(activity)) {
            return;
        }
        FragmentManager manager = ((FragmentActivity) activity).getSupportFragmentManager();
        if (fragmentCallbacks.containsKey(manager)) {
            return;
        }
        RecorderFragmentLifecycleCallback callback = new RecorderFragmentLifecycleCallback(this);
        manager.registerFragmentLifecycleCallbacks(callback, true);
        fragmentCallbacks.put(manager, callback);
    }

    @androidx.annotation.RestrictTo(androidx.annotation.RestrictTo.Scope.LIBRARY_GROUP)
    public synchronized void unregisterFragmentLifecycleCallbacks() {
        // An Activity creation callback may already be in flight during shutdown.
        released = true;
        for (Map.Entry<FragmentManager, RecorderFragmentLifecycleCallback> entry : fragmentCallbacks.entrySet()) {
            entry.getKey().unregisterFragmentLifecycleCallbacks(entry.getValue());
        }
        fragmentCallbacks.clear();
    }

    @Override
    public void onWindowsAdded(List<Window> windows) {
        for (Window window : windows) {
            currentActiveWindows.put(window, null);
        }
        onWindowRefreshedCallback.onWindowsAdded(windows);
    }

    @Override
    public void onWindowsRemoved(List<Window> windows) {
        for (Window window : windows) {
            currentActiveWindows.remove(window);
        }
        onWindowRefreshedCallback.onWindowsRemoved(windows);
    }

    @Override
    public List<Window> getCurrentWindows() {
        return new ArrayList<>(currentActiveWindows.keySet());
    }

    @MainThread
    @Override
    public void onActivityCreated(Activity activity, Bundle savedInstanceState) {
        registerFragmentLifecycleCallbacks(activity);
    }

    @MainThread
    @Override
    public void onActivityStarted(Activity activity) {
        // No-op
    }

    @MainThread
    @Override
    public void onActivityResumed(Activity activity) {
        Window window = activity.getWindow();
        if (window != null) {
            currentActiveWindows.put(window, null);
            onWindowRefreshedCallback.onWindowsAdded(List.of(window));
        }
    }

    @MainThread
    @Override
    public void onActivityPaused(Activity activity) {
        Window window = activity.getWindow();
        if (window != null) {
            currentActiveWindows.remove(window);
            onWindowRefreshedCallback.onWindowsRemoved(List.of(window));
        }
    }

    @MainThread
    @Override
    public void onActivityStopped(Activity activity) {
        // No-op
    }

    @MainThread
    @Override
    public void onActivitySaveInstanceState(Activity activity, Bundle outState) {
        // No-op
    }

    @MainThread
    @Override
    public synchronized void onActivityDestroyed(Activity activity) {
        if (fragmentCallbacks.isEmpty() || !isFragmentActivity(activity)) {
            return;
        }
        FragmentManager manager = ((FragmentActivity) activity).getSupportFragmentManager();
        RecorderFragmentLifecycleCallback callback = fragmentCallbacks.remove(manager);
        if (callback != null) {
            manager.unregisterFragmentLifecycleCallbacks(callback);
        }
    }
}
