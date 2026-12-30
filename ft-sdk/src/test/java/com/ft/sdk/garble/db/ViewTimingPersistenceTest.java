package com.ft.sdk.garble.db;

import com.ft.sdk.FTApplication;
import com.ft.sdk.internal.RUMCustomKeys;
import java.util.Collections;
import java.util.List;
import com.ft.sdk.garble.bean.*;
import com.ft.sdk.garble.db.file.*;
import org.junit.*;
import org.junit.rules.TemporaryFolder;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowContentResolver;
import java.lang.reflect.Field;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 28)
public class ViewTimingPersistenceTest {
    @Rule public TemporaryFolder folder = new TemporaryFolder();
    private String databaseName;
    private Object oldApplication;
    private Field application;

    @Before public void setup() throws Exception {
        application = FTApplication.class.getDeclaredField("instance");
        application.setAccessible(true);
        oldApplication = application.get(null);
        application.set(null, RuntimeEnvironment.getApplication());
        databaseName = FTDBConfig.DATABASE_NAME;
        FTDBConfig.DATABASE_NAME = "view-timing-" + System.nanoTime() + ".db";
        FTDBManager.release();
        FTContentProvider provider = Robolectric.buildContentProvider(FTContentProvider.class).create().get();
        ShadowContentResolver.registerProviderInternal(FTContentProvider.getUriViewData().getAuthority(), provider);
    }

    @After public void cleanup() throws Exception {
        FTDBManager.release();
        RuntimeEnvironment.getApplication().deleteDatabase(FTDBConfig.DATABASE_NAME);
        FTDBConfig.DATABASE_NAME = databaseName;
        application.set(null, oldApplication);
    }

    private FTDataStore[] stores() throws Exception {
        return new FTDataStore[]{FTDBManager.get(),
                new FTFileDataStore(new FTFileStorePaths(folder.newFolder()))};
    }

    private ViewBean openView(FTDataStore store) {
        ActiveViewBean active = new ActiveViewBean("screen", "parent", -1, "session");
        active.setCollectType(CollectType.COLLECT_BY_SAMPLE);
        ViewBean view = active.convertToViewBean();
        store.initSumView(view);
        return view;
    }

    @Test public void sameMillisecondCloseIsPendingUntilTheClosedSummaryIsWritten() throws Exception {
        for (FTDataStore store : stores()) {
            ViewBean view = openView(store);
            String id = view.getId();
            store.increaseViewPendingResource(id);
            store.updateActiveViewUploadTime(id, 100);
            store.closeView(id, -1, 500, view.getAttrJsonString());
            store.updateViewUpdateTime(id, 100);

            List<ViewBean> pending = store.querySumView(0);
            assertEquals(store.getClass().getSimpleName(), 1, pending.size());
            assertTrue(pending.get(0).isClose());
            assertEquals(500, pending.get(0).getTimeSpent());
            assertEquals(3, pending.get(0).getViewUpdateTime());

            // A pending resource keeps the aggregate alive, but cannot cause duplicate summaries.
            store.updateViewUploadTime(id, 100);
            store.cleanCloseViewData();
            assertEquals(1, store.querySumView(0, true).size());
            assertTrue(store.querySumView(0).isEmpty());
            store.closeView(id, -1, 600, view.getAttrJsonString());
            assertTrue(store.querySumView(0).isEmpty());
            assertEquals(600, store.querySumView(0, true).get(0).getTimeSpent());

            store.reduceViewPendingResource(id);
            store.updateViewUpdateTime(id, 101);
            assertEquals(1, store.querySumView(0).size());
            store.updateViewUploadTime(id, 101);
            assertTrue(store.querySumView(0).isEmpty());
            store.cleanCloseViewData();
            assertTrue(store.querySumView(0, true).isEmpty());
        }
    }

    @Test public void lateActiveWriteCannotHideTheFinalSummaryInEitherStore() throws Exception {
        FTDataStore[] delegates = stores();
        FTDataStore store = new FTShadowDataStore(delegates[0], delegates[1]);
        ViewBean view = openView(store);
        String id = view.getId();
        store.closeView(id, -1, 500, view.getAttrJsonString());
        store.updateViewUpdateTime(id, 100);
        store.updateActiveViewUploadTime(id, 101);
        for (FTDataStore delegate : delegates) {
            List<ViewBean> pending = delegate.querySumView(0);
            assertEquals(delegate.getClass().getSimpleName(), 1, pending.size());
            assertEquals(2, pending.get(0).getViewUpdateTime());
        }
        store.updateViewUploadTime(id, 101);
        store.updateActiveViewUploadTime(id, 99);
        for (FTDataStore delegate : delegates) assertTrue(delegate.querySumView(0).isEmpty());
    }

    @Test public void recoveredActiveViewsStillNeedAClosedSummary() throws Exception {
        for (FTDataStore store : stores()) {
            ViewBean closed = openView(store);
            store.closeView(closed.getId(), -1, 500, closed.getAttrJsonString());
            store.updateViewUploadTime(closed.getId(), 100);
            String id = openView(store).getId();
            store.updateActiveViewUploadTime(id, 100);
            store.closeAllActionAndView();
            // Align the recovered close with the prior active write without waiting for a clock tick.
            store.updateViewUpdateTime(id, 100);
            store.updateViewUpdateTime(closed.getId(), 100);
            List<ViewBean> pending = store.querySumView(0);
            assertEquals(store.getClass().getSimpleName(), 1, pending.size());
            assertEquals(id, pending.get(0).getId());
            assertTrue(pending.get(0).isClose());
        }
    }

    @Test public void historicalAnrClosesTheViewOnceEvenAtTheSameTimestamp() throws Exception {
        for (FTDataStore store : stores()) {
            String id = openView(store).getId();
            store.updateActiveViewUploadTime(id, 100);
            HistoricalRumDataStore historical = (HistoricalRumDataStore) store;
            SyncData error = new SyncData(DataType.RUM_APP);
            error.setDataString("error");
            error.setUuid("anr");
            error.setTime(100);
            assertEquals(InsertResult.INSERTED,
                    historical.prepareHistoricalRum("anr-key", id, error, 500, true));
            store.updateViewUpdateTime(id, 100);
            assertEquals(store.getClass().getSimpleName(), 1, store.querySumView(0).size());
            store.updateViewUploadTime(id, 100);
            assertEquals(InsertResult.ALREADY_EXISTS,
                    historical.prepareHistoricalRum("anr-key", id, error, 500, true));
            assertTrue(store.querySumView(0).isEmpty());
        }
    }

    @Test public void bothStoresKeepNullableViewMetricsAndExplicitActionStopsWithoutSchemaChanges() throws Exception {
        for (FTDataStore store : stores()) {
            ActiveViewBean active = new ActiveViewBean("screen", "parent", -1, "session");
            active.setCollectType(CollectType.COLLECT_BY_SAMPLE);
            ViewBean view = active.convertToViewBean();
            view.setId("abcdef0123456789abcdef0123456789");
            RUMCustomKeys.putUserProperties(view.getProperty(), Collections.singletonMap("view_biz", true));
            store.initSumView(view);
            ViewBean restored = store.querySumView(0, true).get(0);
            assertEquals(Collections.singleton("view_biz"), RUMCustomKeys.parse(
                    new RUMCustomKeys(restored.getTags(), restored.getProperty()).serialize(
                            restored.getTags(), restored.getProperty(), Collections.emptySet(), Collections.emptySet())));
            assertNull(restored.networkSettledTime);
            assertNull(restored.interactionToNextViewTime);
            view.networkSettledTime = 0L;
            view.interactionToNextViewTime = 250_000_000L;
            store.updateViewExtraAttr(view.getId(), view.getAttrJsonString());
            restored = store.querySumView(0, true).get(0);
            assertEquals(Long.valueOf(0), restored.networkSettledTime);
            assertEquals(Long.valueOf(250_000_000), restored.interactionToNextViewTime);
            view.networkSettledTime = null;
            store.closeView(view.getId(), -1, 1000, view.getAttrJsonString());
            restored = store.querySumView(0, true).get(0);
            assertNull(restored.networkSettledTime);
            assertEquals(Long.valueOf(250_000_000), restored.interactionToNextViewTime);

            ActiveActionBean action = new ActiveActionBean("tap", "click", "session",
                    view.getId(), "screen", "parent", true);
            action.setCollectType(CollectType.COLLECT_BY_SAMPLE);
            RUMCustomKeys.putUserProperties(action.getProperty(), Collections.singletonMap("action_biz", false));
            store.initSumAction(action.convertToActionBean());
            store.increaseActionError(action.getId());
            action.interactionStopTimeNano = action.getStartTimeNanoForDuration() + 100;
            store.updateActionExtraAttr(action.getId(), action.getAttrJsonString());
            store.closeAction(action.getId(), 300, true);
            ActionBean persisted = store.querySumAction(0).get(0);
            assertEquals(Collections.singleton("action_biz"), RUMCustomKeys.parse(
                    new RUMCustomKeys(persisted.getTags(), persisted.getProperty()).serialize(
                            persisted.getTags(), persisted.getProperty(), Collections.emptySet(), Collections.emptySet())));
            assertEquals(action.getInteractionTimeNano(), persisted.getInteractionTimeNano());
            assertEquals(1, persisted.getErrorCount());
            assertEquals(300, persisted.getDuration());
        }
    }
}
