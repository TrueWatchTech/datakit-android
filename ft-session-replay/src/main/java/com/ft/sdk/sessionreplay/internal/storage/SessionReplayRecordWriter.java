package com.ft.sdk.sessionreplay.internal.storage;


import com.ft.sdk.api.context.SessionReplayContext;
import com.ft.sdk.feature.DataConsumerCallback;
import com.ft.sdk.feature.Feature;
import com.ft.sdk.feature.FeatureSdkCore;
import com.ft.sdk.feature.FeatureScope;
import com.ft.sdk.sessionreplay.SessionReplayFeature;
import com.ft.sdk.sessionreplay.internal.RecordCallback;
import com.ft.sdk.sessionreplay.internal.processor.EnrichedRecord;
import com.ft.sdk.storage.EventBatchWriter;

import java.nio.charset.StandardCharsets;

public class SessionReplayRecordWriter implements RecordWriter {

    private static final String TAG = "SessionReplayRecordWriter";

    private final FeatureSdkCore sdkCore;
    private final RecordCallback recordCallback;
    private final java.lang.ref.WeakReference<FeatureScope> owner;
    private String viewId = "";
    private String webViewId = "";

    public SessionReplayRecordWriter(FeatureSdkCore sdkCore, RecordCallback recordCallback) {
        this.sdkCore = sdkCore;
        this.owner = new java.lang.ref.WeakReference<>(sdkCore.getFeature(Feature.SESSION_REPLAY_FEATURE_NAME));
        this.recordCallback = recordCallback;
    }

    @Override
    public void write(EnrichedRecord record) {
        FeatureScope scope = owner.get();
        if (scope == null || scope != sdkCore.getFeature(Feature.SESSION_REPLAY_FEATURE_NAME)) return;
        SessionReplayFeature feature = scope.unwrap();
        feature.session.submitCapture(record.capturedAtNs, () -> enqueue(scope, record));
    }

    private void enqueue(FeatureScope scope, EnrichedRecord record) {
        boolean web = record.isWebRecord();
        boolean forceNew = !(web ? webViewId : viewId).equals(record.getViewId());
        if (web) webViewId = record.getViewId();
        else viewId = record.getViewId();

        scope.withWriteContext(forceNew, new DataConsumerCallback(web) {
            @Override
            public void onConsume(SessionReplayContext context, EventBatchWriter writer) {
                if (writer == ConsentAwareStorage.REJECTED_WRITE) return;
                RawBatchEvent event = new RawBatchEvent(record.toJson().getBytes(StandardCharsets.UTF_8), null);
                if (scope == sdkCore.getFeature(Feature.SESSION_REPLAY_FEATURE_NAME)
                        && writer.write(event, null, EventType.DEFAULT)
                        && scope == sdkCore.getFeature(Feature.SESSION_REPLAY_FEATURE_NAME)) {
                    recordCallback.onRecordForViewSent(record);
                }
            }
        });
    }
}
