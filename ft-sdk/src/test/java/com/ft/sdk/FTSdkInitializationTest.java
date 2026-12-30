package com.ft.sdk;

import android.app.ActivityManager;
import android.app.Application;
import android.content.Context;
import android.os.Process;

import org.junit.After;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.powermock.reflect.Whitebox;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowLog;

import java.util.Collections;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 31)
public class FTSdkInitializationTest {
    private static FTSDKConfig baseConfig() {
        return FTSDKConfig.builder().setOnlySupportMainProcess(false)
                .setAutoSync(false).setRemoteConfiguration(false).setEnableDataFilter(false);
    }

    @After
    public void tearDown() {
        if (FTSdk.checkInstallState()) {
            FTSdk.shutDown();
        }
    }

    @Test
    public void coldQueriesAreSilentAndDoNotInstall() {
        assertFalse(FTSdk.isInitialized());
        assertFalse(FTSdk.isInitialized());
        assertFalse(FTSdk.checkInstallState());
        assertTrue(ShadowLog.getLogsForTag(FTSdk.TAG).isEmpty());
    }

    @Test
    public void baseInstallSurvivesCacheClearAndNetworkLossUntilShutdown() {
        FTSdk.install(baseConfig());
        assertTrue(FTSdk.isInitialized());
        FTSdk.clearAllData();
        assertTrue(FTSdk.isInitialized());
        FTNetworkListener.get().getNetworkStateBean().setNetworkNotAvailable();
        assertTrue(FTSdk.isInitialized());

        FTSdk.shutDown();
        assertFalse(FTSdk.isInitialized());
        FTSdk.install(baseConfig());
        assertTrue(FTSdk.isInitialized());
    }

    @Test
    public void initializedIsFalseWhileShutdownIsStillReleasingResources() {
        FTSdk.install(baseConfig());
        assertTrue(FTSdk.isInitialized());
        assertNotNull(Whitebox.getInternalState(FTMetrics.getInstance(), "writer"));
        ExecutorService reader = Executors.newSingleThreadExecutor();
        AtomicBoolean queried = new AtomicBoolean();
        try {
            Whitebox.setInternalState(FTSdk.get(), "mRemoteConfigManager", new FTRemoteConfigManager(0, null) {
                @Override void close() {
                    assertNull(Whitebox.getInternalState(FTMetrics.getInstance(), "writer"));
                    assertConcurrentQueries(reader, false);
                    queried.set(true);
                }
            });
            FTSdk.shutDown();
            assertTrue(queried.get());
            assertFalse(FTSdk.checkInstallState());
        } finally {
            reader.shutdownNow();
        }
    }

    @Test
    public void reinstallWaitsForOldShutdownAndKeepsTheNewWorkers() throws Exception {
        FTSdk.install(baseConfig());
        assertTrue(FTSdk.isInitialized());
        FTSDKConfig next = baseConfig();
        CountDownLatch closing = new CountDownLatch(1);
        CountDownLatch resume = new CountDownLatch(1);
        CountDownLatch attempting = new CountDownLatch(1);
        CountDownLatch installed = new CountDownLatch(1);
        // Pause at the last resource, after the old writer has been released.
        Whitebox.setInternalState(FTSdk.get(), "mRemoteConfigManager", new FTRemoteConfigManager(0, null) {
            @Override void close() {
                closing.countDown();
                try {
                    assertTrue(resume.await(10, TimeUnit.SECONDS));
                } catch (InterruptedException e) {
                    throw new AssertionError(e);
                }
            }
        });

        ExecutorService workers = Executors.newFixedThreadPool(2);
        try {
            Future<?> shutdown = workers.submit(FTSdk::shutDown);
            assertTrue(closing.await(5, TimeUnit.SECONDS));
            Future<?> reinstall = workers.submit(() -> {
                attempting.countDown();
                FTSdk.install(next);
                installed.countDown();
            });
            assertTrue(attempting.await(5, TimeUnit.SECONDS));
            assertFalse(installed.await(250, TimeUnit.MILLISECONDS));
            resume.countDown();
            shutdown.get(5, TimeUnit.SECONDS);
            reinstall.get(5, TimeUnit.SECONDS);
            assertTrue(FTSdk.isInitialized());
            assertSame(next, FTSdk.get().getBaseConfig());
            assertNotNull(Whitebox.getInternalState(FTMetrics.getInstance(), "writer"));
        } finally {
            resume.countDown();
            workers.shutdownNow();
        }
    }

    @Test
    public void failedConfigurationDoesNotInheritPreviousSuccess() {
        FTSdk.install(baseConfig());
        assertTrue(FTSdk.isInitialized());
        FTSdk.install(baseConfig().setDataModifier((key, value) -> {
            throw new IllegalStateException("Failed to configure global context");
        }));
        assertTrue(FTSdk.checkInstallState());
        assertFalse(FTSdk.isInitialized());

        FTSdk.install(baseConfig());
        assertTrue(FTSdk.isInitialized());
    }

    @Test
    public void concurrentQueriesDoNotWaitForInstallationOrChangeItsResult() {
        ExecutorService reader = Executors.newSingleThreadExecutor();
        AtomicBoolean queriedDuringInstall = new AtomicBoolean();
        try {
            FTSdk.install(baseConfig().addGlobalContext("probe", "value").setDataModifier((key, value) -> {
                if ("probe".equals(key)) {
                    assertTrue(FTSdk.checkInstallState());
                    assertConcurrentQueries(reader, false);
                    queriedDuringInstall.set(true);
                }
                return value;
            }));
            assertTrue(queriedDuringInstall.get());
            assertConcurrentQueries(reader, true);
        } finally {
            reader.shutdownNow();
        }
    }

    private static void assertConcurrentQueries(ExecutorService reader, boolean expected) {
        Runnable query = () -> {
            for (int i = 0; i < 100; i++) {
                assertEquals(expected, FTSdk.isInitialized());
            }
        };
        Future<?> result = reader.submit(query);
        query.run();
        try {
            result.get(5, TimeUnit.SECONDS);
        } catch (Exception e) {
            throw new AssertionError(e);
        }
    }

    @Test
    @Config(sdk = 23)
    public void mainProcessOnlySkipsChildProcess() {
        Application app = RuntimeEnvironment.getApplication();
        ActivityManager manager = (ActivityManager) app.getSystemService(Context.ACTIVITY_SERVICE);
        ActivityManager.RunningAppProcessInfo child = new ActivityManager.RunningAppProcessInfo(
                app.getPackageName() + ":worker", Process.myPid(), new String[]{app.getPackageName()});
        Shadows.shadowOf(manager).setProcesses(Collections.singletonList(child));

        FTSdk.install(baseConfig().setOnlySupportMainProcess(true));
        assertFalse(FTSdk.isInitialized());
        assertFalse(FTSdk.checkInstallState());
        FTSdk.install(baseConfig());
        assertTrue(FTSdk.isInitialized());
    }
}
