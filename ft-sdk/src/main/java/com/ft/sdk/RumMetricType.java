package com.ft.sdk;

/** Groups of automatic numeric points in the {@code rum_metrics} measurement. */
public enum RumMetricType {
    /** Fatal crashes, ANRs and UI blocks from the enabled RUM detectors. */
    STABILITY,
    /** One count per automatic cold, warm or hot launch, with available identity tags. */
    ACTIVE,
    /** Cold/hot launch duration, page loading time and frame rates when available. */
    VITAL
}
