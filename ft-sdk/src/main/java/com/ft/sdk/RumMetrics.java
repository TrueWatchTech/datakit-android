package com.ft.sdk;

import com.ft.sdk.garble.bean.ViewBean;
import com.ft.sdk.garble.threadpool.RunnerCompleteCallBack;
import com.ft.sdk.garble.utils.Constants;
import com.ft.sdk.garble.utils.LogUtils;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/** Projects accepted RUM events onto the fixed metric schema before the detail sampling gate. */
final class RumMetrics {
    static final RumMetrics DISABLED = new RumMetrics(null, null, null, null);
    private final FTRUMConfig config;
    private final String appId;
    private final String version;
    private final String env;
    private String lastClosedView;

    RumMetrics(FTRUMConfig config, String appId, String env, String version) {
        this.config = config;
        this.appId = appId;
        this.env = env;
        this.version = version;
    }

    private boolean enabled(RumMetricType group) {
        return config != null && config.isRumMetricEnabled(group) && config.isRumEnable();
    }

    void launch(String type, long duration, long start, Map<String, Object> actionTags) {
        if (config == null || !config.isEnableTraceUserAction()) return;
        boolean timed = Constants.ACTION_TYPE_LAUNCH_COLD.equals(type)
                || Constants.ACTION_TYPE_LAUNCH_HOT.equals(type);
        if (!timed && !Constants.ACTION_TYPE_LAUNCH_WARM.equals(type)) return;
        boolean reportDuration = timed && duration > 0 && enabled(RumMetricType.VITAL);
        boolean reportCount = enabled(RumMetricType.ACTIVE);
        if (!reportCount && !reportDuration) return;
        // Both fields now share the same tags and timestamp.
        Map<String, Long> fields = new LinkedHashMap<>();
        if (reportCount) fields.put("launch", 1L);
        if (reportDuration) fields.put(type, duration);
        write(start, fields, actionTags);
    }

    void issue(FTIssueCategory category, long occurredAtNs) {
        issue(category, occurredAtNs, false, null);
    }

    /** Only an accepted point will signal completion from the writer. */
    boolean issue(FTIssueCategory category, long occurredAtNs, boolean historical,
                  RunnerCompleteCallBack completion) {
        if (!enabled(RumMetricType.STABILITY)) return false;
        boolean crash = category == FTIssueCategory.CRASH;
        if (crash ? !config.isEnableTrackAppCrash() : !config.isEnableTrackAppANR()) return false;
        String field = crash ? "crash" : "anr";
        return write(occurredAtNs, Collections.singletonMap(field, 1L), null, historical,
                occurredAtNs + ":" + field + ":" + appId, completion);
    }

    void longTask(long start) {
        if (enabled(RumMetricType.STABILITY) && config.isEnableTrackAppUIBlock()) {
            write(start, Collections.singletonMap("long_task", 1L), null);
        }
    }

    // Only the final close of an automatic page contributes. Periodic summaries can be rewritten.
    synchronized void closePage(ViewBean view) {
        if (!enabled(RumMetricType.VITAL)
                || !(config.isEnableTraceUserView() || config.isEnableTraceUserViewInFragment())) return;
        if (view.getId().equals(lastClosedView)) return;
        lastClosedView = view.getId();
        Map<String, Number> fields = new LinkedHashMap<>();
        if (view.getLoadTime() > 0) fields.put(Constants.KEY_RUM_VIEW_LOAD, view.getLoadTime());
        if ((config.getDeviceMetricsMonitorType() & DeviceMetricsMonitorType.FPS.getValue()) != 0) {
            // Implicit page replacement can bypass stopView's final monitor snapshot.
            if (!validFps(view.getFpsAvg())) FTMonitorManager.get().attachMonitorData(view);
            if (validFps(view.getFpsAvg())) fields.put(Constants.KEY_FPS_AVG, view.getFpsAvg());
            if (validFps(view.getFpsMini())) fields.put(Constants.KEY_FPS_MINI, view.getFpsMini());
        }
        if (!fields.isEmpty()) write(view.getStartTime(), fields, view.getTags());
    }

    private static boolean validFps(double fps) {
        return fps > 0 && fps < Double.MAX_VALUE;
    }

    private void write(long timestamp, Map<String, ? extends Number> fields,
                       Map<String, Object> eventTags) {
        write(timestamp, fields, eventTags, false, null, null);
    }

    private boolean write(long timestamp, Map<String, ? extends Number> fields,
                          Map<String, Object> eventTags, boolean historical,
                          String issueKey, RunnerCompleteCallBack completion) {
        try {
            // Use the Action or View snapshot when available. Anonymous RUM events
            // carry a synthetic userid which must not count as a signed-in user.
            String userId = null;
            if (eventTags == null || !eventTags.containsKey(Constants.KEY_RUM_IS_SIGN_IN)) {
                userId = FTMetrics.tagValue(FTRUMConfigManager.get().boundUserId(timestamp, historical));
            } else if ("T".equals(eventTags.get(Constants.KEY_RUM_IS_SIGN_IN))) {
                userId = FTMetrics.tagValue(eventTags.get(Constants.KEY_RUM_USER_ID));
            }
            MetricPoint point = new MetricPoint("rum_metrics", userId == null ? null
                    : Collections.singletonMap(Constants.KEY_RUM_USER_ID, userId), fields);
            point.time = timestamp;
            point.issueKey = issueKey;
            point.issueCompletion = completion;
            point.tags.put("platform", "android");
            point.link(Constants.KEY_RUM_APP_ID, appId);
            point.link(Constants.KEY_ENV, env);
            point.link(Constants.KEY_APP_VERSION_NAME, version);
            Map<String, Object> context = config.getGlobalContext();
            point.link(Constants.KEY_SERVICE, FTMetrics.tagValue(context.get(Constants.KEY_SERVICE)));
            if (config.isEnableRumMetricOsTags()) {
                point.link(Constants.KEY_DEVICE_OS, FTMetrics.tagValue(context.get(Constants.KEY_DEVICE_OS)));
                point.link(Constants.KEY_DEVICE_OS_VERSION,
                        FTMetrics.tagValue(context.get(Constants.KEY_DEVICE_OS_VERSION)));
            }
            return FTMetrics.getInstance().enqueueRum(this, point);
        } catch (RuntimeException ignored) {
            LogUtils.wOnce(Constants.LOG_TAG_PREFIX + "RumMetrics", "Unable to enqueue RUM metric");
            return false;
        }
    }
}
