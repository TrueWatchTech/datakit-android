package com.ft.sdk.garble.threadpool;

import androidx.annotation.RestrictTo;

import com.ft.sdk.garble.utils.LogUtils;

import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.Map;

/**
 * Responsible for data entry into database, determines thread pool core size based on {@link #CPU_COUNT}. Scenarios: {@link com.ft.sdk.SyncTaskManager} synchronization,
 * and {@link com.ft.sdk.FTExceptionHandler} native crash file loading and writing
 *
 * @author Brandon
 */
public class DataProcessThreadPool extends BaseThreadPoolExecutor {
    /**
     * Current available CPU count
     */
    private final static int CPU_COUNT = Runtime.getRuntime().availableProcessors();
    /**
     * Thread pool core size is the same as CPU core count
     */
    private final static int CORE_POOL_SIZE = CPU_COUNT;
    private static DataProcessThreadPool threadPoolUtils;
    private final Map<String, ArrayDeque<Runnable>> viewWrites = new HashMap<>();

    private DataProcessThreadPool() {
        super(CORE_POOL_SIZE, "FTDataProcess", Thread.MIN_PRIORITY);
    }

    public static DataProcessThreadPool get() {
        synchronized (DataProcessThreadPool.class) {
            if (threadPoolUtils == null) {
                threadPoolUtils = new DataProcessThreadPool();
            }
            return threadPoolUtils;
        }
    }

    // Active and closed summaries replace the same cached record. Only writes for the
    // same View need to share a worker, and only while at least one write is pending.
    @RestrictTo(RestrictTo.Scope.LIBRARY)
    public void executeViewWrite(String viewId, Runnable write) {
        synchronized (viewWrites) {
            ArrayDeque<Runnable> pending = viewWrites.get(viewId);
            if (pending != null) {
                pending.addLast(write);
                return;
            }
            ArrayDeque<Runnable> queue = new ArrayDeque<>(2);
            queue.addLast(write);
            viewWrites.put(viewId, queue);
            try {
                execute(() -> drainViewWrites(viewId, queue));
            } catch (RuntimeException rejected) {
                viewWrites.remove(viewId);
                throw rejected;
            }
        }
    }

    private void drainViewWrites(String viewId, ArrayDeque<Runnable> queue) {
        while (true) {
            Runnable write;
            synchronized (viewWrites) {
                // Shutdown can replace a queue while a previous worker is still finishing.
                if (viewWrites.get(viewId) != queue) return;
                write = queue.pollFirst();
                if (write == null) {
                    viewWrites.remove(viewId);
                    return;
                }
            }
            try {
                write.run();
            } catch (RuntimeException failure) {
                LogUtils.e(TAG, LogUtils.getStackTraceString(failure));
            }
        }
    }

    @Override public void shutDown() {
        synchronized (viewWrites) {
            for (ArrayDeque<Runnable> pending : viewWrites.values()) pending.clear();
            viewWrites.clear();
            super.shutDown();
        }
    }

}
