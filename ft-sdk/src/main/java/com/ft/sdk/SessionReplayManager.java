package com.ft.sdk;

import static com.ft.sdk.feature.Feature.SESSION_REPLAY_FEATURE_NAME;
import static com.ft.sdk.feature.Feature.SESSION_REPLAY_RESOURCES_FEATURE_NAME;

import android.app.Activity;
import android.content.Context;
import android.graphics.Bitmap;
import android.os.Handler;
import android.os.Looper;
import android.view.View;

import androidx.annotation.Nullable;

import com.ft.sdk.api.TrackingConsentProvider;
import com.ft.sdk.feature.DataConsumerCallback;
import com.ft.sdk.feature.Feature;
import com.ft.sdk.feature.FeatureContextUpdateReceiver;
import com.ft.sdk.feature.FeatureEventReceiver;
import com.ft.sdk.feature.FeatureScope;
import com.ft.sdk.feature.FeatureSdkCore;
import com.ft.sdk.garble.threadpool.ThreadPoolFactory;
import com.ft.sdk.garble.utils.Constants;
import com.ft.sdk.garble.utils.Utils;
import com.ft.sdk.sessionreplay.SDKFeature;
import com.ft.sdk.sessionreplay.SessionInnerLogger;
import com.ft.sdk.sessionreplay.SessionReplayFeature;
import com.ft.sdk.sessionreplay.internal.SessionReplayRecordCallback;
import com.ft.sdk.sessionreplay.internal.persistence.TrackingConsent;
import com.ft.sdk.sessionreplay.internal.processor.EnrichedResource;
import com.ft.sdk.sessionreplay.internal.recorder.resources.MD5HashGenerator;
import com.ft.sdk.sessionreplay.internal.recorder.resources.WebPImageCompression;
import com.ft.sdk.sessionreplay.internal.storage.EventType;
import com.ft.sdk.sessionreplay.internal.storage.NoOpRecordWriter;
import com.ft.sdk.sessionreplay.internal.storage.RawBatchEvent;
import com.ft.sdk.sessionreplay.internal.storage.RecordWriter;
import com.ft.sdk.sessionreplay.utils.InternalLogger;

import java.io.File;
import java.nio.ByteBuffer;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashMap;
import java.util.Map;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.ThreadFactory;


/**
 * Controls Session Replay recording and manages local Replay data for this process.
 * Initialize Replay with {@link FTSdk#initSessionReplayConfig(Object)} before starting recording.
 */
public class SessionReplayManager implements FeatureSdkCore {

    private static final String TAG = "SessionReplayManager";

    private static final String MISSING_FEATURE_FOR_EVENT_RECEIVER =
            "Cannot add event receiver for feature \"%s\", it is not registered.";
    private static final String EVENT_RECEIVER_ALREADY_EXISTS =
            "Feature \"%s\" already has event receiver registered, overwriting it.";

    private static final boolean HAS_EXTERNAL_RECORDER_SWITCH = hasExternalRecorderSwitch();

    private static boolean hasExternalRecorderSwitch() {
        try {
            SessionReplayFeature.class.getMethod("setExternalRecorderActive", boolean.class);
            SessionReplayFeature.class.getMethod("setExternalRecorderActive", String.class, boolean.class);
            return true;
        } catch (NoSuchMethodException legacy) {
            return false;
        }
    }

    private static class SingletonHolder {
        private static final SessionReplayManager INSTANCE = new SessionReplayManager();
    }

    /** Returns the shared Session Replay manager without starting recording. */
    public static SessionReplayManager get() {
        return SessionReplayManager.SingletonHolder.INSTANCE;
    }

    private final Map<String, SDKFeature> features = new ConcurrentHashMap<>();
    // Legacy Replay removes the original runnable, leaving wrapped retries on the executor.
    private final Deque<ScheduledThreadPoolExecutor> legacyUploaders = new ArrayDeque<>();

    private final TrackingConsentProvider trackingConsentProvider = new TrackingConsentProvider(TrackingConsent.NOT_GRANTED);

    private Context context;

//    private RecordWriter currentSessionWriter = new NoOpRecordWriter();

    // Remember the cache location after shutdown without retaining the recorder.
    private volatile File replayCacheRoot;
    // WebView retries can outlive the Replay instance that received the original capture.
    private volatile long lastReplayClearNs = Long.MIN_VALUE;
    private volatile SessionReplayFeature sessionReplayFeature;
    private String privacyLevel = "mask";
    private String[] rumLinkKeys = new String[]{};
    private String externalViewId = "";
    // Standalone recordings can outlive a native pause. Access under the Replay scope lock.
    private String externalReplayViewId;
    private long externalMetadataGeneration;
    private volatile ConcurrentHashMap<String, Object> externalResourceIds = new ConcurrentHashMap<>();

    public void init(Context context) {
        this.context = context;
    }

    public void setConsentProvider(TrackingConsent consentProvider) {
        this.trackingConsentProvider.setConsent(consentProvider);
    }

    public TrackingConsent getConsentProvider() {
        return this.trackingConsentProvider.getConsent();
    }

    /**
     *
     * @param sessionReplaySampleRate
     * @param sessionReplayOnErrorSampleRate
     * @deprecated Use hotUpdateSamplingRates with percentage values.
     */
    @Deprecated
    public void hotUpdate(Float sessionReplaySampleRate, Float sessionReplayOnErrorSampleRate) {
        if (sessionReplayFeature != null) {
            if (sessionReplayFeature.isRecording()) {
                if (sessionReplaySampleRate != null && sessionReplaySampleRate == 0) {
                    FTRUMInnerManager.get().forceRefreshSessionReplay();
                }
            } else {
                if ((sessionReplaySampleRate != null && sessionReplaySampleRate == 1)
                        || (sessionReplayOnErrorSampleRate != null && sessionReplayOnErrorSampleRate == 1)) {
                    FTRUMInnerManager.get().forceRefreshSessionReplay();
                }
            }
        }
    }

    /**
     * Applies the existing session-refresh decision using percentages in [0,100].
     * Null means no update for that field. This lifecycle notification does not
     * assign sampler values; set them through the corresponding setters first.
     */
    public void hotUpdateSamplingRates(Float sessionReplaySamplingRate, Float sessionReplayOnErrorSamplingRate) {
        if (sessionReplaySamplingRate != null) validateSamplingPercentage(sessionReplaySamplingRate);
        if (sessionReplayOnErrorSamplingRate != null) validateSamplingPercentage(sessionReplayOnErrorSamplingRate);
        hotUpdate(sessionReplaySamplingRate == null ? null : sessionReplaySamplingRate / 100f,
                sessionReplayOnErrorSamplingRate == null ? null : sessionReplayOnErrorSamplingRate / 100f);
    }

    private final Map<String, Map<String, Object>> fieldLinkMap = new ConcurrentHashMap<>();
    private final Map<String, Object> tagLinkMap = new ConcurrentHashMap<>();
    private static final int FIELD_LINK_MAP_CAPACITY = 5;
    private final Deque<String> fieldLinkOrder = new ArrayDeque<>();

    @Override
    public long getErrorTimeLine() {
        return SyncTaskManager.get().getErrorTimeLine();
    }

    @Override
    public InternalLogger getInternalLogger() {
        return new SessionInnerLogger();
    }

    @Override
    public synchronized void registerFeature(Feature feature) {
        String name = feature.getName();
        if (features.containsKey(name)) {
            getInternalLogger().w(TAG, "Ignoring duplicate feature registration: " + name);
            return;
        }
        SDKFeature scope = new SDKFeature(this, feature, getInternalLogger(), trackingConsentProvider);
        // Initialization looks up its own scope and registers the resource feature reentrantly.
        features.put(name, scope);
        try {
            initializeFeature(scope, feature);
        } catch (RuntimeException | Error failure) {
            if (features.get(name) != scope) throw failure;
            if (feature instanceof SessionReplayFeature) {
                // The resource uploader may already be running.
                shutDown();
            } else {
                features.remove(name);
                scope.stop();
            }
            throw failure;
        }
    }

    @Override
    @androidx.annotation.RestrictTo(androidx.annotation.RestrictTo.Scope.LIBRARY_GROUP)
    public boolean supportsReplaySessions() {
        return SDKFeature.SUPPORTS_REPLAY_SESSIONS;
    }

    private void initializeFeature(SDKFeature scope, Feature feature) {
        scope.init(context, null);
        // A callback may have closed or replaced this registration during onInitialize.
        if (features.get(feature.getName()) != scope) return;
        if (feature instanceof SessionReplayFeature) {
            if (supportsReplaySessions()) {
                ((SessionReplayFeature) feature).onResourceDeletion(() -> {
                    if (sessionReplayFeature == feature) externalResourceIds.clear();
                });
            }
            sessionReplayFeature = (SessionReplayFeature) feature;
            replayCacheRoot = FTApplication.getApplication().getCacheDir();
            privacyLevel = sessionReplayFeature.getPrivacyLevel();
            rumLinkKeys = sessionReplayFeature.getLinkRumKeys();
            if (rumLinkKeys.length > 0) {
                appendSessionReplayRUMLinkKeys(FTTrackInner.getInstance().getSessionReplayRUMLinksKeys(rumLinkKeys));
            }
        }
    }

    /** @deprecated Use setSessionReplaySamplingRate, in percent. */
    @Deprecated
    public void setSampleRate(float sampleRate) {
        if (sessionReplayFeature != null) {
            sessionReplayFeature.updateSampleRate(sampleRate);
        }
    }

    /** @deprecated Use setSessionReplayOnErrorSamplingRate, in percent. */
    @Deprecated
    public void setSessionReplayOnErrorSampleRate(float sessionReplayOnErrorSampleRate) {
        if (sessionReplayFeature != null) {
            sessionReplayFeature.updateSessionReplayOnErrorSampleRate(sessionReplayOnErrorSampleRate);
        }
    }

    /** @deprecated Use getSessionReplaySamplingRate, in percent. */
    @Deprecated
    public Float sampleRate() {
        if (sessionReplayFeature != null) {
            return sessionReplayFeature.getSampleRate();
        }
        return null;
    }

    /** @deprecated Use getSessionReplayOnErrorSamplingRate, in percent. */
    @Deprecated
    public Float sessionReplayOnErrorSampleRate() {
        if (sessionReplayFeature != null) {
            return sessionReplayFeature.getSessionReplayOnErrorSampleRate();
        }
        return null;
    }

    /** Sets the active Replay sampling percentage in [0,100]. */
    public void setSessionReplaySamplingRate(float percentage) {
        validateSamplingPercentage(percentage);
        setSampleRate(percentage / 100f);
    }

    /** Sets the active error-Replay sampling percentage in [0,100]. */
    public void setSessionReplayOnErrorSamplingRate(float percentage) {
        validateSamplingPercentage(percentage);
        setSessionReplayOnErrorSampleRate(percentage / 100f);
    }

    /** Returns the active Replay percentage, or null when Replay is unavailable. */
    public Float getSessionReplaySamplingRate() {
        Float probability = sampleRate();
        return probability == null ? null : probability * 100f;
    }

    /** Returns the active error-Replay percentage, or null when Replay is unavailable. */
    public Float getSessionReplayOnErrorSamplingRate() {
        Float probability = sessionReplayOnErrorSampleRate();
        return probability == null ? null : probability * 100f;
    }

    private static void validateSamplingPercentage(float percentage) {
        if (Float.isNaN(percentage) || Float.isInfinite(percentage) || percentage < 0f || percentage > 100f) {
            throw new IllegalArgumentException("Sampling percentage must be finite and within [0,100]");
        }
    }

    /**
     * Enables native capture for the initialized Replay instance and evaluates sampling for an
     * already active RUM View if its session has not been evaluated. Capture remains subject to
     * recorder ownership. The next eligible frame is a full snapshot.
     */
    public synchronized void startRecording() {
        SessionReplayFeature feature = sessionReplayFeature;
        if (feature != null && supportsReplaySessions()) {
            feature.manuallyStartRecording();
            Map<String, Object> page = getCurrentExternalRumContext();
            if (!page.isEmpty()) {
                String sessionId = (String) page.get(Constants.KEY_RUM_SESSION_ID);
                SessionReplayBridge.sendSessionRenewed(sessionId,
                        FTRUMInnerManager.get().checkSessionWillCollect(sessionId), false);
            }
        }
    }

    /**
     * Pauses native capture. Standalone recordings and uploads continue.
     */
    public synchronized void stopRecording() {
        SessionReplayFeature feature = sessionReplayFeature;
        if (feature != null && supportsReplaySessions()) {
            feature.manuallyStopRecording();
            boolean externalActive = isExternalRecorderActive(feature);
            if (!externalActive) externalMetadataGeneration++;
            SDKFeature scope = features.get(SESSION_REPLAY_FEATURE_NAME);
            if (scope != null) {
                synchronized (scope) {
                    FTRUMInnerManager.get().onReplayStopped(externalActive ? externalReplayViewId : null);
                }
            }
        }
    }

    private static boolean isExternalRecorderActive(SessionReplayFeature feature) {
        try {
            return feature.isExternalRecorderActive();
        } catch (NoSuchMethodError legacy) {
            // Older Replay versions only expose the View marker to Core.
            return true;
        }
    }

    /**
     * Reports the result of {@link SessionReplayManager#clearAllSessionReplayData(ClearDataCallback)}.
     * Success confirms local cleanup only. Requests already sent may still complete.
     */
    public interface ClearDataCallback {
        /** Called once on the main thread. An empty cache counts as success. */
        void onComplete(boolean success);
    }

    @Override
    @androidx.annotation.RestrictTo(androidx.annotation.RestrictTo.Scope.LIBRARY_GROUP)
    public long getLastReplayClearNs() {
        return lastReplayClearNs;
    }

    /**
     * Deletes local Replay records, images and error-sampled files asynchronously.
     * Also available before SDK installation and after shutdown, without starting Replay.
     * Discards pending local captures made before this call. Recording continues, and
     * requests already sent are not cancelled.
     *
     * @param callback optional completion, false if unavailable or deletion failed
     */
    public synchronized void clearAllSessionReplayData(@Nullable ClearDataCallback callback) {
        long requestedAtNs = System.nanoTime();
        File root = supportsReplaySessions() ? resolveReplayCacheRoot() : null;
        if (root == null) {
            notifyClearResult(callback, false);
            return;
        }
        lastReplayClearNs = requestedAtNs;
        // The reservation map also identifies images whose encoding began before this clear.
        externalResourceIds = new ConcurrentHashMap<>();
        SessionReplayFeature.clearReplayData(sessionReplayFeature, root,
                () -> notifyClearResult(callback, true), () -> notifyClearResult(callback, false));
    }

    @Nullable
    private File resolveReplayCacheRoot() {
        if (replayCacheRoot != null) return replayCacheRoot;
        // A previous process may have left files before this one installed the SDK.
        Context application = FTApplication.getApplication();
        if (application == null) return null;
        try {
            return application.getCacheDir();
        } catch (RuntimeException unavailable) {
            return null;
        }
    }

    private static void notifyClearResult(@Nullable ClearDataCallback callback, boolean success) {
        if (callback != null) {
            new Handler(Looper.getMainLooper()).post(() -> callback.onComplete(success));
        }
    }

    public RecordWriter getCurrentSessionWriter() {
        SessionReplayFeature feature = sessionReplayFeature;
        return feature != null && feature.isRecording() ? feature.getDataWriter()
                : new NoOpRecordWriter();
    }

    /**
     * Returns the current Session Replay and linked RUM context for a framework recorder.
     */
    public Map<String, Object> getCurrentExternalRumContext() {
        if (sessionReplayFeature == null) return java.util.Collections.emptyMap();
        Map<String, Object> page = getFeatureContext(SESSION_REPLAY_FEATURE_NAME);
        Object viewId = page.get(Constants.KEY_RUM_VIEW_ID);
        if (!Boolean.TRUE.equals(page.get(Constants.KEY_RUM_VIEW_IS_ACTIVE))
                || !(viewId instanceof String) || ((String) viewId).isEmpty()
                || SessionReplayBridge.NULL_UUID.equals(viewId)) {
            return java.util.Collections.emptyMap();
        }
        return page;
    }

    /**
     * Updates the replay availability metadata for an externally recorded RUM view.
     */
    public void setExternalHasReplay(String viewId, boolean hasReplay) {
        updateExternalViewMetadata(viewId, hasReplay, null);
    }

    /**
     * Updates the accumulated record count for an externally recorded RUM view.
     */
    public void setExternalRecordCount(String viewId, long recordsCount) {
        updateExternalViewMetadata(viewId, null, recordsCount);
    }

    /**
     * Writes a framework-generated Session Replay segment using the native storage pipeline.
     */
    public synchronized void writeExternalSegment(String segment, String viewId) {
        if (Utils.isNullOrEmpty(segment) || Utils.isNullOrEmpty(viewId)) {
            return;
        }
        FeatureScope scope = getFeature(SESSION_REPLAY_FEATURE_NAME);
        if (scope == null) {
            getInternalLogger().w(TAG, String.format(MISSING_FEATURE_FOR_EVENT_RECEIVER, SESSION_REPLAY_FEATURE_NAME));
            return;
        }

        boolean forceNew = !viewId.equals(externalViewId);
        if (forceNew) {
            externalViewId = viewId;
            getInternalLogger().i(TAG, "External SR forceNew:viewId:" + externalViewId);
        }

        long generation = externalMetadataGeneration;
        scope.withWriteContext(forceNew, new DataConsumerCallback(false) {
            @Override
            public void onConsume(com.ft.sdk.api.context.SessionReplayContext context,
                                  com.ft.sdk.storage.EventBatchWriter writer) {
                byte[] serializedRecord = segment.getBytes(StandardCharsets.UTF_8);
                RawBatchEvent rawBatchEvent = new RawBatchEvent(serializedRecord, null);
                if (scope == getFeature(SESSION_REPLAY_FEATURE_NAME)
                        && writer.write(rawBatchEvent, null, EventType.DEFAULT)) {
                    synchronized (SessionReplayManager.this) {
                        if (generation == externalMetadataGeneration
                                && scope == getFeature(SESSION_REPLAY_FEATURE_NAME)) {
                            updateExternalViewMetadata(viewId, true, null);
                        }
                    }
                }
            }
        });
    }

    /**
     * Stores an RGBA image supplied by a framework recorder and returns its content identifier.
     */
    public String saveExternalImageResource(byte[] rgbaBytes, int width, int height) {
        if (rgbaBytes == null || rgbaBytes.length == 0 || width <= 0 || height <= 0) {
            return null;
        }
        ConcurrentHashMap<String, Object> reservations = externalResourceIds;
        FeatureScope owner = getFeature(SESSION_REPLAY_RESOURCES_FEATURE_NAME);
        if (owner == null) {
            getInternalLogger().w(TAG, String.format(MISSING_FEATURE_FOR_EVENT_RECEIVER, SESSION_REPLAY_RESOURCES_FEATURE_NAME));
            return null;
        }

        Bitmap bitmap = null;
        try {
            bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
            bitmap.copyPixelsFromBuffer(ByteBuffer.wrap(rgbaBytes));
            byte[] compressedBytes = new WebPImageCompression(getInternalLogger()).compressBitmap(bitmap);
            if (compressedBytes == null || compressedBytes.length == 0) {
                return null;
            }

            String resourceId = new MD5HashGenerator(getInternalLogger()).generate(compressedBytes);
            if (Utils.isNullOrEmpty(resourceId)) {
                return null;
            }

            return saveExternalResource(compressedBytes, resourceId, owner, reservations) ? resourceId : null;
        } catch (Throwable e) {
            getInternalLogger().e(TAG, "Unable to save external Session Replay image resource.", e);
            return null;
        } finally {
            if (bitmap != null && !bitmap.isRecycled()) {
                bitmap.recycle();
            }
        }
    }

    /**
     * Stores a budgeted WebP image supplied by a framework recorder.
     *
     * <p>The existing three-argument API intentionally keeps its original fixed-quality behavior.
     * This V2 entry point reports the actual encoded size and rejects oversized images before
     * writing them to the resource store.</p>
     */
    public Map<String, Object> saveExternalImageResourceV2(
            byte[] rgbaBytes,
            int width,
            int height,
            float quality,
            int maxFrameBytes
    ) {
        Map<String, Object> rejected = new HashMap<>();
        rejected.put("accepted", false);
        ConcurrentHashMap<String, Object> reservations = externalResourceIds;
        FeatureScope owner = getFeature(SESSION_REPLAY_RESOURCES_FEATURE_NAME);
        if (rgbaBytes == null || rgbaBytes.length == 0 || width <= 0 || height <= 0
                || maxFrameBytes <= 0 || owner == null) {
            return rejected;
        }

        Bitmap source = null;
        try {
            source = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
            source.copyPixelsFromBuffer(ByteBuffer.wrap(rgbaBytes));
            WebPImageCompression compression = new WebPImageCompression(getInternalLogger());
            WebPImageCompression.BudgetedResult compressed =
                    compression.compressBitmapWithBudget(source, quality, maxFrameBytes);
            byte[] compressedBytes = compressed.getBytes();
            if (compressedBytes.length == 0) return rejected;
            width = compressed.getWidth();
            height = compressed.getHeight();

            String resourceId = new MD5HashGenerator(getInternalLogger()).generate(compressedBytes);
            if (Utils.isNullOrEmpty(resourceId)) return rejected;
            if (!saveExternalResource(compressedBytes, resourceId, owner, reservations)) return rejected;
            Map<String, Object> result = new HashMap<>();
            result.put("accepted", true);
            result.put("resourceId", resourceId);
            result.put("byteSize", compressedBytes.length);
            result.put("width", width);
            result.put("height", height);
            return result;
        } catch (Throwable error) {
            getInternalLogger().e(TAG, "Unable to save budgeted external Session Replay image resource.", error);
            return rejected;
        } finally {
            if (source != null && !source.isRecycled()) source.recycle();
        }
    }

    private synchronized boolean saveExternalResource(byte[] bytes, String resourceId, FeatureScope scope,
                                                      ConcurrentHashMap<String, Object> reservations) {
        // Encoding happens outside the lifecycle lock. Never reserve an ID across clear or restart.
        if (reservations != externalResourceIds || scope != getFeature(SESSION_REPLAY_RESOURCES_FEATURE_NAME)) {
            return false;
        }
        Object reservation = new Object();
        if (reservations.putIfAbsent(resourceId, reservation) != null) return true;
        try {
            scope.withWriteContext(false, new DataConsumerCallback(false) {
                @Override
                public void onConsume(com.ft.sdk.api.context.SessionReplayContext context,
                                      com.ft.sdk.storage.EventBatchWriter writer) {
                    boolean success = false;
                    try {
                        EnrichedResource resource = new EnrichedResource(bytes, resourceId);
                        RawBatchEvent event = new RawBatchEvent(bytes, resource.asBinaryMetadata(context.getAppId()));
                        success = scope == getFeature(SESSION_REPLAY_RESOURCES_FEATURE_NAME)
                                && writer.write(event, null, EventType.DEFAULT);
                    } finally {
                        if (!success) reservations.remove(resourceId, reservation);
                    }
                }
            });
            return scope == getFeature(SESSION_REPLAY_RESOURCES_FEATURE_NAME);
        } catch (RuntimeException | Error failure) {
            reservations.remove(resourceId, reservation);
            throw failure;
        }
    }

    private void updateExternalViewMetadata(String viewId, Boolean hasReplay, Long recordsCount) {
        if (Utils.isNullOrEmpty(viewId)) return;
        updateFeatureContext(SESSION_REPLAY_FEATURE_NAME, new SessionReplayRecordCallback.UpdateCallBack() {
            @Override
            public void onUpdate(Map<String, Object> context) {
                Object existing = context.get(viewId);
                Map<String, Object> viewMetadata = existing instanceof Map
                        ? new HashMap<>((Map<String, Object>) existing)
                        : new HashMap<>();
                if (hasReplay != null) {
                    if (viewId.equals(context.get(Constants.KEY_RUM_VIEW_ID))) {
                        externalReplayViewId = hasReplay ? viewId : null;
                    }
                    viewMetadata.put(SessionReplayRecordCallback.HAS_REPLAY_KEY, hasReplay);
                    viewMetadata.put(SessionReplayRecordCallback.SAMPLED_ON_ERROR,
                            trackingConsentProvider.getConsent() == TrackingConsent.SAMPLED_ON_ERROR_SESSION);
                }
                if (recordsCount != null) {
                    viewMetadata.put(SessionReplayRecordCallback.VIEW_RECORDS_COUNT_KEY, recordsCount);
                }
                context.put(viewId, viewMetadata);
            }
        });
    }

    /**
     * Pauses or resumes native view recording for the default external recorder owner.
     */
    public void setExternalRecorderActive(boolean active) {
        SessionReplayFeature feature = sessionReplayFeature;
        if (feature != null && HAS_EXTERNAL_RECORDER_SWITCH) {
            feature.setExternalRecorderActive(active);
        }
    }

    /**
     * Pauses or resumes native view recording for a framework or engine instance.
     * Native recording resumes only after every active owner has released ownership.
     */
    public void setExternalRecorderActive(String owner, boolean active) {
        SessionReplayFeature feature = sessionReplayFeature;
        if (feature != null && HAS_EXTERNAL_RECORDER_SWITCH) {
            feature.setExternalRecorderActive(owner, active);
        }
    }

    /** @deprecated Use {@link #getCurrentExternalRumContext()} instead. */
    @Deprecated
    public Map<String, Object> getCurrentFlutterRumContext() {
        return getCurrentExternalRumContext();
    }

    /** @deprecated Use {@link #setExternalHasReplay(String, boolean)} instead. */
    @Deprecated
    public void setFlutterHasReplay(String viewId, boolean hasReplay) {
        setExternalHasReplay(viewId, hasReplay);
    }

    /** @deprecated Use {@link #setExternalRecordCount(String, long)} instead. */
    @Deprecated
    public void setFlutterRecordCount(String viewId, long recordsCount) {
        setExternalRecordCount(viewId, recordsCount);
    }

    /** @deprecated Use {@link #writeExternalSegment(String, String)} instead. */
    @Deprecated
    public void writeFlutterSegment(String segment, String viewId) {
        writeExternalSegment(segment, viewId);
    }

    /** @deprecated Use {@link #saveExternalImageResource(byte[], int, int)} instead. */
    @Deprecated
    public String saveFlutterImageResource(byte[] rgbaBytes, int width, int height) {
        return saveExternalImageResource(rgbaBytes, width, height);
    }

    public com.ft.sdk.sessionreplay.SlotIdWebviewBinder getSlotIdWebviewBinder() {
        SessionReplayFeature feature = sessionReplayFeature;
        return feature != null ? feature.getSlotIdWebviewBinder() : null;
    }

    @Override
    public String resolvePermanentId(View view) {
        return resolvePermanentId(view, null);
    }

    @Override
    @androidx.annotation.RestrictTo(androidx.annotation.RestrictTo.Scope.LIBRARY_GROUP)
    public String resolvePermanentId(View view, Map<View, Integer> siblingIndices) {
        if (!isHeatMapEnabled()) {
            return null;
        }
        return FTViewPermanentIdResolver.resolve(view, siblingIndices);
    }

    @Override
    public boolean isHeatMapEnabled() {
        return FTRUMConfigManager.get().isHeatMapEnabled();
    }

    public void tryGetFullSnapshotForLinkView() {
        SessionReplayFeature feature = sessionReplayFeature;
        if (feature != null && feature.isRecording()) {
            feature.forceFullSnapShotForLinkView();
        }
    }

    public String getPrivacyLevel() {
        return privacyLevel;
    }

    public String[] getRumLinkKeys() {
        return rumLinkKeys;
    }

    public boolean hasRumLinkKeys() {
        return rumLinkKeys != null && rumLinkKeys.length > 0;
    }


    @Override
    public FeatureScope getFeature(String featureName) {
        return features.get(featureName);
    }


    public boolean isReplayEnable() {
        return features.containsKey(SESSION_REPLAY_FEATURE_NAME);
    }

    public boolean isReplayResourceEnable() {
        return features.containsKey(SESSION_REPLAY_RESOURCES_FEATURE_NAME);
    }

    void appendSessionReplayRUMLinkKeys(String key, Object value) {
        HashMap<String, Object> source = new HashMap<>();
        source.put(key, value);
        Map<String, Object> filteredMaps = filterRumLinkData(source);
        if (!filteredMaps.isEmpty()) {
            tagLinkMap.putAll(filteredMaps);
        }
    }

    void appendSessionReplayRUMLinkKeys(Map<String, Object> maps) {
        if (maps == null || maps.isEmpty()) {
            return;
        }
        Map<String, Object> filteredMaps = filterRumLinkData(maps);
        if (!filteredMaps.isEmpty()) {
            tagLinkMap.putAll(filteredMaps);
        }
    }

    void appendSessionReplayRUMLinkKeysWithView(String viewId, Map<String, Object> property) {
        if (Utils.isNullOrEmpty(viewId)) {
            return;
        }
        HashMap<String, Object> rumLinkData = new HashMap<>(filterRumLinkData(property));

        // Store matched data to global hashMap if any matches found (cap size to 10 by removing oldest)
        if (!rumLinkData.isEmpty()) {
            synchronized (fieldLinkMap) {
                boolean isNewKey = !fieldLinkMap.containsKey(viewId);
                fieldLinkMap.put(viewId, rumLinkData);
                if (isNewKey) {
                    fieldLinkOrder.addLast(viewId);
                    while (fieldLinkOrder.size() > FIELD_LINK_MAP_CAPACITY) {
                        String eldestKey = fieldLinkOrder.removeFirst();
                        fieldLinkMap.remove(eldestKey);
                    }
                }
            }
        }
    }

    /**
     * Keep only values whose keys match the configured link keys so all replay link paths
     * share the same filtering rule.
     */
    private Map<String, Object> filterRumLinkData(Map<String, Object> source) {
        HashMap<String, Object> rumLinkData = new HashMap<>();
        if (source == null || source.isEmpty() || rumLinkKeys == null || rumLinkKeys.length == 0) {
            return rumLinkData;
        }
        for (Map.Entry<String, Object> entry : source.entrySet()) {
            if (entry.getValue() != null && isRumLinkKeyMatched(entry.getKey())) {
                rumLinkData.put(entry.getKey(), entry.getValue());
            }
        }
        return rumLinkData;
    }

    /**
     * A source key is treated as linkable when it contains one of the configured link-key
     * fragments, matching the historical contains-based behavior used by replay view linking.
     */
    private boolean isRumLinkKeyMatched(String key) {
        if (Utils.isNullOrEmpty(key) || rumLinkKeys == null || rumLinkKeys.length == 0) {
            return false;
        }
        for (String rumKey : rumLinkKeys) {
            if (!Utils.isNullOrEmpty(rumKey) && key.contains(rumKey)) {
                return true;
            }
        }
        return false;
    }

    public boolean checkFieldContextChanged(String viewId, Map<String, Object> map) {
        return Utils.checkContextChanged(viewId, fieldLinkMap, map);
    }

    public Map<String, Map<String, Object>> getFieldLinkMap() {
        return fieldLinkMap;
    }

    public Map<String, Object> getTagLinkMap() {
        return tagLinkMap;
    }

    @Override
    public void updateFeatureContext(String featureName, SessionReplayRecordCallback.UpdateCallBack updateCallback) {
        SDKFeature scope = features.get(featureName);
        if (scope != null) {
            synchronized (scope) {
                if (scope != features.get(featureName)) return;
                Map<String, Object> featureContext = getFeatureContext(featureName);
                updateCallback.onUpdate(featureContext);

                for (String key : features.keySet()) {
                    if (!key.equals(featureName)) {
                        SDKFeature feature = features.get(key);
                        if (feature != null) {
                            feature.notifyContextUpdated(featureName, featureContext);
                        }
                    }
                }
                FTRUMInnerManager.get().updateSessionViewMap(featureContext);
            }
        }
    }

    @Override
    public Map<String, Object> getFeatureContext(String featureName) {
        return FTRUMInnerManager.get().getCurrentViewSession();
    }

    @Override
    public void setEventReceiver(String featureName, FeatureEventReceiver receiver) {
        SDKFeature scope = features.get(featureName);
        if (scope == null) {
            getInternalLogger().w(TAG, String.format(MISSING_FEATURE_FOR_EVENT_RECEIVER, featureName));
        } else {
            if (scope.getEventReceiver().get() != null) {
                getInternalLogger().w(TAG, String.format(EVENT_RECEIVER_ALREADY_EXISTS, featureName));
            }
            scope.getEventReceiver().set(receiver);
        }
    }

    @Override
    public void setContextUpdateReceiver(String featureName, FeatureContextUpdateReceiver listener) {
        SDKFeature scope = features.get(featureName);
        if (scope != null) {
            scope.setContextUpdateListener(listener);
        }
    }

    @Override
    public void removeContextUpdateReceiver(String featureName, FeatureContextUpdateReceiver listener) {
        SDKFeature scope = features.get(featureName);
        if (scope != null) {
            scope.removeContextUpdateListener(listener);
        }
    }

    @Override
    public void removeEventReceiver(String featureName) {
        SDKFeature scope = features.get(featureName);
        if (scope != null) {
            scope.getEventReceiver().set(null);
        }
    }

    @Override
    public ExecutorService createSingleThreadExecutorService(String executorContext) {
        return new ThreadPoolFactory(executorContext).getExecutor();
    }

    @Override
    public synchronized ScheduledExecutorService createScheduledExecutorService(String executorContext) {
        ScheduledThreadPoolExecutor executor = new ScheduledThreadPoolExecutor(1, new ThreadFactory() {
            @Override
            public Thread newThread(Runnable r) {
                Thread thread = new Thread(r, "FT-" + executorContext);
                thread.setPriority(4);
                return thread;
            }
        });
        if (!supportsReplaySessions() && features.containsKey(executorContext)) {
            executor.setExecuteExistingDelayedTasksAfterShutdownPolicy(false);
            legacyUploaders.add(executor);
        }
        return executor;
    }

    @Override
    public String getName() {
        return SESSION_REPLAY_FEATURE_NAME;
    }

    @Override
    public String getService() {
        return "";
    }


    /** @deprecated Retained for callers using the original package-private entry point. */
    @Deprecated
    void stop() {
        shutDown();
    }

    /**
     * Stops Replay without shutting down RUM or deleting stored data. Requests already
     * sent may finish. Call FTSdk.initSessionReplayConfig to start a new instance.
     */
    public synchronized void shutDown() {
        while (!legacyUploaders.isEmpty()) legacyUploaders.removeFirst().shutdown();
        for (SDKFeature value : features.values()) {
            value.stop();
        }
        SDKFeature replay = features.get(SESSION_REPLAY_FEATURE_NAME);
        features.clear();
        if (replay != null) {
            synchronized (replay) {
                externalReplayViewId = null;
                FTRUMInnerManager.get().onReplayStopped(null);
            }
        }
        sessionReplayFeature = null;
        trackingConsentProvider.setConsent(TrackingConsent.NOT_GRANTED);
        rumLinkKeys = new String[0];
        privacyLevel = "mask";
        tagLinkMap.clear();
        synchronized (fieldLinkMap) {
            fieldLinkMap.clear();
            fieldLinkOrder.clear();
        }
        externalViewId = "";
        externalResourceIds.clear();
    }

    @Override
    public Activity curentActivity() {
        return FTActivityManager.get().curentActivity();
    }
}
