package com.ft.sdk.sessionreplay;


import android.app.Application;
import android.content.Context;

import com.ft.sdk.api.ConsentProvider;
import com.ft.sdk.feature.FeatureEventReceiver;
import com.ft.sdk.feature.FeatureSdkCore;
import com.ft.sdk.feature.FeatureStorageConfiguration;
import com.ft.sdk.sessionreplay.internal.DefaultRecorderProvider;
import com.ft.sdk.sessionreplay.internal.RecorderProvider;
import com.ft.sdk.sessionreplay.internal.ResourcesFeature;
import com.ft.sdk.sessionreplay.internal.SessionReplayRecordCallback;
import com.ft.sdk.sessionreplay.internal.StorageBackedFeature;
import com.ft.sdk.sessionreplay.internal.TouchPrivacyManager;
import com.ft.sdk.sessionreplay.internal.persistence.TrackingConsent;
import com.ft.sdk.sessionreplay.internal.recorder.NoOpRecorder;
import com.ft.sdk.sessionreplay.internal.recorder.Recorder;
import com.ft.sdk.sessionreplay.internal.recorder.SessionReplayRecorder;
import com.ft.sdk.sessionreplay.internal.resources.ResourceDataStoreManager;
import com.ft.sdk.sessionreplay.internal.resources.ResourceHashesEntryDeserializer;
import com.ft.sdk.sessionreplay.internal.resources.ResourceHashesEntrySerializer;
import com.ft.sdk.sessionreplay.internal.storage.ConsentAwareStorage;
import com.ft.sdk.sessionreplay.internal.storage.ConsentAwareStorage.Session;
import com.ft.sdk.sessionreplay.internal.storage.FilePersistenceConfig;
import com.ft.sdk.sessionreplay.internal.storage.MetricsDispatcher;
import com.ft.sdk.sessionreplay.internal.storage.NoOpRecordWriter;
import com.ft.sdk.sessionreplay.internal.storage.RecordWriter;
import com.ft.sdk.sessionreplay.internal.storage.SessionReplayRecordWriter;
import com.ft.sdk.sessionreplay.recorder.OptionSelectorDetector;
import com.ft.sdk.sessionreplay.utils.DrawableToColorMapper;
import com.ft.sdk.sessionreplay.utils.InternalLogger;

import java.io.File;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;

public class SessionReplayFeature implements StorageBackedFeature, FeatureEventReceiver {

    private static final String TAG = "SessionReplayFeature";
    public static final FeatureStorageConfiguration STORAGE_CONFIGURATION =
            FeatureStorageConfiguration.DEFAULT.copyWith(
                    10 * 1024 * 1024, -1,
                    10 * 1024 * 1024, -1
            );

    public static final String REQUIRES_APPLICATION_CONTEXT_WARN_MESSAGE =
            "Session Replay could not be initialized without the Application context.";

    public static final String SESSION_SAMPLED_OUT_MESSAGE =
            "This session was sampled out from recording. No replay will be provided for it.";

    public static final String UNSUPPORTED_EVENT_TYPE =
            "Session Replay feature receive an event of unsupported type=%s.";

    public static final String UNKNOWN_EVENT_TYPE_PROPERTY_VALUE =
            "Session Replay feature received an event with unknown value of \"type\" property=%s.";

    public static final String EVENT_MISSING_MANDATORY_FIELDS =
            "Session Replay feature received an event where one or more mandatory (collect_key) fields" +
                    " are either missing or have wrong type.";

    public static final String CANNOT_START_RECORDING_NOT_INITIALIZED =
            "Cannot start session recording, because Session Replay feature is not initialized.";


    public static final String SESSION_REPLAY_SAMPLE_RATE_KEY = "session_replay_sample_rate";
    public static final String SESSION_REPLAY_ON_ERROR_SAMPLE_RATE_KEY = "session_replay_on_error_sample_rate";
    //    public static final String SESSION_REPLAY_PRIVACY_KEY = "session_replay_privacy";
    public static final String SESSION_REPLAY_TEXT_AND_INPUT_PRIVACY_KEY = "session_replay_text_and_input_privacy";
    public static final String SESSION_REPLAY_IMAGE_PRIVACY_KEY = "session_replay_image_privacy";
    public static final String SESSION_REPLAY_TOUCH_PRIVACY_KEY = "session_replay_touch_privacy";
    public static final String SESSION_REPLAY_START_IMMEDIATE_RECORDING_KEY =
            "session_replay_start_immediate_recording";
    public static final String SESSION_REPLAY_ENABLED_KEY =
            "session_replay_is_enabled";
    public static final String SESSION_REPLAY_ENABLED_ON_ERROR_KEY =
            "session_replay_is_enabled_on_error";

    @androidx.annotation.RestrictTo(androidx.annotation.RestrictTo.Scope.LIBRARY_GROUP)
    public final Session session;
    private final FeatureSdkCore sdkCore;
    private final String customEndpointUrl;
    private final TouchPrivacy touchPrivacy;
    private final TextAndInputPrivacy textAndInputPrivacy;
    private final ImagePrivacy imagePrivacy;
    private volatile Sampler sessionRelaySampler;
    private volatile Sampler sessionRelayErrorSampler;
    private final RecorderProvider recorderProvider;
    private final String[] linkRumKeys;
    private final boolean enableNativeRecorder;
    private static final String DEFAULT_EXTERNAL_RECORDER_OWNER = "external";
    // Serialize manual commands, session decisions and framework ownership on the same monitor.
    private final Set<String> activeExternalRecorderOwners = new HashSet<>();
    private boolean userIntentToRecord = true;
    private final SessionReplayRecordCallback recordCallback;
    private String currentRumSessionId;
    private volatile boolean isSessionSampledIn;
    private volatile boolean nativeRecorderRunning;
    Recorder
            sessionReplayRecorder = new NoOpRecorder();
    RecordWriter
            dataWriter = new NoOpRecordWriter();
    SlotIdWebviewBinder slotIdWebviewBinder;
    final AtomicBoolean initialized = new AtomicBoolean(false);

    // region Constructor

    public SessionReplayFeature(FeatureSdkCore sdkCore, FTSessionReplayConfig config) {
        this(sdkCore,
                config.getCustomEndpointUrl(),
                config.getTextAndInputPrivacy(),
                config.getTouchPrivacy(),
                new TouchPrivacyManager(config.getTouchPrivacy()),
                config.getImagePrivacy(),
                config.getCustomMappers(),
                config.getCustomOptionSelectorDetectors(),
                config.getCustomDrawableMapper(),
                config.getSampleRate(),
                config.getSessionReplayOnErrorSampleRate(),
                config.isDelayInit(),
                config.useFixedDrawDeadline(),
                config.getInternalCallback(), config.getRumLinkKeys(),
                new SlotIdWebviewBinder(sdkCore.getInternalLogger()),
                !config.isExternalRecorderMode(), config.initialTrackingConsent());
        userIntentToRecord = config.isStartRecordingImmediately();
        if (!userIntentToRecord && !sdkCore.supportsReplaySessions()) {
            throw new IllegalStateException("Manual Replay recording requires Agent 1.7.8-alpha02 or later");
        }
    }

    public SessionReplayFeature(FeatureSdkCore sdkCore, String customEndpointUrl,
                                TextAndInputPrivacy textAndInputPrivacy,
                                TouchPrivacy touchPrivacy,
                                ImagePrivacy imagePrivacy,
                                Sampler sessionReplaySampler,
                                Sampler sessionReplayErrorSampler,
                                RecorderProvider recorderProvider, String[] linkRumKeys,
                                SlotIdWebviewBinder slotIdWebviewBinder) {
        this(sdkCore, customEndpointUrl, textAndInputPrivacy, touchPrivacy, imagePrivacy,
                sessionReplaySampler, sessionReplayErrorSampler, recorderProvider, linkRumKeys,
                slotIdWebviewBinder, true, SessionReplayTrackingConsent.GRANTED);
    }

    private SessionReplayFeature(FeatureSdkCore sdkCore, String customEndpointUrl,
                                 TextAndInputPrivacy textAndInputPrivacy,
                                 TouchPrivacy touchPrivacy,
                                 ImagePrivacy imagePrivacy,
                                 Sampler sessionReplaySampler,
                                 Sampler sessionReplayErrorSampler,
                                 RecorderProvider recorderProvider, String[] linkRumKeys,
                                 SlotIdWebviewBinder slotIdWebviewBinder,
                                 boolean enableNativeRecorder, SessionReplayTrackingConsent initialConsent) {
        this.sdkCore = sdkCore;
        // Reject before an old Agent registers either scope or starts its uploaders.
        if (initialConsent != SessionReplayTrackingConsent.GRANTED && !sdkCore.supportsReplaySessions()) {
            throw new IllegalStateException("Replay consent requires Agent 1.7.8-alpha02 or later");
        }
        session = new Session(initialConsent);
        recordCallback = new SessionReplayRecordCallback(sdkCore);
        this.customEndpointUrl = customEndpointUrl;
        this.textAndInputPrivacy = textAndInputPrivacy;
        this.touchPrivacy = touchPrivacy;
        this.imagePrivacy = imagePrivacy;
        this.sessionRelaySampler = sessionReplaySampler;
        this.sessionRelayErrorSampler = sessionReplayErrorSampler;
        this.recorderProvider = recorderProvider;
        this.linkRumKeys = linkRumKeys == null ? new String[]{} : linkRumKeys;
        this.slotIdWebviewBinder = slotIdWebviewBinder;
        this.enableNativeRecorder = enableNativeRecorder;
    }

    public SessionReplayFeature(FeatureSdkCore sdkCore, String customEndpointUrl,
                                TextAndInputPrivacy textAndInputPrivacy,
                                TouchPrivacy touchPrivacy,
                                TouchPrivacyManager touchPrivacyManager,
                                ImagePrivacy imagePrivacy,
                                List<MapperTypeWrapper<?>> customMappers,
                                List<OptionSelectorDetector> customOptionSelectorDetectors,
                                List<DrawableToColorMapper> customDrawableMappers,
                                float sampleRate,
                                float sessionReplayOnErrorSampleRate,
                                boolean isDelayInit,
                                boolean dynamicOptimizationEnabled,
                                SessionReplayInternalCallback internalCallback, String[] linkRumKeys, SlotIdWebviewBinder slotIdWebviewBinder) {
        this(sdkCore, customEndpointUrl, textAndInputPrivacy, touchPrivacy, touchPrivacyManager,
                imagePrivacy, customMappers, customOptionSelectorDetectors, customDrawableMappers,
                sampleRate, sessionReplayOnErrorSampleRate, isDelayInit, dynamicOptimizationEnabled,
                internalCallback, linkRumKeys, slotIdWebviewBinder, true, SessionReplayTrackingConsent.GRANTED);
    }

    private SessionReplayFeature(FeatureSdkCore sdkCore, String customEndpointUrl,
                                 TextAndInputPrivacy textAndInputPrivacy,
                                 TouchPrivacy touchPrivacy,
                                 TouchPrivacyManager touchPrivacyManager,
                                 ImagePrivacy imagePrivacy,
                                 List<MapperTypeWrapper<?>> customMappers,
                                 List<OptionSelectorDetector> customOptionSelectorDetectors,
                                 List<DrawableToColorMapper> customDrawableMappers,
                                 float sampleRate,
                                 float sessionReplayOnErrorSampleRate,
                                 boolean isDelayInit,
                                 boolean dynamicOptimizationEnabled,
                                 SessionReplayInternalCallback internalCallback, String[] linkRumKeys,
                                 SlotIdWebviewBinder slotIdWebviewBinder,
                                 boolean enableNativeRecorder, SessionReplayTrackingConsent initialConsent) {
        this(sdkCore, customEndpointUrl,
                textAndInputPrivacy,
                touchPrivacy,
                imagePrivacy,
                new RateBasedSampler(sampleRate),
                new RateBasedSampler(sessionReplayOnErrorSampleRate),
                new DefaultRecorderProvider(sdkCore,
                        textAndInputPrivacy,
                        imagePrivacy,
                        touchPrivacyManager, customMappers,
                        customOptionSelectorDetectors,
                        customDrawableMappers,
                        dynamicOptimizationEnabled,
                        internalCallback,
                        isDelayInit, linkRumKeys != null && linkRumKeys.length > 0,
                        slotIdWebviewBinder
                ), linkRumKeys, slotIdWebviewBinder, enableNativeRecorder, initialConsent);
    }

    public RecordWriter getDataWriter() {
        return dataWriter;
    }

    public SlotIdWebviewBinder getSlotIdWebviewBinder() {
        return slotIdWebviewBinder;
    }

    public String[] getLinkRumKeys() {
        return linkRumKeys;
    }

    public String getPrivacyLevel() {
        if (this.touchPrivacy == TouchPrivacy.SHOW) {
            if (this.textAndInputPrivacy == TextAndInputPrivacy.MASK_SENSITIVE_INPUTS) {
                return "allow";
            } else if (this.textAndInputPrivacy == TextAndInputPrivacy.MASK_ALL_INPUTS) {
                return "mask-user-input";
            }
        }
        return "mask";
    }

    @Override
    public String getName() {
        return SESSION_REPLAY_FEATURE_NAME;
    }

    ConsentAwareStorage createStorage(File root, boolean resources, ConsentProvider sampling,
                                        FilePersistenceConfig config, InternalLogger logger,
                                        MetricsDispatcher dispatcher) {
        session.start(root, sdkCore.getLastReplayClearNs());
        return new ConsentAwareStorage(session, resources, sampling, config, logger, dispatcher);
    }

    @androidx.annotation.RestrictTo(androidx.annotation.RestrictTo.Scope.LIBRARY_GROUP)
    public void onResourceDeletion(Runnable reset) {
        session.onResourceDeletion(reset);
    }

    @androidx.annotation.RestrictTo(androidx.annotation.RestrictTo.Scope.LIBRARY_GROUP)
    public static void clearReplayData(SessionReplayFeature feature, File root, Runnable success, Runnable failure) {
        Session.ClearResult result = cleared -> (cleared ? success : failure).run();
        if (feature == null) Session.clearAfterShutdown(root, result);
        else feature.session.clear(feature.sdkCore.getLastReplayClearNs(), result);
    }

    @Override
    public void onInitialize(Context appContext) {
        if (!(appContext instanceof Application)) {
            sdkCore.getInternalLogger().w(TAG, REQUIRES_APPLICATION_CONTEXT_WARN_MESSAGE);
            return;
        }

        sdkCore.setEventReceiver(getName(), this);

        ResourcesFeature resourcesFeature = registerResourceFeature(sdkCore);

        ResourceDataStoreManager resourceDataStoreManager = new ResourceDataStoreManager(
                sdkCore, new ResourceHashesEntrySerializer(), new ResourceHashesEntryDeserializer(sdkCore.getInternalLogger())
        );

        if (!userIntentToRecord) recordCallback.setNativeRecording(false);
        dataWriter = new SessionReplayRecordWriter(sdkCore, recordCallback);
        if (enableNativeRecorder) {
            sessionReplayRecorder = recorderProvider.provideSessionReplayRecorder(
                    resourceDataStoreManager, resourcesFeature.getDataWriter(), dataWriter, (Application) appContext
            );
            sessionReplayRecorder.registerCallbacks();
        } else {
            sessionReplayRecorder = new NoOpRecorder();
        }
        final boolean startRecordingImmediately;
        synchronized (activeExternalRecorderOwners) {
            startRecordingImmediately = userIntentToRecord;
            initialized.set(true);
        }
        sdkCore.updateFeatureContext(getName(), new SessionReplayRecordCallback.UpdateCallBack() {
            @Override
            public void onUpdate(Map<String, Object> context) {
                Float sampleRate = sessionRelaySampler.getSampleRate();
                Float onErrorSampleRate = sessionRelayErrorSampler.getSampleRate();
                context.put(SESSION_REPLAY_SAMPLE_RATE_KEY, sampleRate != null ? sampleRate * 100f : null);
                context.put(SESSION_REPLAY_ON_ERROR_SAMPLE_RATE_KEY,
                        onErrorSampleRate != null ? onErrorSampleRate * 100f : null);
                context.put(SESSION_REPLAY_IMAGE_PRIVACY_KEY, imagePrivacy.toString().toLowerCase(Locale.US));
                context.put(SESSION_REPLAY_TOUCH_PRIVACY_KEY, touchPrivacy.toString().toLowerCase(Locale.US));
                context.put(SESSION_REPLAY_TEXT_AND_INPUT_PRIVACY_KEY, textAndInputPrivacy.toString().toLowerCase(Locale.US));
                context.put(SESSION_REPLAY_START_IMMEDIATE_RECORDING_KEY, startRecordingImmediately);
            }
        });
    }


    @Override
    public FeatureStorageConfiguration getStorageConfiguration() {
        return STORAGE_CONFIGURATION;
    }


    /** Updates regular Replay sampling using a finite percentage in [0,100]. */
    public void updateSessionReplaySamplingRate(float percentage) {
        validateSamplingPercentage(percentage);
        updateSampleRate(percentage / 100f);
    }

    /** Updates error-Replay sampling using a finite percentage in [0,100]. */
    public void updateSessionReplayOnErrorSamplingRate(float percentage) {
        validateSamplingPercentage(percentage);
        updateSessionReplayOnErrorSampleRate(percentage / 100f);
    }

    public float getSessionReplaySamplingRate() { return getSampleRate() * 100f; }
    public float getSessionReplayOnErrorSamplingRate() { return getSessionReplayOnErrorSampleRate() * 100f; }

    private static void validateSamplingPercentage(float percentage) {
        if (Float.isNaN(percentage) || Float.isInfinite(percentage) || percentage < 0f || percentage > 100f) {
            throw new IllegalArgumentException("Sampling percentage must be finite and within [0,100]");
        }
    }

    /** @deprecated Use updateSessionReplaySamplingRate, in percent. */
    @Deprecated
    public void updateSampleRate(float sampleRate) {
        sessionRelaySampler = new RateBasedSampler(sampleRate);
    }

    /** @deprecated Use updateSessionReplayOnErrorSamplingRate, in percent. */
    @Deprecated
    public void updateSessionReplayOnErrorSampleRate(float sessionReplayOnErrorSampleRate) {
        sessionRelayErrorSampler = new RateBasedSampler(sessionReplayOnErrorSampleRate);
    }

    /** @deprecated Use getSessionReplaySamplingRate, in percent. */
    @Deprecated
    public float getSampleRate() {
        return sessionRelaySampler.getSampleRate();
    }

    /** @deprecated Use getSessionReplayOnErrorSamplingRate, in percent. */
    @Deprecated
    public float getSessionReplayOnErrorSampleRate() {
        return sessionRelayErrorSampler.getSampleRate();
    }

    private void publishSessionEligibility() {
        boolean sampled = isRecording();
        boolean errorSampled = sampled && sdkCore.getConsentProvider() == TrackingConsent.SAMPLED_ON_ERROR_SESSION;
        sdkCore.updateFeatureContext(getName(), context -> {
            context.put(SESSION_REPLAY_ENABLED_KEY, sampled);
            context.put(SESSION_REPLAY_ENABLED_ON_ERROR_KEY, errorSampled);
        });
    }

    @Override
    public void onStop() {
        boolean wasSampled;
        synchronized (activeExternalRecorderOwners) {
            initialized.set(false);
            recordCallback.setNativeRecording(false);
            wasSampled = isSessionSampledIn;
            isSessionSampledIn = false;
            currentRumSessionId = null;
            handleRecording();
        }
        session.close();
        if (wasSampled) publishSessionEligibility();
        sessionReplayRecorder.unregisterCallbacks();
        sessionReplayRecorder.stopProcessingRecords();
        slotIdWebviewBinder.clear();
        dataWriter = new NoOpRecordWriter();
        sessionReplayRecorder = new NoOpRecorder();
        synchronized (activeExternalRecorderOwners) {
            activeExternalRecorderOwners.clear();
        }
    }

    public void forceFullSnapShotForLinkView() {
        if (sessionReplayRecorder instanceof SessionReplayRecorder) {
            ((SessionReplayRecorder) sessionReplayRecorder).forceFullSnapshotForLinkView();
        }
    }

    @Override
    public void onReceive(Object event) {
        if (!(event instanceof Map)) {
            sdkCore.getInternalLogger().w(TAG, String.format(Locale.US, UNSUPPORTED_EVENT_TYPE, event.getClass().getCanonicalName()));
            return;
        }

        Map<?, ?> message = (Map<?, ?>) event;
        handleRumSession(message);
    }

    public void handleRumSession(Map<?, ?> sessionMetadata) {
        Object type = sessionMetadata.get(SessionReplayConstants.SESSION_REPLAY_BUS_MESSAGE_TYPE_KEY);
        if (SessionReplayConstants.RUM_SESSION_RENEWED_BUS_MESSAGE.equals(type)) {
            checkStatusAndApplySample(sessionMetadata);
        } else {
            sdkCore.getInternalLogger().w(TAG, String.format(Locale.US, UNKNOWN_EVENT_TYPE_PROPERTY_VALUE, sessionMetadata.get(SessionReplayConstants.SESSION_REPLAY_BUS_MESSAGE_TYPE_KEY)));
        }
    }

    private void checkStatusAndApplySample(Map<?, ?> sessionMetadata) {
        String collectType = (String) sessionMetadata.get(SessionReplayConstants.RUM_KEEP_SESSION_BUS_COLLECT_TYPE_KEY);
        String sessionId = (String) sessionMetadata.get(SessionReplayConstants.RUM_SESSION_ID_BUS_MESSAGE_KEY);
        Boolean forceFresh = (Boolean) sessionMetadata.get(SessionReplayConstants.RUM_FORCE_REFRESH);

        if (collectType == null || sessionId == null) {
            sdkCore.getInternalLogger().w(TAG, EVENT_MISSING_MANDATORY_FIELDS);
            return;
        }

        applySampling(sessionId, collectType, Boolean.TRUE.equals(forceFresh));
    }

    private TrackingConsent sampleSession(String collectType) {
        boolean sessionSampled = sessionRelaySampler.sample();
        boolean sampled = sessionSampled || sessionRelayErrorSampler.sample();
        TrackingConsent sampling = TrackingConsent.NOT_GRANTED;
        if (sampled && "collect_by_sample".equals(collectType)) {
            sampling = sessionSampled ? TrackingConsent.GRANTED : TrackingConsent.SAMPLED_ON_ERROR_SESSION;
        } else if (sampled && "collect_by_error_sample".equals(collectType)) {
            sampling = TrackingConsent.SAMPLED_ON_ERROR_SESSION;
        }
        return sampling;
    }

    void applySampling(String sessionId, String collectType, boolean forceRefresh) {
        synchronized (activeExternalRecorderOwners) {
            if (!initialized.get()) {
                sdkCore.getInternalLogger().w(TAG, CANNOT_START_RECORDING_NOT_INITIALIZED);
                return;
            }
            // Only an explicit sampling-rate refresh can resample an existing session.
            if (sessionId.equals(currentRumSessionId) && !forceRefresh) return;
            TrackingConsent sampling = sampleSession(collectType);
            currentRumSessionId = sessionId;
            sdkCore.setConsentProvider(sampling);
            isSessionSampledIn = sampling != TrackingConsent.NOT_GRANTED;
            handleRecording();
        }
        // Core and standalone framework recorders consume eligibility, not the manual pause.
        publishSessionEligibility();
    }

    @androidx.annotation.RestrictTo(androidx.annotation.RestrictTo.Scope.LIBRARY_GROUP)
    public void manuallyStopRecording() {
        setRecordingIntent(false);
    }

    @androidx.annotation.RestrictTo(androidx.annotation.RestrictTo.Scope.LIBRARY_GROUP)
    public void manuallyStartRecording() {
        setRecordingIntent(true);
    }

    private void setRecordingIntent(boolean enabled) {
        synchronized (activeExternalRecorderOwners) {
            if (!initialized.get() || userIntentToRecord == enabled) return;
            userIntentToRecord = enabled;
            recordCallback.setNativeRecording(enabled);
            handleRecording();
        }
    }

    private boolean shouldRecord() {
        return initialized.get() && enableNativeRecorder && userIntentToRecord
                && isRecording() && activeExternalRecorderOwners.isEmpty();
    }

    // Called under the ownership monitor. Window work is dispatched by the recorder.
    private void handleRecording() {
        boolean record = shouldRecord();
        if (record == nativeRecorderRunning) return;
        nativeRecorderRunning = record;
        if (record) {
            sessionReplayRecorder.forceFullSnapshot();
            sessionReplayRecorder.resumeRecorders();
        } else if (!activeExternalRecorderOwners.isEmpty()) {
            sessionReplayRecorder.stopRecordersAndCloseCurrentView();
        } else {
            sessionReplayRecorder.stopRecorders();
        }
    }

    /**
     * Pauses or resumes native view recording for the default external recorder owner.
     */
    public void setExternalRecorderActive(boolean active) {
        setExternalRecorderActive(DEFAULT_EXTERNAL_RECORDER_OWNER, active);
    }

    /**
     * Updates ownership of native view recording for a framework recorder.
     * Native recording resumes only after every active owner has released ownership.
     *
     * @param owner stable framework or engine instance identifier
     * @param active whether this owner currently records the visible surface
     */
    public void setExternalRecorderActive(String owner, boolean active) {
        String normalizedOwner = owner == null ? "" : owner.trim();
        if (normalizedOwner.isEmpty()) {
            throw new IllegalArgumentException("External recorder owner must not be empty.");
        }

        synchronized (activeExternalRecorderOwners) {
            boolean wasActive = !activeExternalRecorderOwners.isEmpty();
            if (active) {
                activeExternalRecorderOwners.add(normalizedOwner);
            } else {
                activeExternalRecorderOwners.remove(normalizedOwner);
            }
            boolean isActive = !activeExternalRecorderOwners.isEmpty();
            if (wasActive != isActive) {
                handleRecording();
            }
        }
    }

    /** External-only mode needs no explicit owner to keep recording during a native pause. */
    @androidx.annotation.RestrictTo(androidx.annotation.RestrictTo.Scope.LIBRARY_GROUP)
    public boolean isExternalRecorderActive() {
        synchronized (activeExternalRecorderOwners) {
            return !enableNativeRecorder || !activeExternalRecorderOwners.isEmpty();
        }
    }

    /** Session eligibility used by Core and external recorders, independent of Replay consent and native pause. */
    public boolean isRecording() {
        return isSessionSampledIn;
    }

    private ResourcesFeature registerResourceFeature(FeatureSdkCore sdkCore) {
        ResourcesFeature resourcesFeature = new ResourcesFeature(sdkCore, customEndpointUrl);
        sdkCore.registerFeature(resourcesFeature);
        return resourcesFeature;
    }


}
