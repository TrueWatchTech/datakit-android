package com.ft.sdk.sessionreplay.internal.recorder.resources;

import android.graphics.Bitmap;
import android.os.Build;

import androidx.annotation.MainThread;

import com.ft.sdk.sessionreplay.internal.processor.RecordedQueuedItemContext;
import com.ft.sdk.sessionreplay.utils.InternalLogger;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Executor;

/**
 * One instance per recorder. Bitmap pixels are captured before returning. Drawables are
 * copied on a worker and can only join a request before that worker begins. Neither pixel
 * processing nor queue delivery nor user callbacks run under the admission lock.
 */
final class PendingImageRequests {
    private static final String TAG = "ReplayImage";
    private static final long MAX_BYTES = 64L * 1024 * 1024;
    private static final int MAX_KEYS = 512;
    private static final int MAX_REQUESTS = 128;
    private static final int MAX_WAITERS = 128;

    // Bound references retained after eviction separately from pixel capture and encoding.
    private static final int HITS_PER_SLICE = 32;
    private final Map<Request, Integer> deliveries = new HashMap<>();
    private int deliveryBytes;
    private HitBatch openBatch;
    private final Set<Request> active = new HashSet<>();
    private final Map<Object, Request> pending = new HashMap<>();
    private final Map<Object, String> published =
            new LinkedHashMap<Object, String>(16, 0.75f, true) {
                @Override protected boolean removeEldestEntry(Map.Entry<Object, String> entry) {
                    return size() > MAX_KEYS;
                }
            };
    private final ImageCaptureBudget budget;
    private final BitmapCachesManager cache;
    private final Executor executor;
    private final ResourceItemCreationHandler queue;
    private final ImageCompression compression;
    private final MD5HashGenerator generator;
    private final InternalLogger logger;
    private final Alpha8BitmapConverter converter;
    private final Alpha8ResourceCache alphaCache =
            new DefaultAlpha8ResourceCache(PendingImageRequests::alphaSignature);
    private boolean stopped;
    private volatile long epoch;

    // Do not sample ALPHA_8. A one-pixel change between sample points is a new image.
    // For large masks use only the version cache, keeping scratch space below conversion cost.
    private static Long alphaSignature(Bitmap bitmap) {
        if (bitmap.getByteCount() > 1024 * 1024) return null;
        ByteBuffer pixels = ByteBuffer.allocate(bitmap.getByteCount());
        bitmap.copyPixelsToBuffer(pixels);
        long signature = 0xcbf29ce484222325L;
        int width = bitmap.getWidth();
        int height = bitmap.getHeight();
        int stride = bitmap.getRowBytes();
        for (int y = 0; y < height; y++) {
            int start = y * stride;
            for (int i = start; i < start + width; i++) {
                signature = (signature ^ (pixels.get(i) & 0xff)) * 0x100000001b3L;
            }
        }
        return signature;
    }

    private byte[] lookup(String id) {
        byte[] bytes = id == null ? null : cache.getResourceData(id);
        return bytes == null || bytes.length == 0 ? null : bytes;
    }

    static long defaultBudget() {
        return Build.VERSION.SDK_INT < 26 ? Math.min(MAX_BYTES, Runtime.getRuntime().maxMemory() / 4) : MAX_BYTES;
    }

    PendingImageRequests(BitmapCachesManager cache, Executor executor, ResourceItemCreationHandler queue,
                          ImageCompression compression, MD5HashGenerator generator, InternalLogger logger,
                          long maxBytes) {
        this.cache = cache;
        this.executor = executor;
        this.queue = queue;
        this.compression = compression;
        this.generator = generator;
        this.logger = logger;
        budget = new ImageCaptureBudget(maxBytes);
        converter = new Alpha8BitmapConverter(logger);
    }

    @MainThread
    void resolve(Bitmap source, RecordedQueuedItemContext context, ResourceResolverCallback callback) {
        Waiter waiter = new Waiter(context, callback);
        if (source == null || source.isRecycled()) {
            fail(waiter);
            return;
        }
        BitmapRequest request = null;
        HitBatch submit = null;
        String reason = "Bitmap request or waiter limit reached";
        try {
            BitmapCaptureKey key = new BitmapCaptureKey(source);
            synchronized (this) {
                Request existing = pending.get(key);
                if (existing != null && existing.waiters.size() < MAX_WAITERS) {
                    existing.waiters.add(waiter);
                    return;
                }
                if (stopped) {
                    reason = "Bitmap recorder stopped";
                } else if (existing == null) {
                    String id = published.get(key);
                    byte[] cached = lookup(id);
                    if (cached != null && deliveries.size() < MAX_KEYS
                            && cached.length <= ResourcesLRUCache.MAX_CACHE_MEMORY_SIZE_BYTES - deliveryBytes) {
                        submit = enqueueHit(key, waiter, id, cached);
                        if (submit == null) return; // Already scheduled.
                    } else if (active.size() < MAX_REQUESTS) {
                        // A full delivery queue can still use the original bounded path.
                        long cost = cached == null ? BitmapCapture.estimateBytes(source) : 0;
                        if (budget.reserve(cost)) {
                            request = registerCapture(key, cost, waiter, id, cached);
                        } else {
                            reason = "Pending bitmap pixel budget exceeded";
                        }
                    }
                }
            }
        } catch (RuntimeException | OutOfMemoryError e) {
            reason = "Cannot inspect bitmap";
            request = null;
            logger.w(TAG, reason, e, true);
        }
        if (submit != null) {
            submit.schedule();
        } else if (request != null) {
            request.captureAndSchedule(source);
        } else {
            logger.w(TAG, reason, true);
            fail(waiter);
        }
    }

    // Both registration paths run under the admission lock. Roll back partial inserts
    // before notifying the caller, including when growing a collection fails.
    private HitBatch enqueueHit(BitmapCaptureKey key, Waiter waiter, String id, byte[] cached) {
        BitmapRequest hit = new BitmapRequest(key, 0, waiter, id, cached);
        HitBatch batch = openBatch == null ? new HitBatch() : openBatch;
        try {
            pending.put(key, hit);
            deliveries.put(hit, cached.length);
            batch.hits.add(hit);
        } catch (RuntimeException | OutOfMemoryError e) {
            deliveries.remove(hit);
            pending.remove(key);
            throw e;
        }
        deliveryBytes += cached.length;
        hit.queued = true;
        if (openBatch != null) return null;
        openBatch = batch;
        return batch;
    }

    private BitmapRequest registerCapture(BitmapCaptureKey key, long cost, Waiter waiter,
                                          String id, byte[] cached) {
        BitmapRequest request = null;
        try {
            request = new BitmapRequest(key, cost, waiter, id, cached);
            pending.put(key, request);
            active.add(request);
            return request;
        } catch (RuntimeException | OutOfMemoryError e) {
            pending.remove(key);
            active.remove(request);
            budget.release(cost, null);
            throw e;
        }
    }

    // Only the admission thread appends, until the worker detaches this batch under the lock.
    private final class HitBatch implements Runnable {
        final List<BitmapRequest> hits = new ArrayList<>();
        private int next;

        void schedule() {
            try {
                executor.execute(this);
            } catch (RuntimeException | OutOfMemoryError error) {
                logger.w(TAG, "Cannot schedule cached images", error);
                detach();
                while (next < hits.size()) hits.get(next++).finish(null, null, false, null);
            }
        }

        private void detach() {
            synchronized (PendingImageRequests.this) {
                if (openBatch == this) openBatch = null;
            }
        }

        @Override public void run() {
            detach();
            while (next < hits.size()) {
                hits.set(next++, null).run();
                if (next < hits.size() && next % HITS_PER_SLICE == 0) {
                    synchronized (PendingImageRequests.this) {
                        if (hits.get(next).startedAt != epoch) return;
                        if (active.isEmpty()) continue;
                    }
                    // Let already queued encoders make progress during a long scan.
                    schedule();
                    return;
                }
            }
        }
    }

    @MainThread
    void resolve(DrawableCapture capture, RecordedQueuedItemContext context, ResourceResolverCallback callback) {
        Waiter waiter = new Waiter(context, callback);
        DrawableCapture.Key key = capture.key;
        // This bounded walk can call application drawable methods. Never perform it under
        // the admission lock. Cache lookup and the decision to join remain atomic.
        List<Bitmap> held = key.detached ? capture.heldBitmaps() : null;
        DrawableRequest request = null;
        String id = null;
        byte[] data = null;
        long version;
        synchronized (this) {
            version = epoch;
            if (!stopped) {
                id = key.custom == null ? published.get(key) : cache.getFromResourceCache(key.custom);
                data = lookup(id);
                if (data == null) {
                    Request existing = pending.get(key);
                    if (existing != null && existing.waiters.size() < MAX_WAITERS) {
                        existing.waiters.add(waiter);
                        return;
                    }
                    if (existing == null && active.size() < MAX_REQUESTS
                            && (held == null || budget.retain(held))) {
                        request = new DrawableRequest(capture, waiter, held);
                        pending.put(key, request);
                        active.add(request);
                    }
                }
            }
        }
        if (data != null) {
            // Preserve the synchronous warm hit and the original routing context.
            deliver(waiter, version, id, data);
        } else if (request != null) {
            request.schedule();
        } else {
            logger.w(TAG, "Drawable capture stopped or over the pending image limit", true);
            fail(waiter);
        }
    }

    /** Do not call this for an ordinary pause: already accepted snapshots must drain. */
    void reset(boolean stop) {
        List<Request> cancelled;
        synchronized (this) {
            stopped |= stop;
            epoch++;
            published.clear();
            alphaCache.onLowMemory();
            cancelled = new ArrayList<>(active);
            cancelled.addAll(deliveries.keySet());
            active.clear();
            deliveries.clear();
            deliveryBytes = 0;
            openBatch = null;
            pending.clear();
        }
        for (Request request : cancelled) {
            request.cancel();
        }
    }

    synchronized long reservedBytes() {
        return budget.reservedBytes();
    }

    private void fail(Waiter waiter) {
        try {
            waiter.callback.onFailure();
        } catch (RuntimeException error) {
            logger.w(TAG, "Image failure callback threw", error);
        }
    }

    private void deliver(Waiter waiter, long version, String id, byte[] bytes) {
        if (version != epoch || id == null || bytes == null) {
            fail(waiter);
            return;
        }
        try {
            queue.queueItem(id, bytes, waiter.context);
        } catch (RuntimeException e) {
            logger.w(TAG, "Cannot enqueue image", e);
            fail(waiter);
            return;
        }
        try {
            waiter.callback.onSuccess(id);
        } catch (RuntimeException e) {
            logger.w(TAG, "Image completion callback threw", e);
        }
    }

    private static final class Waiter {
        final RecordedQueuedItemContext context;
        final ResourceResolverCallback callback;

        Waiter(RecordedQueuedItemContext context, ResourceResolverCallback callback) {
            this.context = context;
            this.callback = callback;
        }
    }

    private abstract class Request implements Runnable {
        final Object key;
        final long startedAt = epoch;
        final List<Waiter> waiters = new ArrayList<>();
        long cost;
        List<Bitmap> held;
        boolean queued;
        boolean released;

        Request(Object key, Waiter first) {
            this.key = key;
            waiters.add(first);
        }

        void schedule() {
            try {
                executor.execute(this);
            } catch (RuntimeException | OutOfMemoryError e) {
                logger.w(TAG, "Cannot schedule image", e);
                finish(null, null, false, null);
            }
        }

        void cancel() {
            synchronized (PendingImageRequests.this) {
                // A running capture/encoder owns its copy until it finishes.
                if (queued) release();
            }
            for (Waiter waiter : waiters) fail(waiter);
            waiters.clear();
        }

        abstract void discardInput();

        private void release() {
            if (released) return;
            released = true;
            queued = false;
            discardInput();
            budget.release(cost, held);
            held = null;
        }

        void finish(String id, byte[] bytes, boolean encoded, Alpha8CacheKey alphaKey) {
            synchronized (PendingImageRequests.this) {
                release();
                if (!active.remove(this)) {
                    Integer size = deliveries.remove(this);
                    if (size == null) return;
                    deliveryBytes -= size;
                }
                if (pending.get(key) == this) pending.remove(key);
                if (id != null && bytes != null) {
                    try {
                        if (encoded) cache.putResourceData(id, bytes);
                        String custom = key instanceof DrawableCapture.Key ? ((DrawableCapture.Key) key).custom : null;
                        if (custom == null) published.put(key, id);
                        else cache.putInResourceCache(custom, id);
                        if (alphaKey != null) alphaCache.put(alphaKey, id);
                    } catch (RuntimeException | OutOfMemoryError ignored) {
                        // Cache publication is optional. Deliver the already encoded bytes.
                    }
                }
            }
            for (Waiter waiter : waiters) deliver(waiter, startedAt, id, bytes);
        }
    }

    private final class DrawableRequest extends Request implements DrawableCapture.Result {
        private DrawableCapture capture;

        DrawableRequest(DrawableCapture capture, Waiter first, List<Bitmap> held) {
            super(capture.key, first);
            this.capture = capture;
            this.held = held;
            queued = true;
        }

        @Override void discardInput() {
            capture = null;
        }

        @Override public void run() {
            DrawableCapture input;
            synchronized (PendingImageRequests.this) {
                if (!queued || startedAt != epoch) return;
                queued = false;
                // The source may change during rendering. A later snapshot must read it again.
                pending.remove(key);
                input = capture;
                capture = null;
            }
            try {
                input.render(compression, this);
            } catch (RuntimeException | OutOfMemoryError error) {
                logger.w(TAG, "Cannot capture drawable", error, true);
                onFailure();
            }
        }

        @Override public boolean reserve(long bytes) {
            synchronized (PendingImageRequests.this) {
                if (startedAt != epoch || released || !budget.reserve(bytes)) return false;
                cost += bytes;
                return true;
            }
        }

        @Override public void onReady(Bitmap bitmap) {
            byte[] bytes = null;
            try {
                if (startedAt == epoch) bytes = compression.compressBitmap(bitmap);
            } catch (RuntimeException | OutOfMemoryError e) {
                logger.w(TAG, "Cannot encode drawable", e, true);
            } finally {
                try {
                    cache.putInBitmapPool(bitmap);
                } finally {
                    encoded(bytes);
                }
            }
        }

        @Override public void encoded(byte[] bytes) {
            String id = null;
            try {
                if (startedAt == epoch && bytes != null && bytes.length > 0) id = generator.generate(bytes);
            } finally {
                finish(id, bytes, true, null);
            }
        }

        @Override public void onFailure() {
            finish(null, null, false, null);
        }
    }

    private final class BitmapRequest extends Request {
        private String id;
        private byte[] data;
        private Bitmap queuedCopy;
        private boolean encodedHere;

        BitmapRequest(BitmapCaptureKey key, long cost, Waiter first, String id, byte[] data) {
            super(key, first);
            this.cost = cost;
            this.id = id;
            this.data = data;
        }

        @Override void discardInput() {
            if (queuedCopy != null) queuedCopy.recycle();
            queuedCopy = null;
            data = null;
        }

        void captureAndSchedule(Bitmap source) {
            BitmapCaptureKey version = (BitmapCaptureKey) key;
            Bitmap copy = null;
            boolean scheduled = false;
            try {
                if (data == null) {
                    if (!version.matches(source)) return;
                    copy = BitmapCapture.capture(source);
                    if (copy == null || !version.matches(source)) return;
                }
                synchronized (PendingImageRequests.this) {
                    if (startedAt != epoch) return;
                    queuedCopy = copy;
                    copy = null;
                    queued = true;
                }
                schedule();
                scheduled = true;
            } catch (RuntimeException | OutOfMemoryError e) {
                logger.w(TAG, "Cannot capture bitmap", e);
            } finally {
                if (copy != null) copy.recycle();
                if (!scheduled) finish(null, null, false, null);
            }
        }

        @Override public void run() {
            Bitmap copy;
            synchronized (PendingImageRequests.this) {
                if (!queued) return;
                queued = false;
                copy = queuedCopy;
                queuedCopy = null;
            }
            Alpha8CacheKey alphaKey = null;
            Bitmap converted = null;
            try {
                if (startedAt != epoch) return;
                if (copy != null) {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P && copy.getConfig() == Bitmap.Config.HARDWARE) {
                        converted = copy.copy(Bitmap.Config.ARGB_8888, false);
                        if (converted == null) return;
                    } else if (copy.getConfig() == Bitmap.Config.ALPHA_8) {
                        alphaKey = alphaCache.generateKey(copy);
                        id = alphaKey == null ? null : alphaCache.get(alphaKey);
                        data = lookup(id);
                        if (data != null) return;
                        converted = converter.convertAlpha8BitmapToArgb8888(copy);
                        if (converted == null) return;
                    }
                    byte[] encoded = compression.compressBitmap(converted != null ? converted : copy);
                    if (encoded == null || encoded.length == 0) return;
                    id = generator.generate(encoded);
                    data = encoded;
                    encodedHere = true;
                }
            } catch (RuntimeException | OutOfMemoryError e) {
                data = null;
                logger.w(TAG, "Cannot encode bitmap", e);
            } finally {
                if (converted != null) converted.recycle();
                if (copy != null) copy.recycle();
                finish(id, data, encodedHere, alphaKey);
            }
        }

    }
}
