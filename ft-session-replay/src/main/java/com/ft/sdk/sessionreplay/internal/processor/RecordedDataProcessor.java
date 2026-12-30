package com.ft.sdk.sessionreplay.internal.processor;

import android.content.res.Configuration;

import androidx.annotation.WorkerThread;

import com.ft.sdk.feature.FeatureSdkCore;
import com.ft.sdk.feature.Feature;
import com.ft.sdk.feature.FeatureScope;
import com.ft.sdk.sessionreplay.SlotIdWebviewBinder;
import com.ft.sdk.sessionreplay.SessionReplayFeature;
import com.ft.sdk.sessionreplay.internal.storage.ConsentAwareStorage.Session;
import com.ft.sdk.sessionreplay.internal.async.ResourceRecordedDataQueueItem;
import com.ft.sdk.sessionreplay.internal.async.SnapshotRecordedDataQueueItem;
import com.ft.sdk.sessionreplay.internal.async.TouchEventRecordedDataQueueItem;
import com.ft.sdk.sessionreplay.internal.async.ViewEndRecordedDataQueueItem;
import com.ft.sdk.sessionreplay.internal.persistence.TrackingConsent;
import com.ft.sdk.sessionreplay.internal.recorder.Node;
import com.ft.sdk.sessionreplay.internal.resources.ResourceDataStoreManager;
import com.ft.sdk.sessionreplay.internal.storage.RecordWriter;
import com.ft.sdk.sessionreplay.internal.storage.ResourcesWriter;
import com.ft.sdk.sessionreplay.model.Data;
import com.ft.sdk.sessionreplay.model.Data1;
import com.ft.sdk.sessionreplay.model.Data2;
import com.ft.sdk.sessionreplay.model.FocusRecord;
import com.ft.sdk.sessionreplay.model.MetaRecord;
import com.ft.sdk.sessionreplay.model.MobileMutationData;
import com.ft.sdk.sessionreplay.model.MobileRecord;
import com.ft.sdk.sessionreplay.model.ViewEndRecord;
import com.ft.sdk.sessionreplay.model.ViewportResizeData;
import com.ft.sdk.sessionreplay.model.WebviewWireframe;
import com.ft.sdk.sessionreplay.model.Wireframe;
import com.ft.sdk.sessionreplay.recorder.SystemInformation;
import com.ft.sdk.sessionreplay.utils.SessionReplayRumContext;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

public class RecordedDataProcessor implements Processor {

    private static final String TAG = "RecordedDataProcessor";
    private final ResourceDataStoreManager resourceDataStoreManager;
    private final ResourcesWriter resourcesWriter;
    private volatile long resourceRevision;

    private final RecordWriter writer;
    private final MutationResolver mutationResolver;
    private final NodeFlattener nodeFlattener;
    private final SlotIdWebviewBinder slotIdWebviewBinder;

    private List<Wireframe> prevSnapshot = new ArrayList<>();
    private long lastSnapshotTimestamp = 0L;
    private long previousCaptureNs = Long.MIN_VALUE;
    private boolean forceNewNextViewForLinkView = false;
    private final AtomicLong forceFullSnapshotAfterTimestampNs = new AtomicLong(0L);
    private int previousOrientation = Configuration.ORIENTATION_UNDEFINED;
    private final boolean enableRUMKeysLink;
    private SessionReplayRumContext prevRumContext = new SessionReplayRumContext();
    private final FeatureSdkCore sdkCore;

    public RecordedDataProcessor(FeatureSdkCore sdkCore, ResourceDataStoreManager resourceDataStoreManager, ResourcesWriter resourcesWriter, RecordWriter writer,
                                 MutationResolver mutationResolver, boolean enableRUMKeyLinks, SlotIdWebviewBinder slotIdWebviewBinder) {
        this(sdkCore, resourceDataStoreManager, resourcesWriter, writer, mutationResolver, new NodeFlattener(), enableRUMKeyLinks, slotIdWebviewBinder);
    }

    public RecordedDataProcessor(FeatureSdkCore sdkCore, ResourceDataStoreManager resourceDataStoreManager, ResourcesWriter resourcesWriter, RecordWriter writer,
                                 MutationResolver mutationResolver, NodeFlattener nodeFlattener, boolean enableRUMKeysLink, SlotIdWebviewBinder slotIdWebviewBinder) {
        this.resourceDataStoreManager = resourceDataStoreManager;
        this.resourcesWriter = resourcesWriter;
        this.writer = writer;
        this.mutationResolver = mutationResolver;
        this.nodeFlattener = nodeFlattener;
        this.sdkCore = sdkCore;
        this.enableRUMKeysLink = enableRUMKeysLink;
        this.slotIdWebviewBinder = slotIdWebviewBinder;
    }

    @androidx.annotation.RestrictTo(androidx.annotation.RestrictTo.Scope.LIBRARY_GROUP)
    public void resetResourceCache() {
        if (resourceDataStoreManager == null) return;
        synchronized (resourceDataStoreManager) {
            resourceRevision++;
            resourceDataStoreManager.clearLocalHashes();
        }
    }

    @androidx.annotation.RestrictTo(androidx.annotation.RestrictTo.Scope.LIBRARY_GROUP)
    public Session captureSession() {
        FeatureScope scope = sdkCore == null ? null : sdkCore.getFeature(Feature.SESSION_REPLAY_FEATURE_NAME);
        SessionReplayFeature feature = scope == null ? null : scope.unwrap();
        return feature == null ? null : feature.session;
    }

    @Override
    @WorkerThread
    public void processResources(ResourceRecordedDataQueueItem item) {
        long revision = resourceRevision;
        String resourceHash = item.getIdentifier();
        Map<String, Object> globalContext = new HashMap<>(item.getRecordedQueuedItemContext()
                .getNewRumContext()
                .getGlobalContext());
        boolean isKnownResource = resourceDataStoreManager.isPreviouslySentResource(
                resourceHash,
                globalContext
        );
        if (isKnownResource) {
            item.onWriteFinished(true);
            return;
        }

        EnrichedResource enrichedResource = new EnrichedResource(
                item.getResourceData(),
                resourceHash,
                globalContext
        );
        ResourcesWriter.WriteCallback completion = new ResourcesWriter.WriteCallback() {
            @Override
            public void onComplete(boolean success) {
                item.onWriteFinished(success);
                synchronized (resourceDataStoreManager) {
                    if (success && revision == resourceRevision && resourceDataStoreManager.isReady()) {
                        resourceDataStoreManager.cacheResourceHash(resourceHash, globalContext);
                    }
                }
            }
        };
        Session session = captureSession();
        Runnable enqueue = () -> resourcesWriter.write(enrichedResource, completion);
        if (session == null) enqueue.run();
        else if (!session.submitCapture(item.getCapturedAtNs(), enqueue)) item.onWriteFinished(false);
    }

    @Override
    @WorkerThread
    public void processScreenSnapshots(SnapshotRecordedDataQueueItem item) {
        Session session = captureSession();
        if (session != null && session.predatesClear(previousCaptureNs) && !prevSnapshot.isEmpty()) {
            // Old wireframes cannot be the base for a post-clear mutation or View end.
            prevSnapshot = new ArrayList<>();
            prevRumContext = new SessionReplayRumContext();
        }
        handleSnapshots(
                item.getRecordedQueuedItemContext().getNewRumContext(),
                item.getRecordedQueuedItemContext().getTimestamp(),
                item.getCapturedAtNs(),
                item.getNodes(),
                item.getSystemInformation()
        );
    }

    @Override
    @WorkerThread
    public void processTouchEventsRecords(TouchEventRecordedDataQueueItem item) {
        writeRecords(item.getRecordedQueuedItemContext().getNewRumContext(),
                item.getTouchData(), item.getCapturedAtNs());
    }

    @WorkerThread
    public void processViewEnd(ViewEndRecordedDataQueueItem item) {
        handleViewEndRecord(item.getTimestamp(), item.getCapturedAtNs());
        prevRumContext = new SessionReplayRumContext();
        prevSnapshot = new ArrayList<>();
        previousOrientation = Configuration.ORIENTATION_UNDEFINED;
        forceNewNextViewForLinkView = false;
        if (slotIdWebviewBinder != null) {
            slotIdWebviewBinder.setAllInactive();
        }
    }

    // Internal methods

    @WorkerThread
    private void handleSnapshots(SessionReplayRumContext newRumContext, long timestamp,
                                 long capturedAtNs,
                                 List<Node> snapshots, SystemInformation systemInformation) {
        List<Wireframe> wireframes = new ArrayList<>();
        for (Node node : snapshots) {
            wireframes.addAll(nodeFlattener.flattenNode(node));
        }

        if (wireframes.isEmpty()) {
            return;
        }

        List<MobileRecord> records = new LinkedList<>();
        boolean isNewViewForContextLink = forceNewNextViewForLinkView && !newRumContext.getGlobalContext().isEmpty();
        boolean isNewView = isNewView(newRumContext) || isNewViewForContextLink;
        boolean isTimeForFullSnapshot = isTimeForFullSnapshot();
        boolean screenOrientationChanged = systemInformation.getScreenOrientation() != previousOrientation;
        boolean isSessionReplayErrorSampled = sdkCore.getConsentProvider() == TrackingConsent.SAMPLED_ON_ERROR_SESSION;
        long forceAfterTimestampNs = forceFullSnapshotAfterTimestampNs.get();
        boolean forceFullSnapshot = forceAfterTimestampNs > 0L
                && capturedAtNs >= forceAfterTimestampNs
                && forceFullSnapshotAfterTimestampNs.compareAndSet(forceAfterTimestampNs, 0L);
        boolean fullSnapshotRequired = isNewView || isTimeForFullSnapshot || screenOrientationChanged
                || forceFullSnapshot;


        if (isNewView) {
            handleViewEndRecord(timestamp, capturedAtNs);
            MetaRecord metaRecord = new MetaRecord(
                    timestamp,
                    null,
                    new Data1(systemInformation.getScreenBounds().getWidth(),
                            systemInformation.getScreenBounds().getHeight(), null)
            );
            FocusRecord focusRecord = new FocusRecord(
                    timestamp,
                    null,
                    new Data2(true)
            );
            records.add(metaRecord);
            records.add(focusRecord);
            if (isNewViewForContextLink) {
                sdkCore.getInternalLogger().d(TAG, "forceNewNextView:" + newRumContext.getViewId());
                forceNewNextViewForLinkView = false;
            }
        }

        if (screenOrientationChanged) {
            ViewportResizeData viewportResizeData =
                    new ViewportResizeData(
                            systemInformation.getScreenBounds().getWidth(),
                            systemInformation.getScreenBounds().getHeight()
                    );
            MobileRecord.MobileIncrementalSnapshotRecord viewportRecord =
                    new MobileRecord.MobileIncrementalSnapshotRecord(
                            timestamp,
                            viewportResizeData
                    );
            records.add(viewportRecord);
        }

        if (fullSnapshotRequired) {
            if (isSessionReplayErrorSampled || enableRUMKeysLink) {
                MetaRecord metaRecord = new MetaRecord(
                        timestamp,
                        null,
                        new Data1(systemInformation.getScreenBounds().getWidth(),
                                systemInformation.getScreenBounds().getHeight(), null)
                );
                records.add(metaRecord);
            }
            records.add(
                    new MobileRecord.MobileFullSnapshotRecord(
                            timestamp,
                            new Data(wireframes)
                    )
            );
        } else {
            MobileMutationData incrementalData = mutationResolver.resolveMutations(prevSnapshot, wireframes);
            if (incrementalData != null) {
                records.add(
                        new MobileRecord.MobileIncrementalSnapshotRecord(
                                timestamp,
                                incrementalData
                        )
                );
            }
        }

        previousCaptureNs = capturedAtNs;
        prevRumContext = newRumContext;
        prevSnapshot = wireframes;
        previousOrientation = systemInformation.getScreenOrientation();

        boolean hasWebview = false;
        for (Wireframe wireframe : wireframes) {
            if (wireframe instanceof WebviewWireframe) {
                hasWebview = true;
                long slotId = wireframe.getId();
                if (slotIdWebviewBinder != null) {
                    slotIdWebviewBinder.bind(slotId, newRumContext.getViewId());
                }
                break;
            }
        }

        if (!hasWebview) {
            if (slotIdWebviewBinder != null) {
                slotIdWebviewBinder.setAllInactive();
            }
        }

        if (!records.isEmpty()) {
            writeRecords(newRumContext, records, capturedAtNs);
        }
    }

    private boolean isTimeForFullSnapshot() {
        if (System.nanoTime() - lastSnapshotTimestamp >= FULL_SNAPSHOT_INTERVAL_IN_NS) {
            lastSnapshotTimestamp = System.nanoTime();
            return true;
        }
        return false;
    }

    public void forceNewNextViewForLinkView() {
        forceNewNextViewForLinkView = true;
    }

    public void forceFullSnapshot() {
        forceFullSnapshotAfterTimestampNs.set(System.nanoTime());
    }

    private void handleViewEndRecord(long timestamp, long capturedAtNs) {
        Session session = captureSession();
        if (prevRumContext.isValid() && (session == null || !session.predatesClear(previousCaptureNs))) {
            ViewEndRecord viewEndRecord =
                    new ViewEndRecord(timestamp, null);
            writeRecords(prevRumContext, List.of(viewEndRecord), capturedAtNs);
        }
    }

    private void writeRecords(SessionReplayRumContext context, List<MobileRecord> records, long capturedAtNs) {
        writer.write(new EnrichedRecord(context.getApplicationId(), context.getSessionId(),
                context.getViewId(), false, records, context.getGlobalContext(), capturedAtNs));
    }

    private boolean isNewView(SessionReplayRumContext newContext) {
        return !newContext.equals(prevRumContext);
    }

    // Constants and additional methods omitted for brevity

    private static final long FULL_SNAPSHOT_INTERVAL_IN_NS = TimeUnit.MILLISECONDS.toNanos(3000);
}
