package com.ft.sdk.sessionreplay.internal.async;

import android.util.Log;

import androidx.annotation.MainThread;
import androidx.annotation.VisibleForTesting;
import androidx.annotation.WorkerThread;

import com.ft.sdk.sessionreplay.internal.processor.RecordedDataProcessor;
import com.ft.sdk.sessionreplay.internal.processor.RecordedQueuedItemContext;
import com.ft.sdk.sessionreplay.internal.processor.RumContextDataHandler;
import com.ft.sdk.sessionreplay.internal.storage.ConsentAwareStorage.Session;
import com.ft.sdk.sessionreplay.model.MobileRecord;
import com.ft.sdk.sessionreplay.recorder.SystemInformation;
import com.ft.sdk.sessionreplay.utils.InternalLogger;

import java.util.List;
import java.util.Locale;
import java.util.Queue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.RejectedExecutionException;

public class RecordedDataQueueHandler implements DataQueueHandler {

    private static final String TAG = "RecordedDataQueueHandle";
    private final Session session;
    private final RecordedDataProcessor processor;
    private final RumContextDataHandler rumContextDataHandler;
    private final InternalLogger internalLogger;
    private final ExecutorService executorService;
    private final Queue<RecordedDataQueueItem> recordedDataQueue;
    private volatile ResourceItemQueueDeduplicator resourceItemQueueDeduplicator;
    private Runnable stopBitmaps;
    // Only stop waits for an in-flight processor. Producers never acquire this lock.
    private final Object processingLock = new Object();
    // Guarded by this, together with the queue and the stopped flag.
    private boolean drainScheduled;
    private boolean notifiedWhileScheduled;
    private boolean isStopped;
    private boolean isAcceptingRecordedData = true;

    public RecordedDataQueueHandler(RecordedDataProcessor processor,
                                    RumContextDataHandler rumContextDataHandler,
                                    InternalLogger internalLogger,
                                    ExecutorService executorService,
                                    Queue<RecordedDataQueueItem> recordedDataQueue) {
        this(processor, rumContextDataHandler, internalLogger, executorService, recordedDataQueue,
                new ResourceItemQueueDeduplicator());
    }

    RecordedDataQueueHandler(RecordedDataProcessor processor,
                             RumContextDataHandler rumContextDataHandler,
                             InternalLogger internalLogger,
                             ExecutorService executorService,
                             Queue<RecordedDataQueueItem> recordedDataQueue,
                             ResourceItemQueueDeduplicator resourceItemQueueDeduplicator) {
        this.processor = processor;
        this.rumContextDataHandler = rumContextDataHandler;
        this.internalLogger = internalLogger;
        this.executorService = executorService;
        this.recordedDataQueue = recordedDataQueue;
        this.resourceItemQueueDeduplicator = resourceItemQueueDeduplicator;
        // The processor and its writers belong to this instance across consent changes.
        this.session = processor == null ? null : processor.captureSession();
        if (session != null) {
            session.onResourceDeletion(() -> {
                processor.resetResourceCache();
                this.resourceItemQueueDeduplicator = new ResourceItemQueueDeduplicator();
            });
        }
    }

    @androidx.annotation.RestrictTo(androidx.annotation.RestrictTo.Scope.LIBRARY_GROUP)
    public void registerBitmapCleanup(Runnable invalidate, Runnable stop) {
        if (session != null) session.onClear(invalidate);
        stopBitmaps = stop;
    }

    @Override
    @MainThread
    public void clearAndStopProcessingQueue() {
        synchronized (this) {
            isStopped = true;
            isAcceptingRecordedData = false;
            RecordedDataQueueItem item;
            while ((item = recordedDataQueue.poll()) != null) {
                releaseResourceItem(item);
            }
        }
        // Do not invalidate the processor's resources while it is using a dequeued item.
        synchronized (processingLock) {
            if (stopBitmaps != null) stopBitmaps.run();
            executorService.shutdown();
        }
    }

    @Override
    @MainThread
    public ResourceRecordedDataQueueItem addResourceItem(String identifier, byte[] resourceData) {
        RecordedQueuedItemContext rumContextData = rumContextDataHandler.createActiveRumContextData();
        return addResourceItemWithContext(identifier, resourceData, rumContextData, false);
    }

    @Override
    @MainThread
    public ResourceRecordedDataQueueItem addResourceItem(String identifier,
                                                         byte[] resourceData,
                                                         RecordedQueuedItemContext rumContextData) {
        if (rumContextData == null) {
            return addResourceItem(identifier, resourceData);
        }
        return addResourceItemWithContext(identifier, resourceData, rumContextData, true);
    }

    private synchronized ResourceRecordedDataQueueItem addResourceItemWithContext(
            String identifier,
            byte[] resourceData,
            RecordedQueuedItemContext rumContextData,
            boolean belongsToAcceptedSnapshot) {
        if (isStopped || (!isAcceptingRecordedData && !belongsToAcceptedSnapshot)
                || rumContextData == null) {
            return null;
        }

        // A late completion must only update the index that accepted the image.
        ResourceItemQueueDeduplicator reservations = resourceItemQueueDeduplicator;
        if ((session != null && session.predatesClear(rumContextData.getCapturedAtNs()))
                || resourceData == null || resourceData.length == 0
                || !reservations.shouldQueue(
                identifier,
                rumContextData.getNewRumContext())) {
            return null;
        }

        ResourceRecordedDataQueueItem item = new ResourceRecordedDataQueueItem(
                rumContextData,
                identifier,
                resourceData,
                new ResourceRecordedDataQueueItem.WriteCompletionCallback() {
                    @Override
                    public void onComplete(boolean success) {
                        reservations.onWriteFinished(
                                identifier,
                                rumContextData.getNewRumContext(),
                                success
                        );
                    }
                }
        );

        if (!insertIntoRecordedDataQueue(item)) {
            item.onWriteFinished(false);
            return null;
        }

        return item;
    }

    @Override
    @MainThread
    public TouchEventRecordedDataQueueItem addTouchEventItem(List<MobileRecord> pointerInteractions) {
        return addTouchEventItem(pointerInteractions, System.nanoTime());
    }

    @MainThread
    @androidx.annotation.RestrictTo(androidx.annotation.RestrictTo.Scope.LIBRARY_GROUP)
    public synchronized TouchEventRecordedDataQueueItem addTouchEventItem(
            List<MobileRecord> pointerInteractions, long gestureStartedAtNs) {
        if (isStopped || !isAcceptingRecordedData) {
            return null;
        }
        RecordedQueuedItemContext rumContextData = rumContextDataHandler.createActiveRumContextData();
        // Check after taking the context so its capture time covers any subsequent clear.
        if (rumContextData == null || (session != null && session.predatesClear(gestureStartedAtNs))) {
            return null;
        }

        TouchEventRecordedDataQueueItem item = new TouchEventRecordedDataQueueItem(
                rumContextData,
                pointerInteractions
        );

        return insertIntoRecordedDataQueue(item) ? item : null;
    }

    @Override
    @MainThread
    public synchronized SnapshotRecordedDataQueueItem addSnapshotItem(SystemInformation systemInformation) {
        if (isStopped || !isAcceptingRecordedData) {
            return null;
        }
        RecordedQueuedItemContext rumContextData = rumContextDataHandler.createActiveRumContextData();
        if (rumContextData == null) {
            return null;
        }

        SnapshotRecordedDataQueueItem item = new SnapshotRecordedDataQueueItem(
                rumContextData,
                systemInformation
        );

        return insertIntoRecordedDataQueue(item) ? item : null;
    }

    @Override
    public void tryToConsumeItems() {
        final DrainTask task;
        synchronized (this) {
            if (isStopped || recordedDataQueue.isEmpty()) return;
            if (drainScheduled) {
                notifiedWhileScheduled = true;
                return;
            }
            task = new DrainTask();
            drainScheduled = true;
            notifiedWhileScheduled = false;
        }
        // A direct executor must not run the processor under the producer lock.
        while (true) {
            try {
                executorService.execute(task);
                return;
            } catch (RejectedExecutionException rejected) {
                if (task.started) throw rejected;
                internalLogger.e(TAG, "Unable to schedule recorded data processing: " + rejected);
                synchronized (this) {
                    // A notification may have arrived during submission. Retry only for new work.
                    if (!notifiedWhileScheduled || isStopped || recordedDataQueue.isEmpty()) {
                        drainScheduled = false;
                        return;
                    }
                    notifiedWhileScheduled = false;
                }
            } catch (RuntimeException | Error failure) {
                // An inline processor may already have scheduled a replacement drain.
                // Only undo a submission that failed before the task took ownership.
                if (!task.started) {
                    synchronized (this) {
                        drainScheduled = false;
                    }
                }
                throw failure;
            }
        }
    }

    private final class DrainTask implements Runnable {
        private volatile boolean started;

        @Override
        public void run() {
            started = true;
            triggerProcessingLoop();
        }
    }

    @WorkerThread
    private void triggerProcessingLoop() {
        try {
            while (true) {
                synchronized (processingLock) {
                    RecordedDataQueueItem item;
                    synchronized (this) {
                        item = pollReadyItem();
                        if (item == null) {
                            // The final readiness check and disarming are atomic with respect
                            // to jobFinished. A later notification will schedule a new drain.
                            drainScheduled = false;
                            return;
                        }
                    }
                    processItem(item);
                }
            }
        } catch (RuntimeException | Error failure) {
            synchronized (this) {
                drainScheduled = false;
            }
            // A failing item was already removed. Preserve coalesced work behind it.
            tryToConsumeItems();
            throw failure;
        }
    }

    // Called with the producer lock. An unfinished head blocks later records, including ViewEnd.
    private RecordedDataQueueItem pollReadyItem() {
        while (!isStopped) {
            RecordedDataQueueItem head = recordedDataQueue.peek();
            if (head == null) return null;
            long age = System.nanoTime() - head.getCreationTimeStampInNs();
            if (session != null && session.predatesClear(head.getCapturedAtNs())) {
                // A cancelled frame may still be waiting for an async drawable.
            } else if (!head.isValid()) {
                internalLogger.e(TAG, String.format(ITEM_DROPPED_INVALID_MESSAGE, head.getClass().getSimpleName()));
            } else if (head instanceof ViewEndRecordedDataQueueItem) {
                return recordedDataQueue.poll();
            } else if (age > MAX_DELAY_NS) {
                internalLogger.e(TAG, String.format(Locale.US, ITEM_DROPPED_EXPIRED_MESSAGE, age));
            } else if (head.isReady()) {
                return recordedDataQueue.poll();
            } else {
                return null;
            }
            releaseResourceItem(recordedDataQueue.poll());
        }
        return null;
    }

    @WorkerThread
    private void processItem(RecordedDataQueueItem nextItem) {
        if (session != null && (session.isClosed() || session.predatesClear(nextItem.getCapturedAtNs()))) {
            releaseResourceItem(nextItem);
            return;
        }
        try {
            if (nextItem instanceof SnapshotRecordedDataQueueItem) {
                processor.processScreenSnapshots((SnapshotRecordedDataQueueItem) nextItem);
            } else if (nextItem instanceof TouchEventRecordedDataQueueItem) {
                processor.processTouchEventsRecords((TouchEventRecordedDataQueueItem) nextItem);
            } else if (nextItem instanceof ResourceRecordedDataQueueItem) {
                processor.processResources((ResourceRecordedDataQueueItem) nextItem);
            } else if (nextItem instanceof ViewEndRecordedDataQueueItem) {
                processor.processViewEnd((ViewEndRecordedDataQueueItem) nextItem);
            }
        } catch (RuntimeException exception) {
            releaseResourceItem(nextItem);
            throw exception;
        }
    }

    private boolean insertIntoRecordedDataQueue(RecordedDataQueueItem recordedDataQueueItem) {
        if (session != null && session.isClosed()) return false;
        try {
            return recordedDataQueue.offer(recordedDataQueueItem);
        } catch (Exception e) {
            logAddToQueueException(e);
            return false;
        }
    }

    private void releaseResourceItem(RecordedDataQueueItem item) {
        if (item instanceof ResourceRecordedDataQueueItem) {
            ((ResourceRecordedDataQueueItem) item).onWriteFinished(false);
        }
    }

    public void forceFullSnapshotForLinkView() {
        processor.forceNewNextViewForLinkView();
    }

    public void forceFullSnapshot() {
        processor.forceFullSnapshot();
    }

    /** Stops accepting data from native recorder callbacks that have not started yet. */
    public synchronized void pauseRecording() {
        isAcceptingRecordedData = false;
    }

    /**
     * Atomically stops accepting native records and puts the View boundary behind records that
     * were already accepted. This prevents a queued draw callback from being attributed to the
     * external recorder's RUM View while the main-thread interceptors are being removed.
     */
    public void pauseRecordingAndCloseCurrentView(long timestamp) {
        synchronized (this) {
            if (isStopped || !isAcceptingRecordedData) return;
            isAcceptingRecordedData = false;
            insertIntoRecordedDataQueue(new ViewEndRecordedDataQueueItem(timestamp));
        }
        tryToConsumeItems();
    }

    public synchronized void resumeRecording() {
        if (!isStopped) {
            isAcceptingRecordedData = true;
        }
    }

    private void logAddToQueueException(Exception e) {
        internalLogger.e(TAG, FAILED_TO_ADD_RECORDS_TO_QUEUE_ERROR_MESSAGE + "," + Log.getStackTraceString(e));
    }

    @VisibleForTesting
    static final long MAX_DELAY_NS = 1_000_000_000L; // 1 second in ns

    static final String FAILED_TO_ADD_RECORDS_TO_QUEUE_ERROR_MESSAGE =
            "SR RecordedDataQueueHandler: failed to add records into the queue";

    @VisibleForTesting
    static final String ITEM_DROPPED_INVALID_MESSAGE =
            "SR RecordedDataQueueHandler: dropped item from the queue. isValid=false, type=%s";

    @VisibleForTesting
    static final String ITEM_DROPPED_EXPIRED_MESSAGE =
            "SR RecordedDataQueueHandler: dropped item from the queue. age=%d ns";
}
