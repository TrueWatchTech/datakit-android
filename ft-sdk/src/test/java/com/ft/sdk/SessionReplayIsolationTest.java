package com.ft.sdk;

import com.ft.sdk.api.context.SessionReplayContext;
import com.ft.sdk.feature.FeatureScope;
import com.ft.sdk.sessionreplay.FTSessionReplayConfig;
import com.ft.sdk.sessionreplay.SessionReplayFeature;
import com.ft.sdk.sessionreplay.internal.ResourcesFeature;
import com.ft.sdk.sessionreplay.internal.persistence.EventBatchWriterCallback;
import com.ft.sdk.sessionreplay.internal.processor.EnrichedRecord;
import com.ft.sdk.sessionreplay.internal.processor.EnrichedResource;
import com.ft.sdk.sessionreplay.internal.storage.EventType;
import com.ft.sdk.sessionreplay.internal.storage.NoOpStorage;
import com.ft.sdk.sessionreplay.internal.storage.RawBatchEvent;
import com.ft.sdk.sessionreplay.internal.storage.RecordWriter;
import com.ft.sdk.sessionreplay.internal.storage.ResourcesWriter;
import com.ft.sdk.sessionreplay.utils.InternalLogger;
import com.ft.sdk.storage.EventBatchWriter;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import static com.ft.sdk.feature.Feature.SESSION_REPLAY_FEATURE_NAME;
import static com.ft.sdk.feature.Feature.SESSION_REPLAY_RESOURCES_FEATURE_NAME;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 31)
public class SessionReplayIsolationTest {
    private SessionReplayManager manager;

    @Before public void setup() {
        FTSdk.install(FTSDKConfig.builder().setOnlySupportMainProcess(false)
                .setAutoSync(false).setRemoteConfiguration(false));
        FTSdk.initRUMWithConfig(new FTRUMConfig().setRumAppId("local-replay"));
        manager = SessionReplayManager.get();
        start();
    }

    private void start() {
        FTSdk.initSessionReplayConfig(new FTSessionReplayConfig().setSessionReplaySamplingRate(100));
    }

    @After public void stop() {
        if (FTSdk.checkInstallState()) FTSdk.shutDown();
    }

    @Test public void retainedWritersDoNotFollowTheReplacement() throws Exception {
        verifyWriters(false);
    }

    @Test public void queuedCallbacksCannotAppendAfterShutdown() throws Exception {
        verifyWriters(true);
    }

    private void verifyWriters(boolean queued) throws Exception {
        SessionReplayFeature replay = manager.getFeature(SESSION_REPLAY_FEATURE_NAME).unwrap();
        ResourcesFeature images = manager.getFeature(SESSION_REPLAY_RESOURCES_FEATURE_NAME).unwrap();
        RecordWriter record = replay.getDataWriter();
        ResourcesWriter image = images.getDataWriter();
        HeldStorage old = intercept(manager);
        List<Boolean> receipts = new ArrayList<>();
        Runnable submit = () -> {
            record.write(new EnrichedRecord("local-replay", "session", "first", Collections.emptyList()));
            image.write(new EnrichedResource(new byte[]{1}, "one"), receipts::add);
        };
        if (queued) {
            submit.run();
            assertEquals(2, old.writes.size());
        }
        manager.shutDown();
        start();
        HeldStorage next = intercept(manager);
        if (!queued) submit.run();
        old.drain();
        next.drain();
        assertEquals(Arrays.asList(0, 0), Arrays.asList(old.appends, next.appends));
        assertEquals(Collections.singletonList(false), receipts);
        ResourcesFeature current = manager.getFeature(SESSION_REPLAY_RESOURCES_FEATURE_NAME).unwrap();
        current.getDataWriter().write(new EnrichedResource(new byte[]{1}, "one"), receipts::add);
        next.drain();
        assertEquals(1, next.appends);
        assertEquals(Arrays.asList(false, true), receipts);
    }

    @Test public void replacementAfterWriterSelectionRejectsLateImage() {
        ResourcesFeature images = manager.getFeature(SESSION_REPLAY_RESOURCES_FEATURE_NAME).unwrap();
        HeldStorage old = intercept(manager);
        List<Boolean> receipts = new ArrayList<>();
        images.getDataWriter().write(new EnrichedResource(new byte[]{1}, "late") {
            @Override public byte[] getResource() {
                manager.shutDown();
                start();
                return super.getResource();
            }
        }, receipts::add);
        old.drain();
        assertEquals(0, old.appends);
        assertEquals(Collections.singletonList(false), receipts);
    }

    @Test public void queuedExternalSegmentAndImageCannotAppendAfterShutdown() {
        HeldStorage old = intercept(manager);
        manager.writeExternalSegment("{}", "first");
        assertTrue(offer(manager, true));
        assertEquals(2, old.writes.size());
        manager.shutDown();
        start();
        HeldStorage next = intercept(manager);
        old.drain();
        assertEquals(0, old.appends);
        assertTrue(offer(manager, true));
        next.drain();
        assertEquals(1, next.appends);
    }

    @Test public void replacementDuringLegacyEncodingIsRejected() {
        verifyEncodingBoundary(false, false);
    }

    @Test public void replacementDuringBudgetedEncodingIsRejected() {
        verifyEncodingBoundary(true, false);
    }

    @Test public void clearDuringLegacyEncodingRejectsOnlyTheOldImage() {
        verifyEncodingBoundary(false, true);
    }

    @Test public void clearDuringBudgetedEncodingRejectsOnlyTheOldImage() {
        verifyEncodingBoundary(true, true);
    }

    private void verifyEncodingBoundary(boolean budgeted, boolean clear) {
        // The encoder requests the logger after the initial availability check.
        class SwitchingManager extends SessionReplayManager {
            Runnable duringEncoding;
            @Override public InternalLogger getInternalLogger() {
                if (duringEncoding != null) {
                    Runnable replace = duringEncoding;
                    duringEncoding = null;
                    replace.run();
                }
                return super.getInternalLogger();
            }
            void open() {
                registerFeature(new SessionReplayFeature(this, new FTSessionReplayConfig()));
            }
        }
        SwitchingManager core = new SwitchingManager();
        core.init(FTApplication.getApplication());
        try {
            core.open();
            HeldStorage[] replacement = new HeldStorage[1];
            core.duringEncoding = () -> {
                if (clear) {
                    core.clearAllSessionReplayData(null);
                } else {
                    core.shutDown();
                    core.open();
                }
                replacement[0] = intercept(core);
            };
            boolean accepted = offer(core, budgeted);
            assertNotNull(replacement[0]);
            assertFalse(accepted);
            assertTrue(replacement[0].writes.isEmpty());
            assertTrue(offer(core, budgeted));
            assertEquals(1, replacement[0].writes.size());
        } finally {
            core.shutDown();
        }
    }

    private boolean offer(SessionReplayManager core, boolean budgeted) {
        byte[] rgba = new byte[16];
        return budgeted ? Boolean.TRUE.equals(core.saveExternalImageResourceV2(rgba, 2, 2, 80, 65536).get("accepted"))
                : core.saveExternalImageResource(rgba, 2, 2) != null;
    }

    private static HeldStorage intercept(SessionReplayManager core) {
        HeldStorage held = new HeldStorage();
        for (String name : new String[]{SESSION_REPLAY_FEATURE_NAME, SESSION_REPLAY_RESOURCES_FEATURE_NAME}) {
            FeatureScope scope = core.getFeature(name);
            try {
                Field field = scope.getClass().getDeclaredField("storage");
                field.setAccessible(true);
                field.set(scope, held);
            } catch (ReflectiveOperationException e) {
                throw new AssertionError(e);
            }
        }
        return held;
    }

    private static class HeldStorage extends NoOpStorage implements EventBatchWriter {
        final List<EventBatchWriterCallback> writes = new ArrayList<>();
        int appends;

        @Override public void writeCurrentBatch(SessionReplayContext context, boolean forceNew,
                                                EventBatchWriterCallback callback) {
            writes.add(callback);
        }
        void drain() {
            for (EventBatchWriterCallback callback : writes) callback.callBack(this);
            writes.clear();
        }
        @Override public byte[] currentMetadata() { return null; }
        @Override public boolean write(RawBatchEvent event, byte[] metadata, EventType type) {
            appends++;
            return true;
        }
    }
}
