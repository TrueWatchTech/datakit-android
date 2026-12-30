package com.ft.sdk;

import static com.ft.sdk.garble.bean.DataType.METRIC;
import static org.junit.Assert.*;

import android.animation.ValueAnimator;
import android.app.Activity;
import android.app.Application;
import android.app.Instrumentation;
import android.content.Intent;
import android.net.Uri;
import android.os.SystemClock;
import android.view.View;
import android.view.ViewTreeObserver;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import com.ft.sdk.garble.bean.AppState;
import com.ft.sdk.garble.bean.CollectType;
import com.ft.sdk.garble.bean.DataType;
import com.ft.sdk.garble.bean.ErrorType;
import com.ft.sdk.garble.bean.ViewBean;
import com.ft.sdk.garble.db.FTDBManager;
import com.ft.sdk.garble.db.FTDataStoreManager;
import com.ft.sdk.garble.db.file.FTFileDataStore;
import com.ft.sdk.garble.utils.LogUtils;
import com.ft.sdk.garble.utils.Utils;
import com.ft.test.utils.LineProtocolData;
import com.google.mockwebserver.MockResponse;
import com.google.mockwebserver.MockWebServer;
import com.google.mockwebserver.RecordedRequest;

import org.junit.After;
import org.junit.Assume;
import org.junit.Test;
import org.junit.runner.RunWith;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.zip.InflaterInputStream;

@RunWith(AndroidJUnit4.class)
public class FTMetricsDeviceTest {
    private final FTMetrics metrics = FTMetrics.getInstance();
    private MockWebServer server;

    private void install(FTSDKConfig config, boolean file) {
        InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
            Application app = (Application) InstrumentationRegistry.getInstrumentation()
                    .getTargetContext().getApplicationContext();
            FTAutoTrack.startApp(app);
            FTSdk.install(config.setOnlySupportMainProcess(false).setAutoSync(false)
                    .setUseFileDataStore(file).setNeedTransformOldCache(false)
                    .setEnableDataFilter(false).setRemoteConfiguration(false)
                    .setCustomSyncPageSize(100).setCompressIntakeRequests(true)
                    .setDataSyncRetryCount(1).setDebug(false));
        });
        assertTrue(FTSdk.checkInstallState());
        assertTrue(file ? FTDataStoreManager.get() instanceof FTFileDataStore
                : FTDataStoreManager.get() instanceof FTDBManager);
        FTSdk.clearAllData();
    }

    @After
    public void tearDown() throws Exception {
        if (FTSdk.checkInstallState()) {
            FTSdk.clearAllData();
            FTSdk.shutDown();
        }
        if (server != null) server.shutdown();
    }

    private interface Condition { boolean ready(); }

    private static void await(Condition condition, String message) {
        long end = SystemClock.elapsedRealtime() + 20000;
        while (SystemClock.elapsedRealtime() < end) {
            if (condition.ready()) return;
            SystemClock.sleep(50);
        }
        fail(message);
    }

    private static int queued() {
        return FTDataStoreManager.get().queryTotalCount(METRIC);
    }

    private String localEndpoint() throws Exception {
        server = new MockWebServer();
        server.play();
        return "http://127.0.0.1:" + server.getPort() + "/";
    }

    private String metricBody() {
        return SyncTaskManager.buildRequestBody(
                FTDataStoreManager.get().queryDataByDataByTypeLimit(100, METRIC), "unused");
    }

    private void setupRum(String url, String app, int rate, int errorRate, boolean file,
                          RumMetricType... groups) {
        install(FTSDKConfig.builder(url).setServiceName("android_rum_metrics_check")
                .setEnv(EnvType.LOCAL).setDataModifier((key, value) ->
                        "device_uuid".equals(key) ? "fixture_device" : value), file);
        InstrumentationRegistry.getInstrumentation().runOnMainSync(() ->
                FTSdk.initRUMWithConfig(new FTRUMConfig().setRumAppId(app)
                        .setSessionSamplingRate(rate).setSessionOnErrorSamplingRate(errorRate)
                        .setEnableTraceUserAction(true).setEnableTraceUserView(true)
                        .setEnableTrackAppCrash(true).setEnableTrackAppANR(true)
                        .setEnableTrackAppUIBlock(true, 60000).setRumMetrics(groups)));
    }

    private void bindAt(String id, long sinceMs) {
        FTSdk.bindRumUserData(id);
        Utils.getSharedPreferences(FTApplication.getApplication()).edit()
                .putLong("ft.user.bound_since_ms", sinceMs).apply();
    }

    // Synthetic collector inputs exercise the SDK's real event, sampling, queue and upload paths.
    private void exerciseCollectors(String app, int rate, int errorRate) {
        FTRUMInnerManager inner = FTRUMInnerManager.get();
        CollectType decision = inner.checkSessionWillCollect(inner.getSessionId());
        if (rate == 0 && errorRate == 0) assertEquals(CollectType.NOT_COLLECT, decision);
        if (rate == 100) assertEquals(CollectType.COLLECT_BY_SAMPLE, decision);
        if (rate == 0 && errorRate == 100) assertEquals(CollectType.COLLECT_BY_ERROR_SAMPLE, decision);
        long t = (System.currentTimeMillis() / 1000 - 90) * 1_000_000_000L;
        long step = 12_000_000_000L;
        // All six points, including the historical ANR, belong to an established binding.
        bindAt("fixture_user", TimeUnit.NANOSECONDS.toMillis(t) - 1);
        long anrTime = System.currentTimeMillis() * 1_000_000L;
        try {
            FTAutoTrack.putRUMLaunchPerformance(true, 850_000_000L, t);
            FTAutoTrack.putRUMLaunchPerformance(false, 120_000_000L, t + step);
            Object owner = new Object();
            inner.onCreateView("Fixture", 320_000_000L);
            inner.startAutomaticView(owner, "Fixture", null);
            inner.stopAutomaticView(owner);
            inner.stopAutomaticView(owner);
            FTMetrics.rum().longTask(t + 2 * step);
            for (boolean historical : new boolean[]{false, true}) {
                inner.addAutomaticIssue("fixture", "native", t + 3 * step, FTIssueCategory.CRASH,
                        ErrorType.NATIVE.toString(), AppState.RUN, historical, "main", null, null);
            }
            inner.enrichHistoricalAnrFields("fixture", anrTime, AppState.RUN,
                    new HashMap<>(), new HashMap<>());
        } finally {
            FTSdk.unbindRumUserData();
        }
        await(() -> queued() >= 6, "expected six automatic points for " + app);
        String body = metricBody();
        assertEquals(body, 6, body.split("\n").length);
        int launches = 0;
        for (String line : body.split("\n")) {
            assertTrue(line, line.startsWith("rum_metrics,") && line.contains("app_id=" + app)
                    && line.contains("platform=android") && line.contains("env=local")
                    && line.contains("service=android_rum_metrics_check"));
            if (line.contains(" launch=1i,")) launches++;
            assertTrue(line, line.contains("device_uuid=fixture_device"));
            assertTrue(line, line.contains("userid=fixture_user"));
            assertFalse(line, line.contains("session_id=") || line.contains("os_version="));
        }
        assertEquals(2, launches);
        assertTrue(body, body.contains(" launch=1i,launch_cold=850000000i " + t));
        assertTrue(body, body.contains(" launch=1i,launch_hot=120000000i " + (t + step)));
        assertTrue(body, body.contains("loading_time=320000000i"));
        assertTrue(body, body.contains(" long_task=1i " + (t + 2 * step)));
        assertTrue(body, body.contains(" crash=1i " + (t + 3 * step)));
        assertTrue(body, body.contains(" anr=1i " + anrTime));
        if (decision == CollectType.NOT_COLLECT) {
            assertEquals(0, FTDataStoreManager.get().queryTotalCount(DataType.RUM_APP));
            assertEquals(0, FTDataStoreManager.get().queryTotalCount(DataType.RUM_APP_ERROR_SAMPLED));
        }
        android.util.Log.i("RumMetricCheck", app + " " + decision + " start_ns=" + t
                + " points=6 launch=2 crash=1 anr=1 long_task=1 users=1 devices=1");
    }

    @Test
    public void automaticMetricsIgnoreSessionAndErrorSampling() throws Exception {
        String endpoint = localEndpoint();
        for (int[] rates : new int[][]{{0, 0}, {100, 0}, {0, 100}, {10, 0}}) {
            String app = "test_s" + rates[0] + "e" + rates[1];
            setupRum(endpoint, app, rates[0], rates[1], rates[0] > 0, RumMetricType.values());
            exerciseCollectors(app, rates[0], rates[1]);
            FTSdk.clearAllData();
            FTSdk.shutDown();
        }
    }

    @Test
    public void manualActionsDoNotCountAsLaunchAndManualTagsStayIndependent() throws Exception {
        setupRum(localEndpoint(), "fixture", 0, 0, false, RumMetricType.ACTIVE);
        FTSdk.initMetricsWithConfig(new FTMetricsConfig().setRumLinkKeys("app_id"));
        FTSdk.unbindRumUserData();
        long t = System.currentTimeMillis() * 1_000_000L;
        FTRUMInnerManager.get().addAction("manual", "launch_cold", 10L, t);
        FTAutoTrack.putRUMLaunchPerformance(true, 10L, t);
        FTMetrics.rum().issue(FTIssueCategory.CRASH, t);
        metrics.addMetricCount("checkout", "done");
        await(() -> queued() >= 2, "missing launch or manual point");
        String body = metricBody();
        assertEquals(body, 2, body.split("\n").length);
        assertTrue(body, body.contains(" launch=1i " + t));
        assertFalse(body, body.contains("userid="));
        assertTrue(body, body.contains("checkout,app_id=fixture done=1i "));
    }

    @Test
    public void samplingChangesPreserveLaunchCountsAndRespectFiltersAndConsent() throws Exception {
        setupRum(localEndpoint(), "dynamic", 0, 0, false, RumMetricType.ACTIVE, RumMetricType.VITAL);
        FTRUMInnerManager inner = FTRUMInnerManager.get();
        FTRUMConfig config = FTRUMConfigManager.get().getConfig();
        FTSdk.unbindRumUserData();
        long t = System.currentTimeMillis() * 1_000_000L;
        String session = inner.getSessionId();
        FTAutoTrack.putRUMReturnLaunchPerformance(ActionSourceType.LAUNCH_WARM, 250L, t, "foreground");
        assertTrue(inner.hotUpdate(1f, 0f));
        assertNotEquals(session, inner.getSessionId());
        assertEquals(CollectType.COLLECT_BY_SAMPLE, inner.checkSessionWillCollect(inner.getSessionId()));
        FTSdk.setEnableAccessAndroidID(false);
        FTAutoTrack.putRUMLaunchPerformance(true, 60L, t + 1);
        assertTrue(inner.hotUpdate(0f, 0f));
        assertEquals(CollectType.NOT_COLLECT, inner.checkSessionWillCollect(inner.getSessionId()));
        config.setActionTrackingHandler(event -> null);
        FTAutoTrack.putRUMLaunchPerformance(false, 80L, t + 2);
        config.setActionTrackingHandler(event -> new HandlerAction("renamed"));
        FTAutoTrack.putRUMLaunchPerformance(false, 90L, t + 3);
        metrics.addMetricCount("marker", "end");
        await(() -> metricBody().contains("marker end=1i"), "batch not stored");
        String body = metricBody();
        assertFalse(body, body.contains("launch_warm=") || body.contains(" " + (t + 2)));
        assertTrue(body, body.contains("launch=1i,launch_cold=60i " + (t + 1)));
        assertTrue(body, body.contains("launch=1i,launch_hot=90i " + (t + 3)));
        assertEquals(body, 3, body.split("launch=1i", -1).length - 1);
        for (String line : body.split("\n")) {
            assertEquals(line, line.endsWith(" " + t), line.contains("device_uuid="));
            assertFalse(line, line.contains("userid="));
        }
    }

    @Test
    public void pageFramesNeedValidSamplesAndAreEmittedOnlyOnce() throws Exception {
        setupRum(localEndpoint(), "frames", 0, 0, false, RumMetricType.VITAL);
        FTRUMConfigManager.get().getConfig().setEnableRumMetricOsTags(true)
                .setDeviceMetricsMonitorTypes(DeviceMetricsMonitorType.FPS);
        ViewBean view = new ViewBean();
        view.setStartTime(System.currentTimeMillis() * 1_000_000L);
        view.setFpsAvg(58.6);
        view.setFpsMini(42.0);
        FTMetrics.rum().closePage(view);
        FTMetrics.rum().closePage(view);
        ViewBean missing = new ViewBean();
        missing.setStartTime(view.getStartTime() + 1);
        missing.setFpsAvg(Double.NaN);
        missing.setFpsMini(Double.MAX_VALUE);
        FTMetrics.rum().closePage(missing);
        metrics.addMetricCount("marker", "end");
        await(() -> metricBody().contains("marker end=1i"), "batch not stored");
        String body = metricBody();
        assertEquals(body, 2, body.split("\n").length);
        assertTrue(body, body.contains("fps_avg=58.6,fps_mini=42.0 "));
        assertTrue(body, body.contains(",os=") && body.contains(",os_version="));
        assertTrue(body, body.contains("device_uuid=fixture_device"));
        assertFalse(body, body.contains("loading_time=") || body.contains("userid="));
    }

    @Test
    public void vitalAndStabilityKeepBoundUsersWithoutDeviceAccess() throws Exception {
        setupRum(localEndpoint(), "identity", 0, 0, true, RumMetricType.VITAL, RumMetricType.STABILITY);
        FTSdk.setEnableAccessAndroidID(false);
        long time = System.currentTimeMillis() * 1_000_000L;
        FTSdk.bindRumUserData("first");
        try {
            FTAutoTrack.putRUMLaunchPerformance(true, 42L, time);
            ViewBean page = new ViewBean();
            page.setTags(FTRUMConfigManager.get().getRUMPublicDynamicTags());
            page.setStartTime(time + 1);
            page.setLoadTime(12L);
            FTSdk.bindRumUserData("second");
            FTMetrics.rum().closePage(page);
            FTMetrics.rum().longTask(time + 2);
        } finally {
            FTSdk.unbindRumUserData();
        }
        FTMetrics.rum().issue(FTIssueCategory.ANR, time + 3);
        await(() -> queued() >= 4, "missing automatic points");
        String body = metricBody();
        assertEquals(body, 4, body.split("\n").length);
        assertFalse(body, body.contains("device_uuid=") || body.contains(" launch="));
        assertTrue(body, body.contains(" launch_cold=42i ") && body.contains(" loading_time=12i "));
        assertTrue(body, body.contains(" long_task=1i ") && body.contains(" anr=1i "));
        for (String line : body.split("\n")) {
            LineProtocolData point = new LineProtocolData(line);
            if (line.contains(" anr=")) assertNull(point.getTag("userid"));
            else assertEquals(line, line.contains(" long_task=") ? "second" : "first", point.getTag("userid"));
        }
    }

    @Test
    public void disabledGroupsKeepCallbacksAndCustomMetrics() throws Exception {
        install(FTSDKConfig.builder(localEndpoint()), false);
        List<FTIssueCategory> issues = new ArrayList<>();
        List<String> actions = new ArrayList<>();
        FTRUMConfig rum = new FTRUMConfig().setRumAppId("callbacks").setSessionSamplingRate(0)
                .setSessionOnErrorSamplingRate(0).setEnableTraceUserAction(true)
                .setEnableTrackAppCrash(true).setEnableTrackAppANR(true)
                .setActionTrackingHandler(event -> {
                    actions.add("launch");
                    return new HandlerAction("renamed");
                }).setIssueDataProvider(issue -> {
                    issues.add(issue.getCategory());
                    return null;
                });
        InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> FTSdk.initRUMWithConfig(rum));
        // Initialization may replay the first Activity drawn by a preceding device test.
        // Count only callbacks for the launch explicitly triggered below.
        actions.clear();
        FTAutoTrack.putRUMLaunchPerformance(true, 10, System.currentTimeMillis() * 1_000_000L);
        FTExceptionHandler.get().uploadCrashLog("fixture", "fixture", AppState.RUN, null);
        assertEquals(Collections.singletonList("launch"), actions);
        assertEquals(Collections.singletonList(FTIssueCategory.CRASH), issues);
        for (int ms : new int[]{320, 850}) {
            Map<String, String> tags = new HashMap<>();
            tags.put("action_type", "login");
            tags.put("result", ms == 320 ? "success" : "failure");
            Map<String, Long> fields = new HashMap<>();
            fields.put("duration_ms", (long) ms);
            fields.put("event_count", 1L);
            metrics.addMetric("business", tags, fields);
        }
        await(() -> queued() >= 2, "missing business points");
        String body = metricBody();
        assertFalse(body, body.contains("rum_metrics"));
        assertTrue(body, body.contains("result=success") && body.contains("duration_ms=320i"));
        assertTrue(body, body.contains("result=failure") && body.contains("duration_ms=850i"));
        assertEquals(2, body.split("event_count=1i", -1).length - 1);
    }

    @Test
    public void realActivityAndMainThreadDispatchAreMeasuredWithoutRumDetails() throws Exception {
        Assume.assumeTrue(android.os.Build.VERSION.SDK_INT >= 29);
        install(FTSDKConfig.builder(localEndpoint()).setDataModifier((key, value) ->
                "device_uuid".equals(key) ? "fixture_device" : value), false);
        Instrumentation instrumentation = InstrumentationRegistry.getInstrumentation();
        instrumentation.runOnMainSync(() -> FTSdk.initRUMWithConfig(new FTRUMConfig()
                .setRumAppId("foreground").setSessionSamplingRate(0).setSessionOnErrorSamplingRate(0)
                .setEnableTraceUserView(true).setEnableTrackAppUIBlock(true, 400)
                .setRumMetrics(RumMetricType.VITAL, RumMetricType.STABILITY)));
        Activity activity = instrumentation.startActivitySync(new Intent(
                instrumentation.getTargetContext(), MonitorLifecycleTestActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        try {
            instrumentation.waitForIdleSync();
            assertTrue(FTActivityLifecycleCallbacks.isAppInForeground());
            instrumentation.runOnMainSync(() -> SystemClock.sleep(550));
            await(() -> metricBody().contains(" long_task=1i "), "foreground block not measured");
        } finally {
            instrumentation.runOnMainSync(activity::finish);
        }
        await(() -> metricBody().contains(" loading_time="), "automatic view not measured");
        String body = metricBody();
        assertEquals(body, 1, body.split(" loading_time=", -1).length - 1);
        assertFalse(body, body.contains("fps_") || body.contains("userid="));
        for (String line : body.split("\n")) assertTrue(line, line.contains("device_uuid=fixture_device"));
        assertEquals(0, FTDataStoreManager.get().queryTotalCount(DataType.RUM_APP));
    }

    @Test
    public void historicalNativeCrashInAccountSwitchMillisecondHasNoUser() throws Exception {
        setupRum(localEndpoint(), "switch", 0, 0, false, RumMetricType.STABILITY);
        File dump = File.createTempFile("tombstone", ".native.xcrash",
                InstrumentationRegistry.getInstrumentation().getTargetContext().getCacheDir());
        try {
            try (FileOutputStream output = new FileOutputStream(dump)) {
                output.write(65);
            }
            FTSdk.bindRumUserData("original");
            // Some Android versions round File.setLastModified to whole seconds.
            // Align the persisted binding with the actual timestamp read by the replay path.
            long switchedAt = dump.lastModified();
            assertTrue(switchedAt > 0);
            bindAt("replacement", switchedAt);
            FTExceptionHandler.get().uploadNativeCrashBackground(dump, AppState.UNKNOWN, true, null);
            await(() -> queued() == 1, "missing historical crash");
            String body = metricBody();
            assertTrue(body, body.contains(" crash=1i " + TimeUnit.MILLISECONDS.toNanos(switchedAt)));
            assertFalse(body, body.contains("userid="));
        } finally {
            FTSdk.unbindRumUserData();
            dump.delete();
        }
    }

    @Test
    public void nativeReplayDoesNotRecountAnAlreadyUploadedCrash() throws Exception {
        FTSDKConfig base = FTSDKConfig.builder(localEndpoint());
        install(base, false);
        CountDownLatch replay = new CountDownLatch(1);
        FTRUMConfig rum = new FTRUMConfig().setRumAppId("replay").setSessionSamplingRate(0)
                .setSessionOnErrorSamplingRate(0).setEnableTrackAppCrash(true)
                .setRumMetrics(RumMetricType.STABILITY).setIssueDataProvider(issue -> {
                    if (issue.isHistorical()) replay.countDown();
                    return null;
                });
        InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> FTSdk.initRUMWithConfig(rum));
        File dump = File.createTempFile("tombstone", ".native.xcrash",
                InstrumentationRegistry.getInstrumentation().getTargetContext().getCacheDir());
        try {
            try (FileOutputStream output = new FileOutputStream(dump)) {
                output.write(65);
            }
            FTExceptionHandler.get().uploadNativeCrashBackground(dump, AppState.RUN, false, null);
            await(() -> queued() == 1, "missing live crash");
            server.enqueue(new MockResponse().setResponseCode(200).setBody("{}"));
            FTSdk.flushSyncData();
            await(() -> server.getRequestCount() == 1 && queued() == 0, "crash not sent");
            String sent = decode(server.takeRequest());
            assertTrue(sent, sent.contains(" crash=1i " + dump.lastModified() * 1_000_000L));
            // Recreate the writer without clearing application storage.
            metrics.install(base);
            metrics.onRumInitialized(rum);
            FTExceptionHandler.get().uploadNativeCrashBackground(dump, AppState.UNKNOWN, true, null);
            assertTrue(replay.await(5, TimeUnit.SECONDS));
            metrics.addMetricCount("marker", "end");
            await(() -> metricBody().contains("marker end=1i"), "missing marker");
            assertFalse(metricBody().contains(" crash=1i "));
        } finally {
            dump.delete();
        }
    }

    /** Real automatic Views. Only an explicit rumMetricDataKitUrl enables a remote upload. */
    @Test
    public void realActivityFpsWithoutRumDetails() throws Exception {
        Assume.assumeTrue(android.os.Build.VERSION.SDK_INT >= 29);
        String url = InstrumentationRegistry.getArguments().getString("rumMetricDataKitUrl");
        boolean remote = url != null && !url.isEmpty();
        String app = "rumfps_" + System.currentTimeMillis() / 1000 + "_s0e0";
        install(FTSDKConfig.builder(remote ? url : localEndpoint())
                .setServiceName("android_rum_metrics_check").setEnv(EnvType.LOCAL)
                .setEnableAccessAndroidID(false), false);
        Instrumentation instrumentation = InstrumentationRegistry.getInstrumentation();
        instrumentation.runOnMainSync(() -> FTSdk.initRUMWithConfig(new FTRUMConfig()
                .setRumAppId(app).setSessionSamplingRate(0).setSessionOnErrorSamplingRate(0)
                .setEnableTraceUserView(true).setDeviceMetricsMonitorTypes(DeviceMetricsMonitorType.FPS)
                .setRumMetrics(RumMetricType.VITAL)));
        FTRUMInnerManager inner = FTRUMInnerManager.get();
        assertEquals(CollectType.NOT_COLLECT, inner.checkSessionWillCollect(inner.getSessionId()));

        // Separate real page starts across storage intervals without changing event timestamps.
        int pages = remote ? 2 : 1;
        for (int i = 0; i < pages; i++) {
            renderActivity(instrumentation, remote ? 12000 : 4000);
            int expected = i + 1;
            await(() -> queued() >= expected, "no automatic page metric");
        }
        String body = metricBody();
        String[] lines = body.split("\n");
        assertEquals(pages, lines.length);
        for (String line : lines) {
            LineProtocolData point = new LineProtocolData(line);
            assertEquals("rum_metrics", point.getMeasurement());
            assertEquals(app, point.getTagAsString("app_id"));
            assertNull(point.getTag("device_uuid"));
            assertNull(point.getTag("userid"));
            assertTrue("missing average FPS", point.getField("fps_avg") instanceof Double);
            assertTrue("missing minimum FPS", point.getField("fps_mini") instanceof Double);
            double avg = point.getFieldAsDouble("fps_avg");
            double min = point.getFieldAsDouble("fps_mini");
            assertTrue(min > 0 && min <= avg + 1e-9 && avg < Double.MAX_VALUE);
            android.util.Log.i("RumMetricCheck", app + " time_ns=" + point.getTimestamp()
                    + " fps_avg=" + avg + " fps_mini=" + min);
        }
        assertEquals(0, FTDataStoreManager.get().queryTotalCount(DataType.RUM_APP));
        assertEquals(0, FTDataStoreManager.get().queryTotalCount(DataType.RUM_APP_ERROR_SAMPLED));
        if (!remote) server.enqueue(new MockResponse().setResponseCode(200).setBody("{}"));
        flushAndCheckMetricResponse(app);
        if (!remote) {
            RecordedRequest request = server.takeRequest();
            assertEquals("/v1/write/metric?precision=n", request.getPath());
            assertEquals(body, decode(request));
        }
    }

    private static void renderActivity(Instrumentation instrumentation, long durationMs) {
        Activity activity = instrumentation.startActivitySync(new Intent(
                instrumentation.getTargetContext(), MonitorLifecycleTestActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        ValueAnimator animation = ValueAnimator.ofFloat(0.9f, 1f);
        int[] draws = {0};
        ViewTreeObserver.OnDrawListener listener = () -> draws[0]++;
        try {
            instrumentation.waitForIdleSync();
            assertTrue(FTActivityLifecycleCallbacks.isAppInForeground());
            instrumentation.runOnMainSync(() -> {
                View root = activity.getWindow().getDecorView();
                root.getViewTreeObserver().addOnDrawListener(listener);
                animation.setDuration(500);
                animation.setRepeatCount(ValueAnimator.INFINITE);
                animation.setRepeatMode(ValueAnimator.REVERSE);
                animation.addUpdateListener(frame -> {
                    root.setAlpha((Float) frame.getAnimatedValue());
                    root.invalidate();
                });
                animation.start();
            });
            SystemClock.sleep(durationMs);
        } finally {
            instrumentation.runOnMainSync(() -> {
                animation.cancel();
                activity.getWindow().getDecorView().getViewTreeObserver().removeOnDrawListener(listener);
                activity.finish();
            });
            instrumentation.waitForIdleSync();
        }
        assertTrue("Activity did not render multiple frames", draws[0] > 1);
    }

    /** Opt in with rumMetricDataKitUrl. Require HTTP 2xx even when the SDK drops a 4xx batch. */
    @Test
    public void rumMetricsDataKitSmoke() throws Exception {
        String url = InstrumentationRegistry.getArguments().getString("rumMetricDataKitUrl");
        Assume.assumeTrue(url != null && !url.isEmpty());
        int rate = Integer.parseInt(InstrumentationRegistry.getArguments().getString("rumRate", "0"));
        int error = Integer.parseInt(InstrumentationRegistry.getArguments().getString("rumErrorRate", "0"));
        String app = "rumverify_" + System.currentTimeMillis() / 1000 + "_s" + rate + "e" + error;
        setupRum(url, app, rate, error, false, RumMetricType.values());
        exerciseCollectors(app, rate, error);
        flushAndCheckMetricResponse(app);
    }

    private static void flushAndCheckMetricResponse(String app) throws InterruptedException {
        CountDownLatch accepted = new CountDownLatch(1);
        LogUtils.setDebug(true);
        LogUtils.registerInnerLogHandler((level, tag, content) -> {
            if (content.contains("pkg_id:metric-") && content.contains(" Sync Success-[code:2")) {
                android.util.Log.i("RumMetricCheck", app + " " + content);
                accepted.countDown();
            }
        });
        try {
            FTSdk.flushSyncData();
            assertTrue("no DataKit 2xx", accepted.await(20, TimeUnit.SECONDS));
            await(() -> queued() == 0, "metric batch still queued");
        } finally {
            LogUtils.registerInnerLogHandler(null);
            LogUtils.setDebug(false);
        }
    }

    @Test
    public void sqliteManualFlushAndDataKitRetry() throws Exception {
        install(FTSDKConfig.builder(localEndpoint()), false);
        server.enqueue(new MockResponse().setResponseCode(503));
        server.enqueue(new MockResponse().setResponseCode(200).setBody("{}"));
        metrics.addMetricCount("m", "launch");
        metrics.addMetricCount("m", "launch");
        metrics.addMetricCount("m", "launch");
        metrics.addMetric("m", null, Collections.singletonMap("launch", 5L));
        FTSdk.flushSyncData();
        await(() -> server.getRequestCount() == 2 && queued() == 0, "retry did not complete");
        RecordedRequest first = server.takeRequest();
        assertEquals("/v1/write/metric?precision=n", first.getPath());
        String body = decode(first);
        assertEquals(body, decode(server.takeRequest()));
        Set<Long> times = new HashSet<>();
        int sum = 0;
        for (String line : body.split("\n")) {
            assertTrue(line, line.matches("m launch=[15]i [0-9]+"));
            sum += Integer.parseInt(line.substring(9, 10));
            times.add(Long.parseLong(line.split(" ")[2]));
        }
        assertEquals(8, sum);
        assertEquals(4, times.size());
    }

    @Test
    public void manualFlushDoesNotWaitForLaterPoints() throws Exception {
        CountDownLatch firstStarted = new CountDownLatch(1);
        CountDownLatch releaseFirst = new CountDownLatch(1);
        CountDownLatch releaseLate = new CountDownLatch(1);
        install(FTSDKConfig.builder(localEndpoint()).setLineDataModifier((measurement, values) -> {
            try {
                if ("first".equals(measurement)) {
                    firstStarted.countDown();
                    releaseFirst.await(30, TimeUnit.SECONDS);
                } else if ("late".equals(measurement)) {
                    releaseLate.await(30, TimeUnit.SECONDS);
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            return values;
        }), false);
        server.enqueue(new MockResponse().setResponseCode(200).setBody("{}"));
        try {
            metrics.addMetricCount("first", "n");
            assertTrue(firstStarted.await(5, TimeUnit.SECONDS));
            for (int i = 0; i < 51; i++) metrics.addMetricCount("batch", "n");
            FTSdk.flushSyncData();
            metrics.addMetricCount("late", "n");
            releaseFirst.countDown();
            await(() -> server.getRequestCount() == 1 && queued() == 0, "manual flush blocked");
            String body = decode(server.takeRequest());
            assertEquals(52, body.split("\n").length);
            assertFalse(body.contains("late"));
        } finally {
            releaseFirst.countDown();
            releaseLate.countDown();
        }
        await(() -> queued() == 1, "later point must remain cached with automatic sync off");
    }

    @Test
    public void automaticSyncUsesModifiedTagsAndNumericFields() throws Exception {
        install(FTSDKConfig.builder(localEndpoint())
                .setDataModifier((key, value) -> "region".equals(key) ? "masked" : value)
                .setLineDataModifier((measurement, values) -> {
                    if ("checkout".equals(measurement)) values.put("duration_ms", 2.5);
                    return values;
                }), true);
        server.enqueue(new MockResponse().setResponseCode(200).setBody("{}"));
        FTSdk.setAutoSync(true);
        metrics.addMetric("checkout", Collections.singletonMap("region", "original"),
                Collections.singletonMap("duration_ms", 1.25));
        await(() -> server.getRequestCount() == 1 && queued() == 0, "automatic upload did not finish");
        String line = decode(server.takeRequest());
        assertTrue(line, line.matches("checkout,region=masked duration_ms=2[.]5 [0-9]+\n"));
    }

    @Test
    public void fileCacheAndDataWayRequestUseOriginalPointTimes() throws Exception {
        install(FTSDKConfig.builder(localEndpoint(), "mock+token/="), true);
        server.enqueue(new MockResponse().setResponseCode(200).setBody("{}"));
        long t = 1797700794000000000L;
        metrics.addMetricCount("m", null, "crash", t);
        metrics.addMetric("m", null, Collections.singletonMap("crash", 1L), t);
        await(() -> queued() == 2, "file queue not populated");
        assertEquals(0, server.getRequestCount());
        FTSdk.flushSyncData();
        await(() -> server.getRequestCount() == 1 && queued() == 0, "DataWay upload not drained");
        RecordedRequest r = server.takeRequest();
        Uri uri = Uri.parse(r.getPath());
        assertEquals("/v1/write/metric", uri.getPath());
        assertEquals("mock+token/=", uri.getQueryParameter("token"));
        assertEquals("true", uri.getQueryParameter("to_headless"));
        assertEquals("n", uri.getQueryParameter("precision"));
        String line = "m crash=1i " + t + "\n";
        assertEquals(line + line, decode(r));
    }

    private String decode(RecordedRequest request) throws Exception {
        assertEquals("POST", request.getMethod());
        assertTrue(request.getHeader("X-Pkg-Id").matches("rumm-[0-9a-z]+\\..+"));
        assertEquals("deflate", request.getHeader("Content-Encoding"));
        assertEquals("text/plain", request.getHeader("Content-Type"));
        try (InflaterInputStream input = new InflaterInputStream(new ByteArrayInputStream(request.getBody()))) {
            ByteArrayOutputStream result = new ByteArrayOutputStream();
            byte[] b = new byte[1024];
            int n;
            while ((n = input.read(b)) != -1) result.write(b, 0, n);
            return result.toString("UTF-8");
        }
    }

    @Test
    public void explicitCallsAreIndependentOfRumSamplingAcrossInstalls() throws Exception {
        String endpoint = localEndpoint();
        for (int rate : new int[]{0, 10, 100}) {
            install(FTSDKConfig.builder(endpoint), false);
            InstrumentationRegistry.getInstrumentation().runOnMainSync(() ->
                    FTSdk.initRUMWithConfig(new FTRUMConfig().setRumAppId("sample-" + rate)
                            .setSessionSamplingRate(rate).setSessionOnErrorSamplingRate(0)));
            metrics.addMetricCount("checkout", "started");
            FTSdk.initMetricsWithConfig(new FTMetricsConfig().setRumLinkKeys("app_id"));
            metrics.addMetricCount("checkout", "started");
            metrics.addMetric("checkout", null, Collections.singletonMap("completed", 2L));
            await(() -> queued() == 3, "unexpected count at sampling rate " + rate);
            String body = SyncTaskManager.buildRequestBody(
                    FTDataStoreManager.get().queryDataByDataByTypeLimit(3, METRIC), "unused");
            assertTrue(body, body.contains("checkout started=1i "));
            assertTrue(body, body.contains("checkout,app_id=sample-" + rate + " started=1i "));
            assertTrue(body, body.contains("checkout,app_id=sample-" + rate + " completed=2i "));
            FTSdk.clearAllData();
            FTSdk.shutDown();
        }
    }

    @Test
    public void snapshotLinksAndZeroRumSampling() throws Exception {
        metrics.addMetricCount("before_install", "launch");
        install(FTSDKConfig.builder(localEndpoint()).setDataModifier((key, value) ->
                "device_uuid".equals(key) ? "masked" : value), false);
        FTMetricsConfig defaults = new FTMetricsConfig().setRumLinkKeys("app_id");
        FTSdk.initMetricsWithConfig(defaults);
        defaults.setRumLinkKeys("device_uuid");
        metrics.addMetricCount("standalone", "launch");
        InstrumentationRegistry.getInstrumentation().runOnMainSync(() ->
                FTSdk.initRUMWithConfig(new FTRUMConfig().setRumAppId("test-app")
                        .setSessionSamplingRate(0).setSessionOnErrorSamplingRate(0)));
        Map<String, String> tags = new HashMap<>();
        tags.put("app_id", "business");
        List<String> keys = new ArrayList<>(Arrays.asList("app_id", "device_uuid", "session_id", "app_id"));
        metrics.addMetricCount("active", tags, "count", keys);
        assertEquals("business", tags.get("app_id"));
        tags.clear();
        keys.clear();
        metrics.addMetricCount("empty", null, "count", keys);
        metrics.addMetricCount("global", "launch");
        metrics.addMetricCount("history", null, "crash", 100L);
        FTSdk.setEnableAccessAndroidID(false);
        metrics.addMetricCount("private", Collections.singletonMap("device_uuid", "fallback"), "count",
                Collections.singletonList("device_uuid"));
        metrics.addMetricCount("invalid", null, "launch", 0);
        metrics.addMetricCount("invalid", "a\nb");
        metrics.addMetric("invalid", null, Collections.singletonMap("x", Double.NaN));
        await(() -> queued() == 6, "metrics must be independent of session sampling");
        String body = SyncTaskManager.buildRequestBody(
                FTDataStoreManager.get().queryDataByDataByTypeLimit(20, METRIC), "unused");
        assertTrue(body, body.contains("standalone launch=1i "));
        assertTrue(body, body.contains("active,app_id=test-app,device_uuid=masked count=1i "));
        assertTrue(body, body.contains("empty count=1i "));
        assertTrue(body, body.contains("global,app_id=test-app launch=1i "));
        assertTrue(body, body.contains("history crash=1i 100\n"));
        assertTrue(body, body.contains("private count=1i "));
        assertFalse(body, body.contains("sdk_data_id"));
        assertEquals(0, server.getRequestCount());
        FTSdk.clearAllData();
        assertEquals(0, queued());
        FTSdk.shutDown();
        metrics.addMetricCount("after_shutdown", "launch");
    }

    /**
     * Opt-in only. Verify source=android_sdk_validation in DQL after this test.
     * A drained local cache alone cannot distinguish a successful upload from an HTTP 4xx.
     */
    @Test
    public void dataKitSmoke() {
        String url = InstrumentationRegistry.getArguments().getString("metricDataKitUrl");
        Assume.assumeTrue(url != null && !url.isEmpty());
        install(FTSDKConfig.builder(url).setServiceName("df_rum_android").setEnv(EnvType.PROD), false);
        Map<String, String> tags = new HashMap<>();
        tags.put("service", "df_rum_android");
        tags.put("env", "prod");
        tags.put("platform", "android");
        tags.put("demo_set", "mobile_app_demo");
        tags.put("source", "android_sdk_validation");
        long start = System.currentTimeMillis() / 1000 - 252;
        for (int i = 0; i < 20; i++) {
            long t = (start + i * 12L) * 1_000_000_000L;
            if (i < 15) metrics.addMetricCount("mobile_app", tags, "launch", t);
            if (i == 15) metrics.addMetric("mobile_app", tags, Collections.singletonMap("launch", 5L), t);
            if (i < 12) {
                Map<String, String> active = new HashMap<>(tags);
                active.put("action_type", "active");
                active.put("device_uuid", String.format(Locale.ROOT, "demo_%02d", i % 8 + 1));
                metrics.addMetricCount("mobile_app", active, "event_count", t + 1_000_000_000L);
            }
            if (i == 7 || i == 17) metrics.addMetricCount("mobile_app", tags, "crash", t + 4_000_000_000L);
        }
        await(() -> queued() == 30, "unexpected batch size");
        android.util.Log.i("MetricsSmoke", "start_s=" + start + " end_s=" + (start + 228)
                + " points=30 launches=20 crashes=2 devices=8");
        FTSdk.flushSyncData();
        await(() -> queued() == 0, "metrics still queued");
    }

    /** Separate opt-in probe. Compare count and sum in DQL for automatic vs. identical explicit times. */
    @Test
    public void dataKitTimestampSmoke() {
        String url = InstrumentationRegistry.getArguments().getString("metricDataKitUrl");
        Assume.assumeTrue(url != null && !url.isEmpty());
        install(FTSDKConfig.builder(url), false);
        Map<String, String> tags = Collections.singletonMap("source", "android_sdk_precision");
        for (int i = 0; i < 3; i++) metrics.addMetricCount("mobile_app", tags, "launch");
        metrics.addMetric("mobile_app", tags, Collections.singletonMap("launch", 5L));
        long t = (System.currentTimeMillis() - 1000L) * 1_000_000L;
        metrics.addMetricCount("mobile_app", tags, "crash", t);
        metrics.addMetricCount("mobile_app", tags, "crash", t);
        await(() -> queued() == 6, "expected four launch and two crash points");
        FTSdk.flushSyncData();
        await(() -> queued() == 0, "metrics still queued");
    }

    /** Probe the target workspace's resolution independently of the SDK's automatic clock. */
    @Test
    public void dataKitIntervalSmoke() {
        String url = InstrumentationRegistry.getArguments().getString("metricDataKitUrl");
        Assume.assumeTrue(url != null && !url.isEmpty());
        install(FTSDKConfig.builder(url), false);
        Map<String, String> tags = Collections.singletonMap("source", "android_sdk_interval");
        long baseMs = (System.currentTimeMillis() / 60000L - 1) * 60000L;
        long[] offsets = {1, 2, 10, 100, 250, 500, 999, 1000, 1500, 2000, 3000, 4999, 5000, 9999, 10000, 20000};
        for (long ms : offsets) {
            metrics.addMetric("mobile_app", tags, Collections.singletonMap("duration_ms", ms),
                    (baseMs + ms) * 1_000_000L);
        }
        await(() -> queued() == offsets.length, "expected all interval points before upload");
        FTSdk.flushSyncData();
        await(() -> queued() == 0, "metrics still queued");
    }
}
