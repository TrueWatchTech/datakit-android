package com.ft.sdk;

import com.ft.sdk.feature.Feature;
import com.ft.sdk.garble.bean.ActiveViewBean;
import com.ft.sdk.sessionreplay.FTSessionReplayConfig;
import com.ft.sdk.sessionreplay.SessionReplayFeature;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

import java.lang.reflect.Field;
import java.util.Map;

import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 31)
public class SessionReplayActiveViewTest {
    private SessionReplayManager manager;
    private FTRUMInnerManager rum;

    @Before public void setup() {
        FTSdk.install(FTSDKConfig.builder().setOnlySupportMainProcess(false)
                .setAutoSync(false).setRemoteConfiguration(false));
        FTSdk.initRUMWithConfig(new FTRUMConfig().setRumAppId("local-replay"));
        rum = FTRUMInnerManager.get();
        manager = SessionReplayManager.get();
    }

    @After public void stop() {
        if (FTSdk.checkInstallState()) FTSdk.shutDown();
    }

    @Test public void flutterAliasAndExternalContextHaveTheSameViewBoundary() throws Exception {
        java.lang.reflect.Method legacy = manager.getClass().getMethod("getCurrentFlutterRumContext");
        rum.startView("first");
        assertEquals(java.util.Collections.emptyMap(), legacy.invoke(manager));
        start(false);
        assertEquals(manager.getCurrentExternalRumContext(), legacy.invoke(manager));
        rum.stopView();
        assertEquals(java.util.Collections.emptyMap(), legacy.invoke(manager));
        rum.startView("second");
        assertEquals(rum.getViewId(), manager.getCurrentFlutterRumContext().get("view_id"));
        manager.getClass().getDeclaredMethod("stop").invoke(manager);
        manager.shutDown();
        assertEquals(java.util.Collections.emptyMap(), legacy.invoke(manager));
        assertTrue(manager.getCurrentExternalRumContext().isEmpty());
        assertTrue(FTSdk.checkInstallState());
    }

    @Test public void noViewAndClosedViewAreUnavailableUntilNextActivePage() {
        start(false);
        Map<String, Object> empty = rum.getCurrentViewSession();
        assertEquals(SessionReplayBridge.NULL_UUID, empty.get("view_id"));
        assertEquals(Boolean.FALSE, empty.get("is_active"));
        assertTrue(manager.getCurrentFlutterRumContext().isEmpty());
        assertTrue(manager.getCurrentExternalRumContext().isEmpty());
        rum.startView("first");
        Map<String, Object> first = manager.getCurrentExternalRumContext();
        String id = rum.getViewId();
        assertEquals(id, first.get("view_id"));
        assertEquals(Boolean.TRUE, first.get("is_active"));
        rum.stopView();
        assertEquals(Boolean.FALSE, rum.getCurrentViewSession().get("is_active"));
        assertTrue(manager.getCurrentExternalRumContext().isEmpty());
        rum.startView("next");
        assertNotEquals(id, rum.getViewId());
        assertEquals(rum.getViewId(), manager.getCurrentExternalRumContext().get("view_id"));
        assertEquals(id, first.get("view_id"));
    }

    @Test public void activePlaceholderIsNotAView() throws Exception {
        start(false);
        rum.startView("placeholder");
        Field field = FTRUMInnerManager.class.getDeclaredField("activeView");
        field.setAccessible(true);
        ActiveViewBean page = (ActiveViewBean) field.get(rum);
        String real = page.getId();
        try {
            for (String invalid : new String[]{SessionReplayBridge.NULL_UUID, ""}) {
                page.setId(invalid);
                assertEquals(invalid, rum.getCurrentViewSession().get("view_id"));
                assertTrue(manager.getCurrentFlutterRumContext().isEmpty());
                assertTrue(manager.getCurrentExternalRumContext().isEmpty());
            }
        } finally {
            page.setId(real);
        }
        assertEquals(real, manager.getCurrentExternalRumContext().get("view_id"));
    }

    @Test public void lateInitIgnoresClosedPageButSamplesTheNextOne() {
        rum.startView("closed");
        rum.stopView();
        SessionReplayFeature feature = start(true);
        assertFalse(feature.isRecording());
        assertTrue(manager.getCurrentExternalRumContext().isEmpty());
        rum.startView("next");
        assertTrue(feature.isRecording());
        assertEquals(rum.getViewId(), manager.getCurrentExternalRumContext().get("view_id"));
    }

    @Test public void explicitStartSamplesExistingViewAfterExternalOwnerClaimsIt() throws Exception {
        rum.startView("visible");
        SessionReplayFeature feature = start(false);
        assertFalse(feature.isRecording());
        assertEquals(rum.getViewId(), manager.getCurrentExternalRumContext().get("view_id"));
        assertFalse(running(feature));

        manager.setExternalRecorderActive("visible-engine", true);
        manager.startRecording();
        assertTrue(feature.isRecording());
        assertFalse(running(feature));
        manager.setExternalRecorderActive("visible-engine", false);
        assertTrue(running(feature));
    }

    @Test public void defaultSetupWaitsForOrdinaryRumNotification() throws Exception {
        rum.startView("existing");
        SessionReplayFeature feature = start(true);
        assertFalse(feature.isRecording());
        assertFalse(running(feature));

        manager.setExternalRecorderActive("legacy-engine", true);
        rum.startView("next");
        assertTrue(feature.isRecording());
        assertFalse(running(feature));
        manager.setExternalRecorderActive("legacy-engine", false);
        assertTrue(running(feature));
    }

    @Test public void explicitStartOnExistingViewDoesNotResampleSameSession() throws Exception {
        rum.startView("native");
        SessionReplayFeature feature = start(true);
        assertFalse(running(feature));

        manager.startRecording();
        assertTrue(running(feature));
        manager.stopRecording();
        manager.setSessionReplaySamplingRate(0);
        manager.startRecording();
        assertTrue(running(feature));
    }

    private SessionReplayFeature start(boolean immediate) {
        FTSdk.initSessionReplayConfig(new FTSessionReplayConfig()
                .setSessionReplaySamplingRate(100).setStartRecordingImmediately(immediate));
        return manager.getFeature(Feature.SESSION_REPLAY_FEATURE_NAME).unwrap();
    }

    private boolean running(SessionReplayFeature feature) throws Exception {
        Field flag = SessionReplayFeature.class.getDeclaredField("nativeRecorderRunning");
        flag.setAccessible(true);
        return flag.getBoolean(feature);
    }
}
