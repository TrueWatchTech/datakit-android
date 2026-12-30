package com.ft.sdk;

import android.content.res.Configuration;

import com.ft.sdk.api.context.SessionReplayContext;
import com.ft.sdk.feature.Feature;
import com.ft.sdk.garble.bean.ActiveViewBean;
import com.ft.sdk.garble.bean.AppState;
import com.ft.sdk.garble.bean.DataType;
import com.ft.sdk.garble.db.FTDataStoreManager;
import com.ft.sdk.garble.threadpool.BaseThreadPool;
import com.ft.sdk.garble.threadpool.DataProcessThreadPool;
import com.ft.sdk.garble.threadpool.EventConsumerThreadPool;
import com.ft.sdk.sessionreplay.FTSessionReplayConfig;
import com.ft.sdk.sessionreplay.IUploader;
import com.ft.sdk.sessionreplay.SessionReplayConstants;
import com.ft.sdk.sessionreplay.SessionReplayFeature;
import com.ft.sdk.sessionreplay.SessionReplayTrackingConsent;
import com.ft.sdk.sessionreplay.internal.ResourcesFeature;
import com.ft.sdk.sessionreplay.internal.async.SnapshotRecordedDataQueueItem;
import com.ft.sdk.sessionreplay.internal.persistence.PlainBatchFileReaderWriter;
import com.ft.sdk.sessionreplay.internal.processor.EnrichedRecord;
import com.ft.sdk.sessionreplay.internal.processor.EnrichedResource;
import com.ft.sdk.sessionreplay.internal.processor.RecordedDataProcessor;
import com.ft.sdk.sessionreplay.internal.processor.RecordedQueuedItemContext;
import com.ft.sdk.sessionreplay.internal.recorder.Node;
import com.ft.sdk.sessionreplay.internal.storage.ConsentAwareStorage;
import com.ft.sdk.sessionreplay.internal.storage.RawBatchEvent;
import com.ft.sdk.sessionreplay.internal.storage.RecordWriter;
import com.ft.sdk.sessionreplay.model.Data;
import com.ft.sdk.sessionreplay.model.Data1;
import com.ft.sdk.sessionreplay.model.Data2;
import com.ft.sdk.sessionreplay.model.FocusRecord;
import com.ft.sdk.sessionreplay.model.MetaRecord;
import com.ft.sdk.sessionreplay.model.MobileRecord;
import com.ft.sdk.sessionreplay.model.PointerEventType;
import com.ft.sdk.sessionreplay.model.PointerInteractionData;
import com.ft.sdk.sessionreplay.model.PointerType;
import com.ft.sdk.sessionreplay.model.ShapeStyle;
import com.ft.sdk.sessionreplay.model.ShapeWireframe;
import com.ft.sdk.sessionreplay.recorder.SystemInformation;
import com.ft.sdk.sessionreplay.utils.GlobalBounds;
import com.ft.sdk.sessionreplay.utils.NoOpInternalLogger;
import com.ft.sdk.sessionreplay.utils.SessionReplayRumContext;
import com.google.mockwebserver.Dispatcher;
import com.google.mockwebserver.MockResponse;
import com.google.mockwebserver.MockWebServer;
import com.google.mockwebserver.RecordedRequest;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Pattern;
import java.util.zip.InflaterInputStream;

import static com.ft.sdk.sessionreplay.SessionReplayTrackingConsent.*;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 31)
public class SessionReplayMetadataTest {
    private static final String APP = "local-replay";
    private static final String RECORDS = SessionReplayConstants.PATH_SESSION_REPLAY;
    private static final String IMAGES = SessionReplayConstants.PATH_SESSION_REPLAY_RESOURCE;
    private final MockWebServer receiver = new MockWebServer();
    private final List<RecordedRequest> rum = Collections.synchronizedList(new ArrayList<>());
    private final List<String> replayBodies = Collections.synchronizedList(new ArrayList<>());
    private final List<String> uploads = Collections.synchronizedList(new ArrayList<>());
    private SessionReplayManager core;
    private SessionReplayFeature feature;
    private ThreadPoolExecutor data;
    private int originalSize;

    @Before
    public void start() throws Exception {
        receiver.setDispatcher(new Dispatcher() {
            @Override public MockResponse dispatch(RecordedRequest request) {
                String path = request.getPath().split("\\?")[0];
                if (path.equals("/v1/write/rum")) rum.add(request);
                if (path.contains("/rum/replay")) uploads.add(path);
                if (path.equals("/v1/write/rum/replay")) {
                    replayBodies.add(new String(request.getBody(), StandardCharsets.ISO_8859_1));
                }
                return new MockResponse().setBody("{}");
            }
        });
        receiver.play();
        DataProcessThreadPool pool = DataProcessThreadPool.get();
        if (!pool.poolRunning()) pool.reStartPool();
        Field executor = BaseThreadPool.class.getDeclaredField("executor");
        executor.setAccessible(true);
        data = (ThreadPoolExecutor) executor.get(pool);
        originalSize = data.getCorePoolSize();
        data.setCorePoolSize(1);
        FTSdk.install(FTSDKConfig.builder(receiver.getUrl("/").toString()).setOnlySupportMainProcess(false)
                .setAutoSync(false).setRemoteConfiguration(false).setCompressIntakeRequests(false));
        FTSdk.initRUMWithConfig(new FTRUMConfig().setRumAppId(APP));
        drainRum();
        // Earlier tests can leave more than two pages of ordinary RUM data queued.
        FTSdk.clearAllData();
        assertEquals(0, FTDataStoreManager.get().queryTotalCount(DataType.RUM_APP));
    }

    @After
    public void stop() throws Exception {
        if (data != null) data.setCorePoolSize(originalSize);
        FTSdk.shutDown();
        receiver.shutdown();
    }

    private ActiveViewBean startView(SessionReplayTrackingConsent consent, int normal, int error) throws Exception {
        return startView(new FTSessionReplayConfig().setTrackingConsent(consent)
                .setSessionReplaySamplingRate(normal).setSessionReplayOnErrorSamplingRate(error));
    }

    private ActiveViewBean startView(FTSessionReplayConfig config) throws Exception {
        FTSdk.initSessionReplayConfig(config);
        core = SessionReplayManager.get();
        feature = core.getFeature(Feature.SESSION_REPLAY_FEATURE_NAME).unwrap();
        core.clearAllSessionReplayData(null);
        drainFiles();
        return freshView();
    }

    private ActiveViewBean freshView() throws Exception {
        FTRUMGlobalManager.get().startView("native");
        drainRum();
        ActiveViewBean view = (ActiveViewBean) field(FTRUMInnerManager.get(), "activeView");
        assertFalse(view.isHasReplay());
        assertEquals(0, view.getRecordsCount());
        return view;
    }

    private static Object field(Object obj, String name) throws Exception {
        Field field = obj.getClass().getDeclaredField(name);
        field.setAccessible(true);
        return field.get(obj);
    }

    private void drainRum() throws Exception {
        CountDownLatch done = new CountDownLatch(1);
        EventConsumerThreadPool.get().execute(done::countDown);
        assertTrue(done.await(5, TimeUnit.SECONDS));
        data.submit(() -> {}).get(5, TimeUnit.SECONDS);
    }

    private void drainFiles() throws Exception {
        feature.session.executor().submit(() -> {}).get(5, TimeUnit.SECONDS);
    }

    private static EnrichedRecord frame(ActiveViewBean view) {
        return new EnrichedRecord(APP, view.getSessionId(), view.getId(), Arrays.asList(
                new MetaRecord(100, null, new Data1(320, 640, null)),
                new FocusRecord(100, null, new Data2(true)),
                new MobileRecord.MobileFullSnapshotRecord(100, new Data(Collections.emptyList()))));
    }

    private int count(String directory) {
        File[] files = new File(FTApplication.getApplication().getCacheDir(), directory)
                .listFiles(f -> f.isFile() && !f.getName().endsWith("_metadata"));
        int count = 0;
        PlainBatchFileReaderWriter reader = new PlainBatchFileReaderWriter(new NoOpInternalLogger());
        if (files != null) for (File file : files) count += reader.readData(file).size();
        return count;
    }

    // OkHttpEngine can reuse a client configured for compression by an earlier SDK installation.
    private static String rumBody(RecordedRequest request) throws IOException {
        byte[] body = request.getBody();
        if (!"deflate".equalsIgnoreCase(request.getHeader("Content-Encoding"))) {
            return new String(body, StandardCharsets.UTF_8);
        }
        try (InflaterInputStream stream = new InflaterInputStream(new ByteArrayInputStream(body))) {
            ByteArrayOutputStream decoded = new ByteArrayOutputStream();
            byte[] buffer = new byte[4096];
            int size;
            while ((size = stream.read(buffer)) != -1) decoded.write(buffer, 0, size);
            return decoded.toString("UTF-8");
        }
    }

    private void checkClosedView(ActiveViewBean view, boolean expected) throws Exception {
        assertEquals("ordinary RUM flag", expected, closeAndReadView(view).contains("session_has_replay=true"));
    }

    private String closeAndReadView(ActiveViewBean view) throws Exception {
        // Keep Replay metadata assertions independent of the millisecond RUM upload checkpoint.
        FTDataStoreManager.get().updateViewUploadTime(view.getId(), 0);
        FTRUMGlobalManager.get().stopView();
        drainRum();
        Method sync = SyncTaskManager.class.getDeclaredMethod("handleSyncOpt", DataType.class, int.class);
        sync.setAccessible(true);
        sync.invoke(SyncTaskManager.get(), DataType.RUM_APP, 2);
        String last = null;
        for (RecordedRequest request : new ArrayList<>(rum)) {
            String body = rumBody(request);
            for (String line : body.split("\n")) {
                if (line.startsWith("view,") && line.contains("view_id=" + view.getId())) last = line;
            }
        }
        assertNotNull("final View in ordinary RUM", last);
        assertTrue("same app", last.contains("app_id=" + APP));
        assertTrue("same session", last.contains("session_id=" + view.getSessionId()));
        assertTrue("closed View", last.contains("is_active=false"));
        return last;
    }

    private static SnapshotRecordedDataQueueItem snapshot(ActiveViewBean view, long timestamp, long x) {
        // Keep orientation unchanged so the processor emits exactly 4/6/10, without a resize.
        SessionReplayRumContext context = new SessionReplayRumContext(APP, view.getSessionId(), view.getId());
        SnapshotRecordedDataQueueItem item = new SnapshotRecordedDataQueueItem(
                new RecordedQueuedItemContext(timestamp, context),
                new SystemInformation(new GlobalBounds(0, 0, 320, 640),
                        Configuration.ORIENTATION_UNDEFINED, 1f, "#ffffff"));
        item.setNodes(Collections.singletonList(new Node(Collections.singletonList(
                new ShapeWireframe(1, x, 2, 50, 50, null, new ShapeStyle("#ff0000ff", 1f, null), null)),
                Collections.emptyList(), Collections.emptyList())));
        item.setFinishedTraversal(true);
        return item;
    }

    private void checkConsent(SessionReplayTrackingConsent consent) throws Exception {
        ActiveViewBean view = startView(consent, 100, 0);
        assertTrue(feature.isRecording());
        ResourcesFeature resources = core.getFeature(Feature.SESSION_REPLAY_RESOURCES_FEATURE_NAME).unwrap();
        List<Boolean> replies = new ArrayList<>();
        resources.getDataWriter().write(new EnrichedResource(new byte[]{1, 2}, "image"), replies::add);
        drainFiles();
        assertEquals(Collections.singletonList(consent != NOT_GRANTED), replies);
        assertEquals(0, view.getRecordsCount());
        assertFalse(view.isHasReplay());
        SnapshotRecordedDataQueueItem item = snapshot(view, 100, 1);
        List<Integer> types = new ArrayList<>();
        new RecordedDataProcessor(core, null, null, record -> {
            for (MobileRecord part : record.getRecords()) types.add(part.toJson().getAsJsonObject().get("type").getAsInt());
            core.getCurrentSessionWriter().write(record);
        }, null, false, null).processScreenSnapshots(item);
        assertEquals(Arrays.asList(4, 6, 10), types);
        drainFiles();
        assertEquals(consent == GRANTED ? 1 : 0, count(RECORDS));
        assertEquals(consent == GRANTED ? 1 : 0, count(IMAGES));
        assertEquals(consent == PENDING ? 1 : 0, count("sessionReplayPending"));
        assertEquals(consent == PENDING ? 1 : 0, count("replayResourcePending"));
        if (consent != GRANTED) {
            for (String name : new String[]{Feature.SESSION_REPLAY_FEATURE_NAME,
                    Feature.SESSION_REPLAY_RESOURCES_FEATURE_NAME}) {
                ConsentAwareStorage storage = (ConsentAwareStorage) field(core.getFeature(name), "storage");
                assertNull(storage.readNextBatch());
            }
        }
        boolean written = consent != NOT_GRANTED;
        checkClosedView(view, written);
        assertEquals(written, view.isHasReplay());
        assertEquals(written ? 3 : 0, view.getRecordsCount());
        assertTrue(uploads.isEmpty());
    }

    @Test
    public void grantedActivity() throws Exception { checkConsent(GRANTED); }
    @Test
    public void pendingActivity() throws Exception { checkConsent(PENDING); }
    @Test
    public void deniedWriteDoesNotMarkView() throws Exception { checkConsent(NOT_GRANTED); }

    @Test
    public void grantWithoutSamplingCannotCreateActivity() throws Exception {
        ActiveViewBean view = startView(NOT_GRANTED, 0, 0);
        assertFalse(feature.isRecording());
        core.setSessionReplayTrackingConsent(GRANTED);
        core.getCurrentSessionWriter().write(frame(view));
        drainFiles();
        assertFalse(view.isHasReplay());
        assertEquals(0, view.getRecordsCount());
        assertEquals(0, count(RECORDS));
        checkClosedView(view, false);
    }

    @Test
    public void nativeStopClearsActiveViewAndReportsExplicitFalse() throws Exception {
        checkStoppedView(false);
    }

    @Test
    public void replayShutdownClearsActiveViewAndReportsExplicitFalse() throws Exception {
        checkStoppedView(true);
    }

    private void checkStoppedView(boolean shutdown) throws Exception {
        ActiveViewBean view = startView(GRANTED, 100, 0);
        core.getCurrentSessionWriter().write(frame(view));
        drainFiles();
        assertTrue(view.isHasReplay());
        if (shutdown) core.shutDown();
        else core.stopRecording();
        boolean afterStop = view.isHasReplay();
        String last = closeAndReadView(view);
        assertFalse("internal View after Replay stop", afterStop);
        assertTrue("explicit false required on the same View", last.contains("session_has_replay=false"));
        assertFalse(last.contains("session_has_replay=true"));
        assertEquals(3, view.getRecordsCount());
        ActiveViewBean next = freshView();
        assertEquals(view.getSessionId(), next.getSessionId());
        assertFalse(closeAndReadView(next).contains("session_has_replay="));
    }

    @Test
    public void lateNativeWriteDoesNotReopenStoppedViewAfterResume() throws Exception {
        ActiveViewBean view = startView(GRANTED, 100, 0);
        RecordWriter writer = core.getCurrentSessionWriter();
        writer.write(frame(view));
        drainFiles();
        CountDownLatch release = new CountDownLatch(1);
        java.util.concurrent.Future<Boolean> held = feature.session.executor()
                .submit(() -> release.await(5, TimeUnit.SECONDS));
        try {
            writer.write(frame(view));
            core.stopRecording();
            core.startRecording();
        } finally {
            release.countDown();
        }
        assertTrue(held.get(5, TimeUnit.SECONDS));
        drainFiles();
        assertEquals(6, view.getRecordsCount());
        assertFalse(view.isHasReplay());
        writer.write(frame(view));
        drainFiles();
        assertTrue(view.isHasReplay());
        assertEquals(9, view.getRecordsCount());
        checkClosedView(view, true);
    }

    @Test
    public void nativePauseLeavesStandaloneReplayActiveUntilShutdown() throws Exception {
        ActiveViewBean view = startView(GRANTED, 100, 0);
        core.setExternalRecorderActive("flutter", true);
        core.setExternalHasReplay(view.getId(), true);
        core.stopRecording();
        assertTrue(view.isHasReplay());
        core.shutDown();
        assertFalse(view.isHasReplay());
        assertTrue(closeAndReadView(view).contains("session_has_replay=false"));
    }

    @Test
    public void nativePauseAfterExternalHandoffReportsExplicitFalse() throws Exception {
        ActiveViewBean view = startView(GRANTED, 100, 0);
        core.setExternalRecorderActive("flutter", true);
        core.setExternalHasReplay(view.getId(), true);
        core.setExternalRecorderActive("flutter", false);
        core.getCurrentSessionWriter().write(frame(view));
        drainFiles();
        assertTrue(view.isHasReplay());
        assertEquals(3, view.getRecordsCount());

        core.stopRecording();
        boolean afterStop = view.isHasReplay();
        String last = closeAndReadView(view);
        assertFalse(afterStop);
        assertTrue(last.contains("session_has_replay=false"));
        assertFalse(last.contains("session_has_replay=true"));
    }

    @Test
    public void lateExternalAppendAfterHandoffCannotReopenPausedView() throws Exception {
        assertDelayedExternalAppend(false);
    }

    @Test
    public void lateExternalAppendWhileOwnerContinuesCanMarkPausedView() throws Exception {
        assertDelayedExternalAppend(true);
    }

    private void assertDelayedExternalAppend(boolean ownerContinues) throws Exception {
        ActiveViewBean view = startView(GRANTED, 100, 0);
        core.setExternalRecorderActive("flutter", true);
        CountDownLatch release = new CountDownLatch(1);
        java.util.concurrent.Future<Boolean> held = feature.session.executor()
                .submit(() -> release.await(5, TimeUnit.SECONDS));
        try {
            core.writeExternalSegment(frame(view).toJson(), view.getId());
            if (!ownerContinues) core.setExternalRecorderActive("flutter", false);
            core.stopRecording();
        } finally {
            release.countDown();
        }
        assertTrue(held.get(5, TimeUnit.SECONDS));
        drainFiles();
        assertEquals(1, count(SessionReplayConstants.PATH_SESSION_REPLAY));
        assertEquals(ownerContinues, view.isHasReplay());
        checkClosedView(view, ownerContinues);
    }

    @Test
    public void nativePausePreservesRemainingExternalOwner() throws Exception {
        ActiveViewBean view = startView(GRANTED, 100, 0);
        core.setExternalRecorderActive(true);
        core.setExternalRecorderActive("flutter", true);
        core.setExternalHasReplay(view.getId(), true);
        core.setExternalRecorderActive(false);
        core.stopRecording();
        assertTrue(view.isHasReplay());
        checkClosedView(view, true);
    }

    @Test
    public void nativePausePreservesExternalOnlyModeWithoutExplicitOwner() throws Exception {
        FTSessionReplayConfig config = new FTSessionReplayConfig().setSessionReplaySamplingRate(100);
        config.setExternalRecorderMode(true);
        ActiveViewBean view = startView(config);
        core.setExternalHasReplay(view.getId(), true);
        core.stopRecording();
        assertTrue(view.isHasReplay());
        checkClosedView(view, true);
    }

    @Test
    public void errorAfterNativeStopDoesNotRestartReplayMetadata() throws Exception {
        ActiveViewBean view = startView(GRANTED, 0, 100);
        core.getCurrentSessionWriter().write(frame(view));
        drainFiles();
        assertTrue(view.isSessionReplayErrorSampled());
        core.stopRecording();
        FTRUMGlobalManager.get().addError("stack", "test", System.currentTimeMillis() * 1000000L,
                "custom", AppState.RUN);
        drainRum();
        boolean marked = view.isHasReplay();
        String last = closeAndReadView(view);
        assertFalse(marked);
        assertTrue(last.contains("session_has_replay=false"));
    }

    @Test
    public void stoppedViewCanStillReceiveStandaloneRecords() throws Exception {
        ActiveViewBean view = startView(GRANTED, 100, 0);
        core.getCurrentSessionWriter().write(frame(view));
        drainFiles();
        core.stopRecording();
        assertFalse(view.isHasReplay());
        core.setExternalHasReplay(view.getId(), true);
        assertTrue(view.isHasReplay());
        checkClosedView(view, true);
    }

    @Test
    public void delayedAppendCannotMarkClosedViewOrItsSuccessor() throws Exception {
        ActiveViewBean view = startView(NOT_GRANTED, 100, 0);
        CountDownLatch release = new CountDownLatch(1);
        feature.session.executor().execute(() -> {
            try { release.await(10, TimeUnit.SECONDS); }
            catch (InterruptedException e) { Thread.currentThread().interrupt(); }
        });
        try {
            core.setSessionReplayTrackingConsent(GRANTED);
            core.getCurrentSessionWriter().write(frame(view));
            assertEquals(0, view.getRecordsCount());
            assertFalse(view.isHasReplay());
            checkClosedView(view, false);
            ActiveViewBean next = freshView();
            release.countDown();
            drainFiles();
            assertEquals(1, count(RECORDS));
            assertFalse(view.isHasReplay());
            assertEquals(0, view.getRecordsCount());
            assertFalse(next.isHasReplay());
            assertEquals(0, next.getRecordsCount());
        } finally {
            release.countDown();
        }
    }

    @Test
    public void failedAppendCountsOnlyAfterSuccessfulRetry() throws Exception {
        verifyFailedWrite(false);
    }

    @Test
    public void rejectedAndFailedAttemptsCountOnlyOnSuccessfulRetry() throws Exception {
        verifyFailedWrite(true);
    }

    private void verifyFailedWrite(boolean startDenied) throws Exception {
        ActiveViewBean view = startView(startDenied ? NOT_GRANTED : GRANTED, 100, 0);
        RecordWriter writer = core.getCurrentSessionWriter();
        EnrichedRecord original = frame(view);
        if (startDenied) {
            writer.write(original);
            drainFiles();
            assertFalse(view.isHasReplay());
            assertEquals(0, view.getRecordsCount());
            assertEquals(0, count(RECORDS));
            core.setSessionReplayTrackingConsent(GRANTED);
            drainFiles();
            assertEquals(0, count(RECORDS));
        }
        AtomicInteger attempts = new AtomicInteger();
        Object store = field(core.getFeature(Feature.SESSION_REPLAY_FEATURE_NAME), "storage");
        Field io = ConsentAwareStorage.class.getDeclaredField("batchEventsReaderWriter");
        io.setAccessible(true);
        Object saved = io.get(store);
        io.set(store, new PlainBatchFileReaderWriter(new NoOpInternalLogger()) {
            @Override public boolean writeData(File file, RawBatchEvent event, boolean append) {
                attempts.incrementAndGet();
                return false;
            }
        });
        try {
            writer.write(original);
            drainFiles();
            assertEquals(1, attempts.get());
            assertEquals(0, count(RECORDS));
            assertEquals(0, view.getRecordsCount());
            assertFalse(view.isHasReplay());
        } finally {
            io.set(store, saved);
        }
        writer.write(new EnrichedRecord(APP, view.getSessionId(), view.getId(), original.getRecords()));
        drainFiles();
        assertEquals(1, count(RECORDS));
        assertTrue(view.isHasReplay());
        assertEquals(3, view.getRecordsCount());
        core.setSessionReplayTrackingConsent(PENDING);
        core.setSessionReplayTrackingConsent(NOT_GRANTED);
        core.clearAllSessionReplayData(null);
        drainFiles();
        assertEquals(0, count(RECORDS));
        assertTrue(view.isHasReplay());
        assertEquals(3, view.getRecordsCount());
        if (startDenied) core.setSessionReplayTrackingConsent(GRANTED);
        writer.write(new EnrichedRecord(APP, view.getSessionId(), view.getId(), Collections.singletonList(
                new MobileRecord.MobileIncrementalSnapshotRecord(101,
                        new PointerInteractionData(PointerEventType.DOWN, PointerType.TOUCH, 1L, 10, 20)))));
        drainFiles();
        assertEquals(startDenied ? 4 : 3, view.getRecordsCount());
        if (startDenied) {
            assertEquals(1, count(RECORDS));
            checkIncrementalUpload(view);
        } else {
            assertEquals(0, count(RECORDS));
        }
        checkClosedView(view, true);
    }

    private void checkIncrementalUpload(ActiveViewBean view) throws Exception {
        Object scope = core.getFeature(Feature.SESSION_REPLAY_FEATURE_NAME);
        Object job = field(field(scope, "uploadScheduler"), "runnable");
        IUploader uploader = (IUploader) field(job, "dataUploader");
        File[] files = new File(FTApplication.getApplication().getCacheDir(), RECORDS)
                .listFiles(f -> f.isFile() && !f.getName().endsWith("_metadata"));
        assertNotNull(files);
        assertEquals(1, files.length);
        List<RawBatchEvent> batch = new PlainBatchFileReaderWriter(new NoOpInternalLogger()).readData(files[0]);
        assertTrue(uploader.upload((SessionReplayContext) field(scope, "sdkContext"), batch, null).isSuccess());
        assertEquals(1, replayBodies.size());
        String body = replayBodies.get(0);
        assertTrue(body.contains("\r\n" + view.getId() + "\r\n"));
        assertTrue(body.contains("\r\n" + view.getSessionId() + "\r\n"));
        assertTrue(Pattern.compile("name=\"records_count\"\\r\\n[^\\r]+\\r\\n\\r\\n1\\r\\n")
                .matcher(body).find());
        assertEquals(4, view.getRecordsCount());
    }

    @Test
    public void deniedErrorSampleCannotMarkViewOnError() throws Exception {
        checkErrorSample(NOT_GRANTED, false);
    }

    @Test
    public void writtenErrorSampleStillRequiresError() throws Exception {
        checkErrorSample(GRANTED, true);
    }

    private void checkErrorSample(SessionReplayTrackingConsent consent, boolean written) throws Exception {
        ActiveViewBean view = startView(consent, 0, 100);
        core.getCurrentSessionWriter().write(frame(view));
        drainFiles();
        assertFalse(view.isHasReplay());
        assertEquals(written ? 3 : 0, view.getRecordsCount());
        assertEquals(written, view.isSessionReplayErrorSampled());
        FTRUMGlobalManager.get().addError("stack", "test", System.currentTimeMillis() * 1000000L,
                "custom", AppState.RUN);
        drainRum();
        assertEquals(written, view.isHasReplay());
        checkClosedView(view, written);
    }
}
