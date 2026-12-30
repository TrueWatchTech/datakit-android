package com.ft.sdk.sessionreplay;

import android.app.Activity;
import android.app.Application;
import android.content.Context;

import com.ft.sdk.feature.Feature;
import com.ft.sdk.feature.FeatureContextUpdateReceiver;
import com.ft.sdk.feature.FeatureEventReceiver;
import com.ft.sdk.feature.FeatureScope;
import com.ft.sdk.feature.FeatureSdkCore;
import com.ft.sdk.sessionreplay.internal.RecorderProvider;
import com.ft.sdk.sessionreplay.internal.SessionReplayRecordCallback;
import com.ft.sdk.sessionreplay.internal.SessionReplayRumContextProvider;
import com.ft.sdk.sessionreplay.internal.persistence.TrackingConsent;
import com.ft.sdk.sessionreplay.internal.recorder.Recorder;
import com.ft.sdk.sessionreplay.internal.resources.ResourceDataStoreManager;
import com.ft.sdk.sessionreplay.internal.storage.RecordWriter;
import com.ft.sdk.sessionreplay.internal.storage.ResourcesWriter;
import com.ft.sdk.sessionreplay.utils.InternalLogger;
import com.ft.sdk.sessionreplay.utils.NoOpInternalLogger;

import org.junit.Test;

import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.ScheduledExecutorService;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class SessionReplayExternalRecorderTest {

    @Test
    public void consentDoesNotChangeSamplingManualPauseOrRecorderOwnership() {
        TestRecorder recorder = new TestRecorder();
        TestFeatureSdkCore core = new TestFeatureSdkCore();
        SessionReplayFeature feature = new SessionReplayFeature(core, new FTSessionReplayConfig()
                .setSessionReplaySamplingRate(100).setTrackingConsent(SessionReplayTrackingConsent.NOT_GRANTED));
        feature.sessionReplayRecorder = recorder;
        feature.initialized.set(true);
        try {
            feature.applySampling("session", "collect_by_sample", true);
            assertTrue(feature.isRecording());
            assertEquals(1, recorder.resumeCount);
            for (SessionReplayTrackingConsent consent : SessionReplayTrackingConsent.values()) {
                feature.session.setConsent(consent);
                assertTrue(feature.isRecording());
                assertEquals(1, core.contextUpdates);
                assertEquals(Boolean.TRUE, core.context.get("session_replay_is_enabled"));
                assertEquals(Boolean.FALSE, core.context.get("session_replay_is_enabled_on_error"));
                assertEquals(0, recorder.stopCount);
                assertEquals(1, recorder.resumeCount);
                assertEquals(1, recorder.forceFullSnapshotCount);
            }
            feature.manuallyStopRecording();
            feature.session.setConsent(SessionReplayTrackingConsent.GRANTED);
            assertEquals(1, recorder.resumeCount);
            feature.setExternalRecorderActive(true);
            feature.manuallyStartRecording();
            feature.session.setConsent(SessionReplayTrackingConsent.NOT_GRANTED);
            feature.session.setConsent(SessionReplayTrackingConsent.GRANTED);
            assertEquals(1, recorder.resumeCount);
            feature.updateSessionReplaySamplingRate(0);
            feature.applySampling("session", "collect_by_sample", true);
            feature.setExternalRecorderActive(false);
            feature.session.setConsent(SessionReplayTrackingConsent.PENDING);
            assertFalse(feature.isRecording());
            assertEquals(1, recorder.resumeCount);
        } finally {
            feature.onStop();
        }
        assertFalse(feature.isRecording());
    }

    @Test
    public void externalOwners_pauseUntilLastOwnerReleases_thenForceFullSnapshot() {
        TestRecorder recorder = new TestRecorder();
        SessionReplayFeature feature = newFeature(recorder);

        feature.applySampling("session", "collect_by_sample", true);
        assertEquals(1, recorder.resumeCount);

        feature.setExternalRecorderActive("flutter-engine", true);
        feature.setExternalRecorderActive("flutter-engine", true);
        assertEquals(1, recorder.closeCurrentViewCount);
        assertEquals(1, recorder.stopCount);

        feature.setExternalRecorderActive("unity-player", true);
        feature.setExternalRecorderActive("flutter-engine", false);
        assertEquals(1, recorder.closeCurrentViewCount);
        assertEquals(1, recorder.stopCount);
        assertEquals(1, recorder.resumeCount);

        feature.setExternalRecorderActive("unity-player", false);
        feature.setExternalRecorderActive("unity-player", false);
        assertEquals(2, recorder.forceFullSnapshotCount);
        assertEquals(2, recorder.resumeCount);
    }

    @Test
    public void externalOwnerActiveBeforeSampling_defersNativeRecorderStart() {
        TestRecorder recorder = new TestRecorder();
        SessionReplayFeature feature = newFeature(recorder);

        feature.setExternalRecorderActive(true);
        feature.applySampling("session", "collect_by_sample", true);
        assertEquals(0, recorder.resumeCount);

        feature.setExternalRecorderActive(false);
        assertEquals(1, recorder.forceFullSnapshotCount);
        assertEquals(1, recorder.resumeCount);
    }

    @Test
    public void delayedNativeRecordingStartsWithFullSnapshotAndRepeatedCallsAreIdempotent() {
        TestRecorder recorder = new TestRecorder();
        SessionReplayFeature feature = newFeature(
                recorder, new FTSessionReplayConfig().setStartRecordingImmediately(false));
        try {
            feature.applySampling("session", "collect_by_sample", true);
            assertTrue(feature.isRecording());
            assertEquals(0, recorder.resumeCount);

            feature.manuallyStartRecording();
            feature.manuallyStartRecording();
            assertEquals(1, recorder.resumeCount);
            assertEquals(1, recorder.forceFullSnapshotCount);

            feature.manuallyStopRecording();
            feature.manuallyStopRecording();
            assertTrue(feature.isRecording());
            assertEquals(1, recorder.stopCount);
            assertEquals(0, recorder.closeCurrentViewCount);

            feature.manuallyStartRecording();
            assertEquals(2, recorder.resumeCount);
            assertEquals(2, recorder.forceFullSnapshotCount);
        } finally {
            feature.onStop();
        }
        feature.manuallyStartRecording();
        assertEquals(2, recorder.resumeCount);
    }

    @Test
    public void pauseSurvivesSampledSessionRenewalAndResumeReusesItsDecision() {
        TestRecorder recorder = new TestRecorder();
        SessionReplayFeature feature = newFeature(recorder);
        try {
            renew(feature, "A", "collect_by_sample", false);
            assertEquals(1, recorder.resumeCount);
            feature.manuallyStopRecording();
            assertEquals(1, recorder.stopCount);

            renew(feature, "B", "collect_by_sample", false);
            assertTrue(feature.isRecording()); // Core still needs session eligibility.
            assertEquals(1, recorder.resumeCount);
            feature.updateSessionReplaySamplingRate(0f);
            feature.manuallyStartRecording();
            assertEquals(2, recorder.resumeCount);
            assertEquals(2, recorder.forceFullSnapshotCount);

            // A duplicate session notification must not resample. A forced rate refresh must.
            renew(feature, "B", "collect_by_sample", null);
            assertEquals(1, recorder.stopCount);
            renew(feature, "B", "collect_by_sample", true);
            assertFalse(feature.isRecording());
            assertEquals(2, recorder.stopCount);
            feature.manuallyStopRecording();
            feature.manuallyStartRecording();
            assertEquals(2, recorder.resumeCount);
        } finally {
            feature.onStop();
        }
    }

    @Test
    public void resumeWhileSampledOutWaitsForEligibleSessionWithoutAnotherStart() {
        TestRecorder recorder = new TestRecorder();
        SessionReplayFeature feature = newFeature(recorder);
        try {
            renew(feature, "A", "collect_by_sample", false);
            feature.manuallyStopRecording();
            renew(feature, "B", "collect_none", false);
            feature.manuallyStartRecording();
            assertFalse(feature.isRecording());
            assertEquals(1, recorder.resumeCount);
            renew(feature, "C", "collect_by_sample", false);
            assertEquals(2, recorder.resumeCount);
            assertEquals(2, recorder.forceFullSnapshotCount);
        } finally {
            feature.onStop();
        }
    }

    @Test
    public void delayedStartAndPauseSurviveErrorSampledSessions() {
        TestRecorder recorder = new TestRecorder();
        TestFeatureSdkCore core = new TestFeatureSdkCore();
        SessionReplayFeature feature = new SessionReplayFeature(core,
                new FTSessionReplayConfig().setStartRecordingImmediately(false));
        feature.updateSessionReplaySamplingRate(100f);
        feature.sessionReplayRecorder = recorder;
        feature.initialized.set(true);
        try {
            renew(feature, "A", "collect_by_error_sample", false);
            assertEquals(0, recorder.resumeCount);
            feature.manuallyStartRecording();
            feature.manuallyStopRecording();
            renew(feature, "B", "collect_by_error_sample", false);
            assertEquals(TrackingConsent.SAMPLED_ON_ERROR_SESSION, core.getConsentProvider());
            assertEquals(Boolean.TRUE, core.context.get(SessionReplayFeature.SESSION_REPLAY_ENABLED_ON_ERROR_KEY));
            assertEquals(1, recorder.resumeCount);
            assertEquals(1, recorder.stopCount);
            feature.manuallyStartRecording();
            assertEquals(2, recorder.resumeCount);
            assertEquals(2, recorder.forceFullSnapshotCount);
        } finally {
            feature.onStop();
        }
    }

    private static void renew(SessionReplayFeature feature, String id, String collectType, Boolean force) {
        Map<String, Object> event = new HashMap<>();
        event.put("type", "rum_session_renewed");
        event.put("sessionId", id);
        event.put("collect_key", collectType);
        if (force != null) event.put("force_refresh", force);
        feature.onReceive(event);
    }

    @Test
    public void manualPauseSurvivesSessionAndOwnershipTransitions() {
        TestRecorder recorder = new TestRecorder();
        SessionReplayFeature feature = newFeature(recorder);
        try {
            feature.applySampling("session", "collect_by_sample", true);
            feature.manuallyStopRecording();

            feature.setExternalRecorderActive("framework", true);
            feature.applySampling("session", "collect_none", true);
            feature.applySampling("session", "collect_by_error_sample", true);
            feature.setExternalRecorderActive("framework", false);
            assertTrue(feature.isRecording());
            assertEquals(1, recorder.stopCount);
            assertEquals(1, recorder.resumeCount);

            feature.applySampling("session", "collect_none", true);
            feature.manuallyStartRecording();
            assertEquals(1, recorder.resumeCount);
            feature.setExternalRecorderActive("framework", true);
            feature.applySampling("session", "collect_by_sample", true);
            assertEquals(1, recorder.resumeCount);
            feature.setExternalRecorderActive("framework", false);
            assertEquals(2, recorder.resumeCount);
            assertEquals(2, recorder.forceFullSnapshotCount);
        } finally {
            feature.onStop();
        }
    }

    @Test
    public void shutdownWithExternalOwnerNeverResumesNativeRecording() {
        for (boolean previouslyRunning : new boolean[]{false, true}) {
            TestRecorder recorder = new TestRecorder();
            SessionReplayFeature feature = newFeature(recorder);
            if (previouslyRunning) renew(feature, "A", "collect_by_sample", true);
            feature.setExternalRecorderActive("framework", true);
            renew(feature, "B", "collect_by_sample", true);
            assertTrue(feature.isRecording());
            int starts = previouslyRunning ? 1 : 0;
            assertEquals(starts, recorder.resumeCount);

            feature.onStop();
            feature.setExternalRecorderActive("framework", false);
            feature.manuallyStartRecording();
            assertFalse(feature.isRecording());
            assertEquals(starts, recorder.resumeCount);
            assertEquals(starts, recorder.forceFullSnapshotCount);
        }
    }

    @Test
    public void oldFeatureStopDoesNotDisableNewFeature() {
        TestRecorder oldRecorder = new TestRecorder();
        TestRecorder newRecorder = new TestRecorder();
        SessionReplayFeature oldFeature = newFeature(oldRecorder);
        SessionReplayFeature newFeature = newFeature(
                newRecorder, new FTSessionReplayConfig().setStartRecordingImmediately(false));
        try {
            newFeature.applySampling("session", "collect_by_sample", true);
            oldFeature.onStop();
            newFeature.manuallyStartRecording();
            assertEquals(0, oldRecorder.resumeCount);
            assertEquals(1, newRecorder.resumeCount);
        } finally {
            newFeature.onStop();
        }
    }

    @Test
    public void rumContextProvider_preservesClosedViewStateDuringRecorderHandoff() {
        TestFeatureSdkCore sdkCore = new TestFeatureSdkCore();
        sdkCore.context.put("application_id", "app-id");
        sdkCore.context.put("session_id", "session-id");
        sdkCore.context.put("view_id", "cocos-view-id");
        sdkCore.context.put("is_active", false);

        assertFalse(new SessionReplayRumContextProvider(sdkCore)
                .getRumContext()
                .isViewActive());

        sdkCore.context.remove("is_active");
        assertTrue(new SessionReplayRumContextProvider(sdkCore)
                .getRumContext()
                .isViewActive());
    }

    private SessionReplayFeature newFeature(TestRecorder recorder) {
        TestFeatureSdkCore sdkCore = new TestFeatureSdkCore();
        SessionReplayFeature feature = new SessionReplayFeature(
                sdkCore,
                null,
                TextAndInputPrivacy.MASK_ALL,
                TouchPrivacy.HIDE,
                ImagePrivacy.MASK_ALL,
                new RateBasedSampler(1f),
                new RateBasedSampler(0f),
                new TestRecorderProvider(recorder),
                new String[]{},
                new SlotIdWebviewBinder(sdkCore.getInternalLogger())
        );
        feature.sessionReplayRecorder = recorder;
        feature.initialized.set(true);
        return feature;
    }

    private SessionReplayFeature newFeature(TestRecorder recorder, FTSessionReplayConfig config) {
        SessionReplayFeature feature = new SessionReplayFeature(new TestFeatureSdkCore(), config);
        feature.sessionReplayRecorder = recorder;
        feature.initialized.set(true);
        return feature;
    }

    private static final class TestRecorderProvider implements RecorderProvider {
        private final Recorder recorder;

        private TestRecorderProvider(Recorder recorder) {
            this.recorder = recorder;
        }

        @Override
        public Recorder provideSessionReplayRecorder(
                ResourceDataStoreManager resourceDataStoreManager,
                ResourcesWriter resourceWriter,
                RecordWriter recordWriter,
                Application application
        ) {
            return recorder;
        }
    }

    private static final class TestRecorder implements Recorder {
        private int resumeCount;
        private int stopCount;
        private int forceFullSnapshotCount;
        private int closeCurrentViewCount;

        @Override
        public void registerCallbacks() {
        }

        @Override
        public void unregisterCallbacks() {
        }

        @Override
        public void stopProcessingRecords() {
        }

        @Override
        public void resumeRecorders() {
            resumeCount += 1;
        }

        @Override
        public void stopRecorders() {
            stopCount += 1;
        }

        @Override
        public void stopRecordersAndCloseCurrentView() {
            closeCurrentViewCount += 1;
            stopCount += 1;
        }

        @Override
        public void forceFullSnapshot() {
            forceFullSnapshotCount += 1;
        }
    }

    private static final class TestFeatureSdkCore implements FeatureSdkCore {
        @Override public boolean supportsReplaySessions() { return true; }
        private final InternalLogger logger = new NoOpInternalLogger();
        private final Map<String, Object> context = new HashMap<>();
        private TrackingConsent trackingConsent = TrackingConsent.GRANTED;
        private int contextUpdates;

        @Override
        public void init(Context context) {
        }

        @Override
        public String getName() {
            return "test";
        }

        @Override
        public String getService() {
            return "test";
        }

        @Override
        public InternalLogger getInternalLogger() {
            return logger;
        }

        @Override
        public void registerFeature(Feature feature) {
        }

        @Override
        public FeatureScope getFeature(String featureName) {
            return null;
        }

        @Override
        public void updateFeatureContext(String featureName, SessionReplayRecordCallback.UpdateCallBack updateCallback) {
            contextUpdates++;
            updateCallback.onUpdate(context);
        }

        @Override
        public Map<String, Object> getFeatureContext(String featureName) {
            return context;
        }

        @Override
        public void setEventReceiver(String featureName, FeatureEventReceiver receiver) {
        }

        @Override
        public void setContextUpdateReceiver(String featureName, FeatureContextUpdateReceiver listener) {
        }

        @Override
        public void removeContextUpdateReceiver(String featureName, FeatureContextUpdateReceiver listener) {
        }

        @Override
        public void removeEventReceiver(String featureName) {
        }

        @Override
        public ExecutorService createSingleThreadExecutorService(String executorContext) {
            return null;
        }

        @Override
        public ScheduledExecutorService createScheduledExecutorService(String executorContext) {
            return null;
        }

        @Override
        public Activity curentActivity() {
            return null;
        }

        @Override
        public void setConsentProvider(TrackingConsent consentProvider) {
            trackingConsent = consentProvider;
        }

        @Override
        public TrackingConsent getConsentProvider() {
            return trackingConsent;
        }

        @Override
        public long getErrorTimeLine() {
            return 0;
        }
    }
}
