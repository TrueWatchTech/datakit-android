package com.ft.sdk.sessionreplay.internal.storage;

import android.system.ErrnoException;
import android.system.Os;
import android.system.OsConstants;

import com.ft.sdk.api.ConsentProvider;
import com.ft.sdk.api.context.SessionReplayContext;
import com.ft.sdk.diagnostics.internal.DiagnosticsBridge;
import com.ft.sdk.sessionreplay.SessionReplayConstants;
import com.ft.sdk.sessionreplay.SessionReplayTrackingConsent;
import com.ft.sdk.sessionreplay.internal.persistence.BatchData;
import com.ft.sdk.sessionreplay.internal.persistence.BatchFileOrchestrator;
import com.ft.sdk.sessionreplay.internal.persistence.BatchFileReaderWriter;
import com.ft.sdk.sessionreplay.internal.persistence.BatchFileReaderWriterFactory;
import com.ft.sdk.sessionreplay.internal.persistence.BatchId;
import com.ft.sdk.sessionreplay.internal.persistence.EventBatchWriterCallback;
import com.ft.sdk.sessionreplay.internal.persistence.FileEventBatchWriter;
import com.ft.sdk.sessionreplay.internal.persistence.FileOrchestrator;
import com.ft.sdk.sessionreplay.internal.persistence.FileReaderWriter;
import com.ft.sdk.sessionreplay.internal.persistence.Storage;
import com.ft.sdk.sessionreplay.internal.persistence.TrackingConsent;
import com.ft.sdk.sessionreplay.internal.utils.ExecutorUtils;
import com.ft.sdk.sessionreplay.utils.InternalLogger;
import com.ft.sdk.storage.EventBatchWriter;

import java.io.File;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

import static com.ft.sdk.sessionreplay.internal.storage.FileMover.existsSafe;

public class ConsentAwareStorage implements Storage {

    private static final String TAG = "ConsentAwareStorage";
    private static final String PENDING_RECORDS = "sessionReplayPending";
    private static final String PENDING_RESOURCES = "replayResourcePending";
    private static final String PENDING_ERROR_RECORDS = "sessionReplayPendingError";
    private static final String PENDING_ERROR_RESOURCES = "replayResourcePendingError";
    private final ExecutorService executorService;
    final FileOrchestrator grantedOrchestrator;
    final FileOrchestrator errorSessionOrchestrator;
    final FileOrchestrator pendingErrorOrchestrator;
    final FileOrchestrator pendingOrchestrator;
    private final BatchFileReaderWriter batchEventsReaderWriter;
    private final FileReaderWriter batchMetadataReaderWriter;
    private final FileMover fileMover;
    private final InternalLogger internalLogger;
    final FilePersistenceConfig filePersistenceConfig;
    private final MetricsDispatcher metricsDispatcher;
    private final ConsentProvider samplingProvider;
    private final Set<Batch> lockedBatches = new HashSet<>();
    // The legacy Agent provides its own executor and directories, without a Replay session.
    private final Session session;
    private final Object filesLock;

    public ConsentAwareStorage(
            ExecutorService executorService,
            FileOrchestrator grantedOrchestrator,
            FileOrchestrator errorSessionOrchestrator,
            FileOrchestrator pendingOrchestrator,
            BatchFileReaderWriter batchEventsReaderWriter,
            FileReaderWriter batchMetadataReaderWriter,
            FileMover fileMover,
            InternalLogger internalLogger,
            FilePersistenceConfig filePersistenceConfig,
            MetricsDispatcher metricsDispatcher,
            ConsentProvider contentProvider) {
        this.executorService = executorService;
        this.grantedOrchestrator = grantedOrchestrator;
        this.errorSessionOrchestrator = errorSessionOrchestrator;
        this.pendingOrchestrator = pendingOrchestrator;
        this.batchEventsReaderWriter = batchEventsReaderWriter;
        this.batchMetadataReaderWriter = batchMetadataReaderWriter;
        this.fileMover = fileMover;
        this.internalLogger = internalLogger;
        this.filePersistenceConfig = filePersistenceConfig;
        this.metricsDispatcher = metricsDispatcher;
        this.samplingProvider = contentProvider;
        this.session = null;
        this.pendingErrorOrchestrator = null;
        this.filesLock = new Object();
    }

    @androidx.annotation.RestrictTo(androidx.annotation.RestrictTo.Scope.LIBRARY_GROUP)
    public ConsentAwareStorage(Session session, boolean resources, ConsentProvider samplingProvider,
                               FilePersistenceConfig config, InternalLogger logger, MetricsDispatcher dispatcher) {
        this.session = session;
        filesLock = session.filesLock;
        this.samplingProvider = samplingProvider;
        executorService = session.executor();
        filePersistenceConfig = config;
        internalLogger = logger;
        metricsDispatcher = dispatcher;
        grantedOrchestrator = new BatchFileOrchestrator(session.granted(resources), config, logger, dispatcher);
        errorSessionOrchestrator = new BatchFileOrchestrator(session.rolling(resources), config, logger, dispatcher);
        pendingErrorOrchestrator = new BatchFileOrchestrator(session.pendingError(resources), config, logger, dispatcher);
        pendingOrchestrator = new BatchFileOrchestrator(session.pending(resources), config, logger, dispatcher);
        batchEventsReaderWriter = BatchFileReaderWriterFactory.create(logger, null);
        batchMetadataReaderWriter = FileReaderWriter.create(logger, null);
        fileMover = new FileMover(logger);
    }

    Session fileSession() {
        return session;
    }

    // Keep disk operations ordered across a rapid shutdown/restart, including a queued clear.
    // No consent, directory, recorder or cache is kept on the shared executor.
    private static ScheduledThreadPoolExecutor fileQueue;
    private static int owners;

    private static synchronized ScheduledThreadPoolExecutor acquireQueue() {
        if (fileQueue == null) {
            fileQueue = new ScheduledThreadPoolExecutor(1, task -> {
                Thread thread = new Thread(task, "ft-replay-storage");
                thread.setDaemon(true);
                return thread;
            });
            fileQueue.setExecuteExistingDelayedTasksAfterShutdownPolicy(false);
        }
        owners++;
        return fileQueue;
    }

    private static synchronized void releaseQueue() {
        if (--owners == 0) {
            fileQueue.shutdown();
            fileQueue = null;
        }
    }

    /** Records and resources in one Replay instance share consent and file ordering. */
    @androidx.annotation.RestrictTo(androidx.annotation.RestrictTo.Scope.LIBRARY_GROUP)
    public static final class Session {
        final Object filesLock = new Object();
        private volatile SessionReplayTrackingConsent consent;
        private volatile boolean closed;
        private volatile boolean storageReady;
        private volatile boolean discardRequired = true;
        // Only the serial file queue schedules and consumes deletion retries.
        private boolean discardRetryScheduled;
        private ScheduledThreadPoolExecutor queue;
        private File root;
        private long lastMaintenance;
        // Guarded by filesLock. Promotion and deletion invalidate pending upload candidates.
        private long readGeneration;
        // Local capture order only. RUM timestamps can come from a different clock.
        private volatile long clearedAtNs = Long.MIN_VALUE;
        private final List<Runnable> resourceResets = new java.util.concurrent.CopyOnWriteArrayList<>();

        // Revocation resets local availability too, but only explicit clear cancels captures.
        private final List<Runnable> captureResets = new java.util.concurrent.CopyOnWriteArrayList<>();

        public void onClear(Runnable reset) {
            captureResets.add(reset);
        }

        public void onResourceDeletion(Runnable reset) {
            resourceResets.add(reset);
        }

        private static boolean runResets(List<Runnable> resets) {
            boolean success = true;
            for (Runnable reset : resets) {
                try {
                    reset.run();
                } catch (RuntimeException failure) {
                    // Complete the other resets and disk deletion even if one recorder failed.
                    success = false;
                }
            }
            return success;
        }

        public Session() {
            this(SessionReplayTrackingConsent.GRANTED);
        }

        public Session(SessionReplayTrackingConsent initial) {
            if (initial == null) throw new IllegalArgumentException("Tracking consent is required");
            consent = initial;
        }

        public void start(File directory) {
            start(directory, Long.MIN_VALUE);
        }

        public synchronized void start(File directory, long lastClearNs) {
            if (queue != null || closed) return;
            // The bridge can receive a new page before storage starts.
            clearedAtNs = lastClearNs;
            root = directory;
            queue = acquireQueue();
            // Upload workers run independently. Let earlier clears on the shared file queue finish first.
            queue.execute(this::reconcile);
        }

        boolean canUpload() {
            return storageReady && !closed;
        }

        public synchronized void close() {
            if (closed) return;
            closed = true;
            if (queue != null) {
                // Join an upload worker's file migration before the next clear or initialization.
                // Network I/O never holds filesLock. Do not wait on the calling thread.
                queue.execute(() -> {
                    synchronized (filesLock) {
                        releaseQueue();
                    }
                });
            }
        }

        public synchronized void setConsent(SessionReplayTrackingConsent value) {
            if (closed) return;
            if (value == null) throw new IllegalArgumentException("Tracking consent is required");
            if (queue == null) {
                // Before start there are no writes or files to order against.
                consent = value;
                return;
            }
            // Compare on the file queue. An earlier transition may still be waiting to run.
            queue.execute(() -> applyConsent(value));
        }

        private void applyConsent(SessionReplayTrackingConsent value) {
            synchronized (filesLock) {
                if (consent == value) return;
                SessionReplayTrackingConsent previous = consent;
                consent = value;
                if (value == SessionReplayTrackingConsent.NOT_GRANTED) {
                    discardRequired = true;
                    if (!closed && previous == SessionReplayTrackingConsent.PENDING) runResets(resourceResets);
                }
                reconcile();
            }
        }

        public boolean isClosed() {
            return closed;
        }

        public ExecutorService executor() {
            return queue;
        }

        public interface ClearResult {
            void complete(boolean success);
        }

        // Queue cleanup behind prior writes and ahead of any subsequent initialization.
        public static void clearAfterShutdown(File directory, ClearResult result) {
            enqueueClear(acquireQueue(), directory, null, result);
        }

        public boolean predatesClear(long capturedAtNs) {
            return capturedAtNs < clearedAtNs;
        }

        // Only the handoff to the file queue shares the clear lock. Never wait for disk I/O here.
        public synchronized boolean submitCapture(long capturedAtNs, Runnable enqueue) {
            if (closed || predatesClear(capturedAtNs)) return false;
            enqueue.run();
            return true;
        }

        public void clear(ClearResult result) {
            clear(Long.MIN_VALUE, result);
        }

        public synchronized void clear(long requestedAtNs, ClearResult result) {
            if (queue == null) {
                result.complete(false);
            } else if (closed) {
                clearAfterShutdown(root, result);
            } else {
                // Reset reservations now so a fresh image can queue immediately behind deletion.
                clearedAtNs = requestedAtNs == Long.MIN_VALUE ? System.nanoTime() : requestedAtNs;
                boolean reset = runResets(resourceResets) & runResets(captureResets);
                enqueueClear(queue, root, this, deleted -> result.complete(reset && deleted));
            }
        }

        private static void enqueueClear(ExecutorService executor, File directory,
                                         Session active, ClearResult result) {
            try {
                executor.execute(() -> {
                    boolean success;
                    try {
                        if (active == null) {
                            success = deleteReplayFiles(directory, true);
                        } else {
                            synchronized (active.filesLock) {
                                active.readGeneration++;
                                success = deleteReplayFiles(directory, true);
                            }
                        }
                    } catch (RuntimeException failure) {
                        success = false;
                    } finally {
                        // Only a clear after shutdown acquired its own queue reference.
                        if (active == null) releaseQueue();
                    }
                    result.complete(success);
                });
            } catch (RejectedExecutionException rejected) {
                if (active == null) releaseQueue();
                result.complete(false);
            }
        }

        private synchronized void maintainIfDue() {
            if (!closed && System.currentTimeMillis() - lastMaintenance >= FilePersistenceConfig.CLEANUP_FREQUENCY_THRESHOLD_MS) {
                lastMaintenance = System.currentTimeMillis();
                queue.execute(this::reconcile);
            }
        }

        private synchronized void scheduleDiscardRetry() {
            if (closed || discardRetryScheduled) return;
            discardRetryScheduled = true;
            queue.schedule(() -> {
                discardRetryScheduled = false;
                // A replacement instance can already own this directory.
                if (!closed && discardRequired) reconcile();
            }, 5, TimeUnit.SECONDS);
        }

        private void reconcile() {
            synchronized (filesLock) {
                readGeneration++;
                // A close immediately following revocation must not skip the queued deletion.
                if (discardRequired) {
                    boolean discarded;
                    try {
                        discarded = deleteReplayFiles(root, false);
                        // A completed check, including a retry, puts earlier clears behind us.
                        // Already authorized uploads can proceed while pending deletion retries.
                        storageReady = true;
                    } catch (RuntimeException unavailable) {
                        discarded = false;
                    }
                    if (closed) return;
                    if (!discarded) {
                        scheduleDiscardRetry();
                        return;
                    }
                    // Never promote a previous session's pending files.
                    discardRequired = false;
                    return;
                }
                if (!canMigrate()) return;
                for (boolean resources : new boolean[]{true, false}) {
                    maintainPending(this, pending(resources), granted(resources), false);
                    if (canPromote()) {
                        maintainPending(this, pendingError(resources), rolling(resources), true);
                    }
                }
            }
        }

        File granted(boolean resources) {
            return new File(root, resources ? SessionReplayConstants.PATH_SESSION_REPLAY_RESOURCE
                    : SessionReplayConstants.PATH_SESSION_REPLAY);
        }

        File pending(boolean resources) {
            return new File(root, resources ? PENDING_RESOURCES : PENDING_RECORDS);
        }

        File rolling(boolean resources) {
            return new File(root, resources ? SessionReplayConstants.PATH_SESSION_REPLAY_ERROR_RESOURCE_SAMPLED
                    : SessionReplayConstants.PATH_SESSION_REPLAY_ERROR_SAMPLED);
        }

        File pendingError(boolean resources) {
            return new File(root, resources ? PENDING_ERROR_RESOURCES : PENDING_ERROR_RECORDS);
        }

        // Error selection may move pending files within pending storage only.
        synchronized boolean canMigrate() {
            return !closed && !discardRequired && consent != SessionReplayTrackingConsent.NOT_GRANTED;
        }

        private synchronized boolean canPromote() {
            return !closed && !discardRequired && consent == SessionReplayTrackingConsent.GRANTED;
        }
    }

    private static void maintainPending(Session session, File source, File directory, boolean error) {
        File[] files = source.listFiles();
        if (files == null) return;
        long cutoff = System.currentTimeMillis() - FilePersistenceConfig.OLD_FILE_THRESHOLD;
        for (File file : files) {
            if (!session.canMigrate()) return;
            if (!file.isFile() || file.getName().endsWith("_metadata")) continue;
            if (!error && file.lastModified() < cutoff) {
                deleteTree(file);
                deleteTree(new File(file.getPath() + "_metadata"));
            } else if (session.canPromote()) {
                if (!directory.isDirectory() && !directory.mkdirs()) return;
                File target = new File(directory, file.getName());
                if (target.exists()) continue;
                File metadata = new File(file.getPath() + "_metadata");
                File targetMetadata = new File(target.getPath() + "_metadata");
                if (!metadata.exists() || metadata.renameTo(targetMetadata)) {
                    if (!session.canPromote() || !file.renameTo(target)) {
                        if (targetMetadata.exists()) targetMetadata.renameTo(metadata);
                    }
                }
            }
        }
    }

    private static boolean deleteReplayFiles(File directory, boolean includeGranted) {
        if (!directory.exists()) return isConfirmedMissing(directory);
        if (!directory.canExecute()) return false;
        String[] names = directory.list();
        if (names == null) {
            // Explicit clear still requires a complete listing. Consent cleanup only needs
            // the four known pending paths, which can remain accessible by name.
            if (includeGranted || !directory.isDirectory()) return false;
            return discardPendingPath(new File(directory, PENDING_RECORDS))
                    & discardPendingPath(new File(directory, PENDING_RESOURCES))
                    & discardPendingPath(new File(directory, PENDING_ERROR_RECORDS))
                    & discardPendingPath(new File(directory, PENDING_ERROR_RESOURCES));
        }
        boolean cleared = true;
        for (String name : names) {
            switch (name) {
                case SessionReplayConstants.PATH_SESSION_REPLAY_ERROR_SAMPLED:
                case SessionReplayConstants.PATH_SESSION_REPLAY_ERROR_RESOURCE_SAMPLED:
                case SessionReplayConstants.PATH_SESSION_REPLAY:
                case SessionReplayConstants.PATH_SESSION_REPLAY_RESOURCE:
                    if (includeGranted) cleared &= deleteTree(new File(directory, name));
                    break;
                case PENDING_RECORDS:
                case PENDING_RESOURCES:
                case PENDING_ERROR_RECORDS:
                case PENDING_ERROR_RESOURCES:
                    cleared &= deleteTree(new File(directory, name));
                    break;
            }
        }
        return cleared;
    }

    private static boolean discardPendingPath(File path) {
        if (path.exists()) return deleteTree(path);
        // Without a parent listing, only ENOENT confirms this path is absent.
        try {
            Os.lstat(path.getPath());
            return false;
        } catch (ErrnoException failure) {
            return failure.errno == OsConstants.ENOENT;
        }
    }

    // exists() also returns false when an ancestor denies access. Confirm absence
    // in the nearest accessible parent before reporting a successful clear.
    private static boolean isConfirmedMissing(File file) {
        File parent = file.getParentFile();
        if (parent == null) return false;
        if (!parent.exists()) return isConfirmedMissing(parent);
        if (!parent.canExecute()) return false;
        String[] names = parent.list();
        if (names == null) return false;
        for (String name : names) if (name.equals(file.getName())) return false;
        return true;
    }

    private static boolean deleteTree(File file) {
        if (!file.exists()) return isConfirmedMissing(file);
        boolean cleared = true;
        if (file.isDirectory()) {
            File[] children = file.listFiles();
            if (children == null) return false;
            for (File child : children) cleared &= deleteTree(child);
        }
        return file.delete() && cleared;
    }

    static final EventBatchWriter REJECTED_WRITE = new EventBatchWriter() {
        @Override public byte[] currentMetadata() { return null; }
        @Override public boolean write(RawBatchEvent event, byte[] metadata, EventType type) { return false; }
    };

    @Override
    public void writeCurrentBatch(SessionReplayContext sdkContext, boolean forceNewBatch,
                                  EventBatchWriterCallback callback) {
        long submittedAtNs = System.nanoTime();
        TrackingConsent sampling = samplingProvider.getConsent();
        Runnable write = () -> {
            synchronized (filesLock) {
                // A queued append may predate clear even though it runs ahead of deletion.
                callback.callBack(session != null && session.predatesClear(submittedAtNs)
                        ? REJECTED_WRITE : selectWriter(sampling, forceNewBatch));
            }
        };
        if (ExecutorUtils.submitSafe(executorService, "Replay data write", internalLogger, write) == null) {
            callback.callBack(REJECTED_WRITE);
        }
    }

    // Called under filesLock. Sampling belongs to the submitted item, consent to this selection.
    private EventBatchWriter selectWriter(TrackingConsent sampling, boolean forceNewBatch) {
        if (session == null) {
            switch (sampling) {
                case GRANTED: return fileWriter(grantedOrchestrator, forceNewBatch);
                case SAMPLED_ON_ERROR_SESSION: return fileWriter(errorSessionOrchestrator, forceNewBatch);
                case PENDING: return fileWriter(pendingOrchestrator, forceNewBatch);
                default: return REJECTED_WRITE;
            }
        }
        // Retry incomplete deletion before allowing another write.
        if (session.discardRequired && !session.closed
                && session.consent != SessionReplayTrackingConsent.NOT_GRANTED) {
            session.reconcile();
        }
        SessionReplayTrackingConsent permission = session.consent;
        if (permission == SessionReplayTrackingConsent.NOT_GRANTED
                || session.discardRequired || session.closed) {
            return REJECTED_WRITE;
        }

        boolean pending = permission == SessionReplayTrackingConsent.PENDING;
        FileOrchestrator destination;
        if (sampling == TrackingConsent.GRANTED) {
            destination = pending ? pendingOrchestrator : grantedOrchestrator;
        } else if (sampling == TrackingConsent.SAMPLED_ON_ERROR_SESSION) {
            destination = pending ? pendingErrorOrchestrator : errorSessionOrchestrator;
        } else {
            return REJECTED_WRITE;
        }

        return fileWriter(destination, forceNewBatch);
    }

    private EventBatchWriter fileWriter(FileOrchestrator destination, boolean forceNewBatch) {
        if (destination == null) return REJECTED_WRITE;
        File file = destination.getWritableFile(forceNewBatch);
        if (file == null || (session != null && session.closed)) return REJECTED_WRITE;

        FileEventBatchWriter writer = new FileEventBatchWriter(file, destination.getMetadataFile(file),
                batchEventsReaderWriter, batchMetadataReaderWriter, filePersistenceConfig, internalLogger);
        if (session == null) return writer;
        return new EventBatchWriter() {
            @Override
            public byte[] currentMetadata() {
                return writer.currentMetadata();
            }

            @Override
            public boolean write(RawBatchEvent event, byte[] metadata, EventType type) {
                return !session.closed && writer.write(event, metadata, type);
            }
        };
    }

    @Override
    public BatchData readNextBatch() {
        return readNextBatch(null);
    }

    BatchData readNextBatch(BatchFileOrchestrator.ReadWindow window) {
        synchronized (filesLock) {
            if (session == null) return readAuthorizedBatch(null);
            session.maintainIfDue();
            return session.canUpload() ? readAuthorizedBatch(window) : null;
        }
    }

    private BatchData readAuthorizedBatch(BatchFileOrchestrator.ReadWindow window) {
        File batchFile;
        File metaFile;
        synchronized (lockedBatches) {
            Set<File> locked = getLockedBatchFiles();
            batchFile = window != null && grantedOrchestrator instanceof BatchFileOrchestrator
                    ? ((BatchFileOrchestrator) grantedOrchestrator).getReadableFile(locked, window, session.readGeneration)
                    : grantedOrchestrator.getReadableFile(locked);
            if (batchFile == null) return null;
            metaFile = grantedOrchestrator.getMetadataFile(batchFile);
            lockedBatches.add(new Batch(batchFile, metaFile));
        }

        BatchId batchId = BatchId.fromFile(batchFile);
        byte[] batchMetadata = (metaFile != null && metaFile.exists())
                ? batchMetadataReaderWriter.readData(metaFile)
                : null;
        List<RawBatchEvent> batchData = batchEventsReaderWriter.readData(batchFile);

        if(DiagnosticsBridge.enabled()) DiagnosticsBridge.batch("replay",batchData.size(),batchFile.length(),
                Math.max(0,System.currentTimeMillis()-batchFile.lastModified()),"file_last_modified");
        return new BatchData(batchId, batchData, batchMetadata);
    }

    @Override
    public void confirmBatchRead(BatchId batchId, RemovalReason removalReason, boolean deleteBatch) {
        Batch batch = null;
        synchronized (lockedBatches) {
            for (Batch b : lockedBatches) {
                if (batchId.matchesFile(b.file)) {
                    batch = b;
                    break;
                }
            }
        }

        if (batch == null) return;

        if (!deleteBatch) DiagnosticsBridge.record("retry", "replay", 1, -1, "batch_retained");
        if (deleteBatch) {
            deleteBatch(batch, removalReason);
        }
        synchronized (lockedBatches) {
            lockedBatches.remove(batch);
        }
    }

    @Override
    public void dropAll() {
        ExecutorUtils.submitSafe(executorService, "ConsentAwareStorage.dropAll", internalLogger, new Runnable() {
            @Override
            public void run() {
                synchronized (lockedBatches) {

                    for (Batch batch : lockedBatches) {
                        deleteBatch(batch, new RemovalReason.Flushed());
                    }
                    lockedBatches.clear();
                }
                for (FileOrchestrator orchestrator : new FileOrchestrator[]{
                        pendingOrchestrator, grantedOrchestrator, pendingErrorOrchestrator, errorSessionOrchestrator}) {
                    if (orchestrator == null) continue;
                    for (File file : orchestrator.getAllFiles()) {
                        File metaFile = orchestrator.getMetadataFile(file);
                        deleteBatch(file, metaFile, new RemovalReason.Flushed());
                    }
                }
            }
        });
    }

    private void deleteBatch(Batch batch, RemovalReason reason) {
        deleteBatch(batch.getFile(), batch.getMetaFile(), reason);
    }

    private void deleteBatch(File batchFile, File metaFile, RemovalReason reason) {
        deleteBatchFile(batchFile, reason);
        if (metaFile != null && existsSafe(metaFile, internalLogger)) {
            deleteBatchMetadataFile(metaFile);
        }
    }

    private void deleteBatchFile(File batchFile, RemovalReason reason) {
        long observedBytes = DiagnosticsBridge.enabled() ? batchFile.length() : -1;
        boolean result = fileMover.delete(batchFile);
        if (result) {
            DiagnosticsBridge.record("storage_remove", "replay", 1, observedBytes, reason.getClass().getSimpleName());
            metricsDispatcher.sendBatchDeletedMetric(batchFile, reason);
        } else {
            internalLogger.w(TAG, String.format(Locale.US, WARNING_DELETE_FAILED, batchFile.getPath()));
        }
    }

    private void deleteBatchMetadataFile(File metadataFile) {
        boolean result = fileMover.delete(metadataFile);
        if (!result) {
            internalLogger.w(TAG, String.format(Locale.US, WARNING_DELETE_FAILED, metadataFile.getPath()));
        }
    }

    private Set<File> getLockedBatchFiles() {
        Set<File> files = new HashSet<>();
        for (Batch batch : lockedBatches) {
            files.add(batch.getFile());
        }
        return files;
    }

    private static class Batch {
        private final File file;
        private final File metaFile;

        Batch(File file, File metaFile) {
            this.file = file;
            this.metaFile = metaFile;
        }

        public File getFile() {
            return file;
        }

        public File getMetaFile() {
            return metaFile;
        }
    }

    private static final String WARNING_DELETE_FAILED = "Unable to delete file: %s";
}
