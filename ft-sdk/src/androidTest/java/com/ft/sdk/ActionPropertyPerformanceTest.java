package com.ft.sdk;

import android.app.Application;
import android.app.Instrumentation;
import android.content.Context;
import android.os.Build;
import android.os.Bundle;
import android.os.SystemClock;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import com.ft.sdk.garble.bean.DataType;
import com.ft.sdk.garble.bean.SyncData;
import com.ft.sdk.garble.db.FTDBManager;
import com.ft.sdk.garble.db.FTDataStore;
import com.ft.sdk.garble.db.FTDataStoreManager;
import com.ft.sdk.garble.threadpool.DataProcessThreadPool;
import com.ft.sdk.garble.threadpool.DataUploadThreadPool;
import com.ft.sdk.garble.threadpool.EventConsumerThreadPool;
import com.ft.test.utils.LineProtocolData;
import com.google.mockwebserver.MockResponse;
import com.google.mockwebserver.MockWebServer;
import com.google.mockwebserver.RecordedRequest;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Assume;
import org.junit.Test;
import org.junit.runner.RunWith;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.zip.InflaterInputStream;

import static org.junit.Assert.*;

/**
 * Opt-in Android/SQLite/HTTP benchmark; never uploads to a remote service.
 * Run only this class with -e actionPropertyPerf true. The JSON contains every round,
 * including warmups. Compare paired rounds, not the fastest individual sample.
 */
@RunWith(AndroidJUnit4.class)
public class ActionPropertyPerformanceTest {
    private static final int PAGE_SIZE = 50;
    private static final long TIMEOUT_SECONDS = 60;
    private static final String[] PROPERTY_KEYS = propertyKeys();
    private Instrumentation instrumentation;
    private Context context;
    private MockWebServer server;
    private FTDataStore realStore;
    private volatile Batch activeBatch;
    private int consumedRequests;
    private int roundSequence;
    private final JSONArray results = new JSONArray();
    private final List<HashMap<String, Object>> inputProperties = new ArrayList<>();

    @Test
    public void compareNoPropertiesWith300SevenDigitProperties() throws Exception {
        Bundle args = InstrumentationRegistry.getArguments();
        Assume.assumeTrue("Explicit benchmark opt-in required",
                "true".equals(args.getString("actionPropertyPerf")));
        int actions = bounded(args, "actions", 200, 50, 500);
        int rounds = bounded(args, "rounds", 6, 2, 10);
        for (int i = 0; i < actions; i++) inputProperties.add(properties(i));
        instrumentation = InstrumentationRegistry.getInstrumentation();
        context = instrumentation.getTargetContext();
        // This test clears its SDK cache. Do not allow it to target the user's sample/business app.
        assertEquals("Use the library instrumentation APK", "com.ft.sdk.test", context.getPackageName());
        JSONObject report = new JSONObject()
                .put("passed", false).put("sdk_version", BuildConfig.FT_SDK_VERSION)
                .put("run_id", args.getString("runId", "manual"))
                .put("device", Build.MANUFACTURER + " " + Build.MODEL)
                .put("android_api", Build.VERSION.SDK_INT).put("abis", new JSONArray(Arrays.asList(Build.SUPPORTED_ABIS)))
                .put("actions_per_round", actions).put("measured_pairs", rounds)
                .put("property_composition", "300 seven-digit integers (1000000..9999999); deterministic per-event values")
                .put("page_size", PAGE_SIZE).put("compression", "deflate")
                .put("transport", "device loopback HTTP 200; no external network")
                .put("data_process_workers", 2).put("rounds", results);
        server = new MockWebServer();
        // A fixed response queue avoids any validation/JSON work on the timed HTTP path.
        for (int i = 0; i < 300; i++) server.enqueue(new MockResponse().setResponseCode(200));
        server.play();
        try {
            instrumentation.runOnMainSync(() -> {
                FTAutoTrack.startApp((Application) context.getApplicationContext());
                // The benchmark uses two workers in both cases, instead of all device cores.
                DataProcessThreadPool.get().getExecutor().setCorePoolSize(2);
                FTSdk.install(FTSDKConfig.builder(server.getUrl("/").toString())
                        .setDebug(false).setAutoSync(false).setEnableDataFilter(false)
                        .setRemoteConfiguration(false).setOnlySupportMainProcess(false)
                        .setNeedTransformOldCache(false).setUseFileDataStore(false)
                        .setCompressIntakeRequests(true).setCustomSyncPageSize(PAGE_SIZE)
                        .setSyncSleepTime(0).setDataSyncRetryCount(0));
                FTSdk.clearAllData();
                FTSdk.initRUMWithConfig(new FTRUMConfig().setRumAppId("action-property-perf")
                        .setSessionSamplingRate(100).setRumCacheLimitCount(10000)
                        .setLastInteractionIdentifier(null));
            });
            realStore = FTDataStoreManager.get();
            assertTrue("Must measure real SQLite, not file-store fallback", realStore instanceof FTDBManager);
            assertEquals(2, DataProcessThreadPool.get().getExecutor().getCorePoolSize());
            installStoreProbe();
            awaitIdle();
            // Prime both branches, database pages, compression, HTTP and ART before measurement.
            for (int i = 0; i < 2; i++) {
                runBatch(50, false, true, -1, 0);
                runBatch(50, true, true, -1, 1);
            }
            for (int pair = 0; pair < rounds; pair++) {
                boolean propertyFirst = pair % 2 != 0;
                runBatch(actions, propertyFirst, false, pair, 0);
                runBatch(actions, !propertyFirst, false, pair, 1);
                writeReport(report);
                Bundle status = new Bundle();
                status.putString("stream", "\nAction property benchmark pair " + (pair + 1) + "/" + rounds + " verified\n");
                instrumentation.sendStatus(0, status);
            }
            report.put("passed", true);
        } finally {
            try {
                writeReport(report);
            } finally {
                activeBatch = null;
                instrumentation.runOnMainSync(FTSdk::shutDown);
                server.shutdown();
            }
        }
    }

    private void runBatch(int count, boolean withProperties, boolean warmup, int pair, int order) throws Exception {
        awaitIdle();
        assertEquals("Previous batch must be drained", 0, realStore.queryTotalCount(DataType.RUM_APP));
        String prefix = String.format(Locale.US, "perf_%03d_", roundSequence++);
        List<HashMap<String, Object>> properties = new ArrayList<>();
        String[] names = new String[count];
        for (int i = 0; i < count; i++) {
            names[i] = prefix + i;
            properties.add(withProperties ? inputProperties.get(i) : null);
        }
        // All payload construction is outside the timing window; inputs remain immutable.
        Batch batch = new Batch(prefix, count);
        activeBatch = batch;
        long[] calls = new long[count];
        instrumentation.runOnMainSync(() -> {
            batch.beginNs = System.nanoTime();
            for (int i = 0; i < count; i++) {
                long start = System.nanoTime();
                batch.callStartNs[i] = start;
                FTRUMGlobalManager.get().addAction(names[i], "custom", properties.get(i));
                calls[i] = System.nanoTime() - start;
            }
        });
        assertTrue("All Actions must finish real database writes", batch.inserted.await(TIMEOUT_SECONDS, TimeUnit.SECONDS));
        awaitIdle();
        List<SyncData> records = realStore.queryDataByDataByTypeLimit(0, DataType.RUM_APP);
        Set<String> actionIds = new HashSet<>();
        Set<String> persistedNames = new HashSet<>();
        long actionBytes = 0;
        int otherRecords = 0;
        for (SyncData record : records) {
            batch.pendingDeleteIds.add(record.getId());
            String line = record.getDataString().trim();
            LineProtocolData parsed = new LineProtocolData(line);
            if (!"action".equals(parsed.getMeasurement())) {
                otherRecords++;
                continue;
            }
            validateAction(parsed, prefix, count, properties, persistedNames);
            assertTrue("Unique persisted action IDs", actionIds.add(parsed.getTagAsString("action_id")));
            actionBytes += line.getBytes(StandardCharsets.UTF_8).length;
        }
        assertEquals("No missing or duplicate stored Actions", count, persistedNames.size());
        if (!warmup) assertEquals("Measured upload must contain only Actions", 0, otherRecords);
        batch.deleted = new CountDownLatch(1);
        long flushStart = System.nanoTime();
        FTSdk.flushSyncData();
        assertTrue("HTTP success must lead to all cached records being deleted",
                batch.deleted.await(TIMEOUT_SECONDS, TimeUnit.SECONDS));
        long uploadNs = batch.deleteEndNs - flushStart;
        awaitIdle();
        assertEquals("Upload cache drained", 0, realStore.queryTotalCount(DataType.RUM_APP));
        int requests = server.getRequestCount() - consumedRequests;
        assertEquals("No retries or unexpected requests", (records.size() + PAGE_SIZE - 1) / PAGE_SIZE, requests);
        Set<String> uploadedNames = new HashSet<>();
        Set<String> uploadedIds = new HashSet<>();
        long compressedBytes = 0;
        long plainBytes = 0;
        for (int i = 0; i < requests; i++) {
            RecordedRequest request = server.takeRequest();
            consumedRequests++;
            assertEquals("POST", request.getMethod());
            assertEquals("Real SDK compression enabled", "deflate", request.getHeader("Content-Encoding"));
            compressedBytes += request.getBody().length;
            byte[] decoded = inflate(request.getBody());
            plainBytes += decoded.length;
            for (String line : new String(decoded, StandardCharsets.UTF_8).split("\n")) {
                if (line.trim().isEmpty()) continue;
                LineProtocolData parsed = new LineProtocolData(line);
                if (!"action".equals(parsed.getMeasurement())) continue;
                validateAction(parsed, prefix, count, properties, uploadedNames);
                assertTrue("Unique uploaded action IDs", uploadedIds.add(parsed.getTagAsString("action_id")));
            }
        }
        assertEquals(persistedNames, uploadedNames);
        assertEquals(actionIds, uploadedIds);
        activeBatch = null;
        double storeMs = (batch.lastInsertNs - batch.beginNs) / 1e6;
        results.put(new JSONObject().put("scenario", withProperties ? "properties_300" : "no_properties")
                .put("warmup", warmup).put("pair", pair).put("order", order).put("actions", count)
                .put("api_us", stats(calls, 1000)).put("db_call_us", stats(batch.dbNs, 1000))
                .put("action_to_stored_ms", stats(batch.latencyNs, 1e6))
                .put("all_stored_ms", storeMs).put("store_actions_per_second", count * 1000.0 / storeMs)
                .put("upload_and_delete_ms", uploadNs / 1e6)
                .put("upload_actions_per_second", count * 1e9 / uploadNs)
                .put("stored_action_bytes", actionBytes).put("stored_bytes_per_action", actionBytes / (double) count)
                .put("http_requests", requests).put("http_deflate_body_bytes", compressedBytes)
                .put("http_plain_body_bytes", plainBytes).put("non_action_records", otherRecords)
                .put("stored_actions_verified", persistedNames.size()).put("uploaded_actions_verified", uploadedNames.size()));
    }

    private static HashMap<String, Object> properties(int event) {
        HashMap<String, Object> values = new HashMap<>(400);
        Random random = new Random(17031L + event);
        for (int i = 0; i < 300; i++) {
            String key = PROPERTY_KEYS[i];
            values.put(key, 1_000_000 + random.nextInt(9_000_000));
        }
        return values;
    }

    private static String[] propertyKeys() {
        String[] keys = new String[300];
        for (int i = 0; i < keys.length; i++) keys[i] = String.format(Locale.US, "property_%03d", i);
        return keys;
    }

    private static void validateAction(LineProtocolData parsed, String prefix, int count,
                                       List<HashMap<String, Object>> properties, Set<String> seen) {
        String name = parsed.getTagAsString("action_name");
        assertTrue("Expected batch name", name.startsWith(prefix));
        int index = Integer.parseInt(name.substring(prefix.length()));
        assertTrue(index >= 0 && index < count);
        assertTrue("No duplicate Action " + name, seen.add(name));
        HashMap<String, Object> expected = properties.get(index);
        for (int i = 0; i < 300; i++) {
            String key = PROPERTY_KEYS[i];
            Object actual = parsed.getField(key);
            if (expected == null) assertNull("Baseline must have no custom property", actual);
            else if (expected.get(key) instanceof Number) {
                assertTrue("Numeric field must survive serialization: " + key, actual instanceof Number);
                assertEquals(((Number) expected.get(key)).doubleValue(), ((Number) actual).doubleValue(), 0.000001);
            } else assertEquals(expected.get(key), actual);
        }
    }

    /** Transparent test-only proxy: calls the actual SQLite store, never substitutes storage. */
    private void installStoreProbe() throws Exception {
        FTDataStore probe = (FTDataStore) Proxy.newProxyInstance(FTDataStore.class.getClassLoader(),
                new Class<?>[]{FTDataStore.class}, (proxy, method, args) -> {
                    Batch batch = activeBatch;
                    int index = -1;
                    if (batch != null && "insertFtOperation".equals(method.getName())) {
                        String line = ((SyncData) args[0]).getDataString();
                        String marker = "action_name=" + batch.prefix;
                        int start = line.indexOf(marker);
                        if (line.startsWith("action,") && start >= 0) {
                            start += marker.length();
                            int end = start;
                            while (end < line.length() && Character.isDigit(line.charAt(end))) end++;
                            index = Integer.parseInt(line.substring(start, end));
                        }
                    }
                    long before = index >= 0 ? System.nanoTime() : 0;
                    Object value;
                    try { value = method.invoke(realStore, args); }
                    catch (InvocationTargetException e) { throw e.getCause(); }
                    long after = System.nanoTime();
                    if (index >= 0 && Boolean.TRUE.equals(value)) {
                        synchronized (batch) {
                            batch.dbNs[index] = after - before;
                            batch.latencyNs[index] = after - batch.callStartNs[index];
                            batch.lastInsertNs = Math.max(batch.lastInsertNs, after);
                            batch.inserted.countDown();
                        }
                    }
                    if (batch != null && batch.deleted != null && "delete".equals(method.getName())
                            && args != null && args.length == 2 && Boolean.FALSE.equals(args[1])) {
                        synchronized (batch) {
                            batch.pendingDeleteIds.removeAll((List<?>) args[0]);
                            if (batch.pendingDeleteIds.isEmpty() && batch.deleted.getCount() != 0) {
                                batch.deleteEndNs = after;
                                batch.deleted.countDown();
                            }
                        }
                    }
                    return value;
                });
        Method setter = FTDataStoreManager.class.getDeclaredMethod("setDataStore", FTDataStore.class);
        setter.setAccessible(true);
        setter.invoke(null, probe);
    }

    private void awaitIdle() throws Exception {
        // A sentinel alone is insufficient for the multi-worker data pool. Wait for all three
        // SDK pools to be quiescent twice, including callbacks queued by completed database work.
        long deadline = SystemClock.elapsedRealtime() + TIMEOUT_SECONDS * 1000;
        int stable = 0;
        while (SystemClock.elapsedRealtime() < deadline) {
            boolean idle = idle(EventConsumerThreadPool.get().getExecutor())
                    && idle(DataProcessThreadPool.get().getExecutor())
                    && idle(DataUploadThreadPool.get().getExecutor());
            stable = idle ? stable + 1 : 0;
            if (stable >= 2) return;
            SystemClock.sleep(10);
        }
        fail("SDK queues did not become idle");
    }

    private static boolean idle(ThreadPoolExecutor pool) {
        return pool.getActiveCount() == 0 && pool.getQueue().isEmpty();
    }

    private static byte[] inflate(byte[] body) throws Exception {
        try (InflaterInputStream input = new InflaterInputStream(new ByteArrayInputStream(body));
             ByteArrayOutputStream output = new ByteArrayOutputStream()) {
            byte[] buffer = new byte[8192];
            for (int n; (n = input.read(buffer)) >= 0;) output.write(buffer, 0, n);
            return output.toByteArray();
        }
    }

    private static JSONObject stats(long[] input, double divisor) throws Exception {
        long[] sorted = input.clone();
        Arrays.sort(sorted);
        double total = 0;
        for (long value : sorted) total += value;
        return new JSONObject().put("mean", total / sorted.length / divisor)
                .put("p50", sorted[(int) Math.ceil(sorted.length * .50) - 1] / divisor)
                .put("p95", sorted[(int) Math.ceil(sorted.length * .95) - 1] / divisor)
                .put("p99", sorted[(int) Math.ceil(sorted.length * .99) - 1] / divisor)
                .put("max", sorted[sorted.length - 1] / divisor);
    }

    private void writeReport(JSONObject report) throws Exception {
        try (FileOutputStream output = new FileOutputStream(new File(context.getFilesDir(), "action-property-perf.json"))) {
            output.write(report.toString(2).getBytes(StandardCharsets.UTF_8));
        }
    }

    private static int bounded(Bundle args, String key, int fallback, int min, int max) {
        int value = Integer.parseInt(args.getString(key, String.valueOf(fallback)));
        assertTrue(key + " must be within " + min + ".." + max, value >= min && value <= max);
        return value;
    }

    private static final class Batch {
        final String prefix;
        final long[] callStartNs;
        final long[] dbNs;
        final long[] latencyNs;
        final CountDownLatch inserted;
        final Set<Long> pendingDeleteIds = new HashSet<>();
        volatile CountDownLatch deleted;
        long beginNs;
        long lastInsertNs;
        long deleteEndNs;

        Batch(String prefix, int count) {
            this.prefix = prefix;
            callStartNs = new long[count];
            dbNs = new long[count];
            latencyNs = new long[count];
            inserted = new CountDownLatch(count);
        }
    }
}
