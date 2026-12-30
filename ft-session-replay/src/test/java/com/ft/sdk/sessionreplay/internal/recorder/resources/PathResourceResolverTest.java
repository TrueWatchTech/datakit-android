package com.ft.sdk.sessionreplay.internal.recorder.resources;

import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Path;
import android.graphics.RectF;

import com.ft.sdk.sessionreplay.internal.async.RecordedDataQueueHandler;
import com.ft.sdk.sessionreplay.internal.async.ResourceRecordedDataQueueItem;
import com.ft.sdk.sessionreplay.internal.processor.RecordedQueuedItemContext;
import com.ft.sdk.sessionreplay.utils.InternalLogger;
import com.ft.sdk.sessionreplay.utils.NoOpInternalLogger;
import com.ft.sdk.sessionreplay.utils.PathUtils;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

@RunWith(RobolectricTestRunner.class)
@Config(manifest = Config.NONE, sdk = 28)
public class PathResourceResolverTest {

    private final InternalLogger logger = new NoOpInternalLogger();
    private final BitmapPool pool = new BitmapPool();
    private final ResourcesLRUCache payloads = new ResourcesLRUCache();
    private final BitmapCachesManager caches =
            new BitmapCachesManager(new ResourcesLRUCache(), payloads, pool, logger);
    private final RecordedQueuedItemContext context = new RecordedQueuedItemContext(1L, null);
    private final Path input = new Path();
    private final ManualExecutor worker = new ManualExecutor();
    private RecordedQueuedItemContext deliveredContext;
    private boolean failEncode;
    private int draws;
    private int encodes;
    private int deliveries;
    private final ResourceResolver resolver = new ResourceResolver(
            caches, worker, new PathUtils(logger, caches, null, null, null) {
                @Override
                public Bitmap convertPathToBitmap(Path path, int color, int width, int height, int stroke) {
                    draws++;
                    assertFalse(path.isEmpty());
                    path.reset();
                    // Robolectric's legacy Canvas does not rasterize paths. Simulate the drawn pixel.
                    Bitmap bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
                    bitmap.setPixel(0, 0, color);
                    return bitmap;
                }
            }, null, bitmap -> {
                encodes++;
                if (failEncode) throw new IllegalStateException("Failed to encode");
                return new byte[]{(byte) encodes};
            }, logger, new MD5HashGenerator(logger),
            new RecordedDataQueueHandler(null, null, null, null, null) {
                @Override
                public ResourceRecordedDataQueueItem addResourceItem(
                        String id, byte[] data, RecordedQueuedItemContext capturedContext) {
                    deliveries++;
                    deliveredContext = capturedContext;
                    assertSame(payloads.get(id), data);
                    return null;
                }
            }
    );

    public PathResourceResolverTest() {
        input.moveTo(1, 2);
        input.lineTo(5, 6);
    }

    @Test
    public void snapshotsBeforeDispatchAndDoesNotMutateUiPath() {
        Result first = submit(Color.BLACK, 8, 4, null, context);
        input.reset();
        input.moveTo(11, 12);
        input.lineTo(15, 16);
        worker.runNext();
        assertNotNull(first.id);
        RectF bounds = new RectF();
        input.computeBounds(bounds, true);
        assertEquals(new RectF(11, 12, 15, 16), bounds);
    }

    @Test
    public void hitsRequireSamePixelsDimensionsAndResidentPayloadAndKeepTheNewContext() {
        String first = capture(Color.BLACK, 8, 4, null, context);
        RecordedQueuedItemContext next = new RecordedQueuedItemContext(2L, null);
        assertEquals(first, capture(Color.BLACK, 8, 4, null, next));
        assertSame(next, deliveredContext);
        assertEquals(2, deliveries);
        assertEquals(1, encodes);

        assertNotEquals(first, capture(Color.RED, 8, 4, null, context));
        assertNotEquals(first, capture(Color.BLACK, 4, 8, null, context));
        assertEquals(3, encodes);

        payloads.clear();
        capture(Color.BLACK, 8, 4, null, next);
        assertEquals(4, encodes);
        assertEquals(5, deliveries);
    }

    @Test
    public void explicitKeyBypassesDrawingOnHit() {
        String first = capture(Color.BLACK, 8, 4, "custom", context);
        assertEquals(first, capture(Color.RED, 8, 4, "custom", context));
        assertEquals(1, draws);
        assertEquals(1, encodes);
        assertEquals(2, deliveries);
    }

    @Test
    public void rejectionAndEncoderExceptionCompleteExactlyOnce() {
        worker.reject = true;
        Result rejected = submit(Color.BLACK, 8, 4, null, context);
        assertEquals(1, rejected.calls);
        assertNull(rejected.id);

        worker.reject = false;
        failEncode = true;
        Result failed = submit(Color.BLACK, 8, 4, null, context);
        worker.runNext();
        assertEquals(1, failed.calls);
        assertNull(failed.id);
        assertEquals(0, deliveries);
        assertNotNull(pool.getBitmapByProperties(8, 4, Bitmap.Config.ARGB_8888));
    }

    @Test
    public void reusedCanvasClearsPreviousImageAndSurvivesTrimWhileBorrowed() {
        Bitmap bitmap = Bitmap.createBitmap(20, 20, Bitmap.Config.ARGB_8888);
        bitmap.setHasAlpha(false);
        bitmap.eraseColor(Color.RED);
        pool.put(bitmap);
        PathUtils paths = new PathUtils(logger, caches, null, null, null);
        Bitmap drawn = paths.convertPathToBitmap(input, Color.BLACK, 20, 20, 1);
        assertSame(bitmap, drawn);
        assertTrue(drawn.hasAlpha());
        assertEquals(Color.TRANSPARENT, drawn.getPixel(0, 19));

        pool.onLowMemory();
        assertFalse(drawn.isRecycled());
        assertNull(pool.getBitmapByProperties(20, 20, Bitmap.Config.ARGB_8888));
        pool.put(drawn);
        pool.clear();
        assertTrue(drawn.isRecycled());
    }

    private Result submit(int color, int width, int height, String key, RecordedQueuedItemContext capture) {
        Result result = new Result();
        resolver.resolveResourceIdFromPath(input, color, 1, width, height, key, capture, result);
        return result;
    }

    private String capture(int color, int width, int height, String key, RecordedQueuedItemContext capture) {
        Result result = submit(color, width, height, key, capture);
        worker.runNext();
        assertEquals(1, result.calls);
        assertNotNull(result.id);
        return result.id;
    }

    private static final class Result implements ResourceResolverCallback {
        int calls;
        String id;

        @Override
        public void onSuccess(String resourceId) {
            calls++;
            id = resourceId;
        }

        @Override
        public void onFailure() {
            calls++;
        }
    }

    private static final class ManualExecutor extends ThreadPoolExecutor {
        boolean reject;

        ManualExecutor() {
            super(1, 1, 0L, TimeUnit.MILLISECONDS, new LinkedBlockingQueue<>());
        }

        @Override
        public void execute(Runnable task) {
            if (reject) throw new RejectedExecutionException();
            getQueue().add(task);
        }

        void runNext() {
            getQueue().remove().run();
        }
    }
}
