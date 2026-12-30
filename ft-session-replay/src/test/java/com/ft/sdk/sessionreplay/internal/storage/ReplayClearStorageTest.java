package com.ft.sdk.sessionreplay.internal.storage;

import com.ft.sdk.api.TrackingConsentProvider;
import com.ft.sdk.feature.Feature;
import com.ft.sdk.feature.FeatureScope;
import com.ft.sdk.sessionreplay.internal.processor.EnrichedResource;
import com.ft.sdk.sessionreplay.internal.processor.RecordedDataProcessor;
import com.ft.sdk.sessionreplay.internal.processor.RumContextDataHandler;
import com.ft.sdk.sessionreplay.internal.async.ResourceRecordedDataQueueItem;
import com.ft.sdk.sessionreplay.internal.async.RecordedDataQueueHandler;
import com.ft.sdk.sessionreplay.internal.resources.ResourceDataStoreManager;
import com.ft.sdk.feature.FeatureSdkCore;
import com.ft.sdk.sessionreplay.SessionReplayTrackingConsent;
import com.ft.sdk.sessionreplay.SystemInfoProxy;
import com.ft.sdk.sessionreplay.internal.persistence.DataUploadConfiguration;
import com.ft.sdk.sessionreplay.internal.persistence.UploadFrequency;
import com.ft.sdk.sessionreplay.internal.storage.ConsentAwareStorage.Session;
import com.ft.sdk.sessionreplay.internal.persistence.BatchClosedMetadata;
import com.ft.sdk.sessionreplay.internal.persistence.TrackingConsent;
import com.ft.sdk.sessionreplay.utils.NoOpInternalLogger;
import com.ft.sdk.sessionreplay.utils.SessionReplayRumContext;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;

import java.io.File;
import java.lang.reflect.Proxy;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
public class ReplayClearStorageTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    private final Session session = new Session();

    private Session start(File root) throws Exception {
        session.start(root);
        drain(session);
        return session;
    }

    @org.junit.After public void releaseSession() {
        session.close();
    }

    @Test public void clearAfterShutdownFailsWhenCacheIsInaccessibleAndSucceedsOnRetry() throws Exception {
        File root = temporary.newFolder();
        start(root);
        File records = session.granted(false);
        assertTrue(records.mkdirs());
        File record = new File(records, "old");
        assertTrue(record.createNewFile());
        session.close();

        assertTrue(root.setExecutable(false, false));
        try {
            assertFalse(records.exists());
            assertFalse(clearAfterShutdown(root));
        } finally {
            assertTrue(root.setExecutable(true));
        }
        assertTrue(record.isFile());
        assertTrue(clearAfterShutdown(root));
        assertFalse(record.exists());
    }

    @Test public void clearAfterShutdownSucceedsWhenCacheDoesNotExist() throws Exception {
        File root = new File(temporary.getRoot(), "missing");
        assertTrue(clearAfterShutdown(root));
        assertFalse(root.exists());
    }

    @Test public void explicitClearStillReportsFailureWhenCacheCannotBeListed() throws Exception {
        File root = temporary.newFolder();
        Session owner = start(root);
        File records = owner.granted(false);
        assertTrue(records.mkdir());
        File record = new File(records, "old");
        assertTrue(record.createNewFile());
        CompletableFuture<Boolean> result = new CompletableFuture<>();
        assertTrue(root.setReadable(false, false));
        try {
            assertNull(root.list());
            assertTrue(record.isFile());
            owner.clear(result::complete);
            assertFalse(result.get(5, TimeUnit.SECONDS));
        } finally {
            assertTrue(root.setReadable(true));
        }
        owner.close();
        assertTrue(clearAfterShutdown(root));
        assertFalse(record.exists());
    }

    private static boolean clearAfterShutdown(File root) throws Exception {
        CompletableFuture<Boolean> result = new CompletableFuture<>();
        Session.clearAfterShutdown(root, result::complete);
        return result.get(5, TimeUnit.SECONDS);
    }

    @Test
    public void incompleteClearReportsFailureAndCanBeRetried() throws Exception {
        start(temporary.newFolder());
        File dir = session.granted(false);
        assertTrue(dir.isDirectory() || dir.mkdirs());
        File record = new File(dir, "undeletable");
        assertTrue(record.createNewFile());
        File other = session.granted(true);
        assertTrue(other.mkdirs());
        assertTrue(new File(other, "image").createNewFile());
        java.util.List<Boolean> results = new java.util.ArrayList<>();
        assertTrue(dir.setWritable(false, false));
        try {
            session.clear(results::add);
            drain(session);
            assertEquals(java.util.Collections.singletonList(false), results);
            assertTrue(record.exists());
            assertFalse(other.exists());
        } finally {
            assertTrue(dir.setWritable(true));
        }
        session.clear(results::add);
        drain(session);
        assertEquals(java.util.Arrays.asList(false, true), results);
        assertFalse(record.exists());
    }

    @Test
    public void failedMemoryResetStillDeletesFilesAndReportsFailureOnce() throws Exception {
        Session owner = start(temporary.newFolder());
        File dir = owner.granted(false);
        assertTrue(dir.isDirectory() || dir.mkdirs());
        File record = new File(dir, "existing");
        assertTrue(record.createNewFile());
        AtomicBoolean retry = new AtomicBoolean();
        owner.onClear(() -> {
            if (!retry.getAndSet(true)) throw new IllegalStateException("reset failed");
        });
        java.util.List<Boolean> results = new java.util.ArrayList<>();
        owner.clear(results::add);
        drain(owner);
        assertFalse(record.exists());
        assertEquals(java.util.Collections.singletonList(false), results);
        owner.clear(results::add);
        drain(owner);
        assertEquals(java.util.Arrays.asList(false, true), results);
    }

    @Test
    public void clearRejectsQueuedAppendAndKeepsNewPendingWrite() throws Exception {
        Session owner = start(temporary.newFolder());
        ConsentAwareStorage store = storage(owner, new TrackingConsentProvider(TrackingConsent.GRANTED), false);
        CountDownLatch release = new CountDownLatch(1);
        java.util.concurrent.Future<Boolean> held = owner.executor().submit(() -> release.await(5, TimeUnit.SECONDS));
        java.util.List<Boolean> writes = new java.util.ArrayList<>();
        RawBatchEvent event = new RawBatchEvent(new byte[]{1}, null);
        try {
            store.writeCurrentBatch(null, false, batch -> writes.add(batch.write(event, null, EventType.DEFAULT)));
            owner.clear(success -> {});
            owner.setConsent(SessionReplayTrackingConsent.PENDING);
            store.writeCurrentBatch(null, false, batch -> writes.add(batch.write(event, null, EventType.DEFAULT)));
        } finally {
            release.countDown();
        }
        assertTrue(held.get(5, TimeUnit.SECONDS));
        drain(owner);
        assertEquals(java.util.Arrays.asList(false, true), writes);
        assertEquals(0, payloadCount(owner.granted(false)));
        assertEquals(1, payloadCount(owner.pending(false)));
        owner.setConsent(SessionReplayTrackingConsent.GRANTED);
        drain(owner);
        assertEquals(1, payloadCount(owner.granted(false)));
        assertEquals(0, payloadCount(owner.pending(false)));
    }

    @Test public void activeClearAllowsOneFreshImageAndIgnoresLateSuccess() throws Exception {
        Session owner = start(temporary.newFolder());
        ConsentAwareStorage store = storage(owner, new TrackingConsentProvider(TrackingConsent.GRANTED), true);
        FeatureScope scope = (FeatureScope) Proxy.newProxyInstance(FeatureScope.class.getClassLoader(),
                new Class<?>[]{FeatureScope.class}, (proxy, method, args) -> null);
        FeatureSdkCore core = (FeatureSdkCore) Proxy.newProxyInstance(FeatureSdkCore.class.getClassLoader(),
                new Class<?>[]{FeatureSdkCore.class}, (proxy, method, args) -> scope);
        ResourceDataStoreManager known = new ResourceDataStoreManager(core, null, null);
        java.util.List<ResourcesWriter.WriteCallback> delayed = new java.util.ArrayList<>();
        java.util.concurrent.atomic.AtomicInteger appends = new java.util.concurrent.atomic.AtomicInteger();
        ResourcesWriter writer = new ResourcesWriter() {
            @Override public void write(EnrichedResource resource) { fail(); }
            @Override public void write(EnrichedResource resource, WriteCallback callback) {
                store.writeCurrentBatch(null, false, batch -> {
                    RawBatchEvent event = new RawBatchEvent(resource.getResource(), resource.asBinaryMetadata("app"));
                    if (batch.write(event, null, EventType.DEFAULT)) appends.incrementAndGet();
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
                new NoOpInternalLogger(), owner.executor(), new java.util.concurrent.ConcurrentLinkedQueue<>());
        byte[] data = {1};
        processor.processResources(queue.addResourceItem("X", data));
        drain(owner);
        delayed.get(0).onComplete(true);
        assertTrue(known.isPreviouslySentResource("X"));
        processor.processResources(queue.addResourceItem("late", data));
        drain(owner);
        owner.clear(success -> {});
        drain(owner);
        delayed.get(1).onComplete(true);
        assertEquals(0, payloadCount(owner.granted(true)));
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

    @Test public void shutdownClearWaitsForActiveMigration() throws Exception {
        File root = temporary.newFolder();
        Session owner = start(root);
        ConsentAwareStorage store = storage(owner,
                new TrackingConsentProvider(TrackingConsent.SAMPLED_ON_ERROR_SESSION), false);
        File source = owner.rolling(false);
        assertTrue(source.mkdirs());
        File record = new File(source, "100");
        assertTrue(record.createNewFile());
        long error = (record.lastModified() + 1000) * 1000000L;
        FeatureSdkCore core = (FeatureSdkCore) Proxy.newProxyInstance(FeatureSdkCore.class.getClassLoader(),
                new Class<?>[]{FeatureSdkCore.class}, (proxy, method, args) -> error);
        CountDownLatch selected = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        CountDownLatch cleared = new CountDownLatch(1);
        AtomicBoolean success = new AtomicBoolean();
        ScheduledThreadPoolExecutor pool = new ScheduledThreadPoolExecutor(1);
        SessionReplayDataUploadRunnable job = new SessionReplayDataUploadRunnable(core,
                Feature.SESSION_REPLAY_FEATURE_NAME, pool, store, (context, batch, metadata) -> {
                    throw new AssertionError("retired uploader");
                }, new DataUploadConfiguration(UploadFrequency.FREQUENT, 1), null, new NoOpInternalLogger(),
                new SystemInfoProxy() {
                    @Override public boolean isNetworkAvailable() { return true; }
                    @Override public boolean isBatteryHealthToSync() { return true; }
                }, root) {
            @Override void migrateErrorFiles(File source, File destination, long errorTimeLine, long timeNow) {
                selected.countDown();
                try {
                    assertTrue(release.await(5, TimeUnit.SECONDS));
                } catch (InterruptedException e) {
                    throw new AssertionError(e);
                }
                super.migrateErrorFiles(source, destination, errorTimeLine, timeNow);
                assertEquals(1, payloadCount(destination));
                assertEquals(1, cleared.getCount());
            }
        };
        java.util.concurrent.Future<?> running = pool.submit(job);
        try {
            assertTrue(selected.await(5, TimeUnit.SECONDS));
            pool.shutdown();
            owner.close();
            Session.clearAfterShutdown(root, result -> {
                success.set(result);
                cleared.countDown();
            });
            assertEquals(1, cleared.getCount());
            release.countDown();
            running.get(5, TimeUnit.SECONDS);
            assertTrue(cleared.await(5, TimeUnit.SECONDS));
            assertTrue(success.get());
            assertEquals("A must not reappear after clear", 0, payloadCount(owner.granted(false)));
            assertTrue(pool.getQueue().isEmpty());
        } finally {
            release.countDown();
            pool.shutdownNow();
        }
    }

    private static void drain(Session owner) throws Exception {
        owner.executor().submit(() -> {}).get(5, TimeUnit.SECONDS);
    }

    private static int payloadCount(File directory) {
        File[] files = directory.listFiles(File::isFile);
        return files == null ? 0 : files.length;
    }

    private static ConsentAwareStorage storage(Session owner,
                                               TrackingConsentProvider sampling, boolean resources) {
        FilePersistenceConfig config = new FilePersistenceConfig();
        NoOpInternalLogger logger = new NoOpInternalLogger();
        MetricsDispatcher dispatcher = new MetricsDispatcher() {
            @Override public void sendBatchDeletedMetric(File file, RemovalReason reason) {}
            @Override public void sendBatchClosedMetric(File file, BatchClosedMetadata metadata) {}
        };
        return new ConsentAwareStorage(owner, resources, sampling, config, logger, dispatcher);
    }
}
