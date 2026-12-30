package com.ft.sdk.sessionreplay.internal.processor;

import com.ft.sdk.feature.FeatureSdkCore;
import com.ft.sdk.sessionreplay.internal.async.SnapshotRecordedDataQueueItem;
import com.ft.sdk.sessionreplay.internal.persistence.TrackingConsent;
import com.ft.sdk.sessionreplay.internal.recorder.Node;
import com.ft.sdk.sessionreplay.model.*;
import com.ft.sdk.sessionreplay.recorder.SystemInformation;
import com.ft.sdk.sessionreplay.utils.*;
import java.lang.reflect.Proxy;
import java.util.*;
import org.junit.Test;
import static org.junit.Assert.*;

public class SnapshotDiffTest {
    private Wireframe image(long id, String key) {
        return new ImageWireframe(id, 85L, 298L, 38L, 38L, null, null, null, null, key, "webp", false);
    }

    @Test public void successiveSnapshotsSupportRandomAccessAndSkipUnchangedImages() {
        FeatureSdkCore sdk = (FeatureSdkCore) Proxy.newProxyInstance(getClass().getClassLoader(),
                new Class<?>[]{FeatureSdkCore.class}, (o, m, a) ->
                        m.getName().equals("getConsentProvider") ? TrackingConsent.GRANTED : null);
        List<EnrichedRecord> out = new ArrayList<>();
        List<Boolean> indexed = new ArrayList<>();
        MutationResolver resolver = new MutationResolver(new NoOpInternalLogger(), null) {
            @Override public MobileMutationData resolveMutations(List<Wireframe> a, List<Wireframe> b) {
                indexed.add(a instanceof RandomAccess && b instanceof RandomAccess);
                return super.resolveMutations(a, b);
            }
        };
        RecordedDataProcessor processor = new RecordedDataProcessor(sdk, null, null, out::add, resolver, false, null);
        for (int i = 0; i < 3; i++) {
            SnapshotRecordedDataQueueItem frame = new SnapshotRecordedDataQueueItem(
                    new RecordedQueuedItemContext(100 + i, new SessionReplayRumContext("app", "session", "view")),
                    new SystemInformation(new GlobalBounds(0, 0, 640, 800), 1, 1f, "#ffffff"));
            Wireframe current = image(1, i < 2 ? "x" : "y");
            frame.setNodes(Collections.singletonList(new Node(Collections.singletonList(current), null, null)));
            processor.processScreenSnapshots(frame);
        }
        assertEquals(Arrays.asList(true, true), indexed);
        assertEquals(2, out.size());
    }
}
