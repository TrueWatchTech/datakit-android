package com.ft.sdk.sessionreplay.internal.recorder.resources;

import android.graphics.Bitmap;

import com.ft.sdk.sessionreplay.ImagePrivacy;
import com.ft.sdk.sessionreplay.internal.async.NoopDataQueueHandler;
import com.ft.sdk.sessionreplay.internal.async.ResourceRecordedDataQueueItem;
import com.ft.sdk.sessionreplay.internal.processor.RecordedQueuedItemContext;
import com.ft.sdk.sessionreplay.model.ImageWireframe;
import com.ft.sdk.sessionreplay.model.PlaceholderWireframe;
import com.ft.sdk.sessionreplay.utils.AsyncJobStatusCallback;
import com.ft.sdk.sessionreplay.utils.GlobalBounds;
import com.ft.sdk.sessionreplay.utils.NoOpInternalLogger;
import com.ft.sdk.sessionreplay.utils.SessionReplayRumContext;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.FutureTask;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 28, manifest = Config.NONE)
public class WarmBatchTest {
    private final ArrayDeque<Runnable> jobs = new ArrayDeque<>();
    private final List<RecordedQueuedItemContext> routes = new ArrayList<>();
    private final List<Bitmap> refs = new ArrayList<>();
    private final NoOpInternalLogger log = new NoOpInternalLogger();
    private final ResourcesLRUCache bytes = new ResourcesLRUCache();
    private final Result res = new Result();
    private int encodes;
    private int encodedSize = 1;
    private boolean reject, failNext;
    private Runnable afterDelivery;
    private final PendingImageRequests q = new PendingImageRequests(
        new BitmapCachesManager(new ResourcesLRUCache(), bytes, null, log),
        job -> {
            if (reject) throw new RejectedExecutionException();
            jobs.add(job);
        }, new ResourceItemCreationHandler(new NoopDataQueueHandler() {
            @Override public ResourceRecordedDataQueueItem addResourceItem(
                    String id, byte[] data, RecordedQueuedItemContext context) {
                if (failNext) { failNext = false; throw new IllegalStateException(); }
                assertEquals(new MD5HashGenerator(log).generate(data), id);
                routes.add(context);
                if (afterDelivery != null) afterDelivery.run();
                return null;
            }
        }), b -> {
            encodes++;
            byte[] data = new byte[encodedSize];
            data[0] = (byte) b.getPixel(0, 0);
            return data;
        },
        new MD5HashGenerator(log), log, PendingImageRequests.defaultBudget());

    private static class Result implements ResourceResolverCallback {
        int success, failure;
        public void onSuccess(String id) { assertNotNull(id); success++; }
        public void onFailure() { failure++; }
    }
    private Bitmap image() {
        Bitmap b = Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888);
        b.setPixel(0, 0, 0xff000000 | refs.size());
        refs.add(b);
        return b;
    }
    private Bitmap warmed() {
        Bitmap b = image();
        Result start = new Result();
        q.resolve(b, null, start);
        drain();
        assertEquals(1, start.success);
        routes.clear();
        return b;
    }
    private RecordedQueuedItemContext route(String space) {
        SessionReplayRumContext rum = new SessionReplayRumContext("app", "session", "view");
        if (space != null) rum.getGlobalContext().put("wgt_id", space);
        return new RecordedQueuedItemContext(123L, rum);
    }
    private void drain() { while (!jobs.isEmpty()) jobs.remove().run(); }

    @Test public void helperPopulatesEveryWarmFrameAndKeepsMaskedImagesOutOfTheQueue() {
        ThreadPoolExecutor worker = new ThreadPoolExecutor(1, 1, 0L, TimeUnit.MILLISECONDS,
                new LinkedBlockingQueue<>()) {
            @Override public void execute(Runnable job) { jobs.add(job); }
        };
        ResourceResolver resolver = new ResourceResolver(
                new BitmapCachesManager(new ResourcesLRUCache(), null, log), worker, null, null,
                bitmap -> { encodes++; return new byte[]{(byte) bitmap.getPixel(0, 0)}; },
                log, new MD5HashGenerator(log), new NoopDataQueueHandler());
        DefaultImageWireframeHelper helper = new DefaultImageWireframeHelper(log, resolver, null, null, null);
        int[] pending = {0};
        AsyncJobStatusCallback status = new AsyncJobStatusCallback() {
            @Override public void jobStarted() { pending[0]++; }
            @Override public void jobFinished() { pending[0]--; }
        };
        GlobalBounds bounds = new GlobalBounds(0, 0, 8, 8);
        List<String> expected = new ArrayList<>();
        List<ImageWireframe> frames = new ArrayList<>();
        for (int i = 0; i < 160; i++) {
            ImageWireframe frame = (ImageWireframe) helper.createImageWireframeByBitmap(
                    i, bounds, image(), 1f, false, ImagePrivacy.MASK_NONE, status, null, null, null);
            drain();
            assertNotNull(frame.getResourceId());
            expected.add(frame.getResourceId());
        }
        assertTrue(helper.createImageWireframeByBitmap(0, bounds, refs.get(0), 1f, false,
                ImagePrivacy.MASK_ALL, status, null, null, null) instanceof PlaceholderWireframe);
        assertTrue(jobs.isEmpty());
        for (int i = 0; i < refs.size(); i++) {
            frames.add((ImageWireframe) helper.createImageWireframeByBitmap(
                    i, bounds, refs.get(i), 1f, false, ImagePrivacy.MASK_NONE, status, null, null, null));
        }
        assertEquals(160, pending[0]);
        assertEquals(1, jobs.size());
        drain();
        assertEquals(0, pending[0]);
        assertEquals(160, encodes);
        for (int i = 0; i < frames.size(); i++) {
            assertFalse(frames.get(i).getEmpty());
            assertEquals(expected.get(i), frames.get(i).getResourceId());
        }
    }

    @Test public void oneAsyncBatchPreservesAllDestinationsAndLeavesColdSlotsFree() {
        List<Bitmap> hot = new ArrayList<>();
        for (int i = 0; i < 160; i++) hot.add(warmed());
        RecordedQueuedItemContext main = route(null), a = route("one"), b = route("two");
        for (Bitmap bitmap : hot) q.resolve(bitmap, main, res);
        q.resolve(hot.get(0), a, res);
        q.resolve(hot.get(0), b, res);
        assertEquals(1, jobs.size());
        assertEquals(0, routes.size());
        assertEquals(0, res.success + res.failure);
        assertEquals(0, q.reservedBytes());
        Result cold = new Result();
        for (int i = 0; i < 129; i++) q.resolve(image(), main, cold);
        assertEquals(129, jobs.size());
        assertEquals(1, cold.failure);
        assertEquals(128 * 256L, q.reservedBytes());
        jobs.remove().run();
        assertEquals(160, encodes);
        assertTrue(res.success > 0 && res.success < 162);
        jobs.remove().run();
        assertEquals(1, cold.success);
        drain();
        assertEquals(162, res.success);
        assertEquals(0, res.failure);
        assertEquals(162 + 128, routes.size());
        assertEquals(160 + 128, Collections.frequency(routes, main));
        assertSame(a, routes.get(1));
        assertSame(b, routes.get(2));
        assertEquals(128, cold.success);
        assertEquals(0, q.reservedBytes());
    }
    @Test public void resetAndStopFailQueuedHitsOnceAcrossBatches() {
        Bitmap b = warmed();
        q.resolve(b, route(null), res);
        q.resolve(b, route("one"), res);
        q.reset(false);
        assertEquals(2, res.failure);
        q.resolve(b, route(null), res);
        drain();
        assertEquals(1, res.success);
        assertEquals(2, encodes);
        q.resolve(b, route("two"), res);
        q.reset(true);
        q.resolve(b, route("two"), res);
        drain();
        assertEquals(4, res.failure);
        assertEquals(1, routes.size());
    }
    @Test public void clearWhileDrainingDropsRemainingHits() {
        Bitmap a = warmed(), b = warmed();
        q.resolve(a, null, res);
        q.resolve(b, null, res);
        afterDelivery = () -> q.reset(false);
        drain();
        assertEquals(1, routes.size());
        assertEquals(1, res.success);
        assertEquals(1, res.failure);
        assertEquals(0, q.reservedBytes());
    }
    @Test public void workerAndRouteRejectionsRecoverIndependently() {
        Bitmap b = warmed();
        reject = true;
        q.resolve(b, null, res);
        assertEquals(1, res.failure);
        reject = false;
        failNext = true;
        q.resolve(b, route("one"), res);
        q.resolve(b, route("two"), res);
        drain();
        assertEquals(2, res.failure);
        assertEquals(1, res.success);
        assertEquals(1, encodes);
        assertEquals(1, routes.size());
    }
    @Test public void hitWaitersStayBoundedAndByteEvictionRequiresRecapture() {
        Bitmap b = warmed();
        for (int i = 0; i < 130; i++) q.resolve(b, null, res);
        assertEquals(2, res.failure);
        drain();
        assertEquals(128, res.success);
        assertEquals(1, encodes);
        bytes.clear();
        q.resolve(b, null, res);
        assertEquals(256, q.reservedBytes());
        drain();
        assertEquals(2, encodes);
        assertEquals(129, res.success);
    }
    @Test public void fullColdQueueAcceptsOnlyGenuineHits() {
        Bitmap a = warmed(), b = warmed();
        for (int i = 0; i < 128; i++) q.resolve(image(), null, new Result());
        q.resolve(a, null, res);
        bytes.clear();
        q.resolve(b, null, res);
        assertEquals(1, res.failure);
        assertEquals(0, res.success);
        drain();
        assertEquals(1, res.success);
        assertEquals(1, res.failure);
        assertEquals(130, encodes);
        assertEquals(0, q.reservedBytes());
    }

    @Test public void fullByteAllowanceFallsBackToOrdinarySlotsAndReleasesAfterReset() {
        encodedSize = 1024 * 1024;
        List<Bitmap> hot = new ArrayList<>();
        // Same compressed data, distinct bitmap versions. Each retained reference is charged.
        for (int i = 0; i < 5; i++) {
            Bitmap b = image();
            b.eraseColor(0xff000000);
            q.resolve(b, null, new Result());
            drain();
            hot.add(b);
        }
        for (Bitmap b : hot) q.resolve(b, null, res);
        assertEquals(2, jobs.size());
        assertEquals(0, q.reservedBytes());
        q.reset(false);
        drain();
        assertEquals(5, res.failure);
        q.resolve(hot.get(0), null, res);
        drain();
        q.resolve(hot.get(0), null, res);
        q.resolve(image(), null, res);
        drain();
        assertEquals(3, res.success);
        assertEquals(7, encodes);
    }

    @Test public void keyLimitCountsDetachedHitsUntilFinished() {
        List<Bitmap> hot = new ArrayList<>();
        for (int i = 0; i < 512; i++) hot.add(warmed());
        for (Bitmap b : hot) q.resolve(b, null, res);
        assertEquals(1, jobs.size());
        Bitmap next = image();
        q.resolve(next, null, res);
        jobs.removeLast().run();
        q.resolve(next, null, res);
        assertEquals(2, jobs.size());
        drain();
        assertEquals(514, res.success);
        assertEquals(0, res.failure);
        assertEquals(513, encodes);
    }

    @Test public void rejectedContinuationFinishesEveryWaiterOnce() {
        List<Bitmap> hot = new ArrayList<>();
        for (int i = 0; i < 64; i++) hot.add(warmed());
        for (Bitmap b : hot) q.resolve(b, null, res);
        q.resolve(image(), null, new Result());
        reject = true;
        drain();
        assertTrue(res.success > 0 && res.failure > 0);
        assertEquals(64, res.success + res.failure);
        reject = false;
        for (Bitmap b : hot) q.resolve(b, null, res);
        drain();
        assertEquals(128, res.success + res.failure);
        assertEquals(65, encodes);
    }

    @Test public void resetCanCompleteWhileDeliveryIsBlockedAndCannotCancelNewGeneration() throws Exception {
        Bitmap first = warmed(), second = warmed();
        Result old = new Result();
        Result fresh = new Result();
        CountDownLatch blocked = new CountDownLatch(1);
        CountDownLatch resume = new CountDownLatch(1);
        afterDelivery = () -> {
            assertFalse(Thread.holdsLock(q));
            blocked.countDown();
            try {
                assertTrue(resume.await(5, TimeUnit.SECONDS));
            } catch (InterruptedException e) {
                throw new AssertionError(e);
            }
        };
        q.resolve(first, null, old);
        q.resolve(second, null, old);
        FutureTask<Void> worker = new FutureTask<>(jobs.remove(), null);
        new Thread(worker, "cached-image-delivery-test").start();
        try {
            assertTrue(blocked.await(5, TimeUnit.SECONDS));
            q.reset(false);
            q.resolve(second, null, fresh);
        } finally {
            resume.countDown();
            worker.get(5, TimeUnit.SECONDS);
        }
        afterDelivery = null;
        drain();
        assertEquals(1, old.success);
        assertEquals(1, old.failure);
        assertEquals(1, fresh.success);
        assertEquals(0, fresh.failure);
        assertEquals(3, encodes);
        assertEquals(0, q.reservedBytes());
    }
}
