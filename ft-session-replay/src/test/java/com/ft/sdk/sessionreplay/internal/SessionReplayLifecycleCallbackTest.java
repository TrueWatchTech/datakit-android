package com.ft.sdk.sessionreplay.internal;

import android.app.Activity;

import androidx.fragment.app.FragmentActivity;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.util.ReflectionHelpers;

import java.util.List;

import static org.junit.Assert.assertEquals;

@RunWith(RobolectricTestRunner.class)
@Config(manifest = Config.NONE, sdk = 28)
public class SessionReplayLifecycleCallbackTest {
    private final FragmentActivity activity = new FragmentActivity();
    private final SessionReplayLifecycleCallback lifecycle = new SessionReplayLifecycleCallback(null);

    @Test
    public void earlyAndLateRegistrationShareOneCallback() {
        int before = callbackCount(activity);
        lifecycle.onActivityCreated(activity, null);
        lifecycle.registerFragmentLifecycleCallbacks(activity);
        assertEquals(before + 1, callbackCount(activity));
    }

    @Test
    public void plainActivityDoesNotAffectRegisteredFragmentActivity() {
        Activity plain = new Activity();
        int before = callbackCount(activity);
        lifecycle.onActivityCreated(activity, null);
        lifecycle.registerFragmentLifecycleCallbacks(plain);
        lifecycle.onActivityCreated(plain, null);
        lifecycle.onActivityDestroyed(plain);
        assertEquals(before + 1, callbackCount(activity));

        lifecycle.onActivityDestroyed(activity);
        assertEquals(before, callbackCount(activity));
    }

    @Test
    public void destroyingOneActivityOnlyUnregistersItsOwnManager() {
        FragmentActivity second = new FragmentActivity();
        int before = callbackCount(activity);
        int secondBefore = callbackCount(second);
        lifecycle.onActivityCreated(activity, null);
        lifecycle.onActivityCreated(second, null);
        lifecycle.onActivityDestroyed(activity);
        assertEquals(before, callbackCount(activity));
        assertEquals(secondBefore + 1, callbackCount(second));
    }

    @Test
    public void shutdownRemovesOnlyOwnedCallbacksAndIgnoresLateRegistration() {
        FragmentActivity second = new FragmentActivity();
        int before = callbackCount(activity);
        int secondBefore = callbackCount(second);
        lifecycle.registerFragmentLifecycleCallbacks(activity);
        lifecycle.onActivityCreated(second, null);
        SessionReplayLifecycleCallback next = new SessionReplayLifecycleCallback(null);
        next.onActivityCreated(activity, null);
        assertEquals(before + 2, callbackCount(activity));

        lifecycle.unregisterFragmentLifecycleCallbacks();
        lifecycle.unregisterFragmentLifecycleCallbacks();
        lifecycle.onActivityCreated(activity, null);
        lifecycle.registerFragmentLifecycleCallbacks(second);
        assertEquals(before + 1, callbackCount(activity));
        assertEquals(secondBefore, callbackCount(second));

        next.unregisterFragmentLifecycleCallbacks();
        assertEquals(before, callbackCount(activity));
    }

    private static int callbackCount(FragmentActivity activity) {
        // AndroidX exposes no public API to inspect registered lifecycle callbacks.
        Object dispatcher = ReflectionHelpers.getField(
                activity.getSupportFragmentManager(), "mLifecycleCallbacksDispatcher");
        List<?> callbacks = ReflectionHelpers.getField(dispatcher, "lifecycleCallbacks");
        return callbacks.size();
    }
}
