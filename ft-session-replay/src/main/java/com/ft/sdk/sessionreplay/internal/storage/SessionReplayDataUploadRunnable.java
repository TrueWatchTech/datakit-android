package com.ft.sdk.sessionreplay.internal.storage;

import static com.ft.sdk.sessionreplay.SessionReplayConstants.DECREASE_PERCENT;
import static com.ft.sdk.sessionreplay.SessionReplayConstants.INCREASE_PERCENT;

import com.ft.sdk.api.context.SessionReplayContext;
import com.ft.sdk.feature.Feature;
import com.ft.sdk.feature.FeatureSdkCore;
import com.ft.sdk.sessionreplay.IUploader;
import com.ft.sdk.sessionreplay.SessionReplayConstants;
import com.ft.sdk.sessionreplay.SystemInfoProxy;
import com.ft.sdk.sessionreplay.internal.persistence.BatchData;
import com.ft.sdk.sessionreplay.internal.persistence.BatchId;
import com.ft.sdk.sessionreplay.internal.persistence.BatchFileOrchestrator.ReadWindow;
import com.ft.sdk.sessionreplay.internal.persistence.DataUploadConfiguration;
import com.ft.sdk.sessionreplay.internal.persistence.Storage;
import com.ft.sdk.sessionreplay.internal.utils.ExecutorUtils;
import com.ft.sdk.sessionreplay.utils.InternalLogger;

import java.io.File;
import java.util.List;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

public class SessionReplayDataUploadRunnable implements Runnable {

    private static final String TAG = "SessionReplayDataUpload";

    private final String featureName;
    private final ScheduledThreadPoolExecutor threadPoolExecutor;
    private final Storage storage;
    private final IUploader dataUploader;
    private long currentDelayIntervalMs;
    private final long minDelayMs;
    private final long maxDelayMs;
    private final long defaultDelayMs;
    private final int maxBatchesPerJob;
    private final SessionReplayContext sdkContext;
    private final InternalLogger internalLogger;
    private final SystemInfoProxy systemInfoProxy;
    private final FeatureSdkCore sdkCore;
    private final File rootPath;
    private int consecutiveRetryableFailures;
    private static final long MAX_SERVICE_ERROR_BACKOFF_MS = 30000L;

    public SessionReplayDataUploadRunnable(FeatureSdkCore sdkCore, String featureName, ScheduledThreadPoolExecutor threadPoolExecutor,
                                           Storage storage,
                                           IUploader uploader,
                                           DataUploadConfiguration dataUploadConfiguration,
                                           SessionReplayContext context,
                                           InternalLogger internalLogger, SystemInfoProxy systemInfoProxy, File rootPath) {
        this.featureName = featureName;
        this.sdkCore = sdkCore;
        this.threadPoolExecutor = threadPoolExecutor;
        this.storage = storage;
        this.currentDelayIntervalMs = dataUploadConfiguration.getDefaultDelayMs();
        this.defaultDelayMs = dataUploadConfiguration.getDefaultDelayMs();
        this.dataUploader = uploader;
        this.minDelayMs = dataUploadConfiguration.getMinDelayMs();
        this.maxDelayMs = dataUploadConfiguration.getMaxDelayMs();
        this.maxBatchesPerJob = dataUploadConfiguration.getMaxBatchesPerUploadJob();
        this.sdkContext = context;
        this.internalLogger = internalLogger;
        this.systemInfoProxy = systemInfoProxy;
        this.rootPath = rootPath;

    }

    @Override
    public void run() {
        if (threadPoolExecutor.isShutdown()) return;
        UploadResult result = null;
        if (!systemInfoProxy.isUploadUrlAvailable()) {
            internalLogger.w(TAG, "Session Replay upload URL is not configured or invalid, skip upload", true);
            consecutiveRetryableFailures = 0;
            currentDelayIntervalMs = maxDelayMs;
            handleNextUpload(currentDelayIntervalMs);
            return;
        }

        if (systemInfoProxy.isNetworkAvailable() && systemInfoProxy.isBatteryHealthToSync()) {
            int batchConsumerAvailableAttempts = maxBatchesPerJob;
            ReadWindow window = maxBatchesPerJob > 1 && storage instanceof ConsentAwareStorage
                    ? new ReadWindow(maxBatchesPerJob) : null;
            do {
                if (threadPoolExecutor.isShutdown()) return;
                batchConsumerAvailableAttempts--;
                long errorTimeLine = sdkCore.getErrorTimeLine() / 1000000;
                if (errorTimeLine > 0) {
                    // Error migration can introduce older files between two reads.
                    window = null;
                    consumeErrorSampledData(errorTimeLine);
                }
                if (threadPoolExecutor.isShutdown()) return;
                result = handleNextBatch(sdkContext, window);

            } while (batchConsumerAvailableAttempts > 0 && result != null && result.isSuccess());
        }
        if (result != null && result.isSuccess()) {
            consecutiveRetryableFailures = 0;
            currentDelayIntervalMs = Math.max((long) (currentDelayIntervalMs * DECREASE_PERCENT), minDelayMs);
        } else if (result != null && result.isNeedReTry()) {
            consecutiveRetryableFailures++;
            currentDelayIntervalMs = getRetryBackoffDelayMs(defaultDelayMs,
                    Math.max(maxDelayMs, MAX_SERVICE_ERROR_BACKOFF_MS),
                    consecutiveRetryableFailures);
        } else {
            consecutiveRetryableFailures = 0;
            currentDelayIntervalMs = Math.min((long) (currentDelayIntervalMs * INCREASE_PERCENT), maxDelayMs);
        }

        handleNextUpload(currentDelayIntervalMs);
    }

    static long getRetryBackoffDelayMs(long defaultDelayMs, long maxDelayMs, int retryCount) {
        long delayMs = Math.min(defaultDelayMs, maxDelayMs);
        int safeRetryCount = Math.max(1, retryCount);
        for (int i = 1; i < safeRetryCount; i++) {
            if (delayMs >= maxDelayMs || delayMs > Long.MAX_VALUE / 2L) {
                return maxDelayMs;
            }
            delayMs = Math.min(delayMs * 2L, maxDelayMs);
        }
        return delayMs;
    }


    private void consumeErrorSampledData(long errorTimeLine) {
        if (!(storage instanceof ConsentAwareStorage) || !rootPath.exists()) return;

        boolean resources = Feature.SESSION_REPLAY_RESOURCES_FEATURE_NAME.equals(featureName);
        ConsentAwareStorage.Session session = ((ConsentAwareStorage) storage).fileSession();
        if (session == null) {
            File source = new File(rootPath, resources ? SessionReplayConstants.PATH_SESSION_REPLAY_ERROR_RESOURCE_SAMPLED
                    : SessionReplayConstants.PATH_SESSION_REPLAY_ERROR_SAMPLED);
            File target = new File(rootPath, resources ? SessionReplayConstants.PATH_SESSION_REPLAY_RESOURCE
                    : SessionReplayConstants.PATH_SESSION_REPLAY);
            migrateErrorFiles(source, target, errorTimeLine, System.currentTimeMillis());
            return;
        }
        synchronized (session.filesLock) {
            if (!session.canUpload()) return;
            // Revocation only blocks pending files. Previously granted samples keep their error window.
            long now = System.currentTimeMillis();
            migrateErrorFiles(session.rolling(resources), session.granted(resources), errorTimeLine, now);
            if (session.canMigrate()) {
                migrateErrorFiles(session.pendingError(resources), session.pending(resources), errorTimeLine, now);
            }
        }
    }

    void migrateErrorFiles(File source, File destination, long errorTimeLine, long timeNow) {
        File[] files = source.listFiles();
        if (files == null) return;
        for (File file : files) {
            if (!file.isFile()) continue;
            if (file.lastModified() < errorTimeLine) {
                // Preserve the original modification time for both error caches.
                File target = new File(destination, file.getName());
                if ((destination.isDirectory() || destination.mkdirs()) && !target.exists() && file.renameTo(target)) {
                    internalLogger.d(TAG, "SR consumeErrorSampledData: " + featureName + " - " + file.getName());
                }
            }
            deleteExpired(file, timeNow);
        }
    }

    private final static int ONE_MINUTES_IN_SECOND = 60000;


    /**
     * Delete expired data that exceeds one minute
     *
     * @param file
     * @param timeNow
     */
    private void deleteExpired(File file, long timeNow) {
        long fileLastModified = file.lastModified();
        if (timeNow - fileLastModified > ONE_MINUTES_IN_SECOND) {
            if (file.delete()) {
                internalLogger.w(TAG, "SR delete expire file:" + file.getName());
            }
        }
    }


    private UploadResult handleNextBatch(SessionReplayContext context, ReadWindow window) {
        UploadResult result = null;
        BatchData nextBatchData = window == null ? storage.readNextBatch()
                : ((ConsentAwareStorage) storage).readNextBatch(window);
        if (nextBatchData != null) {
            if (threadPoolExecutor.isShutdown()) {
                // Shutdown may have raced the disk read. Unlock without sending or deleting.
                storage.confirmBatchRead(nextBatchData.getId(), new RemovalReason.Flushed(), false);
                return null;
            }
            result = consumeBatch(context, nextBatchData.getId(), nextBatchData.getData(),
                    nextBatchData.getMetadata());
        }
        return result;
    }

    private void handleNextUpload(long currentDelayIntervalMs) {
        if (threadPoolExecutor.isShutdown()) return;
        ExecutorUtils.scheduleSafe(threadPoolExecutor,
                featureName + ":data upload", currentDelayIntervalMs,
                TimeUnit.MILLISECONDS,
                internalLogger,
                this);
    }

    private UploadResult consumeBatch(
            SessionReplayContext context,
            BatchId batchId,
            List<RawBatchEvent> batch,
            byte[] batchMeta
    ) {
        UploadResult result = null;
        try {
            result = dataUploader.upload(context, batch, batchMeta);
        } catch (Exception e) {
            // A failed upload has no result. Release the batch below without deleting it.
            internalLogger.e(TAG, e.getMessage(), e);
        }

        try {
            if (result != null) {
                storage.confirmBatchRead(batchId,
                        !result.isInvalid() ? new RemovalReason.Flushed()
                                : new RemovalReason.Invalid(), !result.isNeedReTry());
            } else {
                storage.confirmBatchRead(batchId, new RemovalReason.Flushed(), false);
            }
        } catch (Exception e) {
            internalLogger.e(TAG, e.getMessage(), e);
        }

        return result;
    }
}
