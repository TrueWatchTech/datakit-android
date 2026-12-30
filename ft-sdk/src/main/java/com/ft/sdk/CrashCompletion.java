package com.ft.sdk;

import com.ft.sdk.garble.threadpool.RunnerCompleteCallBack;
import com.ft.sdk.garble.utils.Constants;
import com.ft.sdk.garble.utils.LogUtils;

import java.io.File;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/** Joins the Error/View and stability metric paths for one live crash. */
final class CrashCompletion implements RunnerCompleteCallBack {
    static final String METRIC_ONLY_SUFFIX = ".metric-only";
    private final CountDownLatch latch = new CountDownLatch(1);
    private File nativeDump;
    private boolean errorDone;
    // A failed dump read can finish before any metric is requested.
    private volatile boolean metricDone = true;

    CrashCompletion() {
        this(null);
    }

    CrashCompletion(File nativeDump) {
        this.nativeDump = nativeDump;
    }

    void recordMetric(long timestamp) {
        metricDone = false;
        if (!FTMetrics.rum().issue(FTIssueCategory.CRASH, timestamp, false, this::metricComplete)) {
            metricComplete();
        }
    }

    @Override
    public synchronized void onComplete() {
        if (errorDone) return;
        errorDone = true;
        if (nativeDump != null && !metricDone) {
            // The process can die before await returns. Preserve the mtime used as the
            // metric identity and prevent replay of the already handled Error.
            File pending = new File(nativeDump.getPath() + METRIC_ONLY_SUFFIX);
            if (nativeDump.renameTo(pending)) {
                nativeDump = pending;
            } else {
                LogUtils.w(Constants.LOG_TAG_PREFIX + "CrashCompletion",
                        "Could not mark native dump for metric-only recovery");
            }
        }
        finishIfReady();
    }

    private synchronized void metricComplete() {
        metricDone = true;
        finishIfReady();
    }

    private void finishIfReady() {
        if (!errorDone || !metricDone) return;
        if (nativeDump != null) nativeDump.delete();
        latch.countDown();
    }

    void await() throws InterruptedException {
        // Unsampled crashes have no Error callback and keep the full original wait.
        latch.await(800, TimeUnit.MILLISECONDS);
    }
}
