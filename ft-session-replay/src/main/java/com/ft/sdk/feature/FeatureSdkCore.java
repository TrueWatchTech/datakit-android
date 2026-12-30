package com.ft.sdk.feature;

import android.app.Activity;
import android.view.View;

import com.ft.sdk.api.SdkCore;
import com.ft.sdk.sessionreplay.SessionReplayFeature;
import com.ft.sdk.sessionreplay.SessionReplayTrackingConsent;
import com.ft.sdk.sessionreplay.internal.SessionReplayRecordCallback;
import com.ft.sdk.sessionreplay.internal.persistence.TrackingConsent;
import com.ft.sdk.sessionreplay.utils.InternalLogger;

import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.ScheduledExecutorService;

public interface FeatureSdkCore extends SdkCore {

    /** Old Agents supply only sampling and cannot enforce independent Replay consent. */
    @androidx.annotation.RestrictTo(androidx.annotation.RestrictTo.Scope.LIBRARY_GROUP)
    default boolean supportsReplaySessions() {
        return false;
    }

    /** Monotonic time of the last explicit clear, or no boundary for older Agents. */
    @androidx.annotation.RestrictTo(androidx.annotation.RestrictTo.Scope.LIBRARY_GROUP)
    default long getLastReplayClearNs() {
        return Long.MIN_VALUE;
    }

    /**
     * Updates storage consent for the current Replay instance in file queue order.
     * Recording continues until paused or stopped. Previously granted data remains
     * eligible for upload. Outside the Replay lifetime this has no effect.
     *
     * Keep the typed entry point in Replay so older Replay artifacts can still
     * reflect on SessionReplayManager without resolving a missing consent enum.
     */
    @androidx.annotation.RestrictTo(androidx.annotation.RestrictTo.Scope.LIBRARY_GROUP)
    default void setSessionReplayTrackingConsent(@androidx.annotation.NonNull SessionReplayTrackingConsent consent) {
        FeatureScope scope = getFeature(Feature.SESSION_REPLAY_FEATURE_NAME);
        if (scope == null) return;
        if (!supportsReplaySessions()) {
            throw new IllegalStateException("Replay consent requires Agent 1.7.8-alpha02 or later");
        }
        Feature feature = scope.unwrap();
        if (feature instanceof SessionReplayFeature) {
            ((SessionReplayFeature) feature).session.setConsent(consent);
        }
    }

    /** Effective RUM Heatmap setting. Older Agent implementations default to disabled. */
    default boolean isHeatMapEnabled() {
        return false;
    }

    /** Existing Heatmap Agents implement this signature even when built against older Replay. */
    @androidx.annotation.RestrictTo(androidx.annotation.RestrictTo.Scope.LIBRARY_GROUP)
    default String resolvePermanentId(View view) {
        return null;
    }

    /** The caller owns the identity map for the duration of a single UI traversal. */
    @androidx.annotation.RestrictTo(androidx.annotation.RestrictTo.Scope.LIBRARY_GROUP)
    default String resolvePermanentId(View view, Map<View, Integer> siblingIndices) {
        return resolvePermanentId(view);
    }

    /**
     * Logger for the internal SDK purposes.
     */
    InternalLogger getInternalLogger();

    /**
     * Registers a feature to this instance of the Datadog SDK.
     *
     * @param feature the feature to be registered.
     */
    void registerFeature(Feature feature);

    /**
     * Retrieves a registered feature.
     *
     * @param featureName the name of the feature to retrieve
     * @return the registered feature with the given name, or null
     */
    FeatureScope getFeature(String featureName);

    /**
     * Updates the context if exists with the new entries. If there is no context yet for the
     * provided [featureName], a new one will be created.
     *
     * @param featureName    Feature name.
     * @param updateCallback Provides current feature context for the update. If there is no feature
     *                       with the given name registered, callback won't be called.
     */
    void updateFeatureContext(String featureName, SessionReplayRecordCallback.UpdateCallBack updateCallback);

    /**
     * Retrieves the context for the particular feature.
     *
     * @param featureName Feature name.
     * @return Context for the given feature or empty map if feature is not registered.
     */
    Map<String, Object> getFeatureContext(String featureName);

    /**
     * Sets event receiver for the given feature.
     *
     * @param featureName Feature name.
     * @param receiver    Event receiver.
     */
    void setEventReceiver(String featureName, FeatureEventReceiver receiver);

    /**
     * Sets context update receiver for the given feature.
     *
     * @param featureName Feature name.
     * @param listener    Listener to remove.
     */
    void setContextUpdateReceiver(String featureName, FeatureContextUpdateReceiver listener);

    /**
     * Removes context update listener for the given feature.
     *
     * @param featureName Feature name.
     * @param listener    Listener to remove.
     */
    void removeContextUpdateReceiver(String featureName, FeatureContextUpdateReceiver listener);

    /**
     * Removes events receive for the given feature.
     *
     * @param featureName Feature name.
     */
    void removeEventReceiver(String featureName);

    /**
     * Returns a new single thread [ExecutorService], set up with backpressure and internal monitoring.
     *
     * @param executorContext Context to be used for logging and naming threads running on this executor.
     */
    ExecutorService createSingleThreadExecutorService(String executorContext);

    /**
     * Returns a new [ScheduledExecutorService], set up with internal monitoring.
     * It will use a default of one thread and can spawn at most as many thread as there are CPU cores.
     *
     * @param executorContext Context to be used for logging and naming threads running on this executor.
     */
    ScheduledExecutorService createScheduledExecutorService(String executorContext);

    Activity curentActivity();

    void setConsentProvider(TrackingConsent consentProvider);

    TrackingConsent getConsentProvider();

    long getErrorTimeLine();
}
