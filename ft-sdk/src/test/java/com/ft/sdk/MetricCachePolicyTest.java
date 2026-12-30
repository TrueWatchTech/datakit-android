package com.ft.sdk;

import com.ft.sdk.garble.bean.DataType;
import com.ft.sdk.garble.bean.SyncData;
import com.ft.sdk.garble.db.FTContentProvider;
import com.ft.sdk.garble.db.FTDBCachePolicy;
import com.ft.sdk.garble.db.FTDBConfig;
import com.ft.sdk.garble.db.FTDBManager;
import com.ft.sdk.garble.db.FTDataStore;
import com.ft.sdk.garble.db.FTDataStoreManager;
import com.ft.sdk.garble.db.InsertResult;
import com.ft.sdk.garble.db.file.FTFileDataStore;
import com.ft.sdk.garble.utils.Constants;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.powermock.reflect.Whitebox;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowContentResolver;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static com.ft.sdk.garble.bean.DataType.LOG;
import static com.ft.sdk.garble.bean.DataType.METRIC;
import static com.ft.sdk.garble.bean.DataType.RUM_APP;
import static com.ft.sdk.garble.bean.DataType.RUM_WEBVIEW_ERROR_SAMPLED;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 28)
public class MetricCachePolicyTest {
    private String previousName;
    private FTDBManager sqlite;

    @Before
    public void setUp() {
        previousName = FTDBConfig.DATABASE_NAME;
        FTDBConfig.DATABASE_NAME = "metric-cache-" + System.nanoTime() + ".db";
        FTDBManager.release();
        FTContentProvider provider = Robolectric.buildContentProvider(FTContentProvider.class).create().get();
        ShadowContentResolver.registerProviderInternal(FTContentProvider.getUriSyncDataFlat().getAuthority(), provider);
        sqlite = FTDBManager.get();
    }

    @After
    public void tearDown() {
        FTDBCachePolicy.release();
        FTDataStoreManager.release();
        FTDBManager.release();
        RuntimeEnvironment.getApplication().deleteDatabase(FTDBConfig.DATABASE_NAME);
        FTDBConfig.DATABASE_NAME = previousName;
    }

    @Test
    public void sqliteReplacesOldestLogBeforeRumBetweenSizeChecks() throws Exception {
        verifyLogFallback(sqlite);
    }

    @Test
    public void sqliteReplacesALogAfterPeriodicCleanupLeavesTheCacheFull() throws Exception {
        Whitebox.setInternalState(FTDataStoreManager.class, "dataStore", sqlite);
        FTDBCachePolicy policy = FTDBCachePolicy.get();
        policy.initSDKParams(FTSDKConfig.builder().enableLimitWithCacheSize()
                .setCacheDiscard(CacheDiscard.DISCARD_OLDEST));
        // Lower only the test threshold. SQLite reports the actual page count on this write.
        Whitebox.setInternalState(policy, "cacheLimit", 1L);
        List<SyncData> logs = new ArrayList<>();
        for (int i = 0; i < Constants.CACHE_OLD_DATA_REMOVE_COUNT + 2; i++) {
            logs.add(row(LOG, i + 1));
        }
        Whitebox.setInternalState(sqlite, "lastCacheSizeCheckTime", 0L);
        assertTrue(sqlite.insertFtOptList(logs, false));
        assertTrue(policy.isReachCacheLimit());
        assertEquals(2, sqlite.queryTotalCount(LOG));

        persist(row(METRIC, logs.size() + 1));
        assertEquals(1, sqlite.queryTotalCount(LOG));
        assertEquals(1, sqlite.queryTotalCount(METRIC));
    }

    @Test
    public void fileStoreReplacesOldestLogBeforeRum() throws Exception {
        verifyLogFallback(new FTFileDataStore(RuntimeEnvironment.getApplication()));
    }

    @Test
    public void fileStoreStopsEvictingWhenTheRefreshedSizeIsBelowTheLimit() throws Exception {
        FTFileDataStore store = new FTFileDataStore(RuntimeEnvironment.getApplication());
        assertTrue(store.insertFtOptList(Arrays.asList(row(METRIC, 20), row(LOG, 10)), false));
        fullCache(store, CacheDiscard.DISCARD_OLDEST);
        persist(row(METRIC, 30), row(METRIC, 40));

        assertEquals(1, store.queryTotalCount(LOG));
        assertEquals(2, store.queryTotalCount(METRIC));
    }

    private void verifyLogFallback(FTDataStore store) throws Exception {
        assertTrue(store.insertFtOptList(Arrays.asList(row(LOG, 30), row(LOG, 20), row(RUM_APP, 10)), false));
        fullCache(store, CacheDiscard.DISCARD_OLDEST);
        persist(row(METRIC, 40));

        assertEquals(1, store.queryTotalCount(LOG));
        assertEquals(30, store.queryDataByDataByTypeLimit(1, LOG).get(0).getTime());
        assertEquals(1, store.queryTotalCount(RUM_APP));
        assertEquals(1, store.queryTotalCount(METRIC));
    }

    @Test
    public void batchOnlyEvictsTheShortfallFromLogsThenOldestRum() throws Exception {
        assertTrue(sqlite.insertFtOptList(Arrays.asList(row(METRIC, 40), row(LOG, 30),
                row(RUM_APP, 20), row(RUM_WEBVIEW_ERROR_SAMPLED, 10)), false));
        fullCache(sqlite, CacheDiscard.DISCARD_OLDEST);
        persist(row(METRIC, 50), row(METRIC, 60), row(METRIC, 70));

        assertEquals(3, sqlite.queryTotalCount(METRIC));
        assertEquals(0, sqlite.queryTotalCount(LOG));
        assertEquals(0, sqlite.queryTotalCount(RUM_WEBVIEW_ERROR_SAMPLED));
        assertEquals(1, sqlite.queryTotalCount(RUM_APP));
    }

    @Test
    public void enoughOldMetricsLeavesLogsAndRumAlone() throws Exception {
        assertTrue(sqlite.insertFtOptList(Arrays.asList(row(METRIC, 30), row(LOG, 20), row(RUM_APP, 10)), false));
        fullCache(sqlite, CacheDiscard.DISCARD_OLDEST);
        persist(row(METRIC, 40));

        assertEquals(1, sqlite.queryTotalCount(LOG));
        assertEquals(1, sqlite.queryTotalCount(RUM_APP));
        assertEquals(1, sqlite.queryTotalCount(METRIC));
        assertEquals(40, sqlite.queryDataByDataByTypeLimit(1, METRIC).get(0).getTime());
    }

    @Test
    public void discardDropsNewMetricsWithoutEvictingLogs() throws Exception {
        assertTrue(sqlite.insertFtOperation(row(LOG, 10), false));
        fullCache(sqlite, CacheDiscard.DISCARD);
        persist(row(METRIC, 20));

        assertEquals(1, sqlite.queryTotalCount(LOG));
        assertEquals(0, sqlite.queryTotalCount(METRIC));
    }

    @Test
    public void stillFullCacheOnlyAcceptsAsManyMetricsAsWereEvicted() throws Exception {
        assertTrue(sqlite.insertFtOperation(row(RUM_APP, 10), false));
        fullCache(sqlite, CacheDiscard.DISCARD_OLDEST);
        persist(row(METRIC, 20), row(METRIC, 30));

        assertEquals(0, sqlite.queryTotalCount(RUM_APP));
        assertEquals(1, sqlite.queryTotalCount(METRIC));
        assertEquals(20, sqlite.queryDataByDataByTypeLimit(1, METRIC).get(0).getTime());
    }

    @Test
    public void failedMetricDeletionDoesNotCascadeToLogs() throws Exception {
        FTFileDataStore store = new FTFileDataStore(RuntimeEnvironment.getApplication()) {
            @Override
            public int deleteOldestDataAndCount(DataType[] types, int limit) {
                if (types[0] == METRIC) return -1;
                return super.deleteOldestDataAndCount(types, limit);
            }
        };
        assertTrue(store.insertFtOperation(row(LOG, 10), false));
        fullCache(store, CacheDiscard.DISCARD_OLDEST);
        persist(row(METRIC, 20));

        assertEquals(1, store.queryTotalCount(LOG));
        assertEquals(0, store.queryTotalCount(METRIC));
    }

    @Test
    public void countLimitKeepsExistingMetricsAndNeverEvictsLogs() throws Exception {
        Whitebox.setInternalState(FTDataStoreManager.class, "dataStore", sqlite);
        FTDBCachePolicy.get().initSDKParams(FTSDKConfig.builder().setCacheDiscard(CacheDiscard.DISCARD_OLDEST));
        List<SyncData> records = new ArrayList<>();
        records.add(row(LOG, 0));
        for (int i = 1; i < 5000; i++) records.add(row(METRIC, i));
        assertTrue(sqlite.insertFtOptList(records, false));
        persist(row(METRIC, 5000), row(METRIC, 5001));

        assertEquals(1, sqlite.queryTotalCount(LOG));
        assertEquals(5000, sqlite.queryTotalCount(METRIC));
        assertEquals(1, sqlite.queryDataByDataByTypeLimit(1, METRIC).get(0).getTime());
        assertEquals(5000, sqlite.queryDataByDataByTypeLimitDesc(1, METRIC).get(0).getTime());
    }

    @Test
    public void pendingHistoricalRumCannotMakeRoomForMetrics() throws Exception {
        assertEquals(InsertResult.INSERTED, sqlite.prepareHistoricalRum("issue", "", row(RUM_APP, 10)));
        fullCache(sqlite, CacheDiscard.DISCARD_OLDEST);
        persist(row(METRIC, 20));

        assertEquals(0, sqlite.queryTotalCount(METRIC));
        assertEquals(InsertResult.INSERTED, sqlite.commitHistoricalRum("issue", RUM_APP));
        assertEquals(1, sqlite.queryTotalCount(RUM_APP));
    }

    private void fullCache(FTDataStore store, CacheDiscard discard) {
        Whitebox.setInternalState(FTDataStoreManager.class, "dataStore", store);
        FTSDKConfig config = FTSDKConfig.builder().enableLimitWithCacheSize().setCacheDiscard(discard);
        FTDBCachePolicy policy = FTDBCachePolicy.get();
        policy.initSDKParams(config);
        // Simulate a full size sample without filling 100 MB or triggering periodic DB cleanup.
        policy.setCurrentCacheSize(config.getCacheLimit());
        Whitebox.setInternalState(sqlite, "lastCacheSizeCheckTime", System.currentTimeMillis());
    }

    private void persist(SyncData... records) throws Exception {
        Whitebox.invokeMethod(new MetricWriter(), "persist", new Class[]{List.class, String.class},
                Arrays.asList(records), null);
    }

    private static SyncData row(DataType type, long time) {
        SyncData row = new SyncData(type);
        row.setTime(time);
        row.setUuid("id" + time);
        row.setDataString("test,sdk_data_id=id" + time + " value=1 " + time + "\n");
        return row;
    }
}
