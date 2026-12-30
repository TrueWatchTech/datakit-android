package com.ft.sdk.sessionreplay;

import android.content.Context;
import android.os.BatteryManager;
import android.util.Log;
import android.util.Pair;

import com.ft.sdk.FTApplication;
import com.ft.sdk.FTRUMConfig;
import com.ft.sdk.FTRUMConfigManager;
import com.ft.sdk.FTSDKConfig;
import com.ft.sdk.FTSdk;
import com.ft.sdk.SyncTaskManager;
import com.ft.sdk.api.SessionReplayFormData;
import com.ft.sdk.api.SessionReplayUploadCallback;
import com.ft.sdk.api.TrackingConsentProvider;
import com.ft.sdk.api.context.SessionReplayContext;
import com.ft.sdk.feature.DataConsumerCallback;
import com.ft.sdk.feature.Feature;
import com.ft.sdk.feature.FeatureContextUpdateReceiver;
import com.ft.sdk.feature.FeatureEventReceiver;
import com.ft.sdk.feature.FeatureScope;
import com.ft.sdk.feature.FeatureSdkCore;
import com.ft.sdk.feature.FeatureStorageConfiguration;
import com.ft.sdk.garble.FTHttpConfigManager;
import com.ft.sdk.garble.bean.BatteryBean;
import com.ft.sdk.garble.http.FTResponseData;
import com.ft.sdk.garble.http.HttpBuilder;
import com.ft.sdk.garble.http.RequestMethod;
import com.ft.sdk.garble.threadpool.ThreadPoolFactory;
import com.ft.sdk.garble.utils.Constants;
import com.ft.sdk.garble.utils.ID36Generator;
import com.ft.sdk.garble.utils.NetUtils;
import com.ft.sdk.garble.utils.PackageIdGenerator;
import com.ft.sdk.garble.utils.Utils;
import com.ft.sdk.sessionreplay.internal.StorageBackedFeature;
import com.ft.sdk.sessionreplay.internal.net.BatchesToSegmentsMapper;
import com.ft.sdk.sessionreplay.internal.net.BytesCompressor;
import com.ft.sdk.sessionreplay.internal.persistence.BatchClosedMetadata;
import com.ft.sdk.sessionreplay.internal.persistence.BatchFileOrchestrator;
import com.ft.sdk.sessionreplay.internal.persistence.BatchFileReaderWriterFactory;
import com.ft.sdk.sessionreplay.internal.persistence.BatchProcessingLevel;
import com.ft.sdk.sessionreplay.internal.persistence.PlainFileReaderWriter;
import com.ft.sdk.sessionreplay.internal.persistence.DataUploadConfiguration;
import com.ft.sdk.sessionreplay.internal.persistence.Storage;
import com.ft.sdk.sessionreplay.internal.persistence.TrackingConsent;
import com.ft.sdk.sessionreplay.internal.persistence.UploadFrequency;
import com.ft.sdk.sessionreplay.internal.processor.EnrichedResource;
import com.ft.sdk.sessionreplay.internal.storage.ConsentAwareStorage;
import com.ft.sdk.sessionreplay.internal.storage.DataUploadScheduler;
import com.ft.sdk.sessionreplay.internal.storage.FilePersistenceConfig;
import com.ft.sdk.sessionreplay.internal.storage.MetricsDispatcher;
import com.ft.sdk.sessionreplay.internal.storage.EventType;
import com.ft.sdk.sessionreplay.internal.storage.NoOpStorage;
import com.ft.sdk.sessionreplay.internal.storage.NoOpUploadScheduler;
import com.ft.sdk.sessionreplay.internal.storage.RawBatchEvent;
import com.ft.sdk.sessionreplay.internal.storage.RemovalReason;
import com.ft.sdk.sessionreplay.internal.storage.FileMover;
import com.ft.sdk.sessionreplay.internal.storage.UploadResult;
import com.ft.sdk.sessionreplay.internal.storage.UploadScheduler;
import com.ft.sdk.sessionreplay.utils.InternalLogger;
import com.ft.sdk.storage.DataStoreHandler;
import com.ft.sdk.storage.EventBatchWriter;
import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonNull;
import com.google.gson.JsonObject;

import java.io.File;
import java.io.IOException;
import java.net.HttpURLConnection;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

/**
 *
 */
public class SDKFeature implements FeatureScope {
    private static final String TAG = "SDKFeatureScope";
    private final AtomicReference<FeatureEventReceiver> eventReceiver = new AtomicReference<>(null);
    private final List<FeatureContextUpdateReceiver> contextUpdateListeners = new ArrayList<>();

    private static final String CONTEXT_UPDATE_LISTENER_ALREADY_EXISTS = "Context update listener already exists for feature: %s";
    private static final String NO_EVENT_RECEIVER =
            "Feature \"%s\" has no event receiver registered, ignoring event.";
    private final Feature wrappedFeature;
    private final InternalLogger internalLogger;
    private final AtomicBoolean initialized = new AtomicBoolean(false);
    private SessionReplayContext sdkContext;
    private volatile Storage storage = new NoOpStorage();
    private volatile Storage webStorage = new NoOpStorage();
    private final ID36Generator srGenerator = new ID36Generator();
    private final ID36Generator srResourceGenerator = new ID36Generator();

    private final BatteryPowerWatcher watcher = new BatteryPowerWatcher();
    private Context watcherContext;

    private UploadScheduler uploadScheduler = new NoOpUploadScheduler();
    private final FeatureSdkCore sdkCore;
    private final TrackingConsentProvider trackingConsentProvider;

    public SDKFeature(FeatureSdkCore sdkCore, Feature feature, InternalLogger internalLogger, TrackingConsentProvider trackingConsentProvider) {
        this.wrappedFeature = feature;
        this.internalLogger = internalLogger;
        this.sdkCore = sdkCore;
        this.trackingConsentProvider = trackingConsentProvider;
    }

    public void init(Context context, String instanceId) {
        // Mark ownership before setup so a partial initialization can be stopped.
        if (!initialized.compareAndSet(false, true)) {
            return;
        }

        DataUploadConfiguration dataUploadConfiguration;

        if (wrappedFeature instanceof StorageBackedFeature) {
            String featureName = wrappedFeature.getName();
            prepareStorage(featureName);

            dataUploadConfiguration = new DataUploadConfiguration(UploadFrequency.FREQUENT,
                    BatchProcessingLevel.MEDIUM.getMaxBatchesPerUploadJob());

            FTSDKConfig sdkConfig = FTSdk.get().getBaseConfig();
            FTRUMConfig rumConfig = FTRUMConfigManager.get().getConfig();

            String appId = rumConfig.getRumAppId();
            HashMap<String, Object> map = new HashMap<>();
            map.put("env", sdkConfig.getEnv());
            map.put("sdkVersion", FTSdk.AGENT_VERSION);
            map.put("trackingConsent", TrackingConsent.GRANTED.toString());
            map.put("appId", appId);
            map.put("userAgent", FTHttpConfigManager.get().getUserAgent());
            map.put("appVersion", Utils.getAppVersionName());
            sdkContext = SessionReplayContext.createFromMap(map);

            setupUploader(wrappedFeature, dataUploadConfiguration, sdkConfig);
        }
        wrappedFeature.onInitialize(context);
        if (!initialized.get()) return; // Reentrant shutdown during feature initialization.
        uploadScheduler.startScheduling();
        watcher.register(context);
        watcherContext = context;
    }

    private void prepareStorage(String featureName) {
        if (featureName.equals(Feature.SESSION_REPLAY_FEATURE_NAME)
                || featureName.equals(Feature.SESSION_REPLAY_RESOURCES_FEATURE_NAME)) {
            FeatureStorageConfiguration storageConfiguration = ((StorageBackedFeature) wrappedFeature).getStorageConfiguration();
            // Rotate batches at the default threshold even when a single item can be larger.
            FilePersistenceConfig config = new FilePersistenceConfig(
                    FilePersistenceConfig.MAX_BATCH_SIZE, storageConfiguration.getMaxItemSize());
            storage = createFileStorage(featureName, config);
            webStorage = createFileStorage(featureName, config);
        }
    }

    private void setupUploader(Feature feature, DataUploadConfiguration configuration, FTSDKConfig config) {
        if (Utils.isMainProcess()) {
            IUploader uploader;
            if (feature.getName().equals(Feature.SESSION_REPLAY_RESOURCES_FEATURE_NAME)) {
                    uploader = new SessionReplayResourceUploader(internalLogger, new SessionReplayResourceUploadCallback() {
                        // Replay 0.1.3 through 0.1.7 call these overloads without global context.
                        public UploadResult onCheckFilesExist(String appId, List<String> fileNames) {
                            return onCheckFilesExist(appId, fileNames, null);
                        }

                        public UploadResult onUploadFiles(String appId, List<RawBatchEvent> files) {
                            return onUploadFiles(appId, files, null);
                        }

                        @Override
                        public UploadResult onCheckFilesExist(String appId, List<String> fileNames, Map<String, Object> globalContext) {
                            JsonObject requestBody = new JsonObject();
                            requestBody.addProperty(SessionReplayResourceUploader.KEY_APP_ID, appId);
                            JsonArray filesArray = new JsonArray();
                            for (String fileName : fileNames) {
                                filesArray.add(fileName);
                            }
                            requestBody.add(SessionReplayResourceUploader.KEY_FILES, filesArray);
                            if (globalContext != null && !globalContext.isEmpty()) {
                                JsonObject tagsJson = new JsonObject();
                                for (Map.Entry<String, Object> entry : globalContext.entrySet()) {
                                    Object value = entry.getValue();
                                    if (value == null) {
                                        tagsJson.add(entry.getKey(), JsonNull.INSTANCE);
                                    } else if (value instanceof Boolean) {
                                        tagsJson.addProperty(entry.getKey(), (Boolean) value);
                                    } else if (value instanceof Number) {
                                        tagsJson.addProperty(entry.getKey(), (Number) value);
                                    } else {
                                        tagsJson.addProperty(entry.getKey(), String.valueOf(value));
                                    }
                                }
                                requestBody.add(SessionReplayResourceUploader.KEY_TAGS, tagsJson);
                            }
                            HttpBuilder builder = HttpBuilder.Builder()
                                .setModel(SessionReplayConstants.URL_MODEL_SESSION_REPLAY_RESOURCES_CHECK);
                        builder.setMethod(RequestMethod.POST)
                                .addHeadParam(Constants.SYNC_DATA_USER_AGENT_HEADER,
                                        builder.getHttpConfig().getUserAgentForSR())
                                .addHeadParam(Constants.SYNC_DATA_CONTENT_ENCODING_HEADER, "identity")
                                .addHeadParam("Content-Type", "application/json")
                                .setBodyString(requestBody.toString());

                        if (!initialized.get()) return cancelledUpload();
                        FTResponseData data = builder.executeSync();
                        if (data.getCode() == HttpURLConnection.HTTP_OK) {
                            return new UploadResult(data.getCode(), data.getMessage(), "");
                        }
                        return new UploadResult(data.getCode(), data.getErrorCode() + ","
                                + data.getMessage(), "");
                        }

                        @Override
                        public UploadResult onUploadFiles(String appId, List<RawBatchEvent> files, Map<String, Object> globalContext) {

                        String count = files.size() + "";
                        String pkgId = PackageIdGenerator.generatePackageId(srResourceGenerator.getCurrentId(), SyncTaskManager.pid, count);

                        HashMap<String, String> fieldMap = new HashMap<>();
                        fieldMap.put(SessionReplayResourceUploader.KEY_APP_ID, appId);
                        if (globalContext != null && !globalContext.isEmpty()) {
                            JsonObject tagsJson = new JsonObject();
                            for (Map.Entry<String, Object> entry : globalContext.entrySet()) {
                                Object value = entry.getValue();
                                if (value == null) {
                                    tagsJson.add(entry.getKey(), JsonNull.INSTANCE);
                                } else if (value instanceof Boolean) {
                                    tagsJson.addProperty(entry.getKey(), (Boolean) value);
                                } else if (value instanceof Number) {
                                    tagsJson.addProperty(entry.getKey(), (Number) value);
                                } else {
                                    tagsJson.addProperty(entry.getKey(), String.valueOf(value));
                                }
                            }
                            fieldMap.put(SessionReplayResourceUploader.KEY_TAGS, tagsJson.toString());
                        }

                        String traceHeader = String.format(Constants.SYNC_DATA_TRACE_HEADER_FORMAT, pkgId);
                        HttpBuilder builder = HttpBuilder.Builder()
                                .setModel(SessionReplayConstants.URL_MODEL_SESSION_REPLAY_RESOURCES_UPLOAD)
                                .enableUrlWithMsPrecision();
                        builder.setMethod(RequestMethod.POST)
                                .addHeadParam(Constants.SYNC_DATA_USER_AGENT_HEADER,
                                        builder.getHttpConfig().getUserAgentForSR())
                                .addHeadParam("Content-Type", "multipart/form-data")
                                //If Content-Encoding is not set to identity,
                                // it will automatically be set to deflate when FTSDKConfig.compressIntakeRequests is true.
                                .addHeadParam(Constants.SYNC_DATA_CONTENT_ENCODING_HEADER, Constants.CONTENT_ENCODING_IDENTITY)
                                .addHeadParam(Constants.SYNC_DATA_TRACE_HEADER, traceHeader)
                                .setFormParams(fieldMap);

                        for (RawBatchEvent event : files) {
                            String fileName = EnrichedResource.extractFileName(event.getMetadata());
                            if (fileName != null) {
                                builder.addFileParam(SessionReplayResourceUploader.KEY_FILES, new Pair<>(fileName, event.getData()));
                            }
                        }

                        if (!initialized.get()) return cancelledUpload();
                        FTResponseData data = builder.executeSync();
                        if(data.getCode()==HttpURLConnection.HTTP_OK){
                            srResourceGenerator.next();
                        }
                        return new UploadResult(data.getCode(), data.getErrorCode() + "," + data.getMessage(), pkgId);
                    }
                });
            } else if (feature.getName().equals(Feature.SESSION_REPLAY_FEATURE_NAME)) {
                uploader = new SessionReplayDataUploader(
                        new BatchesToSegmentsMapper(internalLogger),
                        internalLogger,
                        new SessionReplayUploadCallback() {
                            @Override
                            public UploadResult onRequest(SessionReplayFormData provider) {
                                String count = provider.getFields().get(SessionReplayDataUploader.KEY_RECORDS_COUNT);
                                String pkgId = PackageIdGenerator.generatePackageId(srGenerator.getCurrentId()
                                        , SyncTaskManager.pid, count);
                                String traceHeader = String.format(Constants.SYNC_DATA_TRACE_HEADER_FORMAT, pkgId);
                                HttpBuilder builder = HttpBuilder.Builder()
                                        .setModel(SessionReplayConstants.URL_MODEL_SESSION_REPLAY);
                                builder.setMethod(RequestMethod.POST)
                                        .addHeadParam(Constants.SYNC_DATA_USER_AGENT_HEADER, builder.getHttpConfig().getUserAgentForSR())
                                        .addHeadParam(Constants.SYNC_DATA_CONTENT_TYPE_HEADER, "multipart/form-data")
                                        //If Content-Encoding is not set to identity,
                                        // it will automatically be set to deflate when FTSDKConfig.compressIntakeRequests is true.
                                        .addHeadParam(Constants.SYNC_DATA_CONTENT_ENCODING_HEADER, Constants.CONTENT_ENCODING_IDENTITY)
                                        .addHeadParam(Constants.SYNC_DATA_TRACE_HEADER, traceHeader);
                                for (Map.Entry<String, String> field : provider.getFields().entrySet()) {
                                    builder.addFormParam(field.getKey(), field.getValue());
                                }
                                for (Map.Entry<String, Pair<String, byte[]>> fileField : provider.getFileFields().entrySet()) {
                                    builder.addFileParam(fileField.getKey(), fileField.getValue());
                                }
                                if (!initialized.get()) return cancelledUpload();
                                FTResponseData data = builder.executeSync();
                                if (data.getCode() == HttpURLConnection.HTTP_OK) {
                                    srGenerator.next();
                                }
                                return new UploadResult(data.getCode(), data.getErrorCode() + "," + data.getMessage(), pkgId);
                            }
                        });
            } else {
                uploadScheduler = new NoOpUploadScheduler();
                return;
            }

            File rootPath = FTApplication.getApplication().getCacheDir();
            uploadScheduler = new DataUploadScheduler(sdkCore, feature.getName(), internalLogger,
                    configuration, storage, uploader, sdkContext,
                    new SystemInfoProxy() {
                        @Override
                        public boolean isNetworkAvailable() {
                            return NetUtils.isNetworkAvailable();
                        }

                        @Override
                        public boolean isUploadUrlAvailable() {
                            return FTHttpConfigManager.get().isUrlAvailable();
                        }

                        @Override
                        public boolean isBatteryHealthToSync() {
                            BatteryBean batteryBean = watcher.batteryBean;
                            boolean batteryEnough = batteryBean.getLevel() > SessionReplayConstants.BATTERY_LIMIT;
                            boolean batteryPlug = batteryBean.getPlugState() == BatteryManager.BATTERY_PLUGGED_AC
                                    || batteryBean.getPlugState() == BatteryManager.BATTERY_PLUGGED_WIRELESS
                                    || batteryBean.getPlugState() == BatteryManager.BATTERY_PLUGGED_USB;
                            boolean isFullOrCharging = batteryBean.getBatteryStatue() == BatteryManager.BATTERY_STATUS_FULL ||
                                    batteryBean.getBatteryStatue() == BatteryManager.BATTERY_STATUS_CHARGING;
                            return batteryEnough || batteryPlug || !batteryBean.isBatteryPresent() || isFullOrCharging;
                        }
                    }, rootPath);

        } else {
            internalLogger.w(TAG, "Session replay data only sync on main thread");
        }
    }

    @Override
    public DataStoreHandler getDataStore() {
        return null;
    }

    // A retired scope must report failure, including for callbacks already on the file queue.
    private static final EventBatchWriter RETIRED = new EventBatchWriter() {
        @Override public byte[] currentMetadata() { return null; }
        @Override public boolean write(RawBatchEvent event, byte[] metadata, EventType type) { return false; }
    };

    @Override
    public void withWriteContext(boolean forceNewBatch, DataConsumerCallback callback) {
        Storage target = callback.isWebview() ? webStorage : storage;
        if (!initialized.get()) {
            callback.onConsume(sdkContext, RETIRED);
            return;
        }
        target.writeCurrentBatch(sdkContext, forceNewBatch, writer ->
                callback.onConsume(sdkContext, initialized.get() ? writer : RETIRED));
    }

    private UploadResult cancelledUpload() {
        // Older uploaders treat a null check result as an invalid image batch.
        return SUPPORTS_REPLAY_SESSIONS ? null : new UploadResult(HttpURLConnection.HTTP_UNAVAILABLE, "", "");
    }

    @androidx.annotation.RestrictTo(androidx.annotation.RestrictTo.Scope.LIBRARY_GROUP)
    public static final boolean SUPPORTS_REPLAY_SESSIONS = detectReplaySessions();

    // Only an absent API selects the legacy path. Setup failures must propagate to registration.
    private static boolean detectReplaySessions() {
        try {
            SessionReplayFeature.class.getDeclaredMethod("createStorage", File.class, boolean.class,
                    com.ft.sdk.api.ConsentProvider.class, FilePersistenceConfig.class,
                    InternalLogger.class, MetricsDispatcher.class);
            return true;
        } catch (NoSuchMethodException legacy) {
            return false;
        }
    }

    private Storage createFileStorage(String featureName, FilePersistenceConfig filePersistenceConfig) {
        MetricsDispatcher dispatcher = new MetricsDispatcher() {
            @Override
            public void sendBatchDeletedMetric(File batchFile, RemovalReason removalReason) {

            }

            @Override
            public void sendBatchClosedMetric(File batchFile, BatchClosedMetadata batchMetadata) {

            }
        };
        boolean isResource = featureName.equals(Feature.SESSION_REPLAY_RESOURCES_FEATURE_NAME);

        File root = FTApplication.getApplication().getCacheDir();
        if (SUPPORTS_REPLAY_SESSIONS) {
            SessionReplayFeature replay = isResource
                    ? sdkCore.getFeature(Feature.SESSION_REPLAY_FEATURE_NAME).unwrap()
                    : (SessionReplayFeature) wrappedFeature;
            return replay.createStorage(root, isResource, trackingConsentProvider,
                    filePersistenceConfig, internalLogger, dispatcher);
        }

        // FileReaderWriter was an interface before 0.1.5. Use the same unencrypted
        // implementation directly to avoid linking to incompatible static factory signatures.
        File normal = new File(root, isResource ? SessionReplayConstants.PATH_SESSION_REPLAY_RESOURCE
                : SessionReplayConstants.PATH_SESSION_REPLAY);
        File errors = new File(root, isResource ? SessionReplayConstants.PATH_SESSION_REPLAY_ERROR_RESOURCE_SAMPLED
                : SessionReplayConstants.PATH_SESSION_REPLAY_ERROR_SAMPLED);
        return new ConsentAwareStorage(new ThreadPoolFactory(featureName).getExecutor(),
                new BatchFileOrchestrator(normal, filePersistenceConfig, internalLogger, dispatcher),
                new BatchFileOrchestrator(errors, filePersistenceConfig, internalLogger, dispatcher),
                null, BatchFileReaderWriterFactory.create(internalLogger, null),
                new PlainFileReaderWriter(internalLogger), new FileMover(internalLogger),
                internalLogger, filePersistenceConfig, dispatcher, trackingConsentProvider);
    }

    @Override
    public void sendEvent(Object event) {
        FeatureEventReceiver receiver = eventReceiver.get();
        if (receiver == null) {
            internalLogger.i(TAG, String.format(NO_EVENT_RECEIVER, wrappedFeature.getName()));
        } else {
            receiver.onReceive(event);
        }

    }

    /**
     * @noinspection unchecked
     */
    @Override
    public <T extends Feature> T unwrap() {
        return (T) wrappedFeature;
    }

    public AtomicReference<FeatureEventReceiver> getEventReceiver() {
        return eventReceiver;
    }


    public void notifyContextUpdated(String featureName, Map<String, Object> context) {
        for (FeatureContextUpdateReceiver listener : contextUpdateListeners) {
            listener.onContextUpdate(featureName, context);
        }
    }

    public void setContextUpdateListener(FeatureContextUpdateReceiver listener) {
        synchronized (contextUpdateListeners) {
            if (contextUpdateListeners.contains(listener)) {
                internalLogger.e(TAG, String.format(Locale.US, CONTEXT_UPDATE_LISTENER_ALREADY_EXISTS,
                        wrappedFeature.getName()));
            }
            contextUpdateListeners.add(listener);
        }
    }

    public void removeContextUpdateListener(FeatureContextUpdateReceiver listener) {
        synchronized (contextUpdateListeners) {
            contextUpdateListeners.remove(listener);
        }
    }

    public void stop() {
        if (initialized.getAndSet(false)) {
            wrappedFeature.onStop();

            uploadScheduler.stopScheduling();
            uploadScheduler = new NoOpUploadScheduler();
            storage = new NoOpStorage();
            webStorage = new NoOpStorage();
            Context registered = watcherContext;
            watcherContext = null;
            if (registered != null) {
                try {
                    watcher.unRegister(registered);
                } catch (IllegalArgumentException alreadyRemoved) {
                    // An absent receiver must not abort cleanup of the other Replay feature.
                    internalLogger.w(TAG, "Replay battery receiver was not registered.");
                }
            }
        }
    }

}
