package com.ft.sdk.sessionreplay.compose;

import android.app.Instrumentation;
import android.graphics.Color;
import android.graphics.Path;
import android.os.Debug;
import android.os.SystemClock;

import androidx.test.platform.app.InstrumentationRegistry;

import com.ft.sdk.sessionreplay.ImagePrivacy;
import com.ft.sdk.sessionreplay.internal.async.RecordedDataQueueHandler;
import com.ft.sdk.sessionreplay.internal.async.ResourceRecordedDataQueueItem;
import com.ft.sdk.sessionreplay.internal.processor.RecordedQueuedItemContext;
import com.ft.sdk.sessionreplay.internal.recorder.resources.BitmapCachesManager;
import com.ft.sdk.sessionreplay.internal.recorder.resources.BitmapPool;
import com.ft.sdk.sessionreplay.internal.recorder.resources.DefaultImageWireframeHelper;
import com.ft.sdk.sessionreplay.internal.recorder.resources.MD5HashGenerator;
import com.ft.sdk.sessionreplay.internal.recorder.resources.ResourceResolver;
import com.ft.sdk.sessionreplay.internal.recorder.resources.ResourcesLRUCache;
import com.ft.sdk.sessionreplay.internal.recorder.resources.WebPImageCompression;
import com.ft.sdk.sessionreplay.model.ImageWireframe;
import com.ft.sdk.sessionreplay.utils.AsyncJobStatusCallback;
import com.ft.sdk.sessionreplay.utils.GlobalBounds;
import com.ft.sdk.sessionreplay.utils.NoOpInternalLogger;
import com.ft.sdk.sessionreplay.utils.PathUtils;

import org.junit.Test;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/** Measures repeated checkmark capture through the real resource resolver up to queue submission. */
public class CheckboxPathBenchmarkTest {
    private static final int REQUESTS = 100;
    private static final int ROUNDS = 5;
    private final Instrumentation instrumentation = InstrumentationRegistry.getInstrumentation();

    @Test
    public void repeatSameCheckmark() throws Exception {
        File csv = new File(instrumentation.getTargetContext().getFilesDir(), "checkbox-path.csv");
        ExecutorService worker = Executors.newSingleThreadExecutor();
        try (FileOutputStream output = new FileOutputStream(csv)) {
            StringBuilder results = new StringBuilder(
                    "round,requests,encodes,deliveries,distinctIds,elapsedNs,submitNs,mainCpuNs,workerCpuNs,webpNs\n");
            runBatch(worker, 0); // Warm up thread, classes, paths and codec. Discard this cache.
            for (int round = 1; round <= ROUNDS; round++) {
                results.append(runBatch(worker, round)).append('\n');
            }
            output.write(results.toString().getBytes(StandardCharsets.UTF_8));
        } finally {
            worker.shutdownNow();
            worker.awaitTermination(5, TimeUnit.SECONDS);
        }
    }

    private String runBatch(ExecutorService worker, int round) throws Exception {
        Batch batch = new Batch();
        NoOpInternalLogger logger = new NoOpInternalLogger();
        BitmapCachesManager caches = new BitmapCachesManager(new ResourcesLRUCache(), new BitmapPool(), logger);
        WebPImageCompression webp = new WebPImageCompression(logger);
        ResourceResolver resolver = new ResourceResolver(
                caches, worker, new PathUtils(logger, caches, null, null, null), null,
                bitmap -> {
                    batch.encodes++;
                    long start = SystemClock.elapsedRealtimeNanos();
                    byte[] encoded = webp.compressBitmap(bitmap);
                    batch.webpNs += SystemClock.elapsedRealtimeNanos() - start;
                    return encoded;
                }, logger, new MD5HashGenerator(logger),
                new RecordedDataQueueHandler(null, null, null, null, null) {
                    @Override
                    public ResourceRecordedDataQueueItem addResourceItem(
                            String id, byte[] data, RecordedQueuedItemContext context) {
                        if (id != null && data != null && data.length > 0) batch.deliveries++;
                        return null;
                    }
                });
        DefaultImageWireframeHelper helper = new DefaultImageWireframeHelper(logger, resolver, null, null, null);
        GlobalBounds bounds = new GlobalBounds(0, 0, 20, 20);
        ImageWireframe[] frames = new ImageWireframe[REQUESTS];
        // The original resolver transforms its input in place. Give each request identical
        // geometry in an independent instance to avoid racing the worker or measuring input creation.
        Path[] checkmarks = new Path[REQUESTS];
        for (int i = 0; i < REQUESTS; i++) {
            Path path = new Path();
            path.moveTo(4f, 10f);
            path.lineTo(8f, 14f);
            path.lineTo(16f, 6f);
            checkmarks[i] = path;
        }

        long workerStart = worker.submit(Debug::threadCpuTimeNanos).get(10, TimeUnit.SECONDS);
        instrumentation.runOnMainSync(() -> {
            long cpuStart = Debug.threadCpuTimeNanos();
            batch.startNs = SystemClock.elapsedRealtimeNanos();
            for (int i = 0; i < REQUESTS; i++) {
                frames[i] = (ImageWireframe) helper.createImageWireframeByPath(
                        42L, bounds, checkmarks[i], Color.WHITE, 2, 20, 20, 1f, false,
                        ImagePrivacy.MASK_NONE, batch, null, null, null, null);
            }
            batch.submittedNs = SystemClock.elapsedRealtimeNanos();
            batch.mainCpuNs = Debug.threadCpuTimeNanos() - cpuStart;
        });
        // A barrier on the same serial executor makes all callback writes visible to this thread.
        long workerCpuNs = worker.submit(Debug::threadCpuTimeNanos).get(10, TimeUnit.SECONDS) - workerStart;
        long elapsedNs = Math.max(batch.submittedNs, batch.finishedNs) - batch.startNs;

        assertEquals(REQUESTS, batch.started);
        assertEquals(REQUESTS, batch.finished);
        assertEquals(REQUESTS, batch.deliveries);
        assertTrue(batch.encodes >= 1 && batch.encodes <= REQUESTS);
        Set<String> ids = new HashSet<>();
        for (ImageWireframe frame : frames) {
            assertNotNull(frame);
            assertNotNull(frame.getResourceId());
            ids.add(frame.getResourceId());
        }
        return round + "," + REQUESTS + "," + batch.encodes + "," + batch.deliveries + "," +
                ids.size() + "," + elapsedNs + "," + (batch.submittedNs - batch.startNs) + "," +
                batch.mainCpuNs + "," + workerCpuNs + "," + batch.webpNs;
    }

    private static final class Batch implements AsyncJobStatusCallback {
        int started;
        int finished;
        int deliveries;
        int encodes;
        long startNs;
        long submittedNs;
        long finishedNs;
        long mainCpuNs;
        long webpNs;

        @Override public void jobStarted() { started++; }

        @Override public void jobFinished() {
            if (++finished == REQUESTS) finishedNs = SystemClock.elapsedRealtimeNanos();
        }
    }
}
