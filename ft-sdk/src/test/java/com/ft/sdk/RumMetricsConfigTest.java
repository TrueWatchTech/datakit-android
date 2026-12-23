package com.ft.sdk;

import org.junit.Test;

import static com.ft.sdk.RumMetricType.*;
import static org.junit.Assert.*;

public class RumMetricsConfigTest {
    @Test
    public void groupsAreOptInAndEachCallReplacesThePreviousSet() {
        FTRUMConfig config = new FTRUMConfig();
        for (RumMetricType group : values()) assertFalse(config.isRumMetricEnabled(group));
        assertFalse(config.isEnableRumMetricOsTags());
        RumMetricType[] groups = {ACTIVE, null, ACTIVE, STABILITY};
        assertSame(config, config.setRumMetrics(groups));
        groups[0] = VITAL;
        assertTrue(config.isRumMetricEnabled(ACTIVE));
        assertTrue(config.isRumMetricEnabled(STABILITY));
        assertFalse(config.isRumMetricEnabled(VITAL));
        config.setRumMetrics(VITAL);
        assertTrue(config.isRumMetricEnabled(VITAL));
        assertFalse(config.isRumMetricEnabled(ACTIVE));
        config.setRumMetrics();
        assertFalse(config.isRumMetricEnabled(VITAL));
        config.setRumMetrics(ACTIVE).setRumMetrics((RumMetricType[]) null);
        assertFalse(config.isRumMetricEnabled(ACTIVE));
    }
}
