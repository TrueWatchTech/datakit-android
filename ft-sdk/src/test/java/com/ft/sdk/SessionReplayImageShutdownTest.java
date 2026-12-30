package com.ft.sdk;

import com.ft.sdk.feature.Feature;
import com.ft.sdk.sessionreplay.FTSessionReplayConfig;
import com.ft.sdk.sessionreplay.SessionReplayConstants;
import com.ft.sdk.sessionreplay.SessionReplayResourceUploadCallback;
import com.ft.sdk.sessionreplay.SessionReplayResourceUploader;
import com.ft.sdk.sessionreplay.SystemInfoProxy;
import com.ft.sdk.sessionreplay.internal.persistence.BatchData;
import com.ft.sdk.sessionreplay.internal.persistence.BatchId;
import com.ft.sdk.sessionreplay.internal.persistence.DataUploadConfiguration;
import com.ft.sdk.sessionreplay.internal.persistence.PlainBatchFileReaderWriter;
import com.ft.sdk.sessionreplay.internal.persistence.Storage;
import com.ft.sdk.sessionreplay.internal.persistence.UploadFrequency;
import com.ft.sdk.sessionreplay.internal.processor.EnrichedResource;
import com.ft.sdk.sessionreplay.internal.storage.NoOpStorage;
import com.ft.sdk.sessionreplay.internal.storage.RawBatchEvent;
import com.ft.sdk.sessionreplay.internal.storage.RemovalReason;
import com.ft.sdk.sessionreplay.internal.storage.SessionReplayDataUploadRunnable;
import com.ft.sdk.sessionreplay.internal.storage.UploadResult;
import com.ft.sdk.sessionreplay.utils.NoOpInternalLogger;
import com.google.mockwebserver.Dispatcher;
import com.google.mockwebserver.MockResponse;
import com.google.mockwebserver.MockWebServer;
import com.google.mockwebserver.RecordedRequest;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

import java.io.File;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 31)
public class SessionReplayImageShutdownTest {
    private enum Stop { BEFORE_CHECK, BEFORE_BODY, AFTER_BODY, BETWEEN_GROUPS }

    @Test public void cancelledCheckKeepsBatch() throws Exception { verify(Stop.BEFORE_CHECK, 0, false); }
    @Test public void cancelledBodyKeepsBatch() throws Exception { verify(Stop.BEFORE_BODY, 1, false); }
    @Test public void completedBodyCanFinish() throws Exception { verify(Stop.AFTER_BODY, 2, true); }
    @Test public void unsentSecondGroupKeepsBatch() throws Exception { verify(Stop.BETWEEN_GROUPS, 2, false); }

    private void verify(Stop stop, int expectedRequests, boolean delete) throws Exception {
        List<String> requests = Collections.synchronizedList(new ArrayList<>());
        MockWebServer server = new MockWebServer();
        server.setDispatcher(new Dispatcher() {
            @Override public MockResponse dispatch(RecordedRequest request) {
                if (request.getPath().contains("/rum/replay_assets")) requests.add(request.getPath());
                return new MockResponse().setBody("{\"content\":{}}");
            }
        });
        server.play();
        ScheduledThreadPoolExecutor queue = new ScheduledThreadPoolExecutor(1);
        try {
            FTSdk.install(FTSDKConfig.builder(server.getUrl("/").toString()).setOnlySupportMainProcess(false)
                    .setAutoSync(false).setRemoteConfiguration(false));
            FTSdk.initRUMWithConfig(new FTRUMConfig().setRumAppId("local-replay"));
            FTSdk.initSessionReplayConfig(new FTSessionReplayConfig());
            SessionReplayManager manager = SessionReplayManager.get();
            String name = Feature.SESSION_REPLAY_RESOURCES_FEATURE_NAME;
            Object scope = manager.getFeature(name);
            Object scheduler = field(scope, "uploadScheduler");
            ScheduledThreadPoolExecutor worker = (ScheduledThreadPoolExecutor)
                    field(scheduler, "scheduledThreadPoolExecutor");
            worker.setExecuteExistingDelayedTasksAfterShutdownPolicy(false);
            worker.shutdown();
            assertTrue(worker.awaitTermination(5, TimeUnit.SECONDS));
            Object job = field(scheduler, "runnable");
            SessionReplayResourceUploadCallback real = (SessionReplayResourceUploadCallback)
                    field(field(job, "dataUploader"), "uploadCallback");
            // Hold the actual Core callback across stop, just as a running upload does.
            SessionReplayResourceUploadCallback callback = new SessionReplayResourceUploadCallback() {
                private void shutdown() {
                    manager.shutDown();
                    queue.shutdown();
                }

                @Override public UploadResult onCheckFilesExist(String app, List<String> names, Map<String, Object> tags) {
                    if (stop == Stop.BEFORE_CHECK) shutdown();
                    return real.onCheckFilesExist(app, names, tags);
                }

                @Override public UploadResult onUploadFiles(String app, List<RawBatchEvent> files, Map<String, Object> tags) {
                    if (stop == Stop.BEFORE_BODY) shutdown();
                    UploadResult result = real.onUploadFiles(app, files, tags);
                    if (stop == Stop.AFTER_BODY || stop == Stop.BETWEEN_GROUPS) shutdown();
                    return result;
                }
            };
            Storage original = (Storage) field(scope, "storage");
            File directory = new File(FTApplication.getApplication().getCacheDir(),
                    SessionReplayConstants.PATH_SESSION_REPLAY_RESOURCE);
            assertTrue(directory.isDirectory() || directory.mkdirs());
            File batch = new File(directory, Long.toString(System.currentTimeMillis() - 30000));
            PlainBatchFileReaderWriter files = new PlainBatchFileReaderWriter(new NoOpInternalLogger());
            assertTrue(files.writeData(batch, image("one"), false));
            if (stop == Stop.BETWEEN_GROUPS) assertTrue(files.writeData(batch, image("two"), true));
            List<Boolean> confirmations = new ArrayList<>();
            NoOpStorage storage = new NoOpStorage() {
                @Override public BatchData readNextBatch() {
                    return original.readNextBatch();
                }

                @Override public void confirmBatchRead(BatchId id, RemovalReason reason, boolean remove) {
                    original.confirmBatchRead(id, reason, remove);
                    confirmations.add(remove);
                }
            };
            NoOpInternalLogger logger = new NoOpInternalLogger();
            SessionReplayDataUploadRunnable task = new SessionReplayDataUploadRunnable(manager, name, queue,
                    storage, new SessionReplayResourceUploader(logger, callback),
                    new DataUploadConfiguration(UploadFrequency.FREQUENT, 2), null, logger, new SystemInfoProxy() {
                @Override public boolean isNetworkAvailable() { return true; }
                @Override public boolean isBatteryHealthToSync() { return true; }
            }, FTApplication.getApplication().getCacheDir());
            queue.submit(task).get(10, TimeUnit.SECONDS);
            assertEquals(Collections.singletonList(delete), confirmations);
            assertEquals(!delete, batch.exists());
            if (!delete) assertEquals(stop == Stop.BETWEEN_GROUPS ? 2 : 1, files.readData(batch).size());
            if (!delete) assertTrue(batch.delete());
            assertEquals(expectedRequests, requests.size());
            if (stop == Stop.BEFORE_BODY) assertTrue(requests.get(0).contains("/check/rum/replay_assets"));
            assertTrue(queue.isShutdown());
            assertTrue(queue.getQueue().isEmpty());
        } finally {
            queue.shutdownNow();
            if (FTSdk.checkInstallState()) FTSdk.shutDown();
            server.shutdown();
        }
    }

    private RawBatchEvent image(String group) {
        byte[] bytes = {1, 2, 3};
        return new RawBatchEvent(bytes, new EnrichedResource(bytes, group + ".png")
                .asBinaryMetadata("local-replay", Collections.singletonMap("wgt_id", group)));
    }

    private static Object field(Object owner, String name) throws Exception {
        Field field = owner.getClass().getDeclaredField(name);
        field.setAccessible(true);
        return field.get(owner);
    }
}
