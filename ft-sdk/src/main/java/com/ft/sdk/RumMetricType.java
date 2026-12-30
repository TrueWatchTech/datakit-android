package com.ft.sdk;

/**
 * Groups of automatic numeric points in the {@code rum_metrics} measurement.
 * All groups share the same device and signed-in user tags when available.
 */
public enum RumMetricType {
    /** Fatal crashes, ANRs and UI blocks from the enabled RUM detectors. */
    STABILITY,
    /** One count per automatic cold, warm or hot launch. */
    ACTIVE,
    /** Cold/hot launch duration, page loading time and frame rates when available. */
    VITAL
}
