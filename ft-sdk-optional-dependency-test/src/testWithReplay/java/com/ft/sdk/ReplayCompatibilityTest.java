package com.ft.sdk;

import android.app.ActivityManager;
import android.app.Application;
import android.os.Process;

import com.ft.sdk.api.context.SessionReplayContext;
import com.ft.sdk.garble.bean.CollectType;
import com.ft.sdk.garble.utils.VersionUtils;
import com.ft.sdk.sessionreplay.FTSessionReplayConfig;
import com.ft.sdk.sessionreplay.IUploader;
import com.ft.sdk.sessionreplay.SessionReplayTrackingConsent;
import com.ft.sdk.sessionreplay.SystemInfoProxy;
import com.ft.sdk.sessionreplay.internal.persistence.DataUploadConfiguration;
import com.ft.sdk.sessionreplay.internal.persistence.Storage;
import com.ft.sdk.sessionreplay.internal.persistence.TrackingConsent;
import com.ft.sdk.sessionreplay.internal.persistence.UploadFrequency;
import com.ft.sdk.sessionreplay.internal.storage.SessionReplayDataUploadRunnable;
import com.ft.sdk.sessionreplay.utils.NoOpInternalLogger;
import com.google.mockwebserver.Dispatcher;
import com.google.mockwebserver.MockResponse;
import com.google.mockwebserver.MockWebServer;
import com.google.mockwebserver.RecordedRequest;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;

import java.io.File;
import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

import static com.ft.sdk.feature.Feature.SESSION_REPLAY_FEATURE_NAME;
import static com.ft.sdk.feature.Feature.SESSION_REPLAY_RESOURCES_FEATURE_NAME;
import static com.ft.sdk.sessionreplay.SessionReplayConstants.*;
import static org.junit.Assert.*;

/** Also run against the previous Agent or Replay classes.jar on the runtime classpath. */
@RunWith(RobolectricTestRunner.class)
@Config(manifest = Config.NONE, sdk = 23)
public class ReplayCompatibilityTest {
    private final MockWebServer receiver = new MockWebServer();
    private final List<RecordedRequest> requests = Collections.synchronizedList(new ArrayList<>());
    private SessionReplayManager manager;
    private boolean supportsExternalRecorder;

    @Before public void setup() throws Exception {
        String core = (String) Class.forName("com.ft.sdk.BuildConfig").getField("FT_SDK_VERSION").get(null);
        String replay = (String) Class.forName("com.ft.sdk.sessionreplay.BuildConfig").getField("VERSION_NAME").get(null);
        System.out.println("COMPAT " + core + " / " + replay);
        supportsExternalRecorder = VersionUtils.firstVerGreaterEqual(replay, "0.1.9");
        // API 23 exercises the receiver registration overload supported by Robolectric 4.7.
        Application app = RuntimeEnvironment.getApplication();
        ActivityManager.RunningAppProcessInfo process = new ActivityManager.RunningAppProcessInfo(
                app.getPackageName(), Process.myPid(), new String[]{app.getPackageName()});
        Shadows.shadowOf((ActivityManager) app.getSystemService(Application.ACTIVITY_SERVICE))
                .setProcesses(Collections.singletonList(process));
        receiver.setDispatcher(new Dispatcher() {
            @Override public MockResponse dispatch(RecordedRequest request) {
                if (request.getPath().contains("/rum/replay")) requests.add(request);
                return new MockResponse().setBody("{\"content\":{}}");
            }
        });
        receiver.play();
        FTSdk.install(FTSDKConfig.builder(receiver.getUrl("/").toString()).setOnlySupportMainProcess(false)
                .setAutoSync(false).setRemoteConfiguration(false));
        FTSdk.initRUMWithConfig(new FTRUMConfig().setRumAppId("local-replay"));
        manager = SessionReplayManager.get();
    }

    @After public void close() throws Exception {
        FTSdk.shutDown();
        receiver.shutdown();
    }

    @Test public void legacyManagerAndBothScopesAreAvailable() throws Exception {
        // Cocos looks up these exact overloads at runtime, including with a legacy Replay.
        if (supportsExternalRecorder) {
            FTSessionReplayConfig.class.getDeclaredMethod("setExternalRecorderMode", boolean.class);
        }
        SessionReplayManager.class.getMethod("setExternalRecorderActive", boolean.class);
        assertEquals(java.util.Map.class, SessionReplayManager.class.getMethod("saveExternalImageResourceV2",
                byte[].class, int.class, int.class, float.class, int.class).getReturnType());
        SessionReplayManager.class.getMethod("getCurrentFlutterRumContext");
        assertFalse(SDKVersionValidator.validateSDKVersions());
        FTSdk.initSessionReplayConfig(new FTSessionReplayConfig().setSampleRate(1f));
        assertTrue(FTSdk.isSessionReplaySupport());
        assertTrue(manager.isReplayResourceEnable());
        FTRUMInnerManager.get().startView("active");
        manager.setExternalRecorderActive(true);
        manager.setExternalRecorderActive("game", true);
        manager.setExternalRecorderActive(false);
        manager.setExternalRecorderActive("game", false);
        assertTrue(manager.isReplayEnable());
        assertEquals(FTRUMInnerManager.get().getViewId(), manager.getCurrentFlutterRumContext().get("view_id"));
        assertEquals(manager.getCurrentExternalRumContext(), manager.getCurrentFlutterRumContext());
        ScheduledThreadPoolExecutor records = scheduler(SESSION_REPLAY_FEATURE_NAME);
        ScheduledThreadPoolExecutor images = scheduler(SESSION_REPLAY_RESOURCES_FEATURE_NAME);
        try {
            manager.stop();
            manager.stop();
            assertFalse(manager.isReplayEnable());
            assertFalse(manager.isReplayResourceEnable());
            assertTrue(records.isShutdown());
            assertTrue(images.isShutdown());
            FTSdk.initSessionReplayConfig(new FTSessionReplayConfig());
            assertTrue(manager.isReplayEnable());
            assertTrue(manager.isReplayResourceEnable());
        } finally {
            records.shutdownNow();
            images.shutdownNow();
        }
    }

    @Test public void unsupportedOptionsNeverFallBackToGrantedStorage() throws Exception {
        try {
            SessionReplayManager.class.getMethod("shutDown");
        } catch (NoSuchMethodException legacyAgent) {
            for (SessionReplayTrackingConsent consent : new SessionReplayTrackingConsent[]{
                    SessionReplayTrackingConsent.PENDING, SessionReplayTrackingConsent.NOT_GRANTED}) {
                FTSdk.initSessionReplayConfig(new FTSessionReplayConfig().setTrackingConsent(consent));
                assertFalse(manager.isReplayEnable());
                assertFalse(manager.isReplayResourceEnable());
            }
            FTSdk.initSessionReplayConfig(new FTSessionReplayConfig().setStartRecordingImmediately(false));
            assertFalse(manager.isReplayEnable());
            FTSdk.initSessionReplayConfig(new FTSessionReplayConfig().setTrackingConsent(SessionReplayTrackingConsent.GRANTED));
            assertTrue(manager.isReplayEnable());
            assertThrows(IllegalStateException.class, () ->
                    manager.setSessionReplayTrackingConsent(SessionReplayTrackingConsent.NOT_GRANTED));
            return;
        }

        if (!manager.supportsReplaySessions()) {
            FTSdk.initSessionReplayConfig(new FTSessionReplayConfig());
            manager.stopRecording();
            manager.startRecording();
            assertTrue(manager.isReplayEnable());
            java.util.concurrent.atomic.AtomicReference<Boolean> result = new java.util.concurrent.atomic.AtomicReference<>();
            manager.clearAllSessionReplayData(result::set);
            org.robolectric.shadows.ShadowLooper.runUiThreadTasks();
            assertEquals(Boolean.FALSE, result.get());
            return;
        }

        SessionReplayManager.class.getMethod("setSessionReplayTrackingConsent", SessionReplayTrackingConsent.class);
        FTSdk.initSessionReplayConfig(new FTSessionReplayConfig().setTrackingConsent(SessionReplayTrackingConsent.PENDING));
        assertTrue(manager.isReplayEnable());
        manager.setSessionReplayTrackingConsent(SessionReplayTrackingConsent.NOT_GRANTED);
    }

    @Test public void sampledRecordAndImageReachReceiver() throws Exception {
        exerciseUpload(false);
    }

    @Test public void errorSampledRecordAndImageReachReceiver() throws Exception {
        exerciseUpload(true);
    }

    private void exerciseUpload(boolean error) throws Exception {
        FTSessionReplayConfig config = new FTSessionReplayConfig();
        if (supportsExternalRecorder) {
            config.setSessionReplaySamplingRate(error ? 0 : 100).setSessionReplayOnErrorSamplingRate(error ? 100 : 0);
            config.setExternalRecorderMode(true);
        } else {
            config.setSampleRate(error ? 0f : 1f).setSessionReplayOnErrorSampleRate(error ? 1f : 0f);
        }
        FTSdk.initSessionReplayConfig(config);
        SessionReplayBridge.sendSessionRenewed("session-A", CollectType.COLLECT_BY_SAMPLE, true);
        assertEquals(error ? TrackingConsent.SAMPLED_ON_ERROR_SESSION : TrackingConsent.GRANTED,
                manager.getConsentProvider());

        // Drive both real uploaders explicitly after the two serial writers finish.
        for (String name : new String[]{SESSION_REPLAY_FEATURE_NAME, SESSION_REPLAY_RESOURCES_FEATURE_NAME}) {
            ScheduledThreadPoolExecutor pool = scheduler(name);
            pool.shutdownNow();
            assertTrue(pool.awaitTermination(5, TimeUnit.SECONDS));
        }
        long now = System.currentTimeMillis();
        String image = manager.saveExternalImageResource(new byte[16], 2, 2);
        assertNotNull(image);
        String record = "{\"application_id\":\"local-replay\",\"session_id\":\"session-A\","
                + "\"view_id\":\"view-A\",\"records\":[{\"type\":10,\"timestamp\":" + (now - 30000)
                + ",\"resourceId\":\"" + image + "\"}]}";
        manager.writeExternalSegment(record, "view-A");
        for (String name : new String[]{SESSION_REPLAY_FEATURE_NAME, SESSION_REPLAY_RESOURCES_FEATURE_NAME}) {
            Object storage = field(manager.getFeature(name), "storage");
            ((ExecutorService) field(storage, "executorService")).submit(() -> {}).get(5, TimeUnit.SECONDS);
        }
        File root = FTApplication.getApplication().getCacheDir();
        for (String path : new String[]{error ? PATH_SESSION_REPLAY_ERROR_SAMPLED : PATH_SESSION_REPLAY,
                error ? PATH_SESSION_REPLAY_ERROR_RESOURCE_SAMPLED : PATH_SESSION_REPLAY_RESOURCE}) {
            File dir = new File(root, path);
            File[] files = dir.listFiles(File::isFile);
            assertNotNull(path, files);
            assertEquals(path, 1, files.length);
            assertTrue(files[0].setLastModified(now - 30000));
            assertTrue(files[0].renameTo(new File(dir, Long.toString(now - 30000))));
        }
        assertTrue(requests.isEmpty());
        if (error) SyncTaskManager.get().setErrorTimeLine(now * 1000000L, null);
        upload(SESSION_REPLAY_FEATURE_NAME, root);
        upload(SESSION_REPLAY_RESOURCES_FEATURE_NAME, root);
        assertEquals(3, requests.size());
        assertTrue(requests.get(0).getPath().contains("write/rum/replay"));
        assertTrue(new String(requests.get(0).getBody(), StandardCharsets.ISO_8859_1).contains("view-A"));
        assertTrue(requests.get(1).getPath().contains("check/rum/replay_assets"));
        assertTrue(requests.get(2).getPath().contains("write/rum/replay_assets"));
        assertTrue(new String(requests.get(2).getBody(), StandardCharsets.ISO_8859_1).contains(image));
    }

    private ScheduledThreadPoolExecutor scheduler(String name) throws Exception {
        return (ScheduledThreadPoolExecutor) field(field(manager.getFeature(name), "uploadScheduler"),
                "scheduledThreadPoolExecutor");
    }

    private static Object field(Object target, String name) throws Exception {
        Field f = target.getClass().getDeclaredField(name);
        f.setAccessible(true);
        return f.get(target);
    }

    private void upload(String name, File root) throws Exception {
        Object scope = manager.getFeature(name);
        Object job = field(field(scope, "uploadScheduler"), "runnable");
        ScheduledThreadPoolExecutor queue = new ScheduledThreadPoolExecutor(1);
        try {
            SessionReplayDataUploadRunnable task = new SessionReplayDataUploadRunnable(manager, name, queue,
                    (Storage) field(scope, "storage"), (IUploader) field(job, "dataUploader"),
                    new DataUploadConfiguration(UploadFrequency.FREQUENT, 1),
                    (SessionReplayContext) field(scope, "sdkContext"), new NoOpInternalLogger(),
                    new SystemInfoProxy() {
                        @Override public boolean isNetworkAvailable() { return true; }
                        @Override public boolean isBatteryHealthToSync() { return true; }
                    }, root);
            queue.submit(task).get(10, TimeUnit.SECONDS);
        } finally {
            queue.shutdownNow();
        }
    }
}
