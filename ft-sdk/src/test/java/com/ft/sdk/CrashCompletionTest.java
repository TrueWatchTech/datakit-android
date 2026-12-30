package com.ft.sdk;

import com.ft.sdk.garble.bean.AppState;
import com.ft.sdk.garble.bean.DataType;
import com.ft.sdk.garble.bean.ErrorType;
import com.ft.sdk.garble.bean.SyncData;
import com.ft.sdk.garble.db.FTDataStoreManager;
import com.ft.sdk.garble.db.file.FTFileDataStore;
import com.ft.sdk.garble.threadpool.DataProcessThreadPool;
import com.ft.sdk.garble.utils.Constants;
import com.ft.sdk.garble.utils.Utils;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.powermock.reflect.Whitebox;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

import java.io.File;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 31)
public class CrashCompletionTest {
    private final ThreadPoolExecutor queue = new ThreadPoolExecutor(1, 1, 0, TimeUnit.MILLISECONDS,
            new LinkedBlockingQueue<>()) {
        @Override public void execute(Runnable task) {
            getQueue().add(task);
        }
    };
    private ThreadPoolExecutor previous;
    private FTFileDataStore store;
    private FTRUMConfig rum;
    private final FTSDKConfig config = FTSDKConfig.builder().setAutoSync(false).setEnableDataFilter(false);

    @Before public void setUp() {
        previous = DataProcessThreadPool.get().getExecutor();
        Whitebox.setInternalState(DataProcessThreadPool.get(), "executor", queue);
        store = new FTFileDataStore(RuntimeEnvironment.getApplication());
        Whitebox.setInternalState(FTDataStoreManager.class, "dataStore", store);
        FTTrackInner.getInstance().initBaseConfig(config);
        FTMetrics.getInstance().install(config);
        rum = new FTRUMConfig().setRumAppId("crash-test").setEnableTrackAppCrash(true)
                .setSessionSamplingRate(0).setSessionOnErrorSamplingRate(0)
                .setRumMetrics(RumMetricType.STABILITY);
        rum.addGlobalContext(Constants.KEY_RUM_APP_ID, "crash-test");
        FTMetrics.getInstance().onRumInitialized(rum);
        FTRUMInnerManager.get().initParams(rum);
    }

    @After public void tearDown() {
        FTMetrics.getInstance().release();
        MetricWriter.clearIssueHistory();
        FTRUMInnerManager.get().release();
        FTDataStoreManager.release();
        Whitebox.setInternalState(DataProcessThreadPool.get(), "executor", previous);
        queue.shutdownNow();
    }

    private void drain() {
        Runnable next;
        int remaining = 50;
        while ((next = queue.getQueue().poll()) != null) {
            assertTrue(remaining-- > 0);
            next.run();
        }
    }

    private boolean complete(CrashCompletion crash) {
        CountDownLatch latch = Whitebox.getInternalState(crash, "latch");
        return latch.getCount() == 0;
    }

    @Test public void crashMetricsSnapshotIdentityBeforeAsyncPersistence() {
        FTMetrics metrics = FTMetrics.getInstance();
        long time = Utils.getCurrentNanoTime();
        FTSdk.bindRumUserData("original");
        try {
            metrics.onDeviceChanged(true, "permitted");
            FTMetrics.rum().issue(FTIssueCategory.CRASH, time);
            FTSdk.unbindRumUserData();
            metrics.onDeviceChanged(false, "ignored");
            FTMetrics.rum().issue(FTIssueCategory.CRASH, time + 1);
            metrics.onDeviceChanged(true, "replacement");
            FTSdk.bindRumUserData("replacement");
            drain();
        } finally {
            FTSdk.unbindRumUserData();
        }

        List<SyncData> rows = store.queryDataByDataByTypeLimit(2, DataType.METRIC);
        assertEquals(2, rows.size());
        for (SyncData row : rows) {
            String line = row.getDataString();
            assertTrue(line, line.contains(" crash=1i "));
            if (row.getTime() == time) {
                assertTrue(line, line.contains("device_uuid=permitted"));
                assertTrue(line, line.contains("userid=original"));
            } else {
                assertEquals(time + 1, row.getTime());
                assertFalse(line, line.contains("device_uuid=") || line.contains("userid="));
            }
        }
    }

    private void bindAt(String id, long sinceMs) {
        FTSdk.bindRumUserData(id);
        // Model a persisted binding without depending on how fast the test changes accounts.
        Utils.getSharedPreferences(FTApplication.getApplication()).edit()
                .putLong("ft.user.bound_since_ms", sinceMs).apply();
    }

    @Test public void replayedIssuesRequireAnUninterruptedUserBinding() {
        long occurredAtMs = System.currentTimeMillis() - 1_000L;
        long occurredAt = TimeUnit.MILLISECONDS.toNanos(occurredAtMs);
        bindAt("original", occurredAtMs - 1);
        try {
            FTSdk.bindRumUserData("original");
            assertTrue(FTMetrics.rum().issue(FTIssueCategory.CRASH, occurredAt, true, null));
            FTSdk.bindRumUserData("new-account");
            assertTrue(FTMetrics.rum().issue(FTIssueCategory.CRASH, occurredAt + 1, true, null));
            drain();
            List<SyncData> rows = store.queryDataByDataByTypeLimit(2, DataType.METRIC);
            assertEquals(2, rows.size());
            assertMetricUser(rows, "crash", occurredAt, "original");
            assertMetricUser(rows, "crash", occurredAt + 1, null);
        } finally {
            FTSdk.unbindRumUserData();
        }
    }

    @Test public void replayedCrashAndAnrOmitUserThroughoutAccountSwitchMillisecond() {
        rum.setEnableTrackAppANR(true);
        long switchMs = System.currentTimeMillis() - 1_000L;
        long start = TimeUnit.MILLISECONDS.toNanos(switchMs);
        long next = TimeUnit.MILLISECONDS.toNanos(switchMs + 1);
        bindAt("original", switchMs - 1);
        try {
            bindAt("new-account", switchMs);
            assertTrue(FTMetrics.rum().issue(FTIssueCategory.CRASH, start, true, null));
            assertTrue(FTMetrics.rum().issue(FTIssueCategory.ANR, start, true, null));
            assertTrue(FTMetrics.rum().issue(FTIssueCategory.CRASH, next - 1, true, null));
            assertTrue(FTMetrics.rum().issue(FTIssueCategory.CRASH, next, true, null));
            drain();
            List<SyncData> rows = store.queryDataByDataByTypeLimit(4, DataType.METRIC);
            assertEquals(4, rows.size());
            assertMetricUser(rows, "crash", start, null);
            assertMetricUser(rows, "anr", start, null);
            assertMetricUser(rows, "crash", next - 1, null);
            assertMetricUser(rows, "crash", next, "new-account");
        } finally {
            FTSdk.unbindRumUserData();
        }
    }

    private void assertMetricUser(List<SyncData> rows, String field, long time, String user) {
        for (SyncData row : rows) {
            String line = row.getDataString();
            if (row.getTime() == time && line.contains(" " + field + "=1i ")) {
                if (user == null) assertFalse(line, line.contains("userid="));
                else assertTrue(line, line.contains("userid=" + user));
                return;
            }
        }
        fail("Missing " + field + " at " + time);
    }

    @Test public void errorFirstWaitsForMetricAndDeduplicationCheckpoint() {
        long time = Utils.getCurrentNanoTime();
        CrashCompletion crash = new CrashCompletion();
        crash.recordMetric(time);
        crash.onComplete();
        assertFalse(complete(crash));
        assertEquals(0, store.queryTotalCount(DataType.METRIC));
        drain();
        assertTrue(complete(crash));
        assertEquals(1, store.queryTotalCount(DataType.METRIC));

        CrashCompletion repeated = new CrashCompletion();
        repeated.recordMetric(time);
        repeated.onComplete();
        drain();
        assertTrue(complete(repeated));
        assertEquals(1, store.queryTotalCount(DataType.METRIC));
    }

    @Test public void metricFirstStillWaitsForError() {
        CrashCompletion crash = new CrashCompletion();
        crash.recordMetric(Utils.getCurrentNanoTime());
        drain();
        assertEquals(1, store.queryTotalCount(DataType.METRIC));
        assertFalse(complete(crash));
        crash.onComplete();
        assertTrue(complete(crash));
    }

    @Test public void unsampledJavaAndNativeKeepFullWaitWithOrWithoutMetrics() {
        for (boolean enabled : new boolean[]{true, false}) {
            if (!enabled) rum.setRumMetrics();
            for (ErrorType type : new ErrorType[]{ErrorType.JAVA, ErrorType.NATIVE}) {
                CrashCompletion crash = new CrashCompletion();
                FTRUMInnerManager.get().addAutomaticIssue("stack", "crash", Utils.getCurrentNanoTime(),
                        FTIssueCategory.CRASH, type.toString(), AppState.RUN, false, "main", null, crash);
                assertFalse(complete(crash));
                drain();
                assertFalse(complete(crash));
            }
        }
        assertEquals(2, store.queryTotalCount(DataType.METRIC));
        assertEquals(0, store.queryTotalCount(DataType.RUM_APP));
    }

    @Test public void modifierFailureAndWriterShutdownReleaseTheWaiter() {
        config.setLineDataModifier((measurement, values) -> {
            throw new IllegalArgumentException("test modifier");
        });
        FTTrackInner.getInstance().initBaseConfig(config);
        CrashCompletion failed = new CrashCompletion();
        failed.recordMetric(Utils.getCurrentNanoTime());
        failed.onComplete();
        drain();
        assertTrue(complete(failed));
        assertEquals(0, store.queryTotalCount(DataType.METRIC));

        CrashCompletion cancelled = new CrashCompletion();
        cancelled.recordMetric(Utils.getCurrentNanoTime());
        cancelled.onComplete();
        assertFalse(complete(cancelled));
        FTMetrics.getInstance().release();
        assertTrue(complete(cancelled));
    }

    @Test public void disabledMetricsDoNotDelaySampledErrorCompletion() {
        rum.setRumMetrics();
        CrashCompletion crash = new CrashCompletion();
        crash.recordMetric(Utils.getCurrentNanoTime());
        assertFalse(complete(crash));
        crash.onComplete();
        assertTrue(complete(crash));
        assertEquals(0, store.queryTotalCount(DataType.METRIC));
    }

    @Test public void nativeMetricFinishingWithinDeadlineRemovesPendingDump() throws Exception {
        File dump = new File(RuntimeEnvironment.getApplication().getCacheDir(), "tombstone_live.native.xcrash");
        assertTrue(dump.createNewFile());
        File pending = new File(dump.getPath() + CrashCompletion.METRIC_ONLY_SUFFIX);
        CrashCompletion crash = new CrashCompletion(dump);
        crash.recordMetric(dump.lastModified() * 1_000_000L);
        crash.onComplete();
        assertFalse(complete(crash));
        assertFalse(dump.exists());
        assertTrue(pending.exists());
        drain();
        assertTrue(complete(crash));
        assertFalse(pending.exists());
        assertEquals(1, store.queryTotalCount(DataType.METRIC));
    }

    @Test public void nativeExitBeforeWaitReturnsOnlyReplaysMetric() throws Exception {
        File dump = new File(RuntimeEnvironment.getApplication().getCacheDir(), "tombstone_test.native.xcrash");
        assertTrue(dump.createNewFile());
        long time = dump.lastModified() * 1_000_000L;
        CrashCompletion crash = new CrashCompletion(dump);
        crash.recordMetric(time);
        crash.onComplete();
        assertFalse(complete(crash));
        File pending = new File(dump.getPath() + CrashCompletion.METRIC_ONLY_SUFFIX);
        assertFalse(dump.exists());
        assertTrue(pending.exists());
        // Simulate process death without running shutdown callbacks on the stalled writer.
        queue.getQueue().clear();
        Whitebox.setInternalState(FTMetrics.getInstance(), "writer", new MetricWriter());
        bindAt("new-account", TimeUnit.NANOSECONDS.toMillis(time));
        try {
            FTExceptionHandler.get().checkAndSyncPreDump(dump.getParent(), null);
            drain();
        } finally {
            FTSdk.unbindRumUserData();
        }
        assertFalse(pending.exists());
        assertEquals(1, store.queryTotalCount(DataType.METRIC));
        SyncData metric = store.queryDataByDataByTypeLimit(1, DataType.METRIC).get(0);
        assertEquals(time, metric.getTime());
        assertFalse(metric.getDataString(), metric.getDataString().contains("userid="));
        assertEquals(0, store.queryTotalCount(DataType.RUM_APP));
    }
}
