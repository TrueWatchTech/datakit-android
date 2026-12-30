package com.ft.sdk.sessionreplay.internal.resources;

import com.ft.sdk.feature.FeatureScope;
import com.ft.sdk.feature.FeatureSdkCore;
import com.ft.sdk.sessionreplay.model.ResourceHashesEntry;
import com.ft.sdk.storage.DataStoreHandler;
import com.ft.sdk.storage.DataStoreReadCallback;

import org.junit.Test;

import java.lang.reflect.Field;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;

import static org.junit.Assert.*;

public class ResourceIndexTest {
    private ResourceDataStoreManager create(DataStoreHandler store) {
        FeatureScope feature = (FeatureScope) Proxy.newProxyInstance(getClass().getClassLoader(),
                new Class<?>[]{FeatureScope.class}, (obj, method, args) -> store);
        FeatureSdkCore sdk = (FeatureSdkCore) Proxy.newProxyInstance(getClass().getClassLoader(),
                new Class<?>[]{FeatureSdkCore.class}, (obj, method, args) -> feature);
        return new ResourceDataStoreManager(sdk, null, null);
    }

    @Test public void memoryOnlyIndexDoesNotMaterializeSnapshots() throws Exception {
        ResourceDataStoreManager manager = create(null);
        assertTrue(manager.isReady());
        Field field = ResourceDataStoreManager.class.getDeclaredField("knownResources");
        field.setAccessible(true);
        LinkedHashSet<String> keys = new LinkedHashSet<String>() {
            @Override public Object[] toArray() {
                throw new AssertionError("Unexpected full index copy without a store");
            }
        };
        field.set(manager, Collections.synchronizedSet(keys));
        for (int i = 1; i <= 10160; i++) manager.cacheResourceHash("h" + i);
        assertEquals(10000, keys.size());
        assertFalse(manager.isPreviouslySentResource("h160"));
        assertTrue(manager.isPreviouslySentResource("h161"));
        manager.clearLocalHashes();
        assertFalse(manager.isPreviouslySentResource("h10160"));
    }

    @Test public void storeReceivesIndependentSnapshotsIncludingRoutedKeys() {
        List<List<String>> snapshots = new ArrayList<>();
        DataStoreHandler store = (DataStoreHandler) Proxy.newProxyInstance(getClass().getClassLoader(),
                new Class<?>[]{DataStoreHandler.class}, (obj, method, args) -> {
                    if ("value".equals(method.getName())) ((DataStoreReadCallback<?>) args[2]).onFailure();
                    if ("setValue".equals(method.getName())) {
                        snapshots.add(((ResourceHashesEntry) args[1]).getResourceHashes());
                    }
                    return null;
                });
        ResourceDataStoreManager manager = create(store);
        Map<String, Object> route = Collections.singletonMap("wgt_id", "w1");
        manager.cacheResourceHash("image", route);
        assertTrue(manager.isPreviouslySentResource("image"));
        assertTrue(manager.isPreviouslySentResource("image", route));
        assertFalse(manager.isPreviouslySentResource("image", Collections.singletonMap("wgt_id", "w2")));
        manager.cacheResourceHash("next");
        assertEquals(2, snapshots.size());
        assertEquals(2, snapshots.get(0).size());
        assertEquals(3, snapshots.get(1).size());
    }
}
