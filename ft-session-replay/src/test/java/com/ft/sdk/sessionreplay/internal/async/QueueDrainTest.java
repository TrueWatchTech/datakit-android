package com.ft.sdk.sessionreplay.internal.async;

import com.ft.sdk.sessionreplay.internal.processor.RecordedDataProcessor;
import com.ft.sdk.sessionreplay.internal.processor.RumContextDataHandler;
import com.ft.sdk.sessionreplay.internal.recorder.Node;
import com.ft.sdk.sessionreplay.internal.recorder.mapper.QueueStatusCallback;
import com.ft.sdk.sessionreplay.model.ViewEndRecord;
import com.ft.sdk.sessionreplay.utils.NoOpInternalLogger;
import com.ft.sdk.sessionreplay.utils.SessionReplayRumContext;

import org.junit.After;
import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Queue;
import java.util.concurrent.*;

import static org.junit.Assert.*;

public class QueueDrainTest {
    private final Queue<RecordedDataQueueItem> queue = new ConcurrentLinkedQueue<>();
    private final List<String> processed = new ArrayList<>();
    private final CountDownLatch entered = new CountDownLatch(1);
    private final CountDownLatch release = new CountDownLatch(1);
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private boolean block;
    private boolean fail;
    private RecordedDataQueueHandler handler;

    private static final class HeldExecutor extends ThreadPoolExecutor {
        boolean reject;
        Runnable beforeSubmit;
        boolean runInline;
        HeldExecutor() {
            super(1, 1, 0, TimeUnit.SECONDS, new LinkedBlockingQueue<>());
        }
        @Override public void execute(Runnable task) {
            if (beforeSubmit != null) beforeSubmit.run();
            if (reject) throw new RejectedExecutionException();
            if (runInline) {
                runInline = false;
                task.run();
                return;
            }
            getQueue().add(task);
        }
        void runOne() { getQueue().remove().run(); }
    }

    @After public void cleanup() {
        release.countDown();
        worker.shutdownNow();
    }

    private void init(ExecutorService executor) {
        RecordedDataProcessor processor = new RecordedDataProcessor(null, null, null, r -> {}, null, false, null) {
            @Override public void processScreenSnapshots(SnapshotRecordedDataQueueItem item) {
                assertFalse(Thread.holdsLock(handler));
                if (block) {
                    entered.countDown();
                    try {
                        assertTrue(release.await(5, TimeUnit.SECONDS));
                    } catch (InterruptedException e) {
                        throw new AssertionError(e);
                    }
                }
                processed.add("frame");
            }
            @Override public void processViewEnd(ViewEndRecordedDataQueueItem item) {
                processed.add("end");
            }
            @Override public void processTouchEventsRecords(TouchEventRecordedDataQueueItem item) {
                processed.add("touch");
            }
            @Override public void processResources(ResourceRecordedDataQueueItem item) {
                if (fail) throw new IllegalStateException("writer failure");
                processed.add("image");
                item.onWriteFinished(true);
            }
        };
        RumContextDataHandler context = new RumContextDataHandler(
                () -> new SessionReplayRumContext("app", "session", "view"), () -> 100L, null);
        handler = new RecordedDataQueueHandler(processor, context, new NoOpInternalLogger(), executor, queue);
    }

    private SnapshotRecordedDataQueueItem frame() {
        SnapshotRecordedDataQueueItem item = handler.addSnapshotItem(null);
        item.setNodes(Collections.singletonList(new Node(null, null, null)));
        return item;
    }

    @Test public void completionBurstPostsOneDrainAndUnfinishedHeadDoesNotSpin() {
        HeldExecutor executor = new HeldExecutor();
        init(executor);
        SnapshotRecordedDataQueueItem item = frame();
        RecordedDataQueueRefs refs = new RecordedDataQueueRefs(handler);
        refs.setRecordedDataQueueItem(item);
        QueueStatusCallback status = new QueueStatusCallback(refs);
        for (int i = 0; i < 160; i++) status.jobStarted();
        for (int i = 0; i < 159; i++) status.jobFinished();
        assertEquals(1, executor.getQueue().size());
        executor.runOne();
        assertTrue(processed.isEmpty());
        assertTrue(executor.getQueue().isEmpty());
        status.jobFinished();
        executor.runOne();
        assertTrue(processed.isEmpty());
        item.setFinishedTraversal(true);
        handler.tryToConsumeItems();
        executor.runOne();
        assertEquals(Collections.singletonList("frame"), processed);
        assertTrue(executor.getQueue().isEmpty());
    }

    @Test public void busyProcessorAllowsAdmissionAndPreservesPauseBoundary() throws Exception {
        block = true;
        init(worker);
        frame().setFinishedTraversal(true);
        handler.tryToConsumeItems();
        try {
            assertTrue(entered.await(3, TimeUnit.SECONDS));
            assertNotNull(handler.addTouchEventItem(Collections.singletonList(new ViewEndRecord(10L, null))));
            handler.pauseRecordingAndCloseCurrentView(42);
            assertNull(handler.addSnapshotItem(null));
            handler.resumeRecording();
            frame().setFinishedTraversal(true);
            handler.tryToConsumeItems();
        } finally {
            release.countDown();
        }
        worker.submit(() -> {}).get(3, TimeUnit.SECONDS);
        assertEquals(Arrays.asList("frame", "touch", "end", "frame"), processed);
    }

    @Test public void threadCreationFailureAllowsNextNotificationToDrain() {
        OutOfMemoryError failure = new OutOfMemoryError("thread creation failed");
        assertRecoverableSubmission(failure, () -> { throw failure; });
    }

    @Test public void runtimeSubmissionFailureAllowsNextNotificationToDrain() {
        IllegalStateException failure = new IllegalStateException("submission failed");
        assertRecoverableSubmission(failure, () -> { throw failure; });
    }

    private void assertRecoverableSubmission(Throwable failure, Runnable beforeSubmit) {
        HeldExecutor executor = new HeldExecutor();
        init(executor);
        frame().setFinishedTraversal(true);
        executor.beforeSubmit = beforeSubmit;
        assertSame(failure, assertThrows(failure.getClass(), handler::tryToConsumeItems));
        assertTrue(executor.getQueue().isEmpty());
        executor.beforeSubmit = null;
        handler.pauseRecordingAndCloseCurrentView(42);
        handler.tryToConsumeItems();
        assertEquals(1, executor.getQueue().size());
        executor.runOne();
        assertEquals(Arrays.asList("frame", "end"), processed);
        assertTrue(queue.isEmpty());
    }

    @Test public void inlineFailureDoesNotDisarmTheReplacementDrain() {
        HeldExecutor executor = new HeldExecutor();
        init(executor);
        assertNotNull(handler.addResourceItem("a", new byte[]{1}));
        frame().setFinishedTraversal(true);
        fail = true;
        executor.runInline = true;
        assertThrows(IllegalStateException.class, handler::tryToConsumeItems);
        handler.tryToConsumeItems();
        assertEquals(1, executor.getQueue().size());
        executor.runOne();
        assertEquals(Collections.singletonList("frame"), processed);
    }

    @Test public void rejectedSubmissionAndWriterFailureCanRetryWithoutLosingNextItem() {
        HeldExecutor executor = new HeldExecutor();
        init(executor);
        assertNotNull(handler.addResourceItem("a", new byte[]{1}));
        executor.reject = true;
        handler.tryToConsumeItems();
        assertTrue(executor.getQueue().isEmpty());
        executor.reject = false;
        fail = true;
        handler.tryToConsumeItems();
        frame().setFinishedTraversal(true);
        handler.tryToConsumeItems();
        assertThrows(IllegalStateException.class, executor::runOne);
        fail = false;
        assertNotNull(handler.addResourceItem("a", new byte[]{1}));
        handler.tryToConsumeItems();
        executor.runOne();
        assertEquals(Arrays.asList("frame", "image"), processed);
        assertTrue(executor.getQueue().isEmpty());
    }

    @Test public void invalidAndExpiredItemsDoNotBlockViewEndOrLeakResourceReservations() {
        HeldExecutor executor = new HeldExecutor();
        init(executor);
        handler.addSnapshotItem(null).setFinishedTraversal(true);
        List<Boolean> completions = new ArrayList<>();
        queue.add(new ResourceRecordedDataQueueItem(null, "id", new byte[]{1}, completions::add) {
            @Override public Long getCreationTimeStampInNs() {
                return super.getCreationTimeStampInNs() - RecordedDataQueueHandler.MAX_DELAY_NS - 1;
            }
        });
        handler.pauseRecordingAndCloseCurrentView(5);
        executor.runOne();
        assertEquals(Collections.singletonList(false), completions);
        assertEquals(Collections.singletonList("end"), processed);
    }

    @Test public void stopDropsWaitingWorkAndDoesNotCleanUpBeforeActiveProcessorFinishes() throws Exception {
        block = true;
        init(worker);
        CountDownLatch cleaned = new CountDownLatch(1);
        CountDownLatch cancelled = new CountDownLatch(1);
        handler.registerBitmapCleanup(() -> {}, cleaned::countDown);
        frame().setFinishedTraversal(true);
        queue.add(new ResourceRecordedDataQueueItem(null, "id", new byte[]{1}, ok -> {
            if (!ok) cancelled.countDown();
        }));
        handler.tryToConsumeItems();
        assertTrue(entered.await(3, TimeUnit.SECONDS));
        Thread stop = new Thread(handler::clearAndStopProcessingQueue);
        stop.start();
        try {
            assertTrue(cancelled.await(3, TimeUnit.SECONDS));
            assertEquals(1, cleaned.getCount());
            assertNull(handler.addSnapshotItem(null));
        } finally {
            release.countDown();
            stop.join(3000);
        }
        assertFalse(stop.isAlive());
        assertEquals(0, cleaned.getCount());
        assertEquals(Collections.singletonList("frame"), processed);
    }

    @Test public void queuedDrainCannotReviveStoppedWork() {
        HeldExecutor executor = new HeldExecutor();
        init(executor);
        frame().setFinishedTraversal(true);
        List<Boolean> completions = new ArrayList<>();
        queue.add(new ResourceRecordedDataQueueItem(null, "id", new byte[]{1}, completions::add));
        handler.tryToConsumeItems();
        Runnable task = executor.getQueue().remove();
        handler.clearAndStopProcessingQueue();
        task.run();
        assertTrue(processed.isEmpty());
        assertEquals(Collections.singletonList(false), completions);
        assertNull(handler.addSnapshotItem(null));
    }
}
