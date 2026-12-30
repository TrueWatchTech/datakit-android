package com.ft.sdk;

import android.app.Activity;
import android.graphics.Bitmap;
import android.os.Looper;
import android.view.MotionEvent;
import android.view.Window;
import android.widget.TextView;

import com.ft.sdk.api.context.SessionReplayContext;
import com.ft.sdk.feature.Feature;
import com.ft.sdk.feature.FeatureStorageConfiguration;
import com.ft.sdk.garble.bean.AppState;
import com.ft.sdk.garble.bean.CollectType;
import com.ft.sdk.garble.bean.NetStatusBean;
import com.ft.sdk.garble.bean.ResourceParams;
import com.ft.sdk.garble.threadpool.BaseThreadPool;
import com.ft.sdk.garble.threadpool.DataProcessThreadPool;
import com.ft.sdk.garble.threadpool.EventConsumerThreadPool;
import com.ft.sdk.sessionreplay.FTSessionReplayConfig;
import com.ft.sdk.sessionreplay.IUploader;
import com.ft.sdk.sessionreplay.ImagePrivacy;
import com.ft.sdk.sessionreplay.SessionReplayConstants;
import com.ft.sdk.sessionreplay.SessionReplayFeature;
import com.ft.sdk.sessionreplay.SystemInfoProxy;
import com.ft.sdk.sessionreplay.TextAndInputPrivacy;
import com.ft.sdk.sessionreplay.TouchPrivacy;
import com.ft.sdk.sessionreplay.internal.TouchPrivacyManager;
import com.ft.sdk.sessionreplay.internal.async.RecordedDataQueueHandler;
import com.ft.sdk.sessionreplay.internal.async.SnapshotRecordedDataQueueItem;
import com.ft.sdk.sessionreplay.internal.async.ViewEndRecordedDataQueueItem;
import com.ft.sdk.sessionreplay.internal.persistence.DataUploadConfiguration;
import com.ft.sdk.sessionreplay.internal.persistence.PlainBatchFileReaderWriter;
import com.ft.sdk.sessionreplay.internal.persistence.Storage;
import com.ft.sdk.sessionreplay.internal.persistence.TrackingConsent;
import com.ft.sdk.sessionreplay.internal.persistence.UploadFrequency;
import com.ft.sdk.sessionreplay.internal.processor.EnrichedRecord;
import com.ft.sdk.sessionreplay.internal.processor.MutationResolver;
import com.ft.sdk.sessionreplay.internal.processor.NodeFlattener;
import com.ft.sdk.sessionreplay.internal.processor.RecordedDataProcessor;
import com.ft.sdk.sessionreplay.internal.processor.RecordedQueuedItemContext;
import com.ft.sdk.sessionreplay.internal.processor.RumContextDataHandler;
import com.ft.sdk.sessionreplay.internal.recorder.Node;
import com.ft.sdk.sessionreplay.internal.recorder.callback.RecorderWindowCallback;
import com.ft.sdk.sessionreplay.internal.recorder.resources.DefaultImageWireframeHelper;
import com.ft.sdk.sessionreplay.internal.resources.ResourceDataStoreManager;
import com.ft.sdk.sessionreplay.internal.storage.ConsentAwareStorage.Session;
import com.ft.sdk.sessionreplay.internal.storage.FilePersistenceConfig;
import com.ft.sdk.sessionreplay.internal.storage.NoOpRecordWriter;
import com.ft.sdk.sessionreplay.internal.storage.RawBatchEvent;
import com.ft.sdk.sessionreplay.internal.storage.SessionReplayDataUploadRunnable;
import com.ft.sdk.sessionreplay.internal.storage.SessionReplayResourcesWriter;
import com.ft.sdk.sessionreplay.internal.storage.UploadScheduler;
import com.ft.sdk.sessionreplay.model.MobileRecord;
import com.ft.sdk.sessionreplay.model.PointerEventType;
import com.ft.sdk.sessionreplay.model.PointerInteractionData;
import com.ft.sdk.sessionreplay.model.PointerType;
import com.ft.sdk.sessionreplay.model.ShapeStyle;
import com.ft.sdk.sessionreplay.model.ShapeWireframe;
import com.ft.sdk.sessionreplay.model.Wireframe;
import com.ft.sdk.sessionreplay.recorder.MappingContext;
import com.ft.sdk.sessionreplay.recorder.SystemInformation;
import com.ft.sdk.sessionreplay.recorder.mapper.TextViewMapper;
import com.ft.sdk.sessionreplay.utils.DefaultColorStringFormatter;
import com.ft.sdk.sessionreplay.utils.DefaultViewBoundsResolver;
import com.ft.sdk.sessionreplay.utils.DefaultViewIdentifierResolver;
import com.ft.sdk.sessionreplay.utils.DrawableToColorMapperFactory;
import com.ft.sdk.sessionreplay.utils.GlobalBounds;
import com.ft.sdk.sessionreplay.utils.NoOpInternalLogger;
import com.ft.sdk.sessionreplay.utils.SessionReplayRumContext;
import com.ft.sdk.sessionreplay.webview.DataBatcher;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.mockwebserver.Dispatcher;
import com.google.mockwebserver.MockResponse;
import com.google.mockwebserver.MockWebServer;
import com.google.mockwebserver.RecordedRequest;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowLooper;

import java.io.File;
import java.lang.reflect.Field;
import java.lang.reflect.Proxy;
import java.net.HttpURLConnection;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static com.ft.sdk.sessionreplay.SessionReplayTrackingConsent.*;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 31)
public class SessionReplayLifecycleTest {
    private SessionReplayManager manager;
    private Session session;
    private File root;
    private final MockWebServer receiver = new MockWebServer();

    private final List<RecordedRequest> replayRequests = Collections.synchronizedList(new ArrayList<>());
    private final AtomicInteger failedRequests = new AtomicInteger();

    @Before
    public void setup() throws Exception {
        // Core installation can issue unrelated requests. Route by endpoint so a background
        // request cannot consume the fixture's 503 or the asset-check response.
        receiver.setDispatcher(new Dispatcher() {
            @Override public MockResponse dispatch(RecordedRequest request) {
                String path = request.getPath();
                if ("/failed".equals(path)) {
                    failedRequests.incrementAndGet();
                    return new MockResponse().setResponseCode(503).setBody("unavailable");
                }
                if (path.contains("/rum/replay")) replayRequests.add(request);
                if (path.contains("/check/rum/replay_assets")) {
                    return new MockResponse().setBody("{\"content\":{}}");
                }
                return new MockResponse().setBody("{}");
            }
        });
        receiver.play();
        installCore();
        configureReplay();
    }

    private void installCore() throws Exception {
        // Serialize Core's asynchronous persisted timeline load before raising a new error.
        DataProcessThreadPool pool = DataProcessThreadPool.get();
        if (!pool.poolRunning()) pool.reStartPool();
        Field executor = BaseThreadPool.class.getDeclaredField("executor");
        executor.setAccessible(true);
        ThreadPoolExecutor workers = (ThreadPoolExecutor) executor.get(pool);
        int size = workers.getCorePoolSize();
        workers.setCorePoolSize(1);
        try {
            FTSdk.install(FTSDKConfig.builder(receiver.getUrl("/").toString()).setOnlySupportMainProcess(false)
                    .setAutoSync(false).setRemoteConfiguration(false));
            workers.submit(() -> {}).get(5, TimeUnit.SECONDS);
        } finally {
            workers.setCorePoolSize(size);
        }
        FTSdk.initRUMWithConfig(new FTRUMConfig().setRumAppId("local-replay"));
    }

    private void configureReplay() throws Exception {
        FTSessionReplayConfig config = new FTSessionReplayConfig().setTrackingConsent(NOT_GRANTED);
        config.setExternalRecorderMode(true);
        FTSdk.initSessionReplayConfig(config);
        manager = SessionReplayManager.get();
        SessionReplayFeature feature = manager.getFeature(Feature.SESSION_REPLAY_FEATURE_NAME).unwrap();
        session = feature.session;
        root = FTApplication.getApplication().getCacheDir();
        manager.clearAllSessionReplayData(null);
        config.setTrackingConsent(GRANTED);
        drain();
        assertFalse(session.isClosed());
        manager.setSessionReplayTrackingConsent(PENDING);
        drain();
        manager.setConsentProvider(TrackingConsent.GRANTED);
    }

    private void drain() throws Exception {
        session.executor().submit(() -> {}).get(5, TimeUnit.SECONDS);
    }

    @After
    public void stop() throws Exception {
        FTSdk.shutDown();
        receiver.shutdown();
    }

    @Test
    public void defaultSetupPreservesHostConsentUntilReplayIsRecreated() throws Exception {
        // The host already has a sampled Replay instance with pending storage consent.
        FTSessionReplayConfig defaults = new FTSessionReplayConfig();
        defaults.setExternalRecorderMode(true);
        FTSdk.initSessionReplayConfig(defaults);
        SessionReplayFeature host = manager.getFeature(Feature.SESSION_REPLAY_FEATURE_NAME).unwrap();
        assertSame(session, host.session);
        manager.writeExternalSegment("{\"records\":[]}", "host");
        assertNotNull(offerImage(true));
        drain();
        assertEquals(1, stored("sessionReplayPending").size());
        assertEquals(1, stored("replayResourcePending").size());
        assertTrue(stored(SessionReplayConstants.PATH_SESSION_REPLAY).isEmpty());
        assertTrue(stored(SessionReplayConstants.PATH_SESSION_REPLAY_RESOURCE).isEmpty());

        manager.shutDown();
        assertTrue(session.isClosed());
        clearAfterShutdownAndAwaitSuccess();
        FTSdk.initSessionReplayConfig(defaults);
        SessionReplayFeature fresh = manager.getFeature(Feature.SESSION_REPLAY_FEATURE_NAME).unwrap();
        assertNotSame(host, fresh);
        session = fresh.session;
        SessionReplayBridge.sendSessionRenewed("A", CollectType.COLLECT_BY_SAMPLE, true);
        manager.writeExternalSegment("{\"records\":[]}", "fresh");
        assertNotNull(offerImage(true));
        drain();
        assertTrue(stored("sessionReplayPending").isEmpty());
        assertTrue(stored("replayResourcePending").isEmpty());
        assertEquals(1, stored(SessionReplayConstants.PATH_SESSION_REPLAY).size());
        assertEquals(1, stored(SessionReplayConstants.PATH_SESSION_REPLAY_RESOURCE).size());
    }

    @Test
    public void initialDenialSurvivesConfigMutationAndKeepsSampling() throws Exception {
        manager.shutDown();
        FTSessionReplayConfig config = new FTSessionReplayConfig().setTrackingConsent(NOT_GRANTED)
                .setSessionReplaySamplingRate(100);
        config.setExternalRecorderMode(true);
        FTSdk.initSessionReplayConfig(config);
        manager = SessionReplayManager.get();
        SessionReplayFeature feature = manager.getFeature(Feature.SESSION_REPLAY_FEATURE_NAME).unwrap();
        session = feature.session;
        config.setTrackingConsent(GRANTED);
        SessionReplayBridge.sendSessionRenewed("A", CollectType.COLLECT_BY_SAMPLE, true);
        assertTrue(feature.isRecording());
        assertNotNull(offerImage(true));
        manager.writeExternalSegment("{\"records\":[]}", "initial");
        drain();
        assertEquals(0, stored(SessionReplayConstants.PATH_SESSION_REPLAY).size());
        assertEquals(0, stored(SessionReplayConstants.PATH_SESSION_REPLAY_RESOURCE).size());
        assertEquals(0, stored("sessionReplayPending").size());
        assertEquals(0, stored("replayResourcePending").size());
    }

    @Test
    public void deniedImageOffersAreConvertedAndRetryableAfterRegrant() throws Exception {
        SessionReplayFeature feature = manager.getFeature(Feature.SESSION_REPLAY_FEATURE_NAME).unwrap();
        manager.setSessionReplaySamplingRate(100);
        SessionReplayBridge.sendSessionRenewed("A", CollectType.COLLECT_BY_SAMPLE, true);
        FTRUMGlobalManager.get().startView("visible");
        for (boolean budgeted : new boolean[]{false, true}) {
            manager.setSessionReplayTrackingConsent(NOT_GRANTED);
            assertTrue(feature.isRecording());
            assertSame(feature.getDataWriter(), manager.getCurrentSessionWriter());
            assertEquals(Boolean.TRUE, manager.getCurrentExternalRumContext().get("is_active"));
            assertEquals("local-replay", manager.getCurrentExternalRumContext().get("application_id"));
            String id = offerImage(budgeted);
            assertNotNull(id);
            drain();
            File images = new File(root, SessionReplayConstants.PATH_SESSION_REPLAY_RESOURCE);
            assertFalse(images.exists());
            manager.setSessionReplayTrackingConsent(GRANTED);
            drain();
            assertFalse(images.exists());
            assertEquals(id, offerImage(budgeted));
            drain();
            assertEquals(1, images.listFiles(File::isFile).length);
            manager.clearAllSessionReplayData(null);
            drain();
        }
    }

    private String offerImage(boolean budgeted) {
        if (!budgeted) return manager.saveExternalImageResource(new byte[16], 2, 2);
        Map<String, Object> result = manager.saveExternalImageResourceV2(new byte[16], 2, 2, 80, 65536);
        assertEquals(Boolean.TRUE, result.get("accepted"));
        return (String) result.get("resourceId");
    }

    private List<RawBatchEvent> stored(String directory) {
        File[] files = new File(root, directory).listFiles(file -> file.isFile()
                && !file.getName().endsWith("_metadata"));
        List<RawBatchEvent> events = new ArrayList<>();
        PlainBatchFileReaderWriter reader = new PlainBatchFileReaderWriter(new NoOpInternalLogger());
        if (files != null) for (File file : files) events.addAll(reader.readData(file));
        return events;
    }

    private JsonObject payload(RawBatchEvent item) {
        return new JsonParser().parse(new String(item.getData(), StandardCharsets.UTF_8))
                .getAsJsonObject();
    }

    private CountDownLatch holdFiles() {
        CountDownLatch release = new CountDownLatch(1);
        session.executor().execute(() -> {
            try { release.await(5, TimeUnit.SECONDS); }
            catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); }
        });
        return release;
    }

    private void dispatchTouch(long time, TouchPrivacy privacy, boolean visible) throws Exception {
        NoOpInternalLogger logger = new NoOpInternalLogger();
        RecordedDataProcessor processor = new RecordedDataProcessor(manager, null, null,
                manager.getCurrentSessionWriter(), null, false, null);
        ExecutorService worker = Executors.newSingleThreadExecutor();
        RecordedDataQueueHandler handler = new RecordedDataQueueHandler(processor, new RumContextDataHandler(
                () -> new SessionReplayRumContext("local-replay", "A", "visible", Collections.emptyMap(), visible),
                () -> time, logger), logger, worker, new ConcurrentLinkedQueue<>());
        Window.Callback host = (Window.Callback) Proxy.newProxyInstance(
                Window.Callback.class.getClassLoader(), new Class<?>[]{Window.Callback.class},
                (proxy, method, args) -> true);
        RecorderWindowCallback callback = new RecorderWindowCallback(FTApplication.getApplication(),
                handler, host, () -> time, null, logger, TextAndInputPrivacy.MASK_ALL, ImagePrivacy.MASK_ALL,
                new TouchPrivacyManager(privacy), 0, 0, null);
        float density = FTApplication.getApplication().getResources().getDisplayMetrics().density;
        try {
            for (int action : new int[]{MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP}) {
                MotionEvent event = MotionEvent.obtain(0, 1, action, 14 * density, 27 * density, 0);
                try {
                    assertTrue(callback.dispatchTouchEvent(event));
                } finally {
                    event.recycle();
                }
            }
            worker.submit(() -> {}).get(5, TimeUnit.SECONDS);
        } finally {
            handler.clearAndStopProcessingQueue();
        }
    }

    @Test
    public void lateInitRestoresTouchesOnTheSameWindowAfterManualPause() throws Exception {
        withRecordingWindow((window, original, worker) -> {
            assertEquals(2, touchCountAfterTap(window, worker));

            manager.stopRecording();
            ShadowLooper.idleMainLooper();
            assertSame(original, window.getCallback());
            assertEquals(2, touchCountAfterTap(window, worker));

            manager.startRecording();
            ShadowLooper.idleMainLooper();
            assertEquals(4, touchCountAfterTap(window, worker));
            assertTrue(window.getCallback() instanceof RecorderWindowCallback);
        });
    }

    @Test
    public void clearDiscardsBufferedGestureAndAcceptsNextTap() throws Exception {
        withRecordingWindow((window, original, worker) -> {
            dispatchTouch(window, MotionEvent.ACTION_DOWN);
            manager.clearAllSessionReplayData(null);
            drain();
            dispatchTouch(window, MotionEvent.ACTION_UP);
            assertEquals(0, storedTouchCount(worker));
            assertEquals(2, touchCountAfterTap(window, worker));

            dispatchTouch(window, MotionEvent.ACTION_DOWN);
            manager.clearAllSessionReplayData(null);
            dispatchTouch(window, MotionEvent.ACTION_MOVE);
            dispatchTouch(window, MotionEvent.ACTION_CANCEL);
            assertEquals(0, storedTouchCount(worker));

            // A new down can arrive without a terminal event for the previous gesture.
            dispatchTouch(window, MotionEvent.ACTION_DOWN);
            manager.clearAllSessionReplayData(null);
            assertEquals(2, touchCountAfterTap(window, worker));
        });
    }

    private interface WindowScenario {
        void run(Window window, Window.Callback original, ExecutorService worker) throws Exception;
    }

    private void withRecordingWindow(WindowScenario scenario) throws Exception {
        manager.shutDown();
        ActivityController<Activity> host = Robolectric.buildActivity(Activity.class).setup();
        try {
            FTActivityManager.get().setCurrentActivity(host.get());
            Window window = host.get().getWindow();
            Window.Callback original = window.getCallback();
            FTRUMGlobalManager.get().startView("visible");
            FTSdk.initSessionReplayConfig(new FTSessionReplayConfig().setDelayInit(true)
                    .setTouchPrivacy(TouchPrivacy.SHOW).setTrackingConsent(PENDING)
                    .setSessionReplaySamplingRate(100));
            manager.startRecording();
            SessionReplayFeature feature = manager.getFeature(Feature.SESSION_REPLAY_FEATURE_NAME).unwrap();
            session = feature.session;
            assertTrue(feature.isRecording());
            Object queue = field(field(feature, "sessionReplayRecorder"), "recordedDataQueueHandler");
            ExecutorService worker = (ExecutorService) field(queue, "executorService");
            ShadowLooper.idleMainLooper();
            assertTrue(window.getCallback() instanceof RecorderWindowCallback);
            scenario.run(window, original, worker);
        } finally {
            manager.shutDown();
            ShadowLooper.idleMainLooper();
            FTActivityManager.get().setCurrentActivity(null);
            host.pause().stop().destroy();
        }
    }

    private int touchCountAfterTap(Window window, ExecutorService worker) throws Exception {
        dispatchTouch(window, MotionEvent.ACTION_DOWN);
        dispatchTouch(window, MotionEvent.ACTION_UP);
        return storedTouchCount(worker);
    }

    private static void dispatchTouch(Window window, int action) {
        MotionEvent event = MotionEvent.obtain(0, 1, action, 14, 27, 0);
        try {
            window.getCallback().dispatchTouchEvent(event);
        } finally {
            event.recycle();
        }
    }

    private int storedTouchCount(ExecutorService worker) throws Exception {
        worker.submit(() -> {}).get(5, TimeUnit.SECONDS);
        drain();
        int count = 0;
        for (RawBatchEvent item : stored("sessionReplayPending")) {
            for (JsonElement record : payload(item).getAsJsonArray("records")) {
                JsonObject data = record.getAsJsonObject().getAsJsonObject("data");
                if (data != null && data.has("pointerEventType")) count++;
            }
        }
        return count;
    }

    @Test
    public void maskedViewsStayMaskedWhenCapturedDuringDenial() throws Exception {
        manager.setSessionReplaySamplingRate(100);
        SessionReplayBridge.sendSessionRenewed("A", CollectType.COLLECT_BY_SAMPLE, true);
        manager.setSessionReplayTrackingConsent(NOT_GRANTED);
        drain();
        DefaultImageWireframeHelper images = new DefaultImageWireframeHelper(new NoOpInternalLogger(),
                null, DefaultViewIdentifierResolver.get(), null, null);
        GlobalBounds bounds = new GlobalBounds(0, 0, 120, 40);
        SystemInformation screen = new SystemInformation(new GlobalBounds(0, 0, 320, 640), 1, 1f, "#ffffff");
        MappingContext mapping = new MappingContext(screen, images, false, TextAndInputPrivacy.MASK_ALL,
                ImagePrivacy.MASK_ALL, new TouchPrivacyManager(TouchPrivacy.HIDE), null);
        TextView label = new TextView(FTApplication.getApplication());
        label.setText("sensitive");
        List<Wireframe> masked = new ArrayList<>();
        masked.add(new TextViewMapper<TextView>(DefaultViewIdentifierResolver.get(),
                DefaultColorStringFormatter.get(), DefaultViewBoundsResolver.get(), DrawableToColorMapperFactory.getDefault()) {
            Wireframe mapText() { return createTextWireframe(label, mapping, bounds); }
        }.mapText());
        masked.add(images.createImageWireframeByBitmap(2, new GlobalBounds(0, 60, 20, 20),
                Bitmap.createBitmap(2, 2, Bitmap.Config.ARGB_8888), 1f, true, mapping.getImagePrivacy(),
                null, null, null, null));
        SnapshotRecordedDataQueueItem item = new SnapshotRecordedDataQueueItem(
                new RecordedQueuedItemContext(47, new SessionReplayRumContext("local-replay", "A", "visible")), screen);
        item.setNodes(Collections.singletonList(new Node(masked, Collections.emptyList(), Collections.emptyList())));
        item.setFinishedTraversal(true);
        CountDownLatch release = holdFiles();
        try {
            manager.setSessionReplayTrackingConsent(GRANTED);
            new RecordedDataProcessor(manager, null, null, manager.getCurrentSessionWriter(),
                    new MutationResolver(new NoOpInternalLogger(), null), false, null).processScreenSnapshots(item);
        } finally {
            release.countDown();
        }
        drain();
        List<RawBatchEvent> accepted = stored(SessionReplayConstants.PATH_SESSION_REPLAY);
        assertEquals(1, accepted.size());
        JsonArray records = payload(accepted.get(0)).getAsJsonArray("records");
        assertFalse(records.toString().contains("sensitive"));
        JsonArray frames = records.get(records.size() - 1).getAsJsonObject()
                .getAsJsonObject("data").getAsJsonArray("wireframes");
        assertEquals(2, frames.size());
        assertEquals("xxxxxxxxx", frames.get(0).getAsJsonObject().get("text").getAsString());
        assertEquals("placeholder", frames.get(1).getAsJsonObject().get("type").getAsString());
        assertFalse(frames.get(1).getAsJsonObject().has("resourceId"));
        assertEquals(0, stored(SessionReplayConstants.PATH_SESSION_REPLAY_RESOURCE).size());
    }

    @Test
    public void deniedCaptureReachesPendingThenBothUploadOnceAfterRepeatedGrant() throws Exception {
        manager.setSessionReplaySamplingRate(100);
        SessionReplayBridge.sendSessionRenewed("A", CollectType.COLLECT_BY_SAMPLE, true);
        manager.setSessionReplayTrackingConsent(NOT_GRANTED);
        drain();
        CountDownLatch release = holdFiles();
        String id;
        long time = System.currentTimeMillis() - 30000;
        try {
            // Consent is still denied during capture. The pending transition precedes both writes.
            manager.setSessionReplayTrackingConsent(PENDING);
            id = offerImage(true);
            assertNotNull(id);
            dispatchTouch(time - 2, TouchPrivacy.HIDE, true);
            dispatchTouch(time - 1, TouchPrivacy.SHOW, false);
            dispatchTouch(time, TouchPrivacy.SHOW, true);
        } finally {
            release.countDown();
        }
        drain();
        for (String dir : new String[]{"sessionReplayPending", "replayResourcePending"}) {
            File[] files = new File(root, dir).listFiles(File::isFile);
            assertNotNull(files);
            assertEquals(1, files.length);
            assertTrue(files[0].renameTo(new File(root, dir + "/" + time)));
            assertEquals(1, stored(dir).size());
        }
        JsonObject frame = payload(stored("sessionReplayPending").get(0));
        assertEquals("A", frame.get("session_id").getAsString());
        assertEquals("visible", frame.get("view_id").getAsString());
        JsonObject event = frame.getAsJsonArray("records").get(0).getAsJsonObject();
        assertEquals(time, event.get("timestamp").getAsLong());
        assertEquals(2, frame.getAsJsonArray("records").size());
        assertEquals("down", event.getAsJsonObject("data").get("pointerEventType").getAsString());
        assertEquals("up", frame.getAsJsonArray("records").get(1).getAsJsonObject()
                .getAsJsonObject("data").get("pointerEventType").getAsString());
        assertEquals(0, event.getAsJsonObject("data").get("pointerId").getAsInt());
        assertEquals(14, event.getAsJsonObject("data").get("x").getAsInt());
        assertEquals(27, event.getAsJsonObject("data").get("y").getAsInt());
        upload(Feature.SESSION_REPLAY_FEATURE_NAME);
        upload(Feature.SESSION_REPLAY_RESOURCES_FEATURE_NAME);
        assertEquals(0, replayRequests.size());
        manager.setSessionReplayTrackingConsent(GRANTED);
        manager.setSessionReplayTrackingConsent(GRANTED);
        drain();
        assertEquals(1, stored(SessionReplayConstants.PATH_SESSION_REPLAY).size());
        assertEquals(1, stored(SessionReplayConstants.PATH_SESSION_REPLAY_RESOURCE).size());
        upload(Feature.SESSION_REPLAY_FEATURE_NAME);
        upload(Feature.SESSION_REPLAY_RESOURCES_FEATURE_NAME);
        assertEquals(3, replayRequests.size());
        assertTrue(replayRequests.get(0).getPath().contains("write/rum/replay"));
        assertTrue(replayRequests.get(1).getPath().contains("check/rum/replay_assets"));
        assertTrue(replayRequests.get(2).getPath().contains("write/rum/replay_assets"));
        assertTrue(new String(replayRequests.get(2).getBody(), StandardCharsets.ISO_8859_1).contains(id));
    }

    @Test
    public void independentSelectionsKeepDeniedTouchAndImageFinal() throws Exception {
        manager.setSessionReplaySamplingRate(100);
        SessionReplayBridge.sendSessionRenewed("A", CollectType.COLLECT_BY_SAMPLE, true);
        for (boolean rejectImage : new boolean[]{true, false}) {
            manager.setSessionReplayTrackingConsent(NOT_GRANTED);
            drain();
            MobileRecord pointer = new MobileRecord.MobileIncrementalSnapshotRecord(1234,
                    new PointerInteractionData(PointerEventType.DOWN, PointerType.TOUCH, 9L, 14, 27));
            EnrichedRecord frame = new EnrichedRecord("local-replay", "A", "visible",
                    Collections.singletonList(pointer));
            if (rejectImage) assertNotNull(offerImage(true));
            else manager.getCurrentSessionWriter().write(frame);
            drain();
            String records = SessionReplayConstants.PATH_SESSION_REPLAY;
            String images = SessionReplayConstants.PATH_SESSION_REPLAY_RESOURCE;
            assertEquals(0, stored(records).size());
            assertEquals(0, stored(images).size());
            CountDownLatch release = holdFiles();
            try {
                manager.setSessionReplayTrackingConsent(GRANTED);
                if (rejectImage) manager.getCurrentSessionWriter().write(frame);
                else assertNotNull(offerImage(false));
            } finally {
                release.countDown();
            }
            drain();
            assertEquals(rejectImage ? 1 : 0, stored(records).size());
            assertEquals(rejectImage ? 0 : 1, stored(images).size());
            if (rejectImage) {
                JsonObject result = payload(stored(records).get(0));
                assertEquals("visible", result.get("view_id").getAsString());
                assertEquals(1234, result.getAsJsonArray("records").get(0).getAsJsonObject()
                        .get("timestamp").getAsLong());
            }
            manager.clearAllSessionReplayData(null);
            drain();
        }
    }

    private void enableSampledReplay() throws Exception {
        manager.setSessionReplayTrackingConsent(GRANTED);
        manager.setSessionReplaySamplingRate(100);
        SessionReplayBridge.sendSessionRenewed("A", CollectType.COLLECT_BY_SAMPLE, true);
        drain();
    }

    @Test
    public void clearDropsDelayedNativeInputAndImageButAcceptsFreshInput() throws Exception {
        enableSampledReplay();
        NoOpInternalLogger logger = new NoOpInternalLogger();
        RecordedDataProcessor processor = new RecordedDataProcessor(manager,
                new ResourceDataStoreManager(manager, null, null), new SessionReplayResourcesWriter(manager),
                manager.getCurrentSessionWriter(), null, false, null);
        ExecutorService worker = Executors.newSingleThreadExecutor();
        RecordedDataQueueHandler queue = new RecordedDataQueueHandler(processor, new RumContextDataHandler(
                () -> new SessionReplayRumContext("local-replay", "A", "visible"), () -> 42L, logger),
                logger, worker, new ConcurrentLinkedQueue<>());
        MobileRecord pointer = new MobileRecord.MobileIncrementalSnapshotRecord(42,
                new PointerInteractionData(PointerEventType.DOWN, PointerType.TOUCH, 9L, 14, 27));
        try {
            assertNotNull(queue.addTouchEventItem(Collections.singletonList(pointer)));
            assertNotNull(queue.addResourceItem("old", new byte[]{1}));
            SnapshotRecordedDataQueueItem unfinished = queue.addSnapshotItem(null);
            manager.clearAllSessionReplayData(null);
            drain();
            queue.tryToConsumeItems();
            worker.submit(() -> {}).get(5, TimeUnit.SECONDS);
            drain();
            assertEquals(Arrays.asList(0, 0), Arrays.asList(
                    stored(SessionReplayConstants.PATH_SESSION_REPLAY).size(),
                    stored(SessionReplayConstants.PATH_SESSION_REPLAY_RESOURCE).size()));
            assertNull(queue.addResourceItem("image", new byte[]{2}, unfinished.getRecordedQueuedItemContext()));

            // The same RUM timestamp and image ID are valid for a fresh capture.
            assertNotNull(queue.addTouchEventItem(Collections.singletonList(pointer)));
            assertNotNull(queue.addResourceItem("image", new byte[]{2}));
            queue.tryToConsumeItems();
            worker.submit(() -> {}).get(5, TimeUnit.SECONDS);
            drain();
            assertEquals(1, stored(SessionReplayConstants.PATH_SESSION_REPLAY).size());
            assertEquals(1, stored(SessionReplayConstants.PATH_SESSION_REPLAY_RESOURCE).size());
        } finally {
            queue.clearAndStopProcessingQueue();
        }
    }

    @Test
    public void clearDuringSnapshotConversionDropsOldFrameAndRestartsTheBaseline() throws Exception {
        enableSampledReplay();
        SystemInformation screen = new SystemInformation(new GlobalBounds(0, 0, 320, 640), 1, 1f, "#ffffff");
        SessionReplayRumContext context = new SessionReplayRumContext("local-replay", "A", "visible");
        NodeFlattener flattener = new NodeFlattener() {
            boolean first = true;
            @Override public List<Wireframe> flattenNode(Node node) {
                if (first) {
                    first = false;
                    manager.clearAllSessionReplayData(null);
                }
                return super.flattenNode(node);
            }
        };
        RecordedDataProcessor processor = new RecordedDataProcessor(manager, null, null,
                manager.getCurrentSessionWriter(), new MutationResolver(new NoOpInternalLogger(), null),
                flattener, false, null);
        for (int i = 0; i < 2; i++) {
            SnapshotRecordedDataQueueItem frame = new SnapshotRecordedDataQueueItem(
                    new RecordedQueuedItemContext(42L + i, context), screen);
            frame.setNodes(Collections.singletonList(new Node(Collections.singletonList(
                    new ShapeWireframe(1, 2, 3, 4, 5, null, new ShapeStyle("#ffffff", 1f, null), null)),
                    Collections.emptyList(), Collections.emptyList())));
            frame.setFinishedTraversal(true);
            processor.processScreenSnapshots(frame);
            drain();
            assertEquals(i, stored(SessionReplayConstants.PATH_SESSION_REPLAY).size());
        }
        JsonArray records = payload(stored(SessionReplayConstants.PATH_SESSION_REPLAY).get(0)).getAsJsonArray("records");
        assertEquals(10, records.get(records.size() - 1).getAsJsonObject().get("type").getAsInt());

        manager.clearAllSessionReplayData(null);
        processor.processViewEnd(new ViewEndRecordedDataQueueItem(44L));
        drain();
        assertTrue(stored(SessionReplayConstants.PATH_SESSION_REPLAY).isEmpty());
    }

    @Test
    public void clearDropsCachedWebViewInputWithoutComparingPayloadTime() throws Exception {
        enableSampledReplay();
        AtomicInteger calls = new AtomicInteger();
        DataBatcher batcher = new DataBatcher(manager.getInternalLogger(), 1, 60000, true, false,
                () -> calls.getAndIncrement() == 0 ? new NoOpRecordWriter() : manager.getCurrentSessionWriter());
        SessionReplayRumContext context = new SessionReplayRumContext("local-replay", "A", "view");
        try {
            batcher.onData(context, "{\"type\":2,\"timestamp\":100}");
            manager.clearAllSessionReplayData(null);
            batcher.onData(context, "{\"type\":2,\"timestamp\":42}");
            drain();
            List<RawBatchEvent> events = stored(SessionReplayConstants.PATH_SESSION_REPLAY);
            assertEquals(1, events.size());
            assertEquals(42, payload(events.get(0)).getAsJsonArray("records")
                    .get(0).getAsJsonObject().get("timestamp").getAsLong());
        } finally {
            batcher.shutdown();
        }
    }

    @Test
    public void webViewFirstSnapshotBeforeStorageStartSurvivesRestart() throws Exception {
        verifyWebViewFirstSnapshot(false);
    }

    @Test
    public void webViewFirstSnapshotBeforeStorageStartSurvivesAfterClear() throws Exception {
        verifyWebViewFirstSnapshot(true);
    }

    private void verifyWebViewFirstSnapshot(boolean clear) throws Exception {
        DataBatcher batcher = new DataBatcher(manager.getInternalLogger(), 1, 60000, true, false,
                manager::getCurrentSessionWriter);
        ExecutorService worker = (ExecutorService) field(batcher, "scheduler");
        CountDownLatch release = new CountDownLatch(1);
        java.util.concurrent.Future<Boolean> held = worker.submit(() -> release.await(5, TimeUnit.SECONDS));
        try {
            manager.shutDown();
            if (clear) clearAfterShutdownAndAwaitSuccess();
            FTSessionReplayConfig config = new FTSessionReplayConfig();
            config.setExternalRecorderMode(true);
            SessionReplayFeature replacement = new SessionReplayFeature(manager, config) {
                @Override public FeatureStorageConfiguration getStorageConfiguration() {
                    // The bridge can accept the first page before prepareStorage starts the session.
                    assertTrue(FTSdk.isSessionReplaySupport());
                    assertNull(session.executor());
                    assertTrue(manager.getCurrentSessionWriter() instanceof NoOpRecordWriter);
                    SessionReplayBridge.onWebViewData(batcher, "local-replay", "A", "view", null,
                            "{\"type\":4,\"timestamp\":100,\"slotId\":\"10\"}");
                    SessionReplayBridge.onWebViewData(batcher, "local-replay", "A", "view", null,
                            "{\"type\":2,\"timestamp\":101,\"slotId\":\"10\"}");
                    return super.getStorageConfiguration();
                }
            };
            manager.registerFeature(replacement);
            session = replacement.session;
            enableSampledReplay();
            SessionReplayBridge.onWebViewData(batcher, "local-replay", "A", "view", null,
                    "{\"type\":3,\"timestamp\":102,\"slotId\":\"10\"}");
            release.countDown();
            assertTrue(held.get(5, TimeUnit.SECONDS));
            drain();
            List<RawBatchEvent> events = stored(SessionReplayConstants.PATH_SESSION_REPLAY);
            int[] types = {4, 2, 3};
            assertEquals(types.length, events.size());
            for (int i = 0; i < events.size(); i++) {
                JsonArray records = payload(events.get(i)).getAsJsonArray("records");
                assertEquals(1, records.size());
                assertEquals(types[i], records.get(0).getAsJsonObject().get("type").getAsInt());
                assertEquals(100 + i, records.get(0).getAsJsonObject().get("timestamp").getAsLong());
            }
        } finally {
            release.countDown();
            batcher.shutdown();
        }
    }

    @Test
    public void webViewRetryAfterActiveClearCannotWriteIntoReplacement() throws Exception {
        verifyWebViewCacheAcrossClear(false);
    }

    @Test
    public void webViewCacheAfterShutdownClearCannotWriteIntoReplacement() throws Exception {
        verifyWebViewCacheAcrossClear(true);
    }

    private void verifyWebViewCacheAcrossClear(boolean shutdownFirst) throws Exception {
        SessionReplayBridge.sendSessionRenewed("A", CollectType.NOT_COLLECT, true);
        assertTrue(manager.getCurrentSessionWriter() instanceof NoOpRecordWriter);
        CountDownLatch lookups = new CountDownLatch(2);
        DataBatcher batcher = new DataBatcher(manager.getInternalLogger(), 1, 60000, true, false, () -> {
            lookups.countDown();
            return manager.getCurrentSessionWriter();
        });
        ExecutorService worker = (ExecutorService) field(batcher, "scheduler");
        CountDownLatch release = new CountDownLatch(1);
        java.util.concurrent.Future<Boolean> held = worker.submit(() -> release.await(5, TimeUnit.SECONDS));
        SessionReplayRumContext context = new SessionReplayRumContext("local-replay", "A", "view");
        try {
            batcher.onData(context, "{\"type\":2,\"timestamp\":100}");
            if (shutdownFirst) manager.shutDown();
            List<Boolean> results = new ArrayList<>();
            manager.clearAllSessionReplayData(results::add);
            if (!shutdownFirst) manager.shutDown();

            // Do not use configureReplay(), which clears the replacement too.
            FTSessionReplayConfig config = new FTSessionReplayConfig();
            config.setExternalRecorderMode(true);
            FTSdk.initSessionReplayConfig(config);
            SessionReplayFeature replacement = manager.getFeature(Feature.SESSION_REPLAY_FEATURE_NAME).unwrap();
            assertNotSame(session, replacement.session);
            session = replacement.session;
            enableSampledReplay();
            ShadowLooper.runUiThreadTasks();
            assertEquals(Collections.singletonList(true), results);

            if (!shutdownFirst) {
                // Let the timeout retry on its own, with no new Browser message.
                release.countDown();
                assertTrue(lookups.await(5, TimeUnit.SECONDS));
                worker.submit(() -> {}).get(5, TimeUnit.SECONDS);
                drain();
                assertTrue(stored(SessionReplayConstants.PATH_SESSION_REPLAY).isEmpty());
            }
            // In the shutdown-first case the new message drains the cache before the timeout.
            batcher.onData(context, "{\"type\":2,\"timestamp\":42}");
            release.countDown();
            assertTrue(held.get(5, TimeUnit.SECONDS));
            drain();
            List<RawBatchEvent> events = stored(SessionReplayConstants.PATH_SESSION_REPLAY);
            assertEquals(1, events.size());
            JsonArray records = payload(events.get(0)).getAsJsonArray("records");
            assertEquals(1, records.size());
            assertEquals(42, records.get(0).getAsJsonObject().get("timestamp").getAsLong());
        } finally {
            release.countDown();
            batcher.shutdown();
        }
    }

    @Test
    public void clearDropsScheduledWebViewFlushAndKeepsNewInput() throws Exception {
        enableSampledReplay();
        DataBatcher batcher = new DataBatcher(manager.getInternalLogger(), 20, 0, true, false,
                manager::getCurrentSessionWriter);
        ExecutorService worker = org.robolectric.util.ReflectionHelpers.getField(batcher, "scheduler");
        CountDownLatch release = new CountDownLatch(1);
        java.util.concurrent.Future<Boolean> held = worker.submit(() -> release.await(5, TimeUnit.SECONDS));
        SessionReplayRumContext context = new SessionReplayRumContext("local-replay", "A", "view");
        try {
            batcher.onData(context, "{\"type\":2,\"timestamp\":100}");
            manager.clearAllSessionReplayData(null);
            release.countDown();
            assertTrue(held.get(5, TimeUnit.SECONDS));
            worker.submit(() -> {}).get(5, TimeUnit.SECONDS);
            drain();
            assertTrue(stored(SessionReplayConstants.PATH_SESSION_REPLAY).isEmpty());
            batcher.onData(context, "{\"type\":2,\"timestamp\":42}");
            worker.submit(() -> {}).get(5, TimeUnit.SECONDS);
            drain();
            assertEquals(1, stored(SessionReplayConstants.PATH_SESSION_REPLAY).size());
        } finally {
            release.countDown();
            batcher.shutdown();
        }
    }

    @Test
    public void webViewWritesUseConsentAtWriterSelection() throws Exception {
        manager.setSessionReplayTrackingConsent(GRANTED);
        manager.setSessionReplaySamplingRate(100);
        SessionReplayBridge.sendSessionRenewed("A", CollectType.COLLECT_BY_SAMPLE, true);
        drain();
        // Submit each record immediately and control only the file queue.
        DataBatcher batcher = new DataBatcher(manager.getInternalLogger(), 1, 60000, true, false,
                manager::getCurrentSessionWriter);
        SessionReplayRumContext context = new SessionReplayRumContext("local-replay", "A", "view");
        CountDownLatch release = holdFiles();
        try {
            batcher.onData(context, "{\"type\":2,\"timestamp\":42}");
            manager.setSessionReplayTrackingConsent(NOT_GRANTED);
            batcher.onData(context, "{\"type\":3,\"timestamp\":43}");
            manager.setSessionReplayTrackingConsent(GRANTED);
            batcher.onData(context, "{\"type\":2,\"timestamp\":44}");
        } finally {
            release.countDown();
            batcher.shutdown();
        }
        drain();
        File[] files = new File(root, SessionReplayConstants.PATH_SESSION_REPLAY).listFiles(File::isFile);
        assertNotNull(files);
        assertEquals(1, files.length);
        List<RawBatchEvent> events = new PlainBatchFileReaderWriter(new NoOpInternalLogger()).readData(files[0]);
        assertEquals(2, events.size());
        for (int i = 0; i < events.size(); i++) {
            JsonArray records = payload(events.get(i)).getAsJsonArray("records");
            assertEquals(1, records.size());
            assertEquals(i == 0 ? 42 : 44, records.get(0).getAsJsonObject().get("timestamp").getAsLong());
        }
    }

    @Test
    public void restartCannotUploadOldRecordsOrImagesWhileClearIsQueued() throws Exception {
        stopAutomaticUploads();
        enableSampledReplay();
        assertNotNull(offerImage(false));
        dispatchTouch(System.currentTimeMillis(), TouchPrivacy.SHOW, true);
        drain();
        String records = SessionReplayConstants.PATH_SESSION_REPLAY;
        String images = SessionReplayConstants.PATH_SESSION_REPLAY_RESOURCE;
        assertEquals("A", payload(stored(records).get(0)).get("session_id").getAsString());
        assertEquals(1, stored(images).size());

        CountDownLatch release = new CountDownLatch(1);
        java.util.concurrent.Future<Boolean> held = session.executor().submit(() -> release.await(30, TimeUnit.SECONDS));
        List<Boolean> results = new ArrayList<>();
        try {
            manager.shutDown();
            manager.clearAllSessionReplayData(results::add);
            FTSessionReplayConfig config = new FTSessionReplayConfig();
            config.setExternalRecorderMode(true);
            FTSdk.initSessionReplayConfig(config);
            SessionReplayFeature replacement = manager.getFeature(Feature.SESSION_REPLAY_FEATURE_NAME).unwrap();
            session = replacement.session;
            stopAutomaticUploads();
            SessionReplayBridge.sendSessionRenewed("B", CollectType.COLLECT_BY_SAMPLE, true);
            // Make A's batches eligible only after B owns both uploaders.
            makeBatchReadable(records);
            makeBatchReadable(images);
            upload(Feature.SESSION_REPLAY_FEATURE_NAME);
            upload(Feature.SESSION_REPLAY_RESOURCES_FEATURE_NAME);
            assertEquals(0, replayRequests.size());
        } finally {
            release.countDown();
        }
        assertTrue(held.get(5, TimeUnit.SECONDS));
        drain();
        ShadowLooper.runUiThreadTasks();
        assertEquals(Collections.singletonList(true), results);
        assertTrue(stored(records).isEmpty());
        assertTrue(stored(images).isEmpty());

        manager.setSessionReplayTrackingConsent(GRANTED);
        manager.setConsentProvider(TrackingConsent.GRANTED);
        MobileRecord pointer = new MobileRecord.MobileIncrementalSnapshotRecord(1234,
                new PointerInteractionData(PointerEventType.DOWN, PointerType.TOUCH, 9L, 14, 27));
        manager.writeExternalSegment(new EnrichedRecord("local-replay", "B", "from-B",
                Collections.singletonList(pointer)).toJson(), "from-B");
        String image = offerImage(false);
        assertNotNull(image);
        drain();
        makeBatchReadable(records);
        makeBatchReadable(images);
        upload(Feature.SESSION_REPLAY_FEATURE_NAME);
        upload(Feature.SESSION_REPLAY_RESOURCES_FEATURE_NAME);
        assertEquals(3, replayRequests.size());
        String body = new String(replayRequests.get(0).getBody(), StandardCharsets.ISO_8859_1);
        assertTrue(body.contains("\r\nB\r\n"));
        assertTrue(body.contains("from-B"));
        assertTrue(replayRequests.get(2).getPath().contains("write/rum/replay_assets"));
        assertTrue(new String(replayRequests.get(2).getBody(), StandardCharsets.ISO_8859_1).contains(image));
    }

    private void makeBatchReadable(String directory) {
        File folder = new File(root, directory);
        File[] files = folder.listFiles(File::isFile);
        assertNotNull(directory, files);
        assertEquals(directory, 1, files.length);
        assertTrue(files[0].renameTo(new File(folder, Long.toString(System.currentTimeMillis() - 30000))));
    }

    @Test
    public void shutdownCancelsPreparedRecordUploadWithoutLosingTheBatch() throws Exception {
        manager.setSessionReplayTrackingConsent(GRANTED);
        MobileRecord pointer = new MobileRecord.MobileIncrementalSnapshotRecord(1234,
                new PointerInteractionData(PointerEventType.DOWN, PointerType.TOUCH, 9L, 14, 27));
        manager.writeExternalSegment(new EnrichedRecord("local-replay", "A", "visible",
                Collections.singletonList(pointer)).toJson(), "visible");
        drain();
        String records = SessionReplayConstants.PATH_SESSION_REPLAY;
        List<RawBatchEvent> batch = stored(records);
        assertEquals(1, batch.size());
        Object scope = manager.getFeature(Feature.SESSION_REPLAY_FEATURE_NAME);
        Object job = field(field(scope, "uploadScheduler"), "runnable");
        IUploader uploader = (IUploader) field(job, "dataUploader");
        SessionReplayContext context = (SessionReplayContext) field(scope, "sdkContext");

        manager.shutDown();
        assertNull(uploader.upload(context, batch, null));
        assertTrue(replayRequests.isEmpty());
        assertEquals(1, stored(records).size());

        FTSessionReplayConfig config = new FTSessionReplayConfig();
        config.setExternalRecorderMode(true);
        FTSdk.initSessionReplayConfig(config);
        stopAutomaticUploads();
        SessionReplayFeature replacement = manager.getFeature(Feature.SESSION_REPLAY_FEATURE_NAME).unwrap();
        session = replacement.session;
        drain();
        // Make the original batch readable without waiting for the reuse interval.
        makeBatchReadable(records);
        upload(Feature.SESSION_REPLAY_FEATURE_NAME);
        assertEquals(1, replayRequests.size());
        assertTrue(replayRequests.get(0).getPath().contains("write/rum/replay"));
        assertEquals(0, stored(records).size());
    }

    @Test
    public void replayOnlyStopsBothUploadersAndClearCompletesOnce() throws Exception {
        checkShutdown(false);
    }

    @Test
    public void coreStopsBothUploadersAndClearCompletesOnce() throws Exception {
        checkShutdown(true);
    }

    private void checkShutdown(boolean core) throws Exception {
        manager.saveExternalImageResource(new byte[16], 2, 2);
        drain();
        List<ScheduledThreadPoolExecutor> pools = new ArrayList<>();
        for (String name : new String[]{Feature.SESSION_REPLAY_FEATURE_NAME, Feature.SESSION_REPLAY_RESOURCES_FEATURE_NAME}) {
            Object scheduler = field(manager.getFeature(name), "uploadScheduler");
            pools.add((ScheduledThreadPoolExecutor) field(scheduler, "scheduledThreadPoolExecutor"));
        }
        if (core) FTSdk.shutDown();
        else manager.shutDown();
        manager.shutDown();
        for (ScheduledThreadPoolExecutor pool : pools) {
            assertTrue(pool.awaitTermination(5, TimeUnit.SECONDS));
            assertTrue(pool.getQueue().isEmpty());
        }
        manager.startRecording();
        assertNull(manager.getFeature(Feature.SESSION_REPLAY_FEATURE_NAME));
        assertTrue(manager.getCurrentExternalRumContext().isEmpty());
        assertNull(manager.saveExternalImageResource(new byte[16], 2, 2));
        assertEquals(Boolean.FALSE, manager.saveExternalImageResourceV2(new byte[16], 2, 2, 80, 65536).get("accepted"));
        assertEquals(!core, FTSdk.checkInstallState());
        File pending = new File(root, "replayResourcePending");
        assertTrue(pending.exists());
        clearAfterShutdownAndAwaitSuccess();
        assertFalse(pending.exists());
    }

    private void clearAfterShutdownAndAwaitSuccess() throws Exception {
        List<Boolean> results = new ArrayList<>();
        manager.clearAllSessionReplayData(results::add);
        CountDownLatch done = new CountDownLatch(1);
        // A queue barrier on an unrelated directory must not delete the files under test.
        Session.clearAfterShutdown(new File(root, "unused"), success -> done.countDown());
        assertTrue(done.await(5, TimeUnit.SECONDS));
        ShadowLooper.runUiThreadTasks();
        assertEquals(Collections.singletonList(true), results);
    }

    private static Object field(Object target, String name) throws Exception {
        Field f = target.getClass().getDeclaredField(name);
        f.setAccessible(true);
        return f.get(target);
    }

    @Test
    public void batchReuseLimitIsIndependentOfSingleItemLimit() throws Exception {
        for (String name : new String[]{Feature.SESSION_REPLAY_FEATURE_NAME, Feature.SESSION_REPLAY_RESOURCES_FEATURE_NAME}) {
            Object scope = manager.getFeature(name);
            for (String path : new String[]{"storage", "webStorage"}) {
                Object storage = field(scope, path);
                FilePersistenceConfig config = (FilePersistenceConfig) field(storage, "filePersistenceConfig");
                assertEquals(10L * 1024 * 1024, config.getMaxItemSize());
                assertEquals(4L * 1024 * 1024, config.getMaxBatchSize());
            }
        }
    }

    @Test
    public void applicationErrorSelectsEarlierSession() throws Exception {
        errorRoute(false, Restart.NONE);
    }

    @Test
    public void networkErrorWhileReplayStoppedUsesOccurrenceTime() throws Exception {
        errorRoute(true, Restart.REPLAY);
    }

    @Test
    public void persistedApplicationErrorRecoveredAfterCoreReinstall() throws Exception {
        errorRoute(false, Restart.RECOVER);
    }

    @Test
    public void freshNetworkErrorAfterCoreReinstall() throws Exception {
        errorRoute(true, Restart.FRESH);
    }

    private enum Restart { NONE, REPLAY, RECOVER, FRESH }

    private void reinstall() throws Exception {
        FTSdk.shutDown();
        // Simulate loss of process memory without injecting a timeline into the uploader.
        Field timeline = SyncTaskManager.class.getDeclaredField("errorTimeLine");
        timeline.setAccessible(true);
        timeline.setLong(SyncTaskManager.get(), -1);
        installCore();
    }

    @Test
    public void pendingNetworkErrorWaitsForGrant() throws Exception {
        errorRoute(true, Restart.NONE, true, false);
    }

    @Test
    public void applicationErrorAfterRevocationUploadsPreviouslyGrantedData() throws Exception {
        errorRoute(false, Restart.NONE, false, true);
    }

    @Test
    public void networkErrorAfterRevocationUploadsPreviouslyGrantedData() throws Exception {
        errorRoute(true, Restart.NONE, false, true);
    }

    @Test
    public void deniedApplicationErrorCannotReviveDeletedFiles() throws Exception {
        errorRoute(false, Restart.NONE, true, true);
    }

    private void errorRoute(boolean network, Restart restart) throws Exception {
        errorRoute(network, restart, false, false);
    }

    private void errorRoute(boolean network, Restart restart, boolean pending, boolean revoke) throws Exception {
        manager.setSessionReplayTrackingConsent(pending ? PENDING : GRANTED);
        manager.setSessionReplaySamplingRate(0);
        manager.setSessionReplayOnErrorSamplingRate(100);
        SessionReplayBridge.sendSessionRenewed("A", CollectType.COLLECT_BY_SAMPLE, true);
        drain();
        assertEquals(TrackingConsent.SAMPLED_ON_ERROR_SESSION, manager.getConsentProvider());
        long time = System.currentTimeMillis() / 1000 * 1000;
        long errorNs = time * 1000000L;
        long captured = time - 5000;
        String image = manager.saveExternalImageResource(new byte[16], 2, 2);
        assertNotNull(image);
        JsonObject frame = new JsonObject();
        frame.addProperty("timestamp", captured);
        frame.addProperty("type", 10);
        frame.addProperty("resourceId", image);
        manager.writeExternalSegment(new EnrichedRecord("local-replay", "A", "from-A",
                Collections.singletonList(new MobileRecord.MobileWebviewSnapshotRecord(frame))).toJson(), "from-A");
        drain();
        for (String path : new String[]{pending ? "sessionReplayPendingError" : SessionReplayConstants.PATH_SESSION_REPLAY_ERROR_SAMPLED,
                pending ? "replayResourcePendingError" : SessionReplayConstants.PATH_SESSION_REPLAY_ERROR_RESOURCE_SAMPLED}) {
            File dir = new File(root, path);
            File[] stored = dir.listFiles(File::isFile);
            assertNotNull(path, stored);
            assertEquals(1, stored.length);
            assertTrue(stored[0].setLastModified(captured));
        }
        if (revoke) {
            manager.setSessionReplayTrackingConsent(NOT_GRANTED);
            drain();
        }
        if (restart == Restart.FRESH) reinstall();
        else if (restart == Restart.REPLAY) manager.shutDown();
        else SessionReplayBridge.sendSessionRenewed("B", CollectType.COLLECT_BY_SAMPLE, true);
        FTRUMGlobalManager rum = FTRUMGlobalManager.get();
        if (network) {
            ResourceParams params = new ResourceParams();
            params.url = receiver.getUrl("/failed").toString();
            HttpURLConnection request = (HttpURLConnection) receiver.getUrl("/failed").openConnection();
            try {
                request.setConnectTimeout(5000);
                request.setReadTimeout(5000);
                params.resourceStatus = request.getResponseCode();
                assertEquals(503, params.resourceStatus);
                assertEquals(1, failedRequests.get());
            } finally {
                request.disconnect();
            }
            params.resourceMethod = "GET";
            params.responseBody = "unavailable";
            params.requestHeader = "Accept: */*";
            params.responseHeader = "Content-Type: text/plain";
            NetStatusBean timing = new NetStatusBean();
            timing.callStartEpoch = errorNs - 2000000000L;
            timing.callStartTime = 100;
            timing.bodyEndTime = 2000000100L;
            rum.startResource("test");
            rum.stopResource("test");
            rum.addResource("test", params, timing);
        } else {
            rum.addError("stack", "example", errorNs, "custom", AppState.RUN);
        }
        CountDownLatch processed = new CountDownLatch(1);
        EventConsumerThreadPool.get().execute(processed::countDown);
        assertTrue(processed.await(5, TimeUnit.SECONDS));
        assertEquals(errorNs, SyncTaskManager.get().getErrorTimeLine());
        assertEquals(errorNs, SyncTaskManager.get().getErrorTimeLineFromFileCache());
        if (restart == Restart.RECOVER) reinstall();
        if (restart != Restart.NONE) {
            FTSessionReplayConfig config = new FTSessionReplayConfig().setSessionReplaySamplingRate(0)
                    .setSessionReplayOnErrorSamplingRate(100);
            config.setExternalRecorderMode(true);
            FTSdk.initSessionReplayConfig(config);
            SessionReplayFeature feature = manager.getFeature(Feature.SESSION_REPLAY_FEATURE_NAME).unwrap();
            session = feature.session;
            drain();
        }
        assertEquals(errorNs, manager.getErrorTimeLine());
        stopAutomaticUploads();
        for (String path : new String[]{SessionReplayConstants.PATH_SESSION_REPLAY_ERROR_SAMPLED,
                SessionReplayConstants.PATH_SESSION_REPLAY_ERROR_RESOURCE_SAMPLED,
                SessionReplayConstants.PATH_SESSION_REPLAY, SessionReplayConstants.PATH_SESSION_REPLAY_RESOURCE,
                "sessionReplayPendingError", "replayResourcePendingError", "sessionReplayPending", "replayResourcePending"}) {
            File dir = new File(root, path);
            File[] stored = dir.listFiles(File::isFile);
            if (stored == null || stored.length == 0) continue;
            assertEquals(1, stored.length);
            assertEquals(captured, stored[0].lastModified());
            assertTrue(stored[0].renameTo(new File(dir, Long.toString(time - 30000))));
        }
        assertEquals(network ? 1 : 0, failedRequests.get());
        if (pending) {
            upload(Feature.SESSION_REPLAY_FEATURE_NAME);
            upload(Feature.SESSION_REPLAY_RESOURCES_FEATURE_NAME);
            assertEquals(0, replayRequests.size());
            manager.setSessionReplayTrackingConsent(GRANTED);
            drain();
            if (revoke) {
                upload(Feature.SESSION_REPLAY_FEATURE_NAME);
                upload(Feature.SESSION_REPLAY_RESOURCES_FEATURE_NAME);
                assertEquals(0, replayRequests.size());
                return;
            }
        }
        upload(Feature.SESSION_REPLAY_FEATURE_NAME);
        upload(Feature.SESSION_REPLAY_RESOURCES_FEATURE_NAME);
        assertEquals(3, replayRequests.size());
        RecordedRequest record = replayRequests.get(0);
        assertTrue(record.getPath().contains("write/rum/replay"));
        String body = new String(record.getBody(), StandardCharsets.ISO_8859_1);
        assertTrue(body.contains("from-A"));
        assertTrue(body.contains("\r\nA\r\n"));
        assertTrue(body.contains(Long.toString(captured)));
        assertTrue(replayRequests.get(1).getPath().contains("check/rum/replay_assets"));
        RecordedRequest resource = replayRequests.get(2);
        assertTrue(resource.getPath().contains("write/rum/replay_assets"));
        assertTrue(new String(resource.getBody(), StandardCharsets.ISO_8859_1).contains(image));
    }

    private void stopAutomaticUploads() throws Exception {
        // Keep fresh files unreadable until both automatic workers have stopped.
        for (String name : new String[]{Feature.SESSION_REPLAY_FEATURE_NAME, Feature.SESSION_REPLAY_RESOURCES_FEATURE_NAME}) {
            UploadScheduler scheduler = (UploadScheduler) field(manager.getFeature(name), "uploadScheduler");
            scheduler.stopScheduling();
            ScheduledThreadPoolExecutor pool =
                    (ScheduledThreadPoolExecutor) field(scheduler, "scheduledThreadPoolExecutor");
            assertTrue(pool.awaitTermination(5, TimeUnit.SECONDS));
        }
    }

    private void upload(String name) throws Exception {
        Object scope = manager.getFeature(name);
        UploadScheduler scheduler = (UploadScheduler) field(scope, "uploadScheduler");
        Object job = field(scheduler, "runnable");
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

    @Test
    public void queuedGrantPromotesPendingImageBeforeWithdrawal() throws Exception {
        String images = SessionReplayConstants.PATH_SESSION_REPLAY_RESOURCE;
        String id = offerImage(false);
        assertNotNull(id);
        drain();
        assertEquals(1, stored("replayResourcePending").size());

        CountDownLatch release = holdFiles();
        try {
            manager.setSessionReplayTrackingConsent(GRANTED);
            manager.setSessionReplayTrackingConsent(NOT_GRANTED);
        } finally {
            release.countDown();
        }
        drain();
        assertEquals(0, stored("replayResourcePending").size());
        assertEquals(1, stored(images).size());

        manager.setSessionReplayTrackingConsent(GRANTED);
        drain();
        assertEquals(id, offerImage(false));
        drain();
        assertEquals(1, stored(images).size());
    }

    @Test
    public void promotedImageStaysDeduplicatedUntilPendingConsentIsRevoked() throws Exception {
        String images = SessionReplayConstants.PATH_SESSION_REPLAY_RESOURCE;
        String id = offerImage(false);
        assertNotNull(id);
        drain();
        assertEquals(1, stored("replayResourcePending").size());

        manager.setSessionReplayTrackingConsent(GRANTED);
        drain();
        assertEquals(id, offerImage(false));
        drain();
        assertEquals(1, stored(images).size());

        manager.setSessionReplayTrackingConsent(NOT_GRANTED);
        manager.setSessionReplayTrackingConsent(GRANTED);
        drain();
        assertEquals(id, offerImage(false));
        drain();
        assertEquals(1, stored(images).size());

        // Revoking pending consent resets the whole in-memory cache, including this granted ID.
        manager.setSessionReplayTrackingConsent(PENDING);
        manager.setSessionReplayTrackingConsent(NOT_GRANTED);
        manager.setSessionReplayTrackingConsent(GRANTED);
        drain();
        assertEquals(id, offerImage(false));
        drain();
        assertEquals(2, stored(images).size());
    }

    @Test
    public void externalImageSurvivesRetryAndCanBeReofferedAfterDeletion() throws Exception {
        File images = new File(root, SessionReplayConstants.PATH_SESSION_REPLAY_RESOURCE);
        byte[] rgba = new byte[16];
        manager.setConsentProvider(TrackingConsent.NOT_GRANTED);
        manager.saveExternalImageResource(rgba, 2, 2);
        drain();
        manager.setConsentProvider(TrackingConsent.GRANTED);
        String id = manager.saveExternalImageResource(rgba, 2, 2);
        assertNotNull(id);
        drain();
        File pending = new File(root, "replayResourcePending");
        assertTrue(pending.isDirectory());
        assertEquals(1, pending.list().length);
        manager.setSessionReplayTrackingConsent(NOT_GRANTED);
        manager.setSessionReplayTrackingConsent(GRANTED);
        drain();
        assertEquals(id, manager.saveExternalImageResource(rgba, 2, 2));
        drain();
        assertEquals(1, images.list().length);
        List<Boolean> results = new ArrayList<>();
        manager.clearAllSessionReplayData(success -> {
            assertSame(Looper.getMainLooper(), Looper.myLooper());
            results.add(success);
        });
        drain();
        ShadowLooper.runUiThreadTasks();
        assertEquals(Collections.singletonList(true), results);
        assertFalse(images.exists());
        assertEquals(id, manager.saveExternalImageResource(rgba, 2, 2));
        drain();
        File file = images.listFiles()[0];
        long length = file.length();
        assertTrue(length > 0);
        assertEquals(id, manager.saveExternalImageResource(rgba, 2, 2));
        drain();
        assertEquals(1, images.list().length);
        assertEquals(length, file.length());
    }
}
