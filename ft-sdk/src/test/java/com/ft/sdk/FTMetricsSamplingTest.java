package com.ft.sdk;

import com.ft.sdk.garble.bean.DataType;
import com.ft.sdk.garble.bean.RemoteConfigBean;
import com.ft.sdk.garble.bean.SyncData;
import com.ft.sdk.garble.db.FTDataStoreManager;
import com.ft.sdk.garble.threadpool.DataProcessThreadPool;
import com.ft.sdk.garble.threadpool.RemoteConfigThreadPool;
import com.ft.sdk.garble.utils.Constants;
import com.ft.sdk.garble.utils.Utils;
import com.google.mockwebserver.MockResponse;
import com.google.mockwebserver.MockWebServer;

import org.json.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.powermock.reflect.Whitebox;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.Implementation;
import org.robolectric.annotation.Implements;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 31)
public class FTMetricsSamplingTest {
    @Implements(value = Utils.class, isInAndroidSdk = false)
    public static class FixedRandom {
        static int draws;

        @Implementation protected static float generateRandomNumber() {
            draws++;
            return 10.5f;
        }
    }

    // Hold pending writes until after any reconfiguration, then inspect the stored lines.
    private final ThreadPoolExecutor queue = new ThreadPoolExecutor(1, 1, 0, TimeUnit.MILLISECONDS,
            new LinkedBlockingQueue<>()) {
        @Override public void execute(Runnable task) {
            getQueue().add(task);
        }
    };
    private ThreadPoolExecutor previous;
    private final FTMetrics metrics = FTMetrics.getInstance();
    private final FTSDKConfig base = FTSDKConfig.builder().setOnlySupportMainProcess(false)
            .setUseFileDataStore(true).setAutoSync(false).setRemoteConfiguration(false)
            .setEnableDataFilter(false);

    @Before public void clearRemoteCache() {
        Utils.getSharedPreferences(FTApplication.getApplication()).edit()
                .remove(Constants.FT_REMOTE_CONFIG).remove(Constants.FT_REMOTE_CONFIG_FETCH_TIME).commit();
    }

    private void install() {
        FTSdk.install(base);
        // Other test classes can leave metrics in the SDK's persistent file store.
        FTSdk.clearAllData();
        previous = DataProcessThreadPool.get().getExecutor();
        Whitebox.setInternalState(DataProcessThreadPool.get(), "executor", queue);
    }

    private void stop() {
        Whitebox.setInternalState(DataProcessThreadPool.get(), "executor", previous);
        queue.getQueue().clear();
        FTSdk.clearAllData();
        FTSdk.shutDown();
    }

    @After public void shutdown() {
        if (FTSdk.checkInstallState()) stop();
        queue.shutdownNow();
        clearRemoteCache();
    }

    private List<SyncData> stored() {
        Runnable task;
        while ((task = queue.getQueue().poll()) != null) task.run();
        return FTDataStoreManager.get().queryDataByDataByTypeLimit(20, DataType.METRIC);
    }

    @Config(shadows = FixedRandom.class)
    @Test public void samplesOncePerPointBeforeEnqueueWithoutScalingValues() {
        install();
        Map<String, Number> fields = new LinkedHashMap<>();
        fields.put("count", 3L);
        fields.put("latency", 42.5);
        FTSdk.initMetricsWithConfig(new FTMetricsConfig().setMetricsSamplingRate(10.4f));
        FixedRandom.draws = 0;
        metrics.addMetric("global", null, fields);
        assertTrue(queue.getQueue().isEmpty());
        metrics.addMetric("override", null, fields, 123L, null, 10.6f);
        metrics.addMetricCount("counter", "click", 10.6f);
        metrics.addMetricCount("global", "click");
        assertEquals(4, FixedRandom.draws);

        FTSdk.initMetricsWithConfig(new FTMetricsConfig().setMetricsSamplingRate(0));
        List<SyncData> rows = stored();
        assertEquals(2, rows.size());
        String lines = rows.get(0).getDataString() + rows.get(1).getDataString();
        assertTrue(lines, lines.contains("override count=3i,latency=42.5 123\n"));
        assertTrue(lines, lines.contains("counter click=1i "));
        assertEquals(4, FixedRandom.draws);
    }

    @Test public void perCallRatesAndTagListsOverrideIndependentSnapshots() {
        install();
        metrics.onRumInitialized(new FTRUMConfig().setRumAppId("sample")
                .addGlobalContext(Constants.KEY_RUM_APP_ID, "sample"));
        FTMetricsConfig config = new FTMetricsConfig().setMetricsSamplingRate(0).setRumLinkKeys("app_id");
        FTSdk.initMetricsWithConfig(config);
        config.setMetricsSamplingRate(100).setRumLinkKeys();
        long time = Utils.getCurrentNanoTime();
        metrics.addMetricCount("drop", null, "n", time);
        metrics.addMetricCount("keep", null, "n", time, null, 100);
        metrics.addMetric("plain", null, Collections.singletonMap("n", 2), Collections.emptyList(), 100);
        metrics.addMetricCount("drop", null, "n", Collections.emptyList());
        FTSdk.initMetricsWithConfig(config);
        metrics.addMetricCount("drop", null, "n", null, 0);
        metrics.addMetric("drop", null, Collections.singletonMap("n", 3), null, 0);
        metrics.addMetricCount("keep_old_signature", null, "n", 10);

        List<SyncData> rows = stored();
        assertEquals(3, rows.size());
        String lines = rows.get(0).getDataString() + rows.get(1).getDataString() + rows.get(2).getDataString();
        assertTrue(lines, lines.contains("keep,app_id=sample n=1i " + time + "\n"));
        assertTrue(lines, lines.contains("plain n=2i "));
        assertTrue(lines, lines.contains("keep_old_signature n=1i 10\n"));
    }

    @Test public void customZeroDoesNotDisableAutomaticRumMetrics() {
        install();
        FTSdk.initMetricsWithConfig(new FTMetricsConfig().setMetricsSamplingRate(0));
        metrics.onRumInitialized(new FTRUMConfig().setRumAppId("sample")
                .addGlobalContext(Constants.KEY_RUM_APP_ID, "sample")
                .setSessionSamplingRate(0).setSessionOnErrorSamplingRate(0)
                .setEnableTraceUserAction(true).setRumMetrics(RumMetricType.ACTIVE));
        metrics.addMetricCount("rum_metrics", "manual");
        FTMetrics.rum().launch(Constants.ACTION_TYPE_LAUNCH_COLD, 50, Utils.getCurrentNanoTime(), null);
        List<SyncData> rows = stored();
        assertEquals(1, rows.size());
        assertTrue(rows.get(0).getDataString().contains(" launch=1i "));
    }

    @Test public void invalidOverridesDropOnlyThatPointAndReinstallRestoresFullSampling() {
        install();
        for (float invalid : new float[]{-1, 101, Float.NaN, Float.NEGATIVE_INFINITY, Float.POSITIVE_INFINITY}) {
            metrics.addMetricCount("bad", "n", invalid);
        }
        metrics.addMetricCount("default", "n");
        assertEquals(1, stored().size());
        FTSdk.initMetricsWithConfig(new FTMetricsConfig().setMetricsSamplingRate(0));
        metrics.install(base);
        metrics.addMetricCount("reinstalled", "n");
        assertEquals(2, stored().size());
    }

    @Test public void cachedZeroAppliesBeforeLocalSetupAndLeavesRumAndPerCallOverridesIndependent() {
        Utils.getSharedPreferences(FTApplication.getApplication()).edit().putString(
                Constants.FT_REMOTE_CONFIG, "{\"content\":{\"metricsSamplingRate\":0}}").commit();
        base.setRemoteConfiguration(true);
        install();
        metrics.addMetricCount("before_config", "drop");
        FTSdk.initMetricsWithConfig(new FTMetricsConfig().setMetricsSamplingRate(100).setRumLinkKeys("app_id"));
        metrics.onRumInitialized(new FTRUMConfig().setRumAppId("sample")
                .addGlobalContext(Constants.KEY_RUM_APP_ID, "sample")
                .setEnableTraceUserAction(true).setRumMetrics(RumMetricType.ACTIVE));
        metrics.addMetric("manual", null, Collections.singletonMap("drop", 1));
        metrics.addMetricCount("override", "keep", 100);
        FTMetrics.rum().launch(Constants.ACTION_TYPE_LAUNCH_COLD, 50, Utils.getCurrentNanoTime(), null);
        List<SyncData> rows = stored();
        assertEquals(2, rows.size());
        String lines = rows.get(0).getDataString() + rows.get(1).getDataString();
        assertTrue(lines, lines.contains("override,app_id=sample keep=1i "));
        assertTrue(lines, lines.contains(" launch=1i "));

        stop();
        base.setRemoteConfiguration(false);
        install();
        metrics.addMetricCount("local", "keep");
        assertEquals(1, stored().size());
    }

    @Test public void fetchedRatesAffectOnlyNewPointsAndCallbackOverrideSurvivesRestart() throws Exception {
        MockWebServer server = new MockWebServer();
        server.play();
        try {
            LinkedBlockingQueue<Boolean> results = new LinkedBlockingQueue<>();
            base.setRemoteConfiguration(true).setRemoteConfigMiniUpdateInterval(0)
                    .setRemoteConfigurationCallBack(new FTRemoteConfigManager.FetchResult() {
                        @Override public RemoteConfigBean onConfigSuccessFetched(RemoteConfigBean bean, String json) {
                            if (Float.valueOf(12.5f).equals(bean.getMetricsSamplingRate())) {
                                bean.setMetricsSamplingRate(0);
                            }
                            return bean;
                        }

                        @Override public void onResult(boolean success) {
                            results.add(success);
                        }
                    });
            install();
            FTSdk.initMetricsWithConfig(new FTMetricsConfig().setMetricsSamplingRate(0));
            metrics.addMetricCount("before", "drop");
            server.enqueue(new MockResponse().setBody("{\"content\":{\"metricsSamplingRate\":100}}"));
            FTSdk.initRUMWithConfig(new FTRUMConfig().setRumAppId("sample"));
            FTSdk.setDatakitUrl(server.getUrl("/").toString());
            awaitUpdate(results);
            FTSdk.initMetricsWithConfig(new FTMetricsConfig().setMetricsSamplingRate(0).setRumLinkKeys("app_id"));
            metrics.addMetricCount("after", "keep");
            metrics.addMetricCount("override", "drop", 0);

            for (String content : new String[]{"{}", "{\"metricsSamplingRate\":101}"}) {
                String response = "{\"content\":" + content + "}";
                server.enqueue(new MockResponse().setBody(response));
                FTSdk.updateRemoteConfig();
                awaitUpdate(results);
                assertEquals(100f, FTSdk.getRemoteMetricsSamplingRate(), 0f);
                RemoteConfigBean cached = cachedConfig();
                assertEquals(Utils.toMD5(response), cached.getMd5());
                assertNull(cached.getMetricsSamplingRate());
            }
            server.enqueue(new MockResponse().setBody("{\"content\":{\"metricsSamplingRate\":12.5}}"));
            FTSdk.updateRemoteConfig();
            awaitUpdate(results);
            FTSdk.initMetricsWithConfig(new FTMetricsConfig().setMetricsSamplingRate(100));
            metrics.addMetricCount("after_callback", "drop");
            List<SyncData> rows = stored();
            assertEquals(1, rows.size());
            assertTrue(rows.get(0).getDataString().contains("after,app_id=sample keep=1i "));

            stop();
            install();
            metrics.addMetricCount("restored", "drop");
            assertTrue(stored().isEmpty());
            assertEquals(0f, FTSdk.getRemoteMetricsSamplingRate(), 0f);
        } finally {
            server.shutdown();
        }
    }

    @Test public void datawayRatesAreScopedToTheAppAndDeletionTakesEffectOnRestart() throws Exception {
        MockWebServer server = new MockWebServer();
        server.play();
        try {
            LinkedBlockingQueue<Boolean> results = new LinkedBlockingQueue<>();
            LinkedBlockingQueue<String> changes = new LinkedBlockingQueue<>();
            base.setRemoteConfiguration(true).setRemoteConfigMiniUpdateInterval(0)
                    .setRemoteConfigurationCallBack(new FTRemoteConfigManager.FetchResult() {
                        @Override public RemoteConfigBean onConfigSuccessFetched(RemoteConfigBean bean, String json) {
                            changes.add(json);
                            return null;
                        }

                        @Override public void onResult(boolean success) {
                            results.add(success);
                        }
                    });
            install();
            String response = "{\"content\":{\"R.sample.metricsSamplingRate\":12.5,"
                    + "\"R.sample.label\":\"R.sample.release\",\"R.sample.logSamplingRate\":25}}";
            server.enqueue(new MockResponse().setBody(response));
            FTSdk.initRUMWithConfig(new FTRUMConfig().setRumAppId("sample"));
            FTSdk.setDatawayUrl(server.getUrl("/").toString(), "test-token");
            awaitUpdate(results);
            assertEquals(12.5f, FTSdk.getRemoteMetricsSamplingRate(), 0f);
            JSONObject content = new JSONObject(changes.remove());
            assertEquals(12.5, content.getDouble("metricsSamplingRate"), 0d);
            assertEquals("R.sample.release", content.getString("label"));
            RemoteConfigBean cached = cachedConfig();
            assertEquals(Utils.toMD5(response), cached.getMd5());
            assertEquals(12.5f, cached.getMetricsSamplingRate(), 0f);
            assertEquals(25f, cached.getLogSamplingRate(), 0f);
            assertEquals("R.sample.release", new JSONObject(cached.getContentJsonString()).getString("label"));

            server.enqueue(new MockResponse().setBody(response));
            FTSdk.updateRemoteConfig();
            awaitUpdate(results);
            assertTrue(changes.isEmpty());

            server.enqueue(new MockResponse().setBody("{\"content\":{\"R.other.metricsSamplingRate\":100}}"));
            FTSdk.updateRemoteConfig();
            awaitUpdate(results);
            assertEquals(12.5f, FTSdk.getRemoteMetricsSamplingRate(), 0f);
            assertNull(cachedConfig().getMetricsSamplingRate());

            server.enqueue(new MockResponse().setBody("{\"content\":{\"R.sample.metricsSamplingRate\":0}}"));
            FTSdk.updateRemoteConfig();
            awaitUpdate(results);
            assertEquals(0f, cachedConfig().getMetricsSamplingRate(), 0f);
            server.enqueue(new MockResponse().setBody("{\"content\":{}}"));
            FTSdk.updateRemoteConfig();
            awaitUpdate(results);
            assertNull(cachedConfig().getMetricsSamplingRate());
            metrics.addMetricCount("before_restart", "drop");
            assertTrue(stored().isEmpty());
            stop();
            install();
            assertNull(FTSdk.getRemoteMetricsSamplingRate());
            metrics.addMetricCount("after_restart", "keep");
            assertEquals(1, stored().size());
        } finally {
            server.shutdown();
        }
    }

    private RemoteConfigBean cachedConfig() {
        String json = Utils.getSharedPreferences(FTApplication.getApplication())
                .getString(Constants.FT_REMOTE_CONFIG, null);
        return RemoteConfigBean.buildFromConfigJson(json);
    }

    private void awaitUpdate(LinkedBlockingQueue<Boolean> results) throws Exception {
        assertEquals(Boolean.TRUE, results.poll(5, TimeUnit.SECONDS));
        // The fetch result is delivered just before the worker clears its running flag.
        RemoteConfigThreadPool.get().getExecutor().submit(() -> {}).get(5, TimeUnit.SECONDS);
    }
}
