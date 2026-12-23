package com.ft.sdk;

import androidx.annotation.NonNull;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/** Optional defaults for {@link FTMetrics}. No RUM tags are linked by default. */
public final class FTMetricsConfig {
    private List<String> rumLinkKeys = Collections.emptyList();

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
}
