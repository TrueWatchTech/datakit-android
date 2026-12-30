package com.ft.sdk.sessionreplay.internal.storage;

import com.ft.sdk.api.TrackingConsentProvider;
import com.ft.sdk.feature.Feature;
import com.ft.sdk.feature.FeatureScope;
import com.ft.sdk.feature.FeatureSdkCore;
import com.ft.sdk.sessionreplay.IUploader;
import com.ft.sdk.sessionreplay.SessionReplayTrackingConsent;
import com.ft.sdk.sessionreplay.SystemInfoProxy;
import com.ft.sdk.sessionreplay.internal.async.RecordedDataQueueHandler;
import com.ft.sdk.sessionreplay.internal.async.ResourceRecordedDataQueueItem;
import com.ft.sdk.sessionreplay.internal.persistence.BatchClosedMetadata;
import com.ft.sdk.sessionreplay.internal.persistence.BatchData;
import com.ft.sdk.sessionreplay.internal.persistence.BatchFileOrchestrator.ReadWindow;
import com.ft.sdk.sessionreplay.internal.persistence.DataUploadConfiguration;
import com.ft.sdk.sessionreplay.internal.persistence.TrackingConsent;
import com.ft.sdk.sessionreplay.internal.persistence.UploadFrequency;
import com.ft.sdk.sessionreplay.internal.processor.EnrichedResource;
import com.ft.sdk.sessionreplay.internal.processor.RecordedDataProcessor;
import com.ft.sdk.sessionreplay.internal.processor.RumContextDataHandler;
import com.ft.sdk.sessionreplay.internal.resources.ResourceDataStoreManager;
import com.ft.sdk.sessionreplay.internal.storage.ConsentAwareStorage.Session;
import com.ft.sdk.sessionreplay.utils.NoOpInternalLogger;
import com.ft.sdk.sessionreplay.utils.SessionReplayRumContext;
import com.ft.sdk.sessionreplay.webview.DataBatcher;
import com.google.gson.JsonObject;

import org.junit.After;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

import java.io.File;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static com.ft.sdk.sessionreplay.SessionReplayTrackingConsent.*;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
public class ReplayConsentStorageTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    private final List<Session> sessions = new ArrayList<>();

    private Session start(File root, SessionReplayTrackingConsent initial) throws Exception {
        Session session = new Session(initial);
        sessions.add(session);
        session.start(root);
        drain(session);
        return session;
    }

    @After
    public void releaseSessions() {
        for (Session session : sessions) session.close();
    }

    @Test public void uploadWindowRechecksConsentTransitionsClearAndClose() throws Exception {
        Session owner = start(temporary.newFolder(), SessionReplayTrackingConsent.GRANTED);
        ConsentAwareStorage store = storage(owner, new TrackingConsentProvider(TrackingConsent.GRANTED), false);
        long now = System.currentTimeMillis();
        write(store, owner, record("app", "one", 1, now, null), true);
        File directory = owner.granted(false);
        File first = new File(directory, Long.toString(now - 40000));
        assertTrue(only(directory).renameTo(first));
        File next = new File(directory, Long.toString(now - 30000));
        java.nio.file.Files.copy(first.toPath(), next.toPath());
        ReadWindow window = new ReadWindow(10);
        BatchData batch = store.readNextBatch(window);
        assertTrue(batch.getId().matchesFile(first));
        store.confirmBatchRead(batch.getId(), new RemovalReason.Flushed(), true);
        // Authorizing older pending data must invalidate the saved ordering.
        owner.setConsent(SessionReplayTrackingConsent.PENDING);
        drain(owner);
        File pending = owner.pending(false);
        assertTrue(pending.isDirectory() || pending.mkdirs());
        File older = new File(pending, Long.toString(now - 50000));
        java.nio.file.Files.copy(next.toPath(), older.toPath());
        owner.setConsent(SessionReplayTrackingConsent.GRANTED);
        drain(owner);
        File promoted = new File(directory, older.getName());
        assertTrue(promoted.exists());
        BatchData resumed = store.readNextBatch(window);
        assertTrue(resumed.getId().matchesFile(promoted));
        store.confirmBatchRead(resumed.getId(), new RemovalReason.Flushed(), true);
        owner.clear(success -> {});
        drain(owner);
        assertNull(store.readNextBatch(window));
        owner.close();
        assertNull(store.readNextBatch(window));
    }

    @Test
    public void incompleteClearReportsFailureAndCanBeRetriedWithoutChangingConsent() throws Exception {
        Session session = start(temporary.newFolder(), SessionReplayTrackingConsent.PENDING);
        File dir = session.granted(false);
        assertTrue(dir.isDirectory() || dir.mkdirs());
        File record = new File(dir, "undeletable");
        assertTrue(record.createNewFile());
        List<Boolean> results = new ArrayList<>();
        assertTrue(dir.setWritable(false, false));
        try {
            session.clear(results::add);
            drain(session);
            assertEquals(Collections.singletonList(false), results);
            assertTrue(record.exists());
        } finally {
            assertTrue(dir.setWritable(true));
        }
        session.clear(results::add);
        drain(session);
        assertEquals(Arrays.asList(false, true), results);
        assertFalse(record.exists());
        ConsentAwareStorage records = storage(session, new TrackingConsentProvider(TrackingConsent.GRANTED), false);
        write(records, session, record("app", "session", 10, 100, null), true);
        assertEquals(1, payloadCount(session.pending(false)));
        assertEquals(0, payloadCount(session.granted(false)));
    }

    @Test
    public void initialDenialKeepsCaptureIndependentOfSampling() throws Exception {
        Session authorization = start(temporary.newFolder(), SessionReplayTrackingConsent.NOT_GRANTED);
        assertFalse(authorization.isClosed());
        assertFalse(authorization.canMigrate());
        TrackingConsentProvider eligible = new TrackingConsentProvider(TrackingConsent.GRANTED);
        delayedWrite(authorization, storage(authorization, eligible, false),
                NOT_GRANTED, record("app", "one", 1, 1234, null), 0);
        authorization.setConsent(SessionReplayTrackingConsent.PENDING);
        drain(authorization);
        assertFalse(authorization.isClosed());
        TrackingConsentProvider sampling = new TrackingConsentProvider(TrackingConsent.NOT_GRANTED);
        ConsentAwareStorage storage = storage(authorization, sampling, false);
        sampling.setConsent(TrackingConsent.SAMPLED_ON_ERROR_SESSION);
        sampling.setConsent(TrackingConsent.GRANTED);
        write(storage, authorization, record("app", "one", 1, System.currentTimeMillis(), null), true);
        assertEquals(1, payloadCount(authorization.pending(false)));
        assertEquals(0, payloadCount(authorization.granted(false)));
    }

    @Test
    public void webViewKeepsRecordsCapturedBeforeAndDuringDenial() throws Exception {
        Session session = start(temporary.newFolder(), SessionReplayTrackingConsent.GRANTED);
        SessionReplayRumContext context = new SessionReplayRumContext("app", "session", "view");
        List<Long> timestamps = new ArrayList<>();
        DataBatcher batcher = new DataBatcher(new NoOpInternalLogger(), 1, 60000, true, false,
                () -> record -> record.getRecords().forEach(item ->
                        timestamps.add(item.toJson().getAsJsonObject().get("timestamp").getAsLong())));
        try {
            batcher.onData(context, "{\"type\":10,\"timestamp\":1}");
            session.setConsent(SessionReplayTrackingConsent.NOT_GRANTED);
            drain(session);
            batcher.onData(context, "{\"type\":11,\"timestamp\":2}");
            session.setConsent(SessionReplayTrackingConsent.GRANTED);
            drain(session);
            batcher.onData(context, "{\"type\":10,\"timestamp\":3}");
            batcher.onData(context, "{\"type\":11,\"timestamp\":4}");
        } finally {
            batcher.shutdown();
        }
        assertEquals(Arrays.asList(1L, 2L, 3L, 4L), timestamps);
    }

    @Test
    public void pendingNormalDataIsUnreadableUntilGrantedAndEarlierGrantsSurviveWithdrawal() throws Exception {
        File root = temporary.newFolder();
        Session authorization = start(root, SessionReplayTrackingConsent.PENDING);
        TrackingConsentProvider sampling = new TrackingConsentProvider(TrackingConsent.GRANTED);
        ConsentAwareStorage storage = storage(authorization, sampling, false);
        long now = System.currentTimeMillis();
        write(storage, authorization, record("app", "one", 1, now, null), true);
        assertEquals(1, payloadCount(authorization.pending(false)));
        assertNull(storage.readNextBatch());

        authorization.setConsent(SessionReplayTrackingConsent.GRANTED);
        drain(authorization);
        assertEquals(0, payloadCount(authorization.pending(false)));
        assertEquals(1, payloadCount(authorization.granted(false)));

        authorization.setConsent(SessionReplayTrackingConsent.PENDING);
        write(storage, authorization, record("app", "one", 2, now, null), true);
        authorization.setConsent(SessionReplayTrackingConsent.NOT_GRANTED);
        drain(authorization);
        assertEquals(0, payloadCount(authorization.pending(false)));
        assertEquals(1, payloadCount(authorization.granted(false)));
        write(storage, authorization, record("app", "one", 3, now, null), false);

        // Make the granted batch readable without sleeping for the writer's reuse interval.
        File[] files = authorization.granted(false).listFiles(File::isFile);
        assertNotNull(files);
        assertEquals(1, files.length);
        assertTrue(files[0].renameTo(new File(authorization.granted(false), Long.toString(now - 30000))));
        BatchData batch = storage.readNextBatch();
        assertNotNull(batch);
        assertEquals(1, batch.getData().size());
        assertArrayEquals(record("app", "one", 1, now, null).getData(), batch.getData().get(0).getData());
        assertNull(storage.readNextBatch());
    }

    @Test
    public void closeImmediatelyAfterRevocationStillDeletesPendingFiles() throws Exception {
        Session session = start(temporary.newFolder(), SessionReplayTrackingConsent.PENDING);
        ConsentAwareStorage storage = storage(session,
                new TrackingConsentProvider(TrackingConsent.GRANTED), false);
        write(storage, session, record("app", "one", 1, System.currentTimeMillis(), null), true);
        assertEquals(1, payloadCount(session.pending(false)));
        CountDownLatch release = new CountDownLatch(1);
        session.executor().execute(() -> {
            try { release.await(5, TimeUnit.SECONDS); }
            catch (InterruptedException e) { Thread.currentThread().interrupt(); }
        });
        session.setConsent(SessionReplayTrackingConsent.NOT_GRANTED);
        session.close();
        release.countDown();
        assertTrue(session.executor().awaitTermination(5, TimeUnit.SECONDS));
        assertFalse(session.pending(false).exists());
    }

    @Test
    public void errorTimelineRoutesFilesByModificationTimeForRecordsAndImages() throws Exception {
        for (boolean images : new boolean[]{false, true}) {
            File root = temporary.newFolder();
            Session session = start(root, SessionReplayTrackingConsent.PENDING);
            ConsentAwareStorage store = storage(session,
                    new TrackingConsentProvider(TrackingConsent.SAMPLED_ON_ERROR_SESSION), images);
            long errorMs = System.currentTimeMillis() / 1000 * 1000 - 2000;
            // Payload timestamps and identifiers do not determine eligibility.
            write(store, session, images ? resource("app", "asset")
                    : record("app", "other", 10, errorMs + 10000, null), true);
            File[] files = session.pendingError(images).listFiles(File::isFile);
            assertNotNull(files);
            assertEquals(1, files.length);
            assertTrue(files[0].setLastModified(errorMs - 1000));
            runUpload(store, root, images, -1);
            assertTrue(files[0].exists());
            assertEquals(0, payloadCount(session.pending(images)));

            runUpload(store, root, images, errorMs * 1_000_000L);
            assertFalse(files[0].exists());
            assertEquals(errorMs - 1000, only(session.pending(images)).lastModified());
            assertEquals(0, payloadCount(session.granted(images)));
            assertNull(store.readNextBatch());

            session.setConsent(SessionReplayTrackingConsent.GRANTED);
            drain(session);
            assertEquals(0, payloadCount(session.pending(images)));
            assertEquals(errorMs - 1000, only(session.granted(images)).lastModified());
        }
    }

    @Test
    public void grantedErrorsKeepStrictTimeBoundaryAndWithdrawalDropsUnapprovedFiles() throws Exception {
        File root = temporary.newFolder();
        Session session = start(root, SessionReplayTrackingConsent.GRANTED);
        ConsentAwareStorage store = storage(session,
                new TrackingConsentProvider(TrackingConsent.SAMPLED_ON_ERROR_SESSION), false);
        long errorMs = System.currentTimeMillis() / 1000 * 1000 - 2000;
        File dir = session.rolling(false);
        assertTrue(dir.isDirectory() || dir.mkdirs());
        long name = System.currentTimeMillis();
        for (int i = -1; i <= 1; i++) {
            File file = new File(dir, String.valueOf(name + i));
            assertTrue(file.createNewFile());
            assertTrue(file.setLastModified(errorMs + i * 1000));
        }
        runUpload(store, root, false, errorMs * 1_000_000L);
        assertTrue(new File(session.granted(false), String.valueOf(name - 1)).exists());
        assertEquals(1, payloadCount(session.granted(false)));
        assertEquals(2, payloadCount(dir));
        session.setConsent(SessionReplayTrackingConsent.PENDING);
        drain(session);
        runUpload(store, root, false, (errorMs + 1000) * 1_000_000L);
        // A previously authorized file stays authorized while new captures are pending.
        assertEquals(0, payloadCount(session.pending(false)));
        assertEquals(1, payloadCount(dir));
        session.setConsent(SessionReplayTrackingConsent.NOT_GRANTED);
        drain(session);
        assertEquals(1, payloadCount(dir));
        assertEquals(0, payloadCount(session.pending(false)));
        assertEquals(2, payloadCount(session.granted(false)));
    }

    private static void runUpload(ConsentAwareStorage store, File root, boolean images, long errorNs) {
        runUpload(store, root, images, errorNs, (context, batch, metadata) -> {
            throw new AssertionError("Fresh and pending batches must not upload");
        });
    }

    private static void runUpload(ConsentAwareStorage store, File root, boolean images, long errorNs,
                                  IUploader uploader) {
        FeatureSdkCore core = (FeatureSdkCore) Proxy.newProxyInstance(FeatureSdkCore.class.getClassLoader(),
                new Class<?>[]{FeatureSdkCore.class}, (proxy, method, args) -> {
                    if ("getErrorTimeLine".equals(method.getName())) return errorNs;
                    throw new AssertionError(method.getName());
                });
        SystemInfoProxy online = new SystemInfoProxy() {
            @Override public boolean isNetworkAvailable() { return true; }
            @Override public boolean isBatteryHealthToSync() { return true; }
        };
        ScheduledThreadPoolExecutor executor = new ScheduledThreadPoolExecutor(1);
        try {
            String name = images ? Feature.SESSION_REPLAY_RESOURCES_FEATURE_NAME : Feature.SESSION_REPLAY_FEATURE_NAME;
            new SessionReplayDataUploadRunnable(core, name, executor, store, uploader,
                    new DataUploadConfiguration(UploadFrequency.FREQUENT, 1), null,
                    new NoOpInternalLogger(), online, root).run();
        } finally {
            executor.shutdownNow();
        }
    }

    @Test
    public void queuedWritesObserveEachConsentChangeInOrder() throws Exception {
        for (boolean images : new boolean[]{false, true}) {
            Session owner = start(temporary.newFolder(), GRANTED);
            ConsentAwareStorage store = storage(owner, new TrackingConsentProvider(TrackingConsent.GRANTED), images);
            RawBatchEvent item = images ? resource("app", "X") : record("app", "A", 10, 100, null);
            List<Boolean> results = new ArrayList<>();
            Runnable submit = () -> store.writeCurrentBatch(null, false,
                    writer -> results.add(writer.write(item, null, EventType.DEFAULT)));
            synchronized (owner.filesLock) {
                submit.run();
                owner.setConsent(NOT_GRANTED);
                submit.run();
                owner.setConsent(GRANTED);
                submit.run();
            }
            drain(owner);
            assertEquals(Arrays.asList(true, false, true), results);
        }
    }

    @Test
    public void pendingWriteBeforeWithdrawalIsDeletedAndClearPreservesCapture() throws Exception {
        File root = temporary.newFolder();
        Session authorization = start(root, SessionReplayTrackingConsent.PENDING);
        ConsentAwareStorage storage = storage(authorization,
                new TrackingConsentProvider(TrackingConsent.GRANTED), false);
        AtomicBoolean admitted = new AtomicBoolean();
        synchronized (authorization.filesLock) {
            storage.writeCurrentBatch(null, false, writer -> admitted.set(writer.write(
                    record("app", "one", 1, System.currentTimeMillis(), null), null, EventType.DEFAULT)));
            authorization.setConsent(NOT_GRANTED);
            authorization.setConsent(GRANTED);
        }
        drain(authorization);
        assertTrue(admitted.get());
        assertEquals(0, payloadCount(authorization.pending(false)));
        assertEquals(0, payloadCount(authorization.granted(false)));

        write(storage, authorization, record("app", "one", 2, System.currentTimeMillis(), null), true);
        assertEquals(1, payloadCount(authorization.granted(false)));
        authorization.clear(success -> {});
        drain(authorization);
        assertFalse(authorization.isClosed());
        assertEquals(0, payloadCount(authorization.granted(false)));
        write(storage, authorization, record("app", "one", 3, System.currentTimeMillis(), null), true);
        assertEquals(1, payloadCount(authorization.granted(false)));
    }

    @Test
    public void clearUsesRememberedDirectoryAndRemovesOnlyReplayFiles() throws Exception {
        File root = temporary.newFolder();
        Session previous = start(root, SessionReplayTrackingConsent.GRANTED);
        File unrelated = new File(root, "rum");
        assertTrue(unrelated.createNewFile());
        File[] paths = {previous.granted(false), previous.granted(true), previous.pending(false),
                previous.pending(true), previous.rolling(false), previous.rolling(true),
                previous.pendingError(false), previous.pendingError(true)};
        for (File path : paths) {
            assertTrue(path.mkdirs() || path.isDirectory());
            assertTrue(new File(path, "sample").createNewFile());
        }
        previous.clear(success -> {});
        drain(previous);
        for (File path : paths) assertFalse(path.exists());
        assertTrue(unrelated.exists());
    }

    @Test
    public void initializationDiscardsPendingIncludingErrorsButPreservesGranted() throws Exception {
        for (SessionReplayTrackingConsent initial : SessionReplayTrackingConsent.values()) {
            File root = temporary.newFolder();
            Session old = start(root, SessionReplayTrackingConsent.GRANTED);
            TrackingConsentProvider sampling = new TrackingConsentProvider(TrackingConsent.GRANTED);
            ConsentAwareStorage records = storage(old, sampling, false);
            ConsentAwareStorage images = storage(old, sampling, true);
            long now = System.currentTimeMillis();
            write(records, old, record("app", "one", 1, now, null), true);
            old.setConsent(SessionReplayTrackingConsent.PENDING);
            write(records, old, record("app", "one", 2, now, null), true);
            write(images, old, resource("app", "waiting"), true);
            sampling.setConsent(TrackingConsent.SAMPLED_ON_ERROR_SESSION);
            write(records, old, record("app", "one", 3, now, "asset"), true);
            write(images, old, resource("app", "asset"), true);
            drain(old);
            assertEquals(1, payloadCount(old.pending(false)));
            assertEquals(1, payloadCount(old.pending(true)));
            assertEquals(1, payloadCount(old.pendingError(false)));
            assertEquals(1, payloadCount(old.pendingError(true)));
            old.close();
            Session fresh = start(root, initial);
            assertFalse(fresh.isClosed());
            assertTrue(old.isClosed());
            fresh.setConsent(SessionReplayTrackingConsent.GRANTED);
            drain(fresh);
            assertEquals(1, payloadCount(fresh.granted(false)));
            assertEquals(0, payloadCount(fresh.granted(true)));
            assertEquals(0, payloadCount(fresh.pending(false)));
            assertEquals(0, payloadCount(fresh.pending(true)));
            assertEquals(0, payloadCount(fresh.rolling(false)));
            assertEquals(0, payloadCount(fresh.rolling(true)));
            write(storage(fresh, sampling, false), fresh, record("app", "two", 4, now, null), true);
            assertEquals(1, payloadCount(fresh.rolling(false)));
            assertEquals(1, payloadCount(fresh.granted(false)));
        }
    }

    private File[] seedPendingDirectories(File root) throws Exception {
        Session old = start(root, PENDING);
        File[] pending = {old.pending(false), old.pending(true), old.pendingError(false), old.pendingError(true)};
        for (File dir : pending) {
            assertTrue(dir.mkdir());
            assertTrue(new File(dir, "123").createNewFile());
        }
        old.close();
        return pending;
    }

    @Test
    public void unlistableCacheStillDiscardsOldPendingDataAndAcceptsNewWrites() throws Exception {
        File root = temporary.newFolder();
        File[] pending = seedPendingDirectories(root);
        File unrelated = new File(root, "ordinary-rum");
        assertTrue(unrelated.createNewFile());
        assertTrue(root.setReadable(false, false));
        try {
            assertNull(root.list());
            assertTrue(root.canExecute());
            Session fresh = start(root, GRANTED);
            for (File dir : pending) assertFalse(dir.exists());
            assertTrue(unrelated.isFile());
            for (boolean images : new boolean[]{false, true}) {
                ConsentAwareStorage store = storage(fresh, new TrackingConsentProvider(TrackingConsent.GRANTED), images);
                write(store, fresh, images ? resource("app", "new") : record("app", "new", 1, 100, null), true);
                assertEquals(1, payloadCount(fresh.granted(images)));
                assertEquals(0, payloadCount(fresh.rolling(images)));
            }
        } finally {
            assertTrue(root.setReadable(true));
        }
    }

    @Test
    @Config(sdk = 21, manifest = Config.NONE)
    public void inaccessiblePendingDataStillBlocksWritesUntilDiscardSucceeds() throws Exception {
        File root = temporary.newFolder();
        Session previous = start(root, GRANTED);
        RawBatchEvent authorized = record("app", "previous", 1, 99, null);
        write(storage(previous, new TrackingConsentProvider(TrackingConsent.GRANTED), false),
                previous, authorized, true);
        previous.close();
        seedPendingDirectories(root);
        File pending = new File(root, "replayResourcePendingError");
        File old = new File(pending, "123");
        assertTrue(old.isFile());
        Session owner;
        ConsentAwareStorage store;
        assertTrue(root.setReadable(false, false));
        try {
            assertTrue(pending.setReadable(false, false));
            owner = start(root, GRANTED);
            assertFalse(owner.canMigrate());
            store = storage(owner, new TrackingConsentProvider(TrackingConsent.GRANTED), false);
            write(store, owner, record("app", "blocked", 1, 100, null), false);
            assertUploadsRecord(store, root, authorized);
            drain(owner);
            assertFalse(owner.canMigrate());
            assertTrue(old.exists());
            assertEquals(0, payloadCount(owner.rolling(true)));
        } finally {
            assertTrue(root.setReadable(true));
            assertTrue(pending.setReadable(true));
        }
        write(store, owner, record("app", "new", 1, 101, null), true);
        assertTrue(owner.canUpload());
        assertFalse(old.exists());
        assertEquals(0, payloadCount(owner.rolling(true)));
        assertEquals(1, payloadCount(owner.granted(false)));
    }

    @Test
    public void writeAfterTransientCacheFailureRestoresUploads() throws Exception {
        AtomicBoolean first = new AtomicBoolean(true);
        File root = new File(temporary.newFolder().getPath()) {
            @Override public String[] list() {
                if (first.getAndSet(false)) throw new SecurityException("Cache unavailable");
                return super.list();
            }
        };
        Session owner = start(root, GRANTED);
        assertFalse(first.get());
        assertFalse(owner.canUpload());
        ConsentAwareStorage store = storage(owner, new TrackingConsentProvider(TrackingConsent.GRANTED), false);
        RawBatchEvent fresh = record("app", "new", 1, 100, null);
        write(store, owner, fresh, true);
        assertUploadsRecord(store, root, fresh);
    }

    private static void assertUploadsRecord(ConsentAwareStorage store, File root,
                                            RawBatchEvent expected) throws Exception {
        File records = store.fileSession().granted(false);
        File ready = new File(records, Long.toString(System.currentTimeMillis() - 30000));
        assertTrue(only(records).renameTo(ready));
        List<RawBatchEvent> uploaded = new ArrayList<>();
        runUpload(store, root, false, 0, (context, batch, metadata) -> {
            uploaded.addAll(batch);
            return new UploadResult(200, "", "");
        });
        assertEquals(1, uploaded.size());
        assertArrayEquals(expected.getData(), uploaded.get(0).getData());
        assertFalse(ready.exists());
    }

    @Test
    public void initialCacheExceptionRetriesWithoutWaitingForNewCaptures() throws Exception {
        CountDownLatch retried = new CountDownLatch(1);
        File root = new File(temporary.newFolder().getPath()) {
            private boolean first = true;

            @Override public String[] list() {
                if (first) {
                    first = false;
                    throw new SecurityException("First cache check failed");
                }
                retried.countDown();
                return super.list();
            }
        };
        File pending = new File(root, "sessionReplayPending");
        assertTrue(pending.mkdir());
        assertTrue(new File(pending, "123").createNewFile());
        Session owner = start(root, GRANTED);
        assertFalse(owner.canUpload());
        assertFalse(owner.canMigrate());
        assertTrue(retried.await(10, TimeUnit.SECONDS));
        drain(owner);
        assertTrue(owner.canUpload());
        assertFalse(pending.exists());
        assertEquals(0, payloadCount(owner.granted(false)));
    }

    @Test
    public void restartCannotMigrateErrorSamplesWhileClearIsQueued() throws Exception {
        File root = temporary.newFolder();
        Session old = start(root, GRANTED);
        long now = System.currentTimeMillis();
        for (boolean images : new boolean[]{false, true}) {
            File source = old.rolling(images);
            assertTrue(source.mkdirs());
            File sample = new File(source, Long.toString(now));
            assertTrue(sample.createNewFile());
            assertTrue(sample.setLastModified(now - 2000));
        }
        Session fresh = new Session(GRANTED);
        sessions.add(fresh);
        CountDownLatch release = new CountDownLatch(1);
        java.util.concurrent.Future<Boolean> held = old.executor().submit(() -> release.await(5, TimeUnit.SECONDS));
        List<Boolean> results = new ArrayList<>();
        try {
            old.close();
            Session.clearAfterShutdown(root, results::add);
            fresh.start(root);
            for (boolean images : new boolean[]{false, true}) {
                ConsentAwareStorage store = storage(fresh, new TrackingConsentProvider(TrackingConsent.GRANTED), images);
                runUpload(store, root, images, now * 1_000_000L);
                assertEquals(1, payloadCount(fresh.rolling(images)));
                assertEquals(0, payloadCount(fresh.granted(images)));
            }
        } finally {
            release.countDown();
        }
        assertTrue(held.get(5, TimeUnit.SECONDS));
        drain(fresh);
        assertEquals(Collections.singletonList(true), results);
        for (boolean images : new boolean[]{false, true}) {
            assertEquals(0, payloadCount(fresh.rolling(images)));
            assertEquals(0, payloadCount(fresh.granted(images)));
        }
    }

    @Test
    public void queuedOldWriteCannotEnterRestartedStorage() throws Exception {
        File root = temporary.newFolder();
        Session old = start(root, SessionReplayTrackingConsent.GRANTED);
        TrackingConsentProvider sampling = new TrackingConsentProvider(TrackingConsent.GRANTED);
        ConsentAwareStorage storage = storage(old, sampling, false);
        CountDownLatch resume = new CountDownLatch(1);
        old.executor().execute(() -> {
            try { resume.await(5, TimeUnit.SECONDS); }
            catch (InterruptedException e) { Thread.currentThread().interrupt(); }
        });
        AtomicBoolean accepted = new AtomicBoolean(true);
        Session fresh = new Session(SessionReplayTrackingConsent.GRANTED);
        sessions.add(fresh);
        RawBatchEvent record = record("app", "one", 1, System.currentTimeMillis(), null);
        try {
            storage.writeCurrentBatch(null, false, writer ->
                    accepted.set(writer.write(record, null, EventType.DEFAULT)));
            old.close();
            fresh.start(root);
        } finally {
            resume.countDown();
        }
        drain(fresh);
        assertFalse(accepted.get());
        ConsentAwareStorage current = storage(fresh, sampling, false);
        assertEquals(0, payloadCount(fresh.granted(false)));
        write(current, fresh, record, true);
        assertEquals(1, payloadCount(fresh.granted(false)));
    }

    @Test
    public void delayedPairUsesIndependentWriterSelections() throws Exception {
        for (CaptureTime time : CaptureTime.values()) {
            verifyPair(time, NOT_GRANTED, NOT_GRANTED, 0, 0, false);
            verifyPair(time, PENDING, PENDING, 1, 1, false);
            verifyPair(time, GRANTED, GRANTED, 1, 1, false);
            verifyPair(time, NOT_GRANTED, GRANTED, 0, 1, false);
            verifyPair(time, GRANTED, NOT_GRANTED, 1, 0, false);
            verifyPair(time, GRANTED, GRANTED, 0, 0, true);
        }
    }

    private enum CaptureTime { BEFORE_DENIAL, INITIAL_DENIAL, RUNTIME_DENIAL }

    private void verifyPair(CaptureTime time, SessionReplayTrackingConsent recordConsent,
                            SessionReplayTrackingConsent imageConsent, int recordCount,
                            int imageCount, boolean retire) throws Exception {
        File root = temporary.newFolder();
        Session original = start(root, time == CaptureTime.INITIAL_DENIAL ? NOT_GRANTED : GRANTED);
        if (time == CaptureTime.RUNTIME_DENIAL) original.setConsent(NOT_GRANTED);
        TrackingConsentProvider sampling = new TrackingConsentProvider(TrackingConsent.GRANTED);
        ConsentAwareStorage records = storage(original, sampling, false);
        ConsentAwareStorage images = storage(original, sampling, true);
        RawBatchEvent frame = record("app", "one", 10, 1234, "X");
        RawBatchEvent image = resource("app", "X");
        original.setConsent(NOT_GRANTED);
        assertFalse(time.name(), original.isClosed());
        drain(original);
        assertFalse(original.canMigrate());
        Session active = original;
        if (retire) {
            // Delayed work retains its original stores after the new instance starts.
            original.close();
            active = start(root, GRANTED);
        }
        delayedWrite(active, records, recordConsent, frame, recordCount);
        delayedWrite(active, images, imageConsent, image, imageCount);
        if (imageConsent == PENDING) {
            assertEquals(1, payloadCount(active.pending(false)));
            assertEquals(1, payloadCount(active.pending(true)));
            runUpload(records, root, false, -1);
            runUpload(images, root, true, -1);
            assertEquals(0, payloadCount(active.granted(false)));
            assertEquals(0, payloadCount(active.granted(true)));
        }
        active.setConsent(GRANTED);
        drain(active);
        assertEquals(recordCount, payloadCount(active.granted(false)));
        assertEquals(imageCount, payloadCount(active.granted(true)));
    }

    private void delayedWrite(Session session, ConsentAwareStorage store,
                              SessionReplayTrackingConsent consent, RawBatchEvent data, int count) throws Exception {
        session.setConsent(consent);
        drain(session);
        AtomicInteger result = new AtomicInteger(-1);
        store.writeCurrentBatch(null, false,
                writer -> result.set(writer.write(data, null, EventType.DEFAULT) ? 1 : 0));
        drain(session);
        assertEquals(consent.name(), count, result.get());
    }

    @Test
    public void authorizedHistorySurvivesRestartAndWithdrawal() throws Exception {
        for (boolean images : new boolean[]{false, true}) {
            for (boolean restart : new boolean[]{true, false}) {
                File root = temporary.newFolder();
                Session session = start(root, GRANTED);
                TrackingConsentProvider sampling = new TrackingConsentProvider(TrackingConsent.SAMPLED_ON_ERROR_SESSION);
                ConsentAwareStorage store = storage(session, sampling, images);
                write(store, session, images ? resource("app", "A") : record("app", "A", 10, 100, null), true);
                File authorized = only(session.rolling(images));
                byte[] original = Files.readAllBytes(authorized.toPath());
                session.setConsent(PENDING);
                write(store, session, images ? resource("app", "B") : record("app", "B", 10, 101, null), true);
                assertArrayEquals(original, Files.readAllBytes(authorized.toPath()));
                if (restart) {
                    session.close();
                    session = start(root, PENDING);
                    store = storage(session, sampling, images);
                } else {
                    session.setConsent(NOT_GRANTED);
                    drain(session);
                }
                assertTrue(authorized.exists());
                session.setConsent(GRANTED);
                drain(session);
                runUpload(store, root, images, (authorized.lastModified() + 1000) * 1000000L);
                assertArrayEquals(original, Files.readAllBytes(only(session.granted(images)).toPath()));
                assertEquals(0, payloadCount(session.rolling(images)));
            }
        }
    }

    private static File only(File directory) {
        assertEquals(1, payloadCount(directory));
        return directory.listFiles(File::isFile)[0];
    }

    @Test
    public void queuedGrantKeepsErrorSamplesEligibleAfterWithdrawal() throws Exception {
        for (boolean images : new boolean[]{false, true}) {
            File root = temporary.newFolder();
            Session owner = start(root, PENDING);
            ConsentAwareStorage store = storage(owner,
                    new TrackingConsentProvider(TrackingConsent.SAMPLED_ON_ERROR_SESSION), images);
            write(store, owner, images ? resource("app", "X") : record("app", "A", 10, 100, null), true);
            long time = only(owner.pendingError(images)).lastModified();
            synchronized (owner.filesLock) {
                owner.setConsent(GRANTED);
                owner.setConsent(NOT_GRANTED);
            }
            drain(owner);
            assertEquals(0, payloadCount(owner.pendingError(images)));
            assertEquals(time, only(owner.rolling(images)).lastModified());
            runUpload(store, root, images, (time + 1) * 1000000L);
            assertEquals(time, only(owner.granted(images)).lastModified());
        }
    }

    @Test
    public void pendingErrorGrantBeforeMatchPreservesTime() throws Exception {
        for (boolean images : new boolean[]{false, true}) {
            File root = temporary.newFolder();
            Session session = start(root, PENDING);
            ConsentAwareStorage store = storage(session,
                    new TrackingConsentProvider(TrackingConsent.SAMPLED_ON_ERROR_SESSION), images);
            write(store, session, images ? resource("app", "X") : record("app", "A", 10, 100, null), true);
            assertEquals(0, payloadCount(session.rolling(images)));
            File pending = only(session.pendingError(images));
            long time = System.currentTimeMillis() / 1000 * 1000 - 5000;
            assertTrue(pending.setLastModified(time));
            session.setConsent(GRANTED);
            drain(session);
            assertEquals(time, only(session.rolling(images)).lastModified());
            assertEquals(0, payloadCount(session.granted(images)));
            runUpload(store, root, images, time * 1000000L);
            assertEquals(0, payloadCount(session.granted(images)));
            runUpload(store, root, images, (time + 1) * 1000000L);
            session.setConsent(GRANTED);
            drain(session);
            runUpload(store, root, images, (time + 1) * 1000000L);
            assertEquals(time, only(session.granted(images)).lastModified());
        }
    }

    @Test
    public void revocationStillExpiresUnmatchedGrantedErrors() throws Exception {
        for (boolean images : new boolean[]{false, true}) {
            File root = temporary.newFolder();
            Session session = start(root, GRANTED);
            ConsentAwareStorage store = storage(session,
                    new TrackingConsentProvider(TrackingConsent.SAMPLED_ON_ERROR_SESSION), images);
            write(store, session, images ? resource("app", "A") : record("app", "A", 10, 100, null), true);
            File expired = only(session.rolling(images));
            long errorMs = System.currentTimeMillis() / 1000 * 1000 - 120_000;
            assertTrue(expired.setLastModified(errorMs));
            session.setConsent(NOT_GRANTED);
            drain(session);
            assertTrue(expired.exists());
            // Equal timestamps do not match the error, so the expired file must be deleted.
            runUpload(store, root, images, errorMs * 1_000_000L);
            assertFalse(expired.exists());
            assertEquals(0, payloadCount(session.granted(images)));
        }
    }

    @Test
    public void failedPendingErrorDeletionBlocksPromotionAndClearCanRetry() throws Exception {
        File root = temporary.newFolder();
        Session session = start(root, PENDING);
        File dir = session.pendingError(true);
        assertTrue(dir.mkdirs());
        File image = new File(dir, "123");
        assertTrue(image.createNewFile());
        List<Boolean> results = new ArrayList<>();
        assertTrue(dir.setWritable(false, false));
        try {
            session.setConsent(NOT_GRANTED);
            session.setConsent(GRANTED);
            drain(session);
            assertFalse(session.isClosed());
            assertFalse(session.canMigrate());
            delayedWrite(session, storage(session, new TrackingConsentProvider(TrackingConsent.GRANTED), true),
                    GRANTED, resource("app", "new"), 0);
            assertEquals(0, payloadCount(session.rolling(true)));
            // Revocation, regrant and a blocked write share a single delayed deletion retry.
            ScheduledThreadPoolExecutor files = (ScheduledThreadPoolExecutor) session.executor();
            assertEquals(1, files.submit(() -> files.getQueue().size()).get(5, TimeUnit.SECONDS).intValue());
            session.clear(results::add);
            drain(session);
            assertTrue(image.exists());
            assertEquals(Collections.singletonList(false), results);
        } finally {
            assertTrue(dir.setWritable(true));
        }
        session.clear(results::add);
        drain(session);
        assertEquals(Arrays.asList(false, true), results);
        assertFalse(image.exists());
        ConsentAwareStorage images = storage(session, new TrackingConsentProvider(TrackingConsent.GRANTED), true);
        write(images, session, resource("app", "new"), true);
        assertEquals(1, payloadCount(session.granted(true)));
        session.setConsent(PENDING);
        drain(session);
        assertFalse(session.isClosed());
    }

    @Test
    public void onlyPendingRevocationResetsImageQueueDeduplication() throws Exception {
        Session owner = start(temporary.newFolder(), PENDING);
        RecordedDataProcessor processor = new RecordedDataProcessor(null, null, null, record -> {}, null, false, null) {
            @Override public Session captureSession() { return owner; }
        };
        RecordedDataQueueHandler queue = new RecordedDataQueueHandler(processor,
                new RumContextDataHandler(() -> new SessionReplayRumContext("app", "s", "v"), () -> 42L, null),
                new NoOpInternalLogger(), owner.executor(), new ConcurrentLinkedQueue<>());
        queue.addResourceItem("same", new byte[]{1}).onWriteFinished(true);
        ConsentAwareStorage images = storage(owner,
                new TrackingConsentProvider(TrackingConsent.SAMPLED_ON_ERROR_SESSION), true);
        write(images, owner, resource("app", "same"), true);
        owner.setConsent(GRANTED);
        drain(owner);
        assertEquals(1, payloadCount(owner.rolling(true)));
        assertNull(queue.addResourceItem("same", new byte[]{1}));
        owner.setConsent(NOT_GRANTED);
        drain(owner);
        assertNull(queue.addResourceItem("same", new byte[]{1}));

        owner.setConsent(PENDING);
        owner.setConsent(NOT_GRANTED);
        drain(owner);
        owner.setConsent(GRANTED);
        drain(owner);
        assertNotNull(queue.addResourceItem("same", new byte[]{1}));
    }

    @Test
    public void deletedPendingImageMustBeQueuedAgain() throws Exception {
        Session owner = start(temporary.newFolder(), PENDING);
        ConsentAwareStorage store = storage(owner, new TrackingConsentProvider(TrackingConsent.GRANTED), true);
        FeatureScope scope = (FeatureScope) Proxy.newProxyInstance(FeatureScope.class.getClassLoader(),
                new Class<?>[]{FeatureScope.class}, (proxy, method, args) -> null);
        FeatureSdkCore core = (FeatureSdkCore) Proxy.newProxyInstance(FeatureSdkCore.class.getClassLoader(),
                new Class<?>[]{FeatureSdkCore.class}, (proxy, method, args) -> scope);
        ResourceDataStoreManager known = new ResourceDataStoreManager(core, null, null);
        List<ResourcesWriter.WriteCallback> delayed = new ArrayList<>();
        AtomicInteger appends = new AtomicInteger();
        ResourcesWriter writer = new ResourcesWriter() {
            @Override public void write(EnrichedResource resource) { fail(); }
            @Override public void write(EnrichedResource resource, WriteCallback callback) {
                store.writeCurrentBatch(null, false, batch -> {
                    if (batch.write(resource("app", "X"), null, EventType.DEFAULT)) appends.incrementAndGet();
                    delayed.add(callback);
                });
            }
        };
        RecordedDataProcessor processor = new RecordedDataProcessor(core, known, writer,
                record -> {}, null, false, null) {
            @Override public Session captureSession() { return owner; }
        };
        RecordedDataQueueHandler queue = new RecordedDataQueueHandler(processor,
                new RumContextDataHandler(() -> new SessionReplayRumContext("app", "s", "v"), () -> 42L, null),
                new NoOpInternalLogger(), owner.executor(), new ConcurrentLinkedQueue<>());
        byte[] data = {1};
        processor.processResources(queue.addResourceItem("X", data));
        drain(owner);
        delayed.get(0).onComplete(true);
        assertTrue(known.isPreviouslySentResource("X"));
        processor.processResources(queue.addResourceItem("late", data));
        drain(owner);
        owner.setConsent(NOT_GRANTED);
        owner.setConsent(GRANTED);
        drain(owner);
        delayed.get(1).onComplete(true);
        assertEquals(0, payloadCount(owner.pending(true)) + payloadCount(owner.granted(true)));
        ResourceRecordedDataQueueItem fresh = queue.addResourceItem("X", data);
        assertNotNull(fresh);
        assertFalse(known.isPreviouslySentResource("X"));
        assertFalse(known.isPreviouslySentResource("late"));
        assertNotNull(queue.addResourceItem("late", data));
        processor.processResources(fresh);
        drain(owner);
        delayed.get(2).onComplete(true);
        assertNull(queue.addResourceItem("X", data));
        assertEquals(3, appends.get());
        assertEquals(1, payloadCount(owner.granted(true)));
    }

    @Test
    public void errorSelectionPrecedesExpiryAtFixedProcessingTime() throws Exception {
        long base = 1700000000000L;
        for (boolean images : new boolean[]{false, true}) {
            Session session = start(temporary.newFolder(), GRANTED);
            File source = session.rolling(images);
            File target = session.granted(images);
            assertTrue(source.mkdirs());
            SessionReplayDataUploadRunnable job = new SessionReplayDataUploadRunnable(null, "test", null,
                    null, null, new DataUploadConfiguration(UploadFrequency.FREQUENT, 1),
                    null, new NoOpInternalLogger(), null, null);
            for (int offset : new int[]{39000, 40000, 99999, 100000, 101000}) {
                File file = new File(source, String.valueOf(offset));
                assertTrue(file.createNewFile());
                assertTrue(file.setLastModified(base + offset));
            }
            job.migrateErrorFiles(source, target, base + 100000, base + 102000);
            assertEquals(3, payloadCount(target));
            for (int offset : new int[]{39000, 40000, 99999}) {
                assertEquals(base + offset, new File(target, String.valueOf(offset)).lastModified());
            }
            assertEquals(2, payloadCount(source));
            job.migrateErrorFiles(source, target, base + 100000, base + 160001);
            assertEquals(3, payloadCount(target));
            assertEquals("101000", only(source).getName());
        }
    }

    @Test
    public void changingPermissionAfterSelectionDoesNotRetargetTheAppend() throws Exception {
        for (boolean images : new boolean[]{false, true}) {
            Session owner = start(temporary.newFolder(), GRANTED);
            ConsentAwareStorage store = storage(owner, new TrackingConsentProvider(TrackingConsent.GRANTED), images);
            AtomicBoolean appended = new AtomicBoolean();
            store.writeCurrentBatch(null, false, selected -> {
                owner.setConsent(PENDING);
                RawBatchEvent item = images ? resource("app", "X") : record("app", "A", 10, 100, null);
                appended.set(selected.write(item, null, EventType.DEFAULT));
            });
            drain(owner);
            assertTrue(appended.get());
            assertEquals(1, payloadCount(owner.granted(images)));
            assertEquals(0, payloadCount(owner.pending(images)));
        }
    }

    private static RawBatchEvent record(String app, String session, int type, long timestamp, String asset) {
        String frame = "{\"type\":" + type + ",\"timestamp\":" + timestamp +
                (asset == null ? "" : ",\"resourceId\":\"" + asset + "\"") + "}";
        String envelope = "{\"application_id\":\"" + app + "\",\"session_id\":\"" + session +
                "\",\"view_id\":\"view\",\"records\":[" + frame + "]}";
        return new RawBatchEvent(envelope.getBytes(StandardCharsets.UTF_8), null);
    }

    private static RawBatchEvent resource(String app, String name) {
        JsonObject meta = new JsonObject();
        meta.addProperty("applicationId", app);
        meta.addProperty("filename", name);
        return new RawBatchEvent(new byte[]{1}, meta.toString().getBytes(StandardCharsets.UTF_8));
    }

    private static void write(ConsentAwareStorage storage, Session authorization,
                              RawBatchEvent event, boolean expected) throws Exception {
        AtomicBoolean result = new AtomicBoolean(!expected);
        storage.writeCurrentBatch(null, false, writer -> result.set(writer.write(event, null, EventType.DEFAULT)));
        drain(authorization);
        assertEquals(expected, result.get());
    }

    private static void drain(Session authorization) throws Exception {
        authorization.executor().submit(() -> {}).get(5, TimeUnit.SECONDS);
    }

    private static int payloadCount(File directory) {
        File[] files = directory.listFiles(File::isFile);
        return files == null ? 0 : files.length;
    }

    private static ConsentAwareStorage storage(Session authorization,
                                               TrackingConsentProvider sampling, boolean resources) {
        FilePersistenceConfig config = new FilePersistenceConfig();
        NoOpInternalLogger logger = new NoOpInternalLogger();
        MetricsDispatcher dispatcher = new MetricsDispatcher() {
            @Override public void sendBatchDeletedMetric(File file, RemovalReason reason) {}
            @Override public void sendBatchClosedMetric(File file, BatchClosedMetadata metadata) {}
        };
        return new ConsentAwareStorage(authorization, resources, sampling, config, logger, dispatcher);
    }
}
