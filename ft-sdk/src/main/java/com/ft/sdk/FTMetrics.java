package com.ft.sdk;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.ft.sdk.garble.utils.Constants;
import com.ft.sdk.garble.utils.LogUtils;
import com.ft.sdk.garble.utils.Utils;

import java.util.Collections;
import java.util.List;
import java.util.Map;

/**
 * Records numeric metric points after {@link FTSdk#install(FTSDKConfig)}.
 * Each call samples one complete point before enqueueing, independently of RUM sampling.
 * An explicit sampling rate in [0, 100] overrides both remote and local defaults for that call.
 * Invalid overrides drop the point. Retained fields are never scaled by the sampling rate.
 * Returning does not confirm delivery.
 * Automatic timestamps are distinct within this writer. Explicit Unix epoch nanoseconds are
 * preserved. A backend may merge points within its deduplication interval even if their
 * timestamps differ. For high-frequency counters, send an aggregated increment with addMetric.
 */
public final class FTMetrics {
    private static final FTMetrics INSTANCE = new FTMetrics();
    private static final String TAG = Constants.LOG_TAG_PREFIX + "FTMetrics";

    private volatile MetricWriter writer;
    private volatile FTMetricsConfig defaults = new FTMetricsConfig();
    private String appId;
    private String version;
    private String env;
    private String device;
    private volatile RumMetrics rum = RumMetrics.DISABLED;
    private long rumSince;
    private long deviceSince;

    private FTMetrics() {}

    /** Returns the shared metrics instance. Install the SDK before recording points. */
    @NonNull
    public static FTMetrics getInstance() {
        return INSTANCE;
    }

    static RumMetrics rum() {
        return INSTANCE.rum;
    }

    synchronized boolean enqueueRum(RumMetrics source, MetricPoint point) {
        if (source != rum || writer == null || point.time <= 0) return false;
        // Snapshot the permitted device when the collector confirms the event. A cold
        // launch can predate RUM initialization. Manual rumLinkKeys do not apply here.
        point.link(Constants.KEY_DEVICE_UUID, device);
        return writer.offer(point, false);
    }

    /** Writes an integer increment of one. Use sum(fieldName) for the retained count. */
    public void addMetricCount(@NonNull String measurement, @NonNull String fieldName) {
        addMetricCount(measurement, null, fieldName);
    }

    /** Overrides the sampling percentage for this increment only. */
    public void addMetricCount(@NonNull String measurement, @NonNull String fieldName,
                               float samplingRate) {
        addMetricCount(measurement, null, fieldName, null, samplingRate);
    }

    /** Writes an increment of one with optional tags and an automatically allocated timestamp. */
    public void addMetricCount(@NonNull String measurement, @Nullable Map<String, String> tags,
                               @NonNull String fieldName) {
        addMetric(measurement, tags, Collections.singletonMap(fieldName, 1L));
    }

    /**
     * Writes an increment of one with optional tags.
     * The Unix timestamp must be positive and in nanoseconds.
     */
    public void addMetricCount(@NonNull String measurement, @Nullable Map<String, String> tags,
                               @NonNull String fieldName, long timestampNs) {
        addMetric(measurement, tags, Collections.singletonMap(fieldName, 1L), timestampNs);
    }

    /**
     * Writes an increment of one with an automatically allocated timestamp.
     * Pass null for {@code rumLinkKeys} to use the configured RUM tags, or an empty list to omit them.
     */
    public void addMetricCount(@NonNull String measurement, @Nullable Map<String, String> tags,
                               @NonNull String fieldName, @Nullable List<String> rumLinkKeys) {
        addMetric(measurement, tags, Collections.singletonMap(fieldName, 1L), rumLinkKeys);
    }

    /**
     * Writes an increment of one at the supplied Unix time in nanoseconds. The timestamp must be positive.
     * Pass null for {@code rumLinkKeys} to use the configured RUM tags, or an empty list to omit them.
     */
    public void addMetricCount(@NonNull String measurement, @Nullable Map<String, String> tags,
                               @NonNull String fieldName, long timestampNs,
                               @Nullable List<String> rumLinkKeys) {
        addMetric(measurement, tags, Collections.singletonMap(fieldName, 1L), timestampNs, rumLinkKeys);
    }

    /** Overrides the sampling percentage for one increment. Null keys inherit the configured tags. */
    public void addMetricCount(@NonNull String measurement, @Nullable Map<String, String> tags,
                               @NonNull String fieldName, @Nullable List<String> rumLinkKeys,
                               float samplingRate) {
        addMetric(measurement, tags, Collections.singletonMap(fieldName, 1L), rumLinkKeys, samplingRate);
    }

    /** Overrides the sampling percentage for one increment at the supplied Unix time. */
    public void addMetricCount(@NonNull String measurement, @Nullable Map<String, String> tags,
                               @NonNull String fieldName, long timestampNs,
                               @Nullable List<String> rumLinkKeys, float samplingRate) {
        addMetric(measurement, tags, Collections.singletonMap(fieldName, 1L), timestampNs,
                rumLinkKeys, samplingRate);
    }

    /** Writes one or more numeric fields with an automatically allocated timestamp. */
    public void addMetric(@NonNull String measurement, @Nullable Map<String, String> tags,
                          @NonNull Map<String, ? extends Number> fields) {
        addMetric(measurement, tags, fields, null);
    }

    /**
     * Writes one or more numeric fields using the configured RUM keys.
     * The Unix timestamp must be positive and in nanoseconds.
     */
    public void addMetric(@NonNull String measurement, @Nullable Map<String, String> tags,
                          @NonNull Map<String, ? extends Number> fields, long timestampNs) {
        addMetric(measurement, tags, fields, timestampNs, null);
    }

    /** A non-null list replaces the defaults for this point only. An empty list opts out. */
    public void addMetric(@NonNull String measurement, @Nullable Map<String, String> tags,
                          @NonNull Map<String, ? extends Number> fields,
                          @Nullable List<String> rumLinkKeys) {
        record(measurement, tags, fields, null, rumLinkKeys, null);
    }

    /** Writes a point at the supplied Unix time, with optional per-call RUM tags. */
    public void addMetric(@NonNull String measurement, @Nullable Map<String, String> tags,
                          @NonNull Map<String, ? extends Number> fields, long timestampNs,
                          @Nullable List<String> rumLinkKeys) {
        record(measurement, tags, fields, timestampNs, rumLinkKeys, null);
    }

    /** Overrides the sampling percentage for all fields together. Null keys inherit the configured tags. */
    public void addMetric(@NonNull String measurement, @Nullable Map<String, String> tags,
                          @NonNull Map<String, ? extends Number> fields,
                          @Nullable List<String> rumLinkKeys, float samplingRate) {
        record(measurement, tags, fields, null, rumLinkKeys, samplingRate);
    }

    /** Overrides the sampling percentage for one complete point at the supplied Unix time. */
    public void addMetric(@NonNull String measurement, @Nullable Map<String, String> tags,
                          @NonNull Map<String, ? extends Number> fields, long timestampNs,
                          @Nullable List<String> rumLinkKeys, float samplingRate) {
        record(measurement, tags, fields, timestampNs, rumLinkKeys, samplingRate);
    }

    private void record(String measurement, Map<String, String> tags,
                        Map<String, ? extends Number> fields, Long timestamp, List<String> keys,
                        Float samplingRate) {
        MetricWriter current = writer;
        if (current == null) {
            LogUtils.wOnce(TAG, "Install the SDK before recording metrics");
            return;
        }
        try {
            FTMetricsConfig config = defaults;
            if (samplingRate == null) samplingRate = FTSdk.getRemoteMetricsSamplingRate();
            float percentage = samplingRate == null ? config.getMetricsSamplingRate()
                    : FTMetricsConfig.requireValidRate(samplingRate);
            if (!Utils.enableTraceSamplingRate(percentage / 100f)) return;
            MetricPoint point = new MetricPoint(measurement, tags, fields);
            synchronized (this) {
                if (current != writer) return;
                point.time = timestamp == null ? Utils.getCurrentNanoTime() : timestamp;
                if (point.time <= 0) throw new IllegalArgumentException();
                List<String> selected = keys == null ? config.getRumLinkKeys() : keys;
                boolean canLink = rumSince > 0 && point.time >= rumSince;
                if (canLink) {
                    point.link(selected, Constants.KEY_RUM_APP_ID, appId);
                    point.link(selected, Constants.KEY_APP_VERSION_NAME, version);
                }
                // A selected but unavailable device ID must not fall back to a caller's tag.
                if (device == null || (selected.contains(Constants.KEY_DEVICE_UUID)
                        && (!canLink || point.time < deviceSince))) {
                    point.tags.remove(Constants.KEY_DEVICE_UUID);
                } else if (canLink) {
                    point.link(selected, Constants.KEY_DEVICE_UUID, device);
                }
                current.offer(point, timestamp == null);
            }
        } catch (RuntimeException ignored) {
            LogUtils.wOnce(TAG, "Invalid metric or unavailable queue, point dropped");
        }
    }

    synchronized void install(FTSDKConfig config) {
        release();
        Map<String, Object> base = config.getGlobalContext();
        version = tagValue(base.get(Constants.KEY_APP_VERSION_NAME));
        env = tagValue(base.get(Constants.KEY_ENV));
        onDeviceChanged(config.isEnableAccessAndroidID(), base.get(Constants.KEY_DEVICE_UUID));
        writer = new MetricWriter();
    }

    synchronized void configure(FTMetricsConfig config) {
        defaults = config.snapshot();
    }

    synchronized void onRumInitialized(FTRUMConfig config) {
        appId = tagValue(config.getGlobalContext().get(Constants.KEY_RUM_APP_ID));
        rumSince = config.isRumEnable() ? System.currentTimeMillis() * 1_000_000L : 0;
        rum = rumSince > 0 && appId != null ? new RumMetrics(config, appId, env, version)
                : RumMetrics.DISABLED;
    }

    synchronized void onDeviceChanged(boolean enabled, Object value) {
        device = enabled ? tagValue(value) : null;
        deviceSince = System.currentTimeMillis() * 1_000_000L;
    }

    static String tagValue(Object value) {
        return value instanceof String && !((String) value).trim().isEmpty() ? (String) value : null;
    }

    synchronized void clearPending() {
        if (writer != null) {
            writer.close();
            MetricWriter.clearIssueHistory();
            writer = new MetricWriter();
        }
    }

    synchronized boolean flushAfterPendingWrites() {
        return writer != null && writer.flushAfterPendingWrites();
    }

    synchronized void release() {
        if (writer != null) writer.close();
        writer = null;
        defaults = new FTMetricsConfig();
        rum = RumMetrics.DISABLED;
        appId = version = device = env = null;
        rumSince = 0;
    }
}
