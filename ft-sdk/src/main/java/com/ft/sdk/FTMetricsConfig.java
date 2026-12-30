package com.ft.sdk;

import androidx.annotation.NonNull;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/** Optional defaults for custom {@link FTMetrics} points. Automatic RUM metrics are independent. */
public final class FTMetricsConfig {
    private List<String> rumLinkKeys = Collections.emptyList();
    private float metricsSamplingRate = 100f;

    /**
     * Sets the local percentage of custom points to keep. A per-call percentage takes
     * priority over the remote percentage, which takes priority over this local value.
     * Each call is sampled once, including all its fields. Retained values and counts
     * are unchanged.
     *
     * @param metricsSamplingRate finite percentage in [0, 100], e.g. 0.1f for 0.1%
     * @return this config for chaining
     * @throws IllegalArgumentException for a non-finite or out-of-range value
     */
    @NonNull
    public FTMetricsConfig setMetricsSamplingRate(float metricsSamplingRate) {
        this.metricsSamplingRate = requireValidRate(metricsSamplingRate);
        return this;
    }

    /** Returns the local custom metric sampling percentage. Defaults to 100. */
    public float getMetricsSamplingRate() {
        return metricsSamplingRate;
    }

    static float requireValidRate(float rate) {
        if (Float.isNaN(rate) || rate < 0f || rate > 100f) {
            throw new IllegalArgumentException("metricsSamplingRate must be a finite number in [0, 100]");
        }
        return rate;
    }

    /**
     * Replaces the previous selection. Supported names are app_id, version and device_uuid.
     * An empty selection disables automatic tags. Unknown keys are ignored.
     */
    @NonNull
    public FTMetricsConfig setRumLinkKeys(String... keys) {
        rumLinkKeys = keys == null ? Collections.emptyList()
                : Collections.unmodifiableList(Arrays.asList(keys.clone()));
        return this;
    }

    List<String> getRumLinkKeys() {
        return rumLinkKeys;
    }

    FTMetricsConfig snapshot() {
        FTMetricsConfig copy = new FTMetricsConfig();
        copy.rumLinkKeys = rumLinkKeys;
        copy.metricsSamplingRate = metricsSamplingRate;
        return copy;
    }
}
