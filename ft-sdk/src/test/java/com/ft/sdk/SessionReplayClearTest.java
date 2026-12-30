package com.ft.sdk;

import android.app.Application;
import android.os.Looper;

import com.ft.sdk.feature.Feature;
import com.ft.sdk.garble.bean.CollectType;
import com.ft.sdk.sessionreplay.FTSessionReplayConfig;
import com.ft.sdk.sessionreplay.SessionReplayConstants;
import com.ft.sdk.sessionreplay.SessionReplayFeature;
import com.ft.sdk.sessionreplay.internal.persistence.PlainBatchFileReaderWriter;
import com.ft.sdk.sessionreplay.internal.persistence.TrackingConsent;
import com.ft.sdk.sessionreplay.internal.storage.ConsentAwareStorage.Session;
import com.ft.sdk.sessionreplay.internal.storage.RawBatchEvent;
import com.ft.sdk.sessionreplay.internal.storage.SessionReplayRecordWriter;
import com.ft.sdk.sessionreplay.utils.NoOpInternalLogger;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.LooperMode;
import org.robolectric.shadows.ShadowLooper;
import org.robolectric.util.ReflectionHelpers;

import java.io.File;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 31)
@LooperMode(LooperMode.Mode.PAUSED)
public class SessionReplayClearTest {
    private final List<Boolean> results = new ArrayList<>();
    private final SessionReplayManager.ClearDataCallback callback = success -> {
        assertSame(Looper.getMainLooper(), Looper.myLooper());
        results.add(success);
    };
    private SessionReplayManager manager;
    private File root;

    @Before public void setup() {
        // Robolectric replaces the Application between tests but keeps SDK singletons.
        ReflectionHelpers.setStaticField(FTApplication.class, "instance", null);
        manager = SessionReplayManager.get();
        ReflectionHelpers.setField(manager, "replayCacheRoot", null);
        root = RuntimeEnvironment.getApplication().getCacheDir();
    }

    @After public void stop() {
        if (FTSdk.checkInstallState()) FTSdk.shutDown();
    }

    private Session start() {
        if (!FTSdk.checkInstallState()) {
            FTSdk.install(FTSDKConfig.builder().setOnlySupportMainProcess(false)
                    .setAutoSync(false).setRemoteConfiguration(false));
            FTSdk.initRUMWithConfig(new FTRUMConfig().setRumAppId("local-replay"));
        }
        FTSdk.initSessionReplayConfig(new FTSessionReplayConfig().setSessionReplaySamplingRate(100));
        SessionReplayBridge.sendSessionRenewed("s", CollectType.COLLECT_BY_SAMPLE, true);
        manager.setConsentProvider(TrackingConsent.GRANTED);
        SessionReplayFeature feature = manager.getFeature(Feature.SESSION_REPLAY_FEATURE_NAME).unwrap();
        return feature.session;
    }

    private void drain(Session owner) throws Exception {
        owner.executor().submit(() -> {}).get(5, TimeUnit.SECONDS);
        ShadowLooper.runUiThreadTasks();
    }

    private CountDownLatch blockFileQueue(Session owner) {
        CountDownLatch release = new CountDownLatch(1);
        owner.executor().execute(() -> {
            try { release.await(5, TimeUnit.SECONDS); }
            catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); }
        });
        return release;
    }

    private int count(String name) {
        File[] files = new File(root, name).listFiles(File::isFile);
        int total = 0;
        PlainBatchFileReaderWriter reader = new PlainBatchFileReaderWriter(new NoOpInternalLogger());
        if (files != null) for (File file : files) total += reader.readData(file).size();
        return total;
    }

    @Test public void clearBeforeInstallRemovesOnlyReplayData() throws Exception {
        assertFalse(FTSdk.checkInstallState());
        assertOnlyReplayDataCleared();
    }

    @Test public void clearBeforeInstallReportsInaccessibleCacheAndAllowsRetry() throws Exception {
        File parent = new File(root, "private");
        File cache = new File(parent, "cache");
        File records = new File(cache, SessionReplayConstants.PATH_SESSION_REPLAY);
        assertTrue(records.mkdirs());
        File old = new File(records, "old");
        assertTrue(old.createNewFile());
        ReflectionHelpers.setStaticField(FTApplication.class, "instance", new Application() {
            @Override public File getCacheDir() { return cache; }
        });
        Session queueOwner = new Session();
        queueOwner.start(new File(root, "unused"));
        try {
            assertTrue(parent.setExecutable(false, false));
            try {
                assertFalse(cache.exists());
                manager.clearAllSessionReplayData(callback);
                drain(queueOwner);
                assertEquals(Collections.singletonList(false), results);
            } finally {
                assertTrue(parent.setExecutable(true));
            }
            assertTrue(old.isFile());
            manager.clearAllSessionReplayData(callback);
            drain(queueOwner);
            assertEquals(Arrays.asList(false, true), results);
            assertFalse(old.exists());
            assertFalse(manager.isReplayEnable());
        } finally {
            queueOwner.close();
            ReflectionHelpers.setStaticField(FTApplication.class, "instance", null);
        }
    }

    @Test public void unavailableCacheBeforeInstallReportsFailureAndAllowsRetry() throws Exception {
        ReflectionHelpers.setStaticField(FTApplication.class, "instance", new Application() {
            @Override public File getCacheDir() {
                throw new IllegalStateException("Cache unavailable");
            }
        });
        try {
            manager.clearAllSessionReplayData(callback);
            assertTrue(results.isEmpty());
            ShadowLooper.runUiThreadTasks();
            assertEquals(Collections.singletonList(false), results);
        } finally {
            ReflectionHelpers.setStaticField(FTApplication.class, "instance", null);
        }
        results.clear();
        assertOnlyReplayDataCleared();
    }

    @Test public void clearBeforeInstallPrecedesFirstWrites() throws Exception {
        File records = new File(root, SessionReplayConstants.PATH_SESSION_REPLAY);
        assertTrue(records.isDirectory() || records.mkdirs());
        File old = new File(records, "old");
        assertTrue(old.createNewFile());
        // Hold the shared file queue until initialization and the first write are submitted.
        Session queueOwner = new Session();
        queueOwner.start(new File(root, "unused"));
        CountDownLatch release = blockFileQueue(queueOwner);
        Session owner;
        try {
            manager.clearAllSessionReplayData(null);
            owner = start();
            manager.writeExternalSegment("{\"view_id\":\"new\"}", "new");
            assertTrue(old.exists());
        } finally {
            release.countDown();
            queueOwner.close();
        }
        drain(owner);
        assertFalse(old.exists());
        assertEquals(1, count(SessionReplayConstants.PATH_SESSION_REPLAY));
    }

    @Test public void repeatedEmptyClearSucceedsOnMainThread() throws Exception {
        manager.clearAllSessionReplayData(callback);
        assertTrue(results.isEmpty());
        Session owner = start();
        manager.clearAllSessionReplayData(null);
        manager.clearAllSessionReplayData(callback);
        manager.clearAllSessionReplayData(callback);
        drain(owner);
        assertEquals(Arrays.asList(true, true, true), results);
    }

    @Test public void activeClearAllowsOneFreshCopyOfTheSameExternalImage() throws Exception {
        Session owner = start();
        manager.clearAllSessionReplayData(null);
        drain(owner);
        assertTrue(manager.getCurrentSessionWriter() instanceof SessionReplayRecordWriter);
        Object writer = manager.getCurrentSessionWriter();
        String id = manager.saveExternalImageResource(new byte[16], 2, 2);
        assertNotNull(id);
        drain(owner);
        assertEquals(1, count(SessionReplayConstants.PATH_SESSION_REPLAY_RESOURCE));
        manager.clearAllSessionReplayData(callback);
        drain(owner);
        assertEquals(Collections.singletonList(true), results);
        assertSame(writer, manager.getCurrentSessionWriter());
        assertEquals(TrackingConsent.GRANTED, manager.getConsentProvider());
        assertEquals(0, count(SessionReplayConstants.PATH_SESSION_REPLAY_RESOURCE));
        assertEquals(id, manager.saveExternalImageResource(new byte[16], 2, 2));
        assertEquals(id, manager.saveExternalImageResource(new byte[16], 2, 2));
        drain(owner);
        assertEquals(1, count(SessionReplayConstants.PATH_SESSION_REPLAY_RESOURCE));
    }

    @Test public void sameImageCanBeOfferedImmediatelyBehindClear() throws Exception {
        Session owner = start();
        String id = manager.saveExternalImageResource(new byte[16], 2, 2);
        assertNotNull(id);
        drain(owner);
        CountDownLatch release = blockFileQueue(owner);
        try {
            manager.clearAllSessionReplayData(callback);
            assertEquals(id, manager.saveExternalImageResource(new byte[16], 2, 2));
        } finally {
            release.countDown();
        }
        drain(owner);
        assertEquals(Collections.singletonList(true), results);
        assertEquals(1, count(SessionReplayConstants.PATH_SESSION_REPLAY_RESOURCE));
    }

    @Test public void activeClearIsOrderedBetweenOldAndNewWrites() throws Exception {
        Session owner = start();
        String before = "{\"view_id\":\"before\"}";
        String after = "{\"view_id\":\"after\"}";
        manager.writeExternalSegment(before, "before");
        manager.clearAllSessionReplayData(callback);
        manager.writeExternalSegment(after, "after");
        drain(owner);
        assertEquals(Collections.singletonList(true), results);
        File[] files = new File(root, SessionReplayConstants.PATH_SESSION_REPLAY).listFiles(File::isFile);
        assertNotNull(files);
        assertEquals(1, files.length);
        PlainBatchFileReaderWriter reader = new PlainBatchFileReaderWriter(new NoOpInternalLogger());
        List<RawBatchEvent> events = reader.readData(files[0]);
        assertEquals(1, events.size());
        assertArrayEquals(after.getBytes(java.nio.charset.StandardCharsets.UTF_8), events.get(0).getData());
    }

    @Test public void clearAfterReplayShutdownPrecedesReinitializedWrites() throws Exception {
        Session first = start();
        manager.clearAllSessionReplayData(null);
        drain(first);
        assertNotNull(manager.saveExternalImageResource(new byte[16], 2, 2));
        drain(first);
        assertEquals(1, count(SessionReplayConstants.PATH_SESSION_REPLAY_RESOURCE));
        CountDownLatch release = blockFileQueue(first);
        Session second;
        try {
            manager.shutDown();
            manager.clearAllSessionReplayData(callback);
            second = start();
            manager.writeExternalSegment("{\"view_id\":\"B\"}", "B");
            assertTrue(results.isEmpty());
        } finally {
            release.countDown();
        }
        drain(second);
        assertEquals(Collections.singletonList(true), results);
        assertEquals(0, count(SessionReplayConstants.PATH_SESSION_REPLAY_RESOURCE));
        assertEquals(1, count(SessionReplayConstants.PATH_SESSION_REPLAY));
    }

    @Test public void clearAfterCoreShutdownRemovesOnlyReplayData() throws Exception {
        start();
        FTSdk.shutDown();
        assertOnlyReplayDataCleared();
    }

    private void assertOnlyReplayDataCleared() throws Exception {
        File unrelated = new File(root, "ordinary-rum");
        assertTrue(unrelated.createNewFile());
        List<File> records = new ArrayList<>();
        for (String name : Arrays.asList(SessionReplayConstants.PATH_SESSION_REPLAY,
                SessionReplayConstants.PATH_SESSION_REPLAY_RESOURCE,
                SessionReplayConstants.PATH_SESSION_REPLAY_ERROR_SAMPLED,
                SessionReplayConstants.PATH_SESSION_REPLAY_ERROR_RESOURCE_SAMPLED,
                "sessionReplayPending", "replayResourcePending",
                "sessionReplayPendingError", "replayResourcePendingError")) {
            File directory = new File(root, name);
            assertTrue(directory.isDirectory() || directory.mkdirs());
            File payload = new File(directory, "sample");
            assertTrue(payload.createNewFile());
            records.add(payload);
        }
        // Keep the same queue alive through callback delivery without touching the test files.
        Session queueOwner = new Session();
        queueOwner.start(new File(root, "unused"));
        try {
            manager.clearAllSessionReplayData(callback);
            assertTrue(results.isEmpty());
            drain(queueOwner);
        } finally {
            queueOwner.close();
        }
        assertEquals(Collections.singletonList(true), results);
        for (File payload : records) assertFalse(payload.exists());
        assertTrue(unrelated.delete());
        assertFalse(FTSdk.checkInstallState());
        assertFalse(manager.isReplayEnable());
        assertFalse(manager.isReplayResourceEnable());
    }
}
