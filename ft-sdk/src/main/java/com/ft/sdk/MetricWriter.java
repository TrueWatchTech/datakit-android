package com.ft.sdk;

import android.content.SharedPreferences;

import com.ft.sdk.garble.bean.DataType;
import com.ft.sdk.garble.bean.SyncData;
import com.ft.sdk.garble.db.FTDBCachePolicy;
import com.ft.sdk.garble.db.FTDataStore;
import com.ft.sdk.garble.db.FTDataStoreManager;
import com.ft.sdk.garble.threadpool.DataProcessThreadPool;
import com.ft.sdk.garble.utils.Constants;
import com.ft.sdk.garble.utils.LogUtils;
import com.ft.sdk.garble.utils.Utils;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.TreeSet;

/** One bounded queue per installation. Callers never wait on storage or run user modifiers. */
final class MetricWriter implements Runnable {
    private static final String TAG = Constants.LOG_TAG_PREFIX + "MetricWriter";
    private static final int PENDING_LIMIT = 1024;
    private static final int BATCH_SIZE = 50;
    private static final int CACHE_LIMIT = 5000;
    private static final String RECENT_ISSUES = "rum_metric_recent_issues";
    private static final int ISSUE_LIMIT = 64;
    private final ArrayDeque<MetricPoint> pending = new ArrayDeque<>();
    private final Object storageLock = new Object();
    private volatile boolean closed;
    private boolean scheduled;
    // Only wait for the points queued when flush was called, even under sustained writes.
    private int remainingBeforeFlush = -1;
    private int cacheUpperBound = CACHE_LIMIT;
    private long lastAutomaticTime;

    // Resolve clock collisions once, before caching. Never shift times to emulate a server interval.
    synchronized long nextTime(long nowNs) {
        lastAutomaticTime = Math.max(nowNs, lastAutomaticTime + 1);
        return lastAutomaticTime;
    }

    synchronized boolean offer(MetricPoint point, boolean automaticTime) {
        if (closed) return false;
        if (pending.size() >= PENDING_LIMIT) {
            LogUtils.wOnce(TAG, "Metric queue full, point dropped");
            return false;
        }
        if (automaticTime) point.time = nextTime(point.time);
        pending.add(point);
        if (!scheduled) {
            DataProcessThreadPool.get().execute(this);
            scheduled = true;
        }
        return true;
    }

    synchronized boolean flushAfterPendingWrites() {
        if (!scheduled) return false;
        remainingBeforeFlush = pending.size();
        return true;
    }

    void close() {
        synchronized (storageLock) {
            closed = true;
        }
        List<MetricPoint> cancelled = new ArrayList<>();
        synchronized (this) {
            for (MetricPoint point : pending) {
                if (point.issueCompletion != null) cancelled.add(point);
            }
            pending.clear();
        }
        for (MetricPoint point : cancelled) completeIssue(point);
    }

    private static void completeIssue(MetricPoint point) {
        if (point.issueCompletion == null) return;
        try {
            point.issueCompletion.onComplete();
        } catch (RuntimeException ignored) {
            LogUtils.wOnce(TAG, "Failed to notify issue completion");
        }
    }

    static void clearIssueHistory() {
        Utils.getSharedPreferences(FTApplication.getApplication()).edit().remove(RECENT_ISSUES).apply();
    }

    @Override
    public void run() {
        SyncDataHelper helper = FTTrackInner.getInstance().getCurrentDataHelper();
        List<MetricPoint> batch = new ArrayList<>(BATCH_SIZE);
        List<SyncData> records = new ArrayList<>(BATCH_SIZE);
        while (!closed) {
            boolean manual;
            synchronized (this) {
                int limit = remainingBeforeFlush < 0 ? BATCH_SIZE : Math.min(BATCH_SIZE, remainingBeforeFlush);
                while (!pending.isEmpty() && batch.size() < limit) {
                    // Persist replayable incidents individually so only a successful insert is
                    // remembered, even if the cache limit cuts a normal batch short.
                    if (!batch.isEmpty() && pending.peek().issueKey != null) break;
                    batch.add(pending.remove());
                    if (batch.get(0).issueKey != null) break;
                }
                manual = remainingBeforeFlush >= 0 && remainingBeforeFlush <= batch.size();
                if (manual) {
                    remainingBeforeFlush = -1;
                } else if (remainingBeforeFlush > 0) {
                    remainingBeforeFlush -= batch.size();
                }
                if (batch.isEmpty() && !manual) {
                    scheduled = false;
                    return;
                }
            }
            try {
                for (MetricPoint point : batch) {
                    if (closed) return;
                    try {
                        SyncData record = point.toRecord(helper);
                        if (record != null) records.add(record);
                    } catch (Exception ignored) {
                        LogUtils.wOnce(TAG, "Invalid modified metric, point dropped");
                    }
                }
                synchronized (storageLock) {
                    if (closed) return;
                    if (!records.isEmpty()) persist(records, batch.get(0).issueKey);
                    if (manual) {
                        SyncTaskManager.get().executePoll();
                    } else if (!records.isEmpty()) {
                        SyncTaskManager.get().executeSyncPoll();
                    }
                }
            } catch (Exception ignored) {
                LogUtils.wOnce(TAG, "Failed to store or schedule metrics");
            } finally {
                // Issue batches contain exactly one point. Signal after persistence and its
                // deduplication checkpoint, including when filtering or cache policy drops it.
                if (!batch.isEmpty()) completeIssue(batch.get(0));
            }
            batch.clear();
            records.clear();
        }
    }

    private void persist(List<SyncData> records, String issueKey) {
        // This runs only on the writer thread. Native dump recovery can replay a live callback
        // after a restart, even when its first metric has already left the upload queue.
        SharedPreferences prefs = null;
        TreeSet<String> issues = null;
        if (issueKey != null) {
            prefs = Utils.getSharedPreferences(FTApplication.getApplication());
            issues = new TreeSet<>(prefs.getStringSet(RECENT_ISSUES, Collections.emptySet()));
            if (!issues.add(issueKey)) return;
            if (issues.size() > ISSUE_LIMIT) issues.pollFirst();
        }
        FTDataStore store = FTDataStoreManager.get();
        FTDBCachePolicy policy = FTDBCachePolicy.get();
        int available;
        if (policy.isLimitWithCacheSize()) {
            available = policy.prepareMetricBatch(store, records.size());
        } else {
            // Uploads can only lower this estimate. Avoid scanning every file for every point.
            if (cacheUpperBound + records.size() > CACHE_LIMIT) {
                cacheUpperBound = store.queryTotalCount(DataType.METRIC);
            }
            available = Math.max(0, CACHE_LIMIT - cacheUpperBound);
            cacheUpperBound += Math.min(available, records.size());
        }
        if (available < records.size()) {
            LogUtils.wOnce(TAG, "Metric cache full, excess points dropped");
            if (available == 0) return;
            records = records.subList(0, available);
        }
        if (!store.insertFtOptList(records, false)) {
            LogUtils.wOnce(TAG, "Metric cache write failed");
        } else if (issueKey != null) {
            // Complete the small checkpoint on the worker before a fatal process exits.
            prefs.edit().putStringSet(RECENT_ISSUES, issues).commit();
        }
    }
}
