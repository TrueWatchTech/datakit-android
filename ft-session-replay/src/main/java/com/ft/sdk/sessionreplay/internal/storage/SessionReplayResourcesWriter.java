package com.ft.sdk.sessionreplay.internal.storage;


import com.ft.sdk.api.context.SessionReplayContext;
import com.ft.sdk.feature.DataConsumerCallback;
import com.ft.sdk.feature.Feature;
import com.ft.sdk.feature.FeatureSdkCore;
import com.ft.sdk.feature.FeatureScope;
import com.ft.sdk.sessionreplay.internal.processor.EnrichedResource;
import com.ft.sdk.storage.EventBatchWriter;

public class SessionReplayResourcesWriter implements ResourcesWriter {

    private final FeatureSdkCore sdkCore;
    // Retained writers must neither pin the old feature nor follow Core to its replacement.
    private final java.lang.ref.WeakReference<FeatureScope> owner;

    public SessionReplayResourcesWriter(FeatureSdkCore sdkCore) {
        this.sdkCore = sdkCore;
        this.owner = new java.lang.ref.WeakReference<>(sdkCore.getFeature(Feature.SESSION_REPLAY_RESOURCES_FEATURE_NAME));
    }

    @Override
    public void write(EnrichedResource enrichedResource) {
        write(enrichedResource, null);
    }

    @Override
    public void write(EnrichedResource enrichedResource, WriteCallback callback) {
        FeatureScope scope = owner.get();
        if (scope == null || scope != sdkCore.getFeature(Feature.SESSION_REPLAY_RESOURCES_FEATURE_NAME)) {
            if (callback != null) callback.onComplete(false);
            return;
        }
        scope.withWriteContext(false,
                new DataConsumerCallback() {
                    @Override
                    public void onConsume(SessionReplayContext context, EventBatchWriter eventBatchWriter) {
                        synchronized (this) {
                            boolean written = false;
                            try {
                                byte[] serializedMetadata = enrichedResource.asBinaryMetadata(
                                        context.getAppId(),
                                        enrichedResource.getGlobalContext()
                                );
                                RawBatchEvent event = new RawBatchEvent(enrichedResource.getResource(), serializedMetadata);
                                written = scope == sdkCore.getFeature(Feature.SESSION_REPLAY_RESOURCES_FEATURE_NAME)
                                        && eventBatchWriter.write(event, null, EventType.DEFAULT);
                            } finally {
                                if (callback != null) {
                                    callback.onComplete(written);
                                }
                            }
                        }
                    }
                });
    }
}
