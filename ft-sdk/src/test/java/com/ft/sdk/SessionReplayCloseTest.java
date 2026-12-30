package com.ft.sdk;

import android.content.Context;

import com.ft.sdk.sessionreplay.FTSessionReplayConfig;
import com.ft.sdk.sessionreplay.SessionReplayFeature;
import com.ft.sdk.sessionreplay.internal.storage.NoOpRecordWriter;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

import java.lang.reflect.Field;
import java.util.concurrent.ScheduledThreadPoolExecutor;

import static com.ft.sdk.feature.Feature.SESSION_REPLAY_FEATURE_NAME;
import static com.ft.sdk.feature.Feature.SESSION_REPLAY_RESOURCES_FEATURE_NAME;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 31)
public class SessionReplayCloseTest {
    private SessionReplayManager manager;

    @Before public void setup() {
        FTSdk.install(FTSDKConfig.builder().setOnlySupportMainProcess(false)
                .setAutoSync(false).setRemoteConfiguration(false));
        FTSdk.initRUMWithConfig(new FTRUMConfig().setRumAppId("local-replay"));
        manager = SessionReplayManager.get();
        manager.init(FTApplication.getApplication());
    }

    @After public void stop() {
        if (FTSdk.checkInstallState()) FTSdk.shutDown();
    }

    @Test public void duplicateSetupKeepsBothInstalledScopes() {
        FTSdk.initSessionReplayConfig(new FTSessionReplayConfig());
        Object record = manager.getFeature(SESSION_REPLAY_FEATURE_NAME);
        Object image = manager.getFeature(SESSION_REPLAY_RESOURCES_FEATURE_NAME);
        assertNotNull(record);
        assertNotNull(image);
        FTSdk.initSessionReplayConfig(new FTSessionReplayConfig().setStartRecordingImmediately(false));
        assertSame(record, manager.getFeature(SESSION_REPLAY_FEATURE_NAME));
        assertSame(image, manager.getFeature(SESSION_REPLAY_RESOURCES_FEATURE_NAME));
    }

    @Test public void failedSetupRetiresBothSchedulersAndAllowsRetry() {
        ScheduledThreadPoolExecutor[] schedulers = new ScheduledThreadPoolExecutor[2];
        SessionReplayFeature broken = new SessionReplayFeature(manager, new FTSessionReplayConfig()) {
            @Override public void onInitialize(Context context) {
                super.onInitialize(context);
                schedulers[0] = executor(SESSION_REPLAY_FEATURE_NAME);
                schedulers[1] = executor(SESSION_REPLAY_RESOURCES_FEATURE_NAME);
                throw new IllegalStateException("partial setup");
            }
        };
        try {
            manager.registerFeature(broken);
            fail("expected initialization failure");
        } catch (IllegalStateException expected) {
            assertEquals("partial setup", expected.getMessage());
        }
        assertFalse(manager.isReplayEnable());
        assertFalse(manager.isReplayResourceEnable());
        for (ScheduledThreadPoolExecutor executor : schedulers) assertTrue(executor.isShutdown());
        FTSdk.initSessionReplayConfig(new FTSessionReplayConfig());
        assertTrue(manager.isReplayEnable());
        assertTrue(manager.isReplayResourceEnable());
    }

    @Test public void replayStopRetiresOnlyReplayAndLeavesNoCurrentWriterOrPage() {
        FTRUMInnerManager.get().startView("same-page");
        String page = FTRUMInnerManager.get().getViewId();
        FTSdk.initSessionReplayConfig(new FTSessionReplayConfig());
        assertFalse(manager.getCurrentExternalRumContext().isEmpty());
        SessionReplayBridge.stop();
        SessionReplayBridge.stop();
        assertTrue(FTSdk.checkInstallState());
        assertEquals(page, FTRUMInnerManager.get().getViewId());
        assertTrue(manager.getCurrentExternalRumContext().isEmpty());
        assertTrue(manager.getCurrentSessionWriter() instanceof NoOpRecordWriter);
        FTSdk.initSessionReplayConfig(new FTSessionReplayConfig());
        assertEquals(page, manager.getCurrentExternalRumContext().get("view_id"));
    }

    @Test public void stopDuringInitializationCannotRestartTheRetiredUploader() {
        ScheduledThreadPoolExecutor[] old = new ScheduledThreadPoolExecutor[2];
        manager.registerFeature(new SessionReplayFeature(manager, new FTSessionReplayConfig()) {
            @Override public void onInitialize(Context context) {
                super.onInitialize(context);
                old[0] = executor(SESSION_REPLAY_FEATURE_NAME);
                old[1] = executor(SESSION_REPLAY_RESOURCES_FEATURE_NAME);
                SessionReplayBridge.stop();
            }
        });
        try {
            assertTrue(old[0].isShutdown());
            assertTrue(old[1].isShutdown());
            assertFalse(manager.isReplayEnable());
            assertTrue(manager.getCurrentSessionWriter() instanceof NoOpRecordWriter);
        } finally {
            for (ScheduledThreadPoolExecutor pool : old) pool.shutdownNow();
        }
    }

    private ScheduledThreadPoolExecutor executor(String name) {
        try {
            Object scope = manager.getFeature(name);
            Field upload = scope.getClass().getDeclaredField("uploadScheduler");
            upload.setAccessible(true);
            Object scheduler = upload.get(scope);
            Field pool = scheduler.getClass().getDeclaredField("scheduledThreadPoolExecutor");
            pool.setAccessible(true);
            return (ScheduledThreadPoolExecutor) pool.get(scheduler);
        } catch (ReflectiveOperationException e) {
            throw new AssertionError(e);
        }
    }
}
