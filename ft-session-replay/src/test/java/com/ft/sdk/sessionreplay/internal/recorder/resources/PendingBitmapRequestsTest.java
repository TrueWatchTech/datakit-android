package com.ft.sdk.sessionreplay.internal.recorder.resources;

import android.graphics.Bitmap;

import com.ft.sdk.sessionreplay.internal.async.NoopDataQueueHandler;
import com.ft.sdk.sessionreplay.internal.async.ResourceRecordedDataQueueItem;
import com.ft.sdk.sessionreplay.internal.processor.RecordedQueuedItemContext;
import com.ft.sdk.sessionreplay.utils.NoOpInternalLogger;
import com.ft.sdk.sessionreplay.utils.SessionReplayRumContext;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.RejectedExecutionException;

import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 28, manifest = Config.NONE)
public class PendingBitmapRequestsTest {
    private final NoOpInternalLogger logger = new NoOpInternalLogger();
    private final ArrayDeque<Runnable> tasks = new ArrayDeque<>();
    private final List<RecordedQueuedItemContext> destinations = new ArrayList<>();
    private final List<Bitmap> encoded = new ArrayList<>();
    private final ResourcesLRUCache bytes = new ResourcesLRUCache();
    private final BitmapCachesManager cache = new BitmapCachesManager(new ResourcesLRUCache(), bytes, null, logger);
    private boolean reject;
    private boolean failDelivery;
    private Runnable duringEncode;
    private final ResourceItemCreationHandler queue = new ResourceItemCreationHandler(new NoopDataQueueHandler() {
        @Override public ResourceRecordedDataQueueItem addResourceItem(
                String id, byte[] data, RecordedQueuedItemContext context) {
            if (failDelivery) {
                failDelivery = false;
                throw new IllegalStateException("one destination unavailable");
            }
            destinations.add(context);
            return null;
        }
    });

    private final PendingImageRequests requests = new PendingImageRequests(cache, task -> {
        if (reject) throw new RejectedExecutionException();
        tasks.add(task);
    }, queue, bitmap -> {
        encoded.add(bitmap);
        if (duringEncode != null) duringEncode.run();
        return new byte[]{42};
    }, new MD5HashGenerator(logger), logger, 256);

    private final Bitmap source = Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888);

    @Test public void blockedEncodingJoinsAndDeliversEachOriginalContextAndThenHitsCache() {
        Result result = new Result();
        RecordedQueuedItemContext main = context(null);
        RecordedQueuedItemContext first = context("one");
        RecordedQueuedItemContext second = context("two");
        requests.resolve(source, main, result);
        requests.resolve(source, first, result);
        duringEncode = () -> requests.resolve(source, second, result);
        assertEquals(1, tasks.size());
        assertEquals(256, requests.reservedBytes());
        tasks.remove().run();
        assertEquals(Arrays.asList(main, first, second), destinations);
        assertEquals(0, requests.reservedBytes());
        assertEquals(1, encoded.size());
        assertNotSame(source, encoded.get(0));
        assertTrue(encoded.get(0).isRecycled());
        assertFalse(source.isRecycled());
        requests.resolve(source, first, result);
        assertEquals(0, requests.reservedBytes());
        tasks.remove().run();
        assertEquals(1, encoded.size());
        assertEquals(4, result.success);
        assertEquals(0, result.failure);
        assertSame(first, destinations.get(3));
    }

    @Test public void evictionOfResourceBytesForcesNewCaptureAndNewInstanceDoesNotAlias() {
        Result result = new Result();
        requests.resolve(source, null, result);
        tasks.remove().run();
        bytes.clear();
        requests.resolve(source, null, result);
        assertEquals(256, requests.reservedBytes());
        tasks.remove().run();
        requests.resolve(Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888), null, result);
        tasks.remove().run();
        assertEquals(3, encoded.size());
        assertEquals(3, result.success);
    }

    @Test public void rejectsOverBudgetIncludingFirstRequestAndRecoversAfterRelease() {
        Result result = new Result();
        requests.resolve(Bitmap.createBitmap(9, 8, Bitmap.Config.ARGB_8888), null, result);
        assertTrue(tasks.isEmpty());
        requests.resolve(source, null, result);
        Bitmap other = Bitmap.createBitmap(2, 2, Bitmap.Config.ARGB_8888);
        requests.resolve(other, null, result);
        assertEquals(2, result.failure);
        assertEquals(256, requests.reservedBytes());
        tasks.remove().run();
        requests.resolve(other, null, result);
        tasks.remove().run();
        assertEquals(2, result.success);
        assertEquals(0, requests.reservedBytes());
    }

    @Test public void callbackLimitOnlyRejectsExcessWaiters() {
        Result result = new Result();
        for (int i = 0; i < 130; i++) requests.resolve(source, null, result);
        assertEquals(2, result.failure);
        tasks.remove().run();
        assertEquals(128, result.success);
        assertEquals(1, encoded.size());
        assertEquals(0, requests.reservedBytes());
    }

    @Test public void rejectionEncoderAndDeliveryExceptionsDoNotStrandWaiters() {
        Result result = new Result();
        reject = true;
        requests.resolve(source, null, result);
        assertEquals(0, requests.reservedBytes());
        reject = false;
        duringEncode = () -> { throw new IllegalArgumentException("test"); };
        requests.resolve(source, null, result);
        requests.resolve(source, null, result);
        tasks.remove().run();
        assertEquals(3, result.failure);
        assertEquals(0, requests.reservedBytes());
        duringEncode = null;
        failDelivery = true;
        requests.resolve(source, null, result);
        requests.resolve(source, null, result);
        tasks.remove().run();
        assertEquals(4, result.failure);
        assertEquals(1, result.success);
        assertEquals(0, requests.reservedBytes());
    }

    @Test public void clearDuringEncodingRetiresOldResultAndAllowsRecapture() {
        Result result = new Result();
        duringEncode = () -> {
            requests.reset(false);
            assertEquals(256, requests.reservedBytes());
        };
        requests.resolve(source, null, result);
        tasks.remove().run();
        assertEquals(0, requests.reservedBytes());
        assertEquals(1, result.failure);
        assertTrue(destinations.isEmpty());
        duringEncode = null;
        requests.resolve(source, null, result);
        tasks.remove().run();
        assertEquals(2, encoded.size());
        assertEquals(1, result.success);
    }

    @Test public void stopDrainsQueuedCallbacksExactlyOnceAndNeverRecyclesTheSource() {
        Result result = new Result();
        requests.resolve(source, null, result);
        requests.resolve(source, null, result);
        requests.reset(true);
        assertEquals(0, requests.reservedBytes());
        requests.resolve(source, null, result);
        tasks.remove().run();
        assertEquals(3, result.failure);
        assertTrue(encoded.isEmpty());
        assertFalse(source.isRecycled());
        assertTrue(destinations.isEmpty());
    }

    private RecordedQueuedItemContext context(String destination) {
        SessionReplayRumContext rum = new SessionReplayRumContext("app", "session", "view");
        if (destination != null) rum.getGlobalContext().put("wgt_id", destination);
        return new RecordedQueuedItemContext(123L, rum);
    }

    private static class Result implements ResourceResolverCallback {
        int success;
        int failure;
        @Override public void onSuccess(String id) { success++; }
        @Override public void onFailure() { failure++; }
    }
}
