package com.ft.sdk.sessionreplay.internal.storage;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import com.ft.sdk.feature.Feature;
import com.ft.sdk.feature.FeatureSdkCore;
import com.ft.sdk.sessionreplay.SystemInfoProxy;
import com.ft.sdk.sessionreplay.internal.persistence.BatchData;
import com.ft.sdk.sessionreplay.internal.persistence.BatchId;
import com.ft.sdk.sessionreplay.internal.persistence.DataUploadConfiguration;
import com.ft.sdk.sessionreplay.internal.persistence.UploadFrequency;
import com.ft.sdk.sessionreplay.utils.NoOpInternalLogger;

import org.junit.Test;

import java.io.IOException;
import java.lang.reflect.Proxy;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

public class SessionReplayDataUploadRunnableTest {

    @Test
    public void stoppingWhileAnUploadIsRunningPreventsRescheduling() throws Exception {
        ScheduledThreadPoolExecutor executor = new ScheduledThreadPoolExecutor(1);
        FeatureSdkCore core = (FeatureSdkCore) Proxy.newProxyInstance(FeatureSdkCore.class.getClassLoader(),
                new Class<?>[]{FeatureSdkCore.class}, (proxy, method, args) -> {
                    if ("createScheduledExecutorService".equals(method.getName())) return executor;
                    throw new AssertionError(method.getName());
                });
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        SystemInfoProxy system = new SystemInfoProxy() {
            @Override public boolean isNetworkAvailable() {
                started.countDown();
                try { release.await(5, TimeUnit.SECONDS); }
                catch (InterruptedException e) { Thread.currentThread().interrupt(); }
                return false;
            }
            @Override public boolean isBatteryHealthToSync() { return true; }
        };
        DataUploadScheduler scheduler = new DataUploadScheduler(core, "replay", new NoOpInternalLogger(),
                new DataUploadConfiguration(UploadFrequency.FREQUENT, 1), null, null, null, system, null);
        try {
            scheduler.startScheduling();
            assertTrue(started.await(5, TimeUnit.SECONDS));
            scheduler.stopScheduling();
            release.countDown();
            assertTrue(executor.awaitTermination(5, TimeUnit.SECONDS));
            assertTrue(executor.getQueue().isEmpty());
        } finally {
            release.countDown();
            executor.shutdownNow();
        }
    }

    @Test
    public void stoppingCancelsQueuedRetriesForRecordsAndResources() throws Exception {
        for (String name : new String[]{Feature.SESSION_REPLAY_FEATURE_NAME, Feature.SESSION_REPLAY_RESOURCES_FEATURE_NAME}) {
            ScheduledThreadPoolExecutor executor = new ScheduledThreadPoolExecutor(1);
            FeatureSdkCore core = (FeatureSdkCore) Proxy.newProxyInstance(FeatureSdkCore.class.getClassLoader(),
                    new Class[]{FeatureSdkCore.class}, (proxy, method, args) -> {
                        if ("createScheduledExecutorService".equals(method.getName())) return executor;
                        throw new AssertionError(method.getName());
                    });
            SystemInfoProxy offline = new SystemInfoProxy() {
                @Override public boolean isNetworkAvailable() { return false; }
                @Override public boolean isBatteryHealthToSync() { return true; }
            };
            DataUploadScheduler scheduler = new DataUploadScheduler(core, name, new NoOpInternalLogger(),
                    new DataUploadConfiguration(UploadFrequency.FREQUENT, 1), null, null, null, offline, null);
            try {
                scheduler.startScheduling();
                executor.submit(() -> {}).get(5, TimeUnit.SECONDS);
                assertEquals(1, executor.getQueue().size());
                scheduler.stopScheduling();
                assertTrue(executor.awaitTermination(5, TimeUnit.SECONDS));
                assertTrue(executor.getQueue().isEmpty());
            } finally {
                executor.shutdownNow();
            }
        }
    }

    @Test
    public void shutdownDuringBatchReadReleasesBatchWithoutSendingIt() {
        verifyShutdownDuringBatch(Feature.SESSION_REPLAY_FEATURE_NAME, true, 0);
    }

    @Test
    public void inFlightResponseAfterShutdownCannotReadOrScheduleAnotherBatch() {
        for (String name : new String[]{Feature.SESSION_REPLAY_FEATURE_NAME, Feature.SESSION_REPLAY_RESOURCES_FEATURE_NAME}) {
            verifyShutdownDuringBatch(name, false, 200);
            verifyShutdownDuringBatch(name, false, 503);
        }
    }

    private void verifyShutdownDuringBatch(String name, boolean stopDuringRead, int responseCode) {
        ScheduledThreadPoolExecutor executor = new ScheduledThreadPoolExecutor(1);
        FeatureSdkCore core = (FeatureSdkCore) Proxy.newProxyInstance(FeatureSdkCore.class.getClassLoader(),
                new Class[]{FeatureSdkCore.class}, (proxy, method, args) -> {
                    if ("getErrorTimeLine".equals(method.getName())) return 0L;
                    throw new AssertionError(method.getName());
                });
        AtomicInteger reads = new AtomicInteger();
        AtomicInteger released = new AtomicInteger();
        AtomicInteger uploads = new AtomicInteger();
        BatchId batch = new BatchId("held");
        NoOpStorage storage = new NoOpStorage() {
            @Override public BatchData readNextBatch() {
                reads.incrementAndGet();
                if (stopDuringRead) executor.shutdown();
                return new BatchData(batch, Collections.emptyList());
            }

            @Override public void confirmBatchRead(BatchId id, RemovalReason reason, boolean delete) {
                assertEquals(batch, id);
                assertEquals(responseCode == 200, delete);
                released.incrementAndGet();
            }
        };
        SystemInfoProxy online = new SystemInfoProxy() {
            @Override public boolean isNetworkAvailable() { return true; }
            @Override public boolean isBatteryHealthToSync() { return true; }
        };
        try {
            new SessionReplayDataUploadRunnable(core, name, executor, storage, (context, data, meta) -> {
                uploads.incrementAndGet();
                executor.shutdown();
                return new UploadResult(responseCode, "", "held");
            }, new DataUploadConfiguration(UploadFrequency.FREQUENT, 2), null,
                    new NoOpInternalLogger(), online, null).run();
            assertEquals(1, reads.get());
            assertEquals(stopDuringRead ? 0 : 1, uploads.get());
            assertEquals(1, released.get());
            assertTrue(executor.getQueue().isEmpty());
        } finally {
            executor.shutdownNow();
        }
    }

    @Test
    public void recordUploadExceptionReleasesBatchForRetry() {
        verifyRetryAfterException(Feature.SESSION_REPLAY_FEATURE_NAME);
    }

    @Test
    public void resourceUploadExceptionReleasesBatchForRetry() {
        verifyRetryAfterException(Feature.SESSION_REPLAY_RESOURCES_FEATURE_NAME);
    }

    private void verifyRetryAfterException(String name) {
        ArrayDeque<Runnable> scheduled = new ArrayDeque<>();
        ScheduledThreadPoolExecutor executor = new ScheduledThreadPoolExecutor(1) {
            @Override public ScheduledFuture<?> schedule(Runnable command, long delay, TimeUnit unit) {
                scheduled.add(command);
                return null;
            }
        };
        FeatureSdkCore core = (FeatureSdkCore) Proxy.newProxyInstance(FeatureSdkCore.class.getClassLoader(),
                new Class<?>[]{FeatureSdkCore.class}, (proxy, method, args) -> {
                    if ("getErrorTimeLine".equals(method.getName())) return 0L;
                    throw new AssertionError(method.getName());
                });
        BatchId batch = new BatchId("retry");
        List<RawBatchEvent> payload = Collections.singletonList(new RawBatchEvent(new byte[]{42}, null));
        List<Boolean> deletions = new ArrayList<>();
        NoOpStorage storage = new NoOpStorage() {
            private boolean locked;
            @Override public BatchData readNextBatch() {
                if (locked || deletions.contains(true)) return null;
                locked = true;
                return new BatchData(batch, payload);
            }
            @Override public void confirmBatchRead(BatchId id, RemovalReason reason, boolean delete) {
                assertEquals(batch, id);
                assertTrue(locked);
                locked = false;
                deletions.add(delete);
            }
        };
        SystemInfoProxy online = new SystemInfoProxy() {
            @Override public boolean isNetworkAvailable() { return true; }
            @Override public boolean isBatteryHealthToSync() { return true; }
        };
        AtomicInteger attempts = new AtomicInteger();
        try {
            new SessionReplayDataUploadRunnable(core, name, executor, storage, (context, data, meta) -> {
                assertEquals(payload, data);
                if (attempts.incrementAndGet() == 1) throw new IOException("interrupted upload");
                return new UploadResult(200, "", "retry");
            }, new DataUploadConfiguration(UploadFrequency.FREQUENT, 1), null,
                    new NoOpInternalLogger(), online, null).run();
            assertEquals(1, scheduled.size());
            scheduled.remove().run();
            assertEquals(2, attempts.get());
            assertEquals(Arrays.asList(false, true), deletions);
        } finally {
            executor.shutdownNow();
        }
    }

    @Test
    public void retryBackoffDoublesFromDefaultDelayAndCapsAtMax() {
        assertEquals(2500L, SessionReplayDataUploadRunnable.getRetryBackoffDelayMs(2500L, 30000L, 1));
        assertEquals(5000L, SessionReplayDataUploadRunnable.getRetryBackoffDelayMs(2500L, 30000L, 2));
        assertEquals(10000L, SessionReplayDataUploadRunnable.getRetryBackoffDelayMs(2500L, 30000L, 3));
        assertEquals(30000L, SessionReplayDataUploadRunnable.getRetryBackoffDelayMs(2500L, 30000L, 8));
    }

    @Test
    public void retryBackoffTreatsInvalidRetryCountAsFirstRetry() {
        assertEquals(2500L, SessionReplayDataUploadRunnable.getRetryBackoffDelayMs(2500L, 30000L, 0));
    }
}
