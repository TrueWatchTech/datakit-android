package com.ft.sdk;

import android.app.Application;
import android.os.SystemClock;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import com.ft.sdk.garble.bean.DataType;
import com.ft.sdk.garble.db.FTDataStoreManager;
import com.ft.sdk.garble.utils.LogUtils;
import com.google.mockwebserver.MockResponse;
import com.google.mockwebserver.MockWebServer;
import com.google.mockwebserver.RecordedRequest;

import org.junit.Test;
import org.junit.runner.RunWith;

import java.io.File;
import java.io.FileOutputStream;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.zip.InflaterInputStream;

import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;

import static org.junit.Assert.*;

/** Device acceptance of actual SDK upload logs, using only local HTTP endpoints. */
@RunWith(AndroidJUnit4.class)
public class FTVisitorIdInternalLogDeviceTest {
    @Test public void configuredVisitorAppearsInDebugUploadLog() throws Exception {
        verify(true, true);
    }

    @Test public void debugDisabledStillUploadsVisitorWithoutLoggingIt() throws Exception {
        verify(true, false);
    }

    @Test public void unconfiguredVisitorIsAbsentFromUploadAndLog() throws Exception {
        verify(false, true);
    }

    private void verify(boolean enabled, boolean debug) throws Exception {
        MockWebServer intake = new MockWebServer();
        MockWebServer business = new MockWebServer();
        List<String> logs = new CopyOnWriteArrayList<>();
        List<String> uploadLogs = new CopyOnWriteArrayList<>();
        String scenario = "visitor-" + enabled + "-debug-" + debug;
        OkHttpClient client = null;
        for (int i = 0; i < 10; i++) intake.enqueue(new MockResponse().setResponseCode(200));
        business.enqueue(new MockResponse().setBody("ok"));
        intake.play();
        business.play();
        String intakeUrl = intake.getUrl("/").toString();
        String businessUrl = business.getUrl("/").toString();
        try {
            LogUtils.registerInnerLogHandler((level, tag, content) -> {
                logs.add(level + " " + tag + " " + content);
                if (tag.contains("SyncTaskManager") && content.startsWith("view,")) {
                    uploadLogs.add(content);
                }
            });
            InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
                FTAutoTrack.startApp((Application) InstrumentationRegistry.getInstrumentation()
                        .getTargetContext().getApplicationContext());
                FTSdk.install(FTSDKConfig.builder(intakeUrl)
                        .setDebug(debug).setSdkLogLevel(SDKLogLevel.D)
                        .setAutoSync(false).setEnableDataFilter(false)
                        .setOnlySupportMainProcess(false));
                FTSdk.clearAllData();
                FTRUMConfig config = new FTRUMConfig().setRumAppId("visitor-log-acceptance")
                        .setSessionSamplingRate(100);
                if (enabled) {
                    config.setVisitorIdConfig(new FTVisitorIdConfig()
                            .setHeader("x-visitor-id").setTtlHours(24)
                            .addMatch(businessUrl));
                }
                FTSdk.initRUMWithConfig(config);
            });
            String id = FTVisitorIdManager.get().getId();
            if (enabled) assertNotNull(id); else assertNull(id);

            client = FTVisitorIdInterceptor.install(new OkHttpClient.Builder()).build();
            try (Response response = client.newCall(new Request.Builder()
                    .url(business.getUrl("/visitor-check")).build()).execute()) {
                assertEquals(200, response.code());
                assertEquals("ok", response.body().string());
            }
            RecordedRequest request = awaitRequest(business);
            assertNotNull(request);
            assertEquals(id, request.getHeader("x-visitor-id"));

            FTRUMGlobalManager.get().startView(scenario);
            FTRUMGlobalManager.get().stopView();
            long deadline = SystemClock.elapsedRealtime() + 10000;
            while (FTDataStoreManager.get().queryDataByDataByTypeLimitDesc(0, DataType.RUM_APP)
                    .isEmpty() && SystemClock.elapsedRealtime() < deadline) {
                SystemClock.sleep(50);
            }
            assertFalse("View must reach SDK storage", FTDataStoreManager.get()
                    .queryDataByDataByTypeLimitDesc(0, DataType.RUM_APP).isEmpty());
            assertTrue("No upload body log before flushing", uploadLogs.isEmpty());
            FTSdk.flushSyncData();
            RecordedRequest upload = awaitRequest(intake);
            assertNotNull("SDK must upload to local intake", upload);
            String body = uploadBody(upload);
            assertTrue(body.contains("view_name=" + scenario));
            assertEquals(enabled, body.contains("visitor_id="));
            if (enabled) assertTrue(body.contains("visitor_id=" + id));
            if (debug) {
                assertTrue("SDK internal log must contain the actual uploaded body",
                        uploadLogs.contains(body));
            } else {
                assertTrue("Debug-off must suppress SDK upload body logs", uploadLogs.isEmpty());
            }
            assertEquals(enabled && debug,
                    logs.stream().anyMatch(line -> line.contains("visitor_id=")));
            File evidence = new File(InstrumentationRegistry.getInstrumentation()
                    .getTargetContext().getFilesDir(), scenario + ".txt");
            try (FileOutputStream output = new FileOutputStream(evidence)) {
                String text = "PASS " + scenario + "\nHTTP header: "
                        + request.getHeader("x-visitor-id") + "\nUpload body:\n" + body
                        + "\nSDK internal logs:\n" + String.join("\n", logs);
                output.write(text.getBytes(StandardCharsets.UTF_8));
            }
        } finally {
            InstrumentationRegistry.getInstrumentation().runOnMainSync(FTSdk::shutDown);
            LogUtils.registerInnerLogHandler(null);
            if (client != null) {
                client.connectionPool().evictAll();
                client.dispatcher().executorService().shutdown();
            }
            intake.shutdown();
            business.shutdown();
        }
    }

    private RecordedRequest awaitRequest(MockWebServer server) throws Exception {
        long deadline = SystemClock.elapsedRealtime() + 15000;
        while (server.getRequestCount() == 0 && SystemClock.elapsedRealtime() < deadline) {
            SystemClock.sleep(50);
        }
        assertTrue("Local endpoint must receive a request", server.getRequestCount() > 0);
        return server.takeRequest();
    }

    private String uploadBody(RecordedRequest request) throws Exception {
        if (!"deflate".equals(request.getHeader("Content-Encoding"))) {
            return request.getUtf8Body();
        }
        try (InflaterInputStream input = new InflaterInputStream(
                new ByteArrayInputStream(request.getBody()));
             ByteArrayOutputStream output = new ByteArrayOutputStream()) {
            byte[] buffer = new byte[4096];
            for (int count; (count = input.read(buffer)) != -1;) {
                output.write(buffer, 0, count);
            }
            return new String(output.toByteArray(), StandardCharsets.UTF_8);
        }
    }
}
