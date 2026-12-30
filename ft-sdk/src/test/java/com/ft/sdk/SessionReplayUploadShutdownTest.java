package com.ft.sdk;

import android.content.BroadcastReceiver;

import com.ft.sdk.feature.Feature;
import com.ft.sdk.sessionreplay.FTSessionReplayConfig;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 31)
public class SessionReplayUploadShutdownTest {
    @Test
    public void missingBatteryReceiverDoesNotLeaveTheOtherUploaderRunning() throws Exception {
        List<ScheduledThreadPoolExecutor> pools = new ArrayList<>();
        try {
            FTSdk.install(FTSDKConfig.builder().setOnlySupportMainProcess(false)
                    .setAutoSync(false).setRemoteConfiguration(false));
            FTSdk.initRUMWithConfig(new FTRUMConfig().setRumAppId("local-replay"));
            FTSdk.initSessionReplayConfig(new FTSessionReplayConfig());
            SessionReplayManager manager = SessionReplayManager.get();
            String[] names = {Feature.SESSION_REPLAY_FEATURE_NAME, Feature.SESSION_REPLAY_RESOURCES_FEATURE_NAME};
            for (String name : names) {
                Object scope = manager.getFeature(name);
                Object scheduler = field(scope, "uploadScheduler");
                pools.add((ScheduledThreadPoolExecutor) field(scheduler, "scheduledThreadPoolExecutor"));
                // Remove both receivers so the first stop encounters this condition in either order.
                BroadcastReceiver watcher = (BroadcastReceiver) field(scope, "watcher");
                try {
                    FTApplication.getApplication().unregisterReceiver(watcher);
                } catch (IllegalArgumentException absent) {
                    // Some Robolectric versions already omit receivers registered with flags.
                }
            }
            FTSdk.shutDown();
            for (ScheduledThreadPoolExecutor pool : pools) {
                assertTrue(pool.isShutdown());
                assertTrue(pool.awaitTermination(5, TimeUnit.SECONDS));
                assertTrue(pool.getQueue().isEmpty());
            }
            for (String name : names) assertNull(manager.getFeature(name));
        } finally {
            for (ScheduledThreadPoolExecutor pool : pools) pool.shutdownNow();
            if (FTSdk.checkInstallState()) FTSdk.shutDown();
        }
    }

    private static Object field(Object owner, String name) throws Exception {
        Field field = owner.getClass().getDeclaredField(name);
        field.setAccessible(true);
        return field.get(owner);
    }
}
