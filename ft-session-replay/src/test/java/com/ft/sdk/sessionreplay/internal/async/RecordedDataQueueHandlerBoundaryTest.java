package com.ft.sdk.sessionreplay.internal.async;

import com.ft.sdk.sessionreplay.SessionReplayTrackingConsent;
import com.ft.sdk.sessionreplay.internal.processor.RecordedDataProcessor;
import com.ft.sdk.sessionreplay.internal.processor.RumContextDataHandler;
import com.ft.sdk.sessionreplay.internal.storage.ConsentAwareStorage.Session;
import com.ft.sdk.sessionreplay.internal.recorder.Node;
import com.ft.sdk.sessionreplay.utils.NoOpInternalLogger;
import com.ft.sdk.sessionreplay.utils.SessionReplayRumContext;

import org.junit.After;
import org.junit.Test;
import org.junit.Rule;
import org.junit.rules.TemporaryFolder;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

public class RecordedDataQueueHandlerBoundaryTest {

    private final Session session =
            new Session(SessionReplayTrackingConsent.GRANTED);
    private final List<ExecutorService> executors = new ArrayList<>();

    @Rule public final TemporaryFolder folder = new TemporaryFolder();

    @Test
    public void clearInvalidatesOldSnapshotResourcesAndStopRunsCleanup() throws Exception {
        session.start(folder.newFolder());
        RecordedDataQueueHandler handler = newHandler(new ConcurrentLinkedQueue<>());
        CountDownLatch invalidated = new CountDownLatch(1);
        CountDownLatch cleared = new CountDownLatch(1);
        CountDownLatch stopped = new CountDownLatch(1);
        handler.registerBitmapCleanup(invalidated::countDown, stopped::countDown);
        SnapshotRecordedDataQueueItem previous = handler.addSnapshotItem(null);
        session.clear(success -> cleared.countDown());
        assertTrue(cleared.await(5, TimeUnit.SECONDS));
        assertEquals(0, invalidated.getCount());
        assertNull(handler.addResourceItem("id", new byte[]{1}, previous.getRecordedQueuedItemContext()));
        SnapshotRecordedDataQueueItem current = handler.addSnapshotItem(null);
        assertNotNull(handler.addResourceItem("id", new byte[]{1}, current.getRecordedQueuedItemContext()));
        assertEquals(1, stopped.getCount());
        handler.clearAndStopProcessingQueue();
        assertEquals(0, stopped.getCount());
    }

    @Test public void snapshotAcceptedAfterClearCallSurvivesDeletion() throws Exception {
        session.start(folder.newFolder());
        RecordedDataQueueHandler handler = newHandler(new ConcurrentLinkedQueue<>());
        CountDownLatch release = new CountDownLatch(1);
        java.util.concurrent.Future<Boolean> held = session.executor().submit(() -> release.await(5, TimeUnit.SECONDS));
        CountDownLatch cleared = new CountDownLatch(1);
        SnapshotRecordedDataQueueItem current;
        try {
            session.clear(success -> cleared.countDown());
            current = handler.addSnapshotItem(null);
        } finally {
            release.countDown();
        }
        assertTrue(held.get(5, TimeUnit.SECONDS));
        assertTrue(cleared.await(5, TimeUnit.SECONDS));
        assertNotNull(handler.addResourceItem("new", new byte[]{1}, current.getRecordedQueuedItemContext()));
    }

    @Test public void regrantKeepsSnapshotWhoseImageHasNotReachedWriter() throws Exception {
        session.start(folder.newFolder());
        RecordedDataQueueHandler handler = newHandler(new ConcurrentLinkedQueue<>());
        CountDownLatch cancelled = new CountDownLatch(1);
        handler.registerBitmapCleanup(cancelled::countDown, () -> {});
        session.setConsent(SessionReplayTrackingConsent.PENDING);
        session.executor().submit(() -> {}).get(5, TimeUnit.SECONDS);
        SnapshotRecordedDataQueueItem current = handler.addSnapshotItem(null);
        session.setConsent(SessionReplayTrackingConsent.NOT_GRANTED);
        session.setConsent(SessionReplayTrackingConsent.GRANTED);
        session.executor().submit(() -> {}).get(5, TimeUnit.SECONDS);
        assertEquals(1, cancelled.getCount());
        assertNotNull(handler.addResourceItem("new", new byte[]{1}, current.getRecordedQueuedItemContext()));
    }

    @After
    public void tearDown() {
        session.close();
        for (ExecutorService executor : executors) {
            executor.shutdownNow();
        }
    }

    @Test
    public void pauseBoundaryKeepsAcceptedSnapshotBeforeViewEndAndRejectsLaterSnapshots() {
        ConcurrentLinkedQueue<RecordedDataQueueItem> queue = new ConcurrentLinkedQueue<>();
        RecordedDataQueueHandler handler = newHandler(queue);

        SnapshotRecordedDataQueueItem accepted = handler.addSnapshotItem(null);
        assertNotNull(accepted);

        handler.pauseRecordingAndCloseCurrentView(1234L);

        assertNull(handler.addSnapshotItem(null));
        assertNotNull(handler.addResourceItem(
                "accepted-snapshot-resource",
                new byte[]{1},
                accepted.getRecordedQueuedItemContext()
        ));
        assertEquals(3, queue.size());
        assertSame(accepted, queue.poll());
        RecordedDataQueueItem boundary = queue.poll();
        assertTrue(boundary instanceof ViewEndRecordedDataQueueItem);
        assertEquals(1234L, ((ViewEndRecordedDataQueueItem) boundary).getTimestamp());
        assertTrue(queue.poll() instanceof ResourceRecordedDataQueueItem);
    }

    @Test
    public void repeatedPauseAddsOneBoundaryAndResumeAcceptsAForcedNativeSnapshot() {
        ConcurrentLinkedQueue<RecordedDataQueueItem> queue = new ConcurrentLinkedQueue<>();
        RecordedDataQueueHandler handler = newHandler(queue);

        assertNotNull(handler.addSnapshotItem(null));
        handler.pauseRecordingAndCloseCurrentView(1234L);
        handler.pauseRecordingAndCloseCurrentView(2345L);

        assertEquals(2, queue.size());
        assertNull(handler.addSnapshotItem(null));

        handler.forceFullSnapshot();
        handler.resumeRecording();

        assertNotNull(handler.addSnapshotItem(null));
        assertEquals(3, queue.size());
    }

    @Test
    public void denialAllowsNewInputAndPreviouslyCapturedImageConversion() {
        RecordedDataQueueHandler handler = newHandler(new ConcurrentLinkedQueue<>());
        SnapshotRecordedDataQueueItem snapshot = handler.addSnapshotItem(null);
        session.setConsent(SessionReplayTrackingConsent.NOT_GRANTED);
        assertNotNull(handler.addSnapshotItem(null));
        assertNotNull(handler.addTouchEventItem(java.util.Collections.emptyList()));
        assertNotNull(handler.addResourceItem("new", new byte[]{2}));
        // Conversion is complete, but the file queue has not selected its Writer yet.
        assertNotNull(handler.addResourceItem("captured", new byte[]{1}, snapshot.getRecordedQueuedItemContext()));
        session.close();
        assertNull(handler.addResourceItem("closed", new byte[]{1}, snapshot.getRecordedQueuedItemContext()));
    }

    @Test
    public void closedInstanceRejectsNewWork() {
        RecordedDataQueueHandler handler = newHandler(new ConcurrentLinkedQueue<>());
        assertNotNull(handler.addSnapshotItem(null));
        session.close();
        assertNull(handler.addSnapshotItem(null));
        assertNull(handler.addResourceItem("closed", new byte[]{1}));
    }

    @Test public void clearDuringProcessingRejectsOldWriteAndKeepsNewCompletion() throws Exception {
        session.start(folder.newFolder());
        ExecutorService consumer = Executors.newSingleThreadExecutor();
        executors.add(consumer);
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        List<Long> writes = new ArrayList<>();
        RecordedDataProcessor processor = new RecordedDataProcessor(null, null, null, r -> {}, null, false, null) {
            @Override public Session captureSession() { return session; }
            @Override public void processScreenSnapshots(SnapshotRecordedDataQueueItem item) {
                entered.countDown();
                try {
                    assertTrue(release.await(5, TimeUnit.SECONDS));
                } catch (InterruptedException e) {
                    throw new AssertionError(e);
                }
                // Same handoff used by SessionReplayRecordWriter.
                session.submitCapture(item.getCapturedAtNs(), () -> writes.add(item.getCapturedAtNs()));
            }
        };
        RumContextDataHandler context = new RumContextDataHandler(
                () -> new SessionReplayRumContext("app", "session", "view"), () -> 100L, null);
        RecordedDataQueueHandler handler = new RecordedDataQueueHandler(processor, context,
                new NoOpInternalLogger(), consumer, new ConcurrentLinkedQueue<>());
        SnapshotRecordedDataQueueItem old = handler.addSnapshotItem(null);
        old.setNodes(java.util.Collections.singletonList(new Node(null, null, null)));
        old.setFinishedTraversal(true);
        handler.tryToConsumeItems();
        SnapshotRecordedDataQueueItem fresh;
        try {
            assertTrue(entered.await(3, TimeUnit.SECONDS));
            session.clear(success -> {});
            fresh = handler.addSnapshotItem(null);
            fresh.incrementPendingJobs();
            fresh.setNodes(old.getNodes());
            fresh.setFinishedTraversal(true);
            handler.tryToConsumeItems();
            fresh.decrementPendingJobs();
            handler.tryToConsumeItems();
        } finally {
            release.countDown();
        }
        consumer.submit(() -> {}).get(3, TimeUnit.SECONDS);
        assertEquals(java.util.Collections.singletonList(fresh.getCapturedAtNs()), writes);
    }

    private RecordedDataQueueHandler newHandler(ConcurrentLinkedQueue<RecordedDataQueueItem> queue) {
        ExecutorService executor = Executors.newSingleThreadExecutor();
        executors.add(executor);
        RecordedDataProcessor processor = new RecordedDataProcessor(
                null,
                null,
                null,
                record -> { },
                null,
                false,
                null
        ) {
            @Override public Session captureSession() { return session; }
        };
        RumContextDataHandler contextHandler = new RumContextDataHandler(
                () -> new SessionReplayRumContext("app-id", "session-id", "native-view-id"),
                () -> 42L,
                null
        );
        return new RecordedDataQueueHandler(
                processor,
                contextHandler,
                new NoOpInternalLogger(),
                executor,
                queue
        );
    }
}
