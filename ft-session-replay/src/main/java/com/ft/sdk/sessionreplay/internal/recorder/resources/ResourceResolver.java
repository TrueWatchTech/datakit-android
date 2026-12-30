package com.ft.sdk.sessionreplay.internal.recorder.resources;

import static com.ft.sdk.sessionreplay.utils.DrawableUtils.MAX_BITMAP_SIZE_BYTES_WITH_RESOURCE_ENDPOINT;

import android.content.Context;
import android.content.res.Resources;
import android.graphics.Bitmap;
import android.graphics.Path;
import android.graphics.drawable.Drawable;
import android.util.DisplayMetrics;

import androidx.annotation.MainThread;
import androidx.annotation.WorkerThread;

import com.ft.sdk.sessionreplay.internal.async.DataQueueHandler;
import com.ft.sdk.sessionreplay.internal.async.RecordedDataQueueHandler;
import com.ft.sdk.sessionreplay.internal.processor.RecordedQueuedItemContext;
import com.ft.sdk.sessionreplay.resources.DrawableCopier;
import com.ft.sdk.sessionreplay.utils.DrawableUtils;
import com.ft.sdk.sessionreplay.utils.InternalLogger;
import com.ft.sdk.sessionreplay.utils.PathUtils;

import java.nio.ByteBuffer;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.LinkedBlockingDeque;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

public class ResourceResolver {
    private final BitmapCachesManager bitmapCachesManager;
    private final ExecutorService threadPoolExecutor;
    private final DrawableUtils drawableUtils;
    private final PathUtils pathUtils;
    private final ImageCompression webPImageCompression;
    private final InternalLogger logger;
    private final MD5HashGenerator md5HashGenerator;
    private final ResourceItemCreationHandler resourceItemCreationHandler;
    private final PendingImageRequests imageRequests;

    public ResourceResolver(
            BitmapCachesManager bitmapCachesManager,
            ExecutorService threadPoolExecutor,
            PathUtils pathUtils,
            DrawableUtils drawableUtils,
            ImageCompression webPImageCompression,
            InternalLogger logger,
            MD5HashGenerator md5HashGenerator,
            DataQueueHandler recordedDataQueueHandler) {
        this.bitmapCachesManager = bitmapCachesManager;
        this.threadPoolExecutor = threadPoolExecutor != null ? threadPoolExecutor : THREADPOOL_EXECUTOR;
        this.drawableUtils = drawableUtils;
        this.pathUtils = pathUtils;
        this.webPImageCompression = webPImageCompression;
        this.logger = logger;
        this.md5HashGenerator = md5HashGenerator;
        this.resourceItemCreationHandler = new ResourceItemCreationHandler(recordedDataQueueHandler);
        this.imageRequests = new PendingImageRequests(bitmapCachesManager, this.threadPoolExecutor,
                resourceItemCreationHandler, webPImageCompression, md5HashGenerator, logger,
                PendingImageRequests.defaultBudget());
        if (recordedDataQueueHandler instanceof RecordedDataQueueHandler) {
            ((RecordedDataQueueHandler) recordedDataQueueHandler).registerBitmapCleanup(
                    () -> imageRequests.reset(false), () -> imageRequests.reset(true));
        }
    }

    @WorkerThread
    private void resolvePathHash(byte[] bytes, String key, ResolveResourceCallback callback) {
        String id = bytes == null || bytes.length == 0 ? null : md5HashGenerator.generate(bytes);
        if (id == null) {
            callback.onFailed();
            return;
        }
        bitmapCachesManager.putResourceData(id, bytes);
        if (key != null) bitmapCachesManager.putInResourceCache(key, id);
        callback.onResolved(id, bytes);
    }

    @MainThread
    void resolveResourceIdFromBitmap(Bitmap bitmap, ResourceResolverCallback resourceResolverCallback) {
        resolveResourceIdFromBitmap(bitmap, null, resourceResolverCallback);
    }

    @MainThread
    void resolveResourceIdFromBitmap(Bitmap bitmap,
                                     RecordedQueuedItemContext recordedQueuedItemContext,
                                     ResourceResolverCallback resourceResolverCallback) {
        imageRequests.resolve(bitmap, recordedQueuedItemContext, resourceResolverCallback);
    }

    @MainThread
    void resolveResourceIdFromDrawable(
            Resources resources,
            Context applicationContext,
            DisplayMetrics displayMetrics,
            Drawable originalDrawable,
            DrawableCopier drawableCopier,
            int drawableWidth,
            int drawableHeight,
            String customResourceIdCacheKey,
            ResourceResolverCallback resourceResolverCallback
    ) {
        resolveResourceIdFromDrawable(
                resources,
                applicationContext,
                displayMetrics,
                originalDrawable,
                drawableCopier,
                drawableWidth,
                drawableHeight,
                customResourceIdCacheKey,
                null,
                resourceResolverCallback
        );
    }

    @MainThread
    void resolveResourceIdFromDrawable(
            Resources resources,
            Context applicationContext,
            DisplayMetrics displayMetrics,
            Drawable originalDrawable,
            DrawableCopier drawableCopier,
            int drawableWidth,
            int drawableHeight,
            String customResourceIdCacheKey,
            RecordedQueuedItemContext recordedQueuedItemContext,
            ResourceResolverCallback resourceResolverCallback
    ) {
        try {
            bitmapCachesManager.registerCallbacks(applicationContext);
            DrawableCapture capture = new DrawableCapture(originalDrawable, resources, displayMetrics,
                    drawableCopier, drawableWidth, drawableHeight, customResourceIdCacheKey, drawableUtils);
            imageRequests.resolve(capture, recordedQueuedItemContext, resourceResolverCallback);
        } catch (RuntimeException | OutOfMemoryError e) {
            logger.w(RESOURCE_RESOLVER_ALIAS, "Cannot inspect drawable", e, true);
            resourceResolverCallback.onFailure();
        }
    }

    @MainThread
    void resolveResourceIdFromPath(
            Path path,
            Integer strokeColor,
            Integer strokeWidth,
            Integer desiredWidth,
            Integer desiredHeight,
            String customResourceIdCacheKey,
            ResourceResolverCallback resourceResolverCallback
    ) {
        resolveResourceIdFromPath(
                path,
                strokeColor,
                strokeWidth,
                desiredWidth,
                desiredHeight,
                customResourceIdCacheKey,
                null,
                resourceResolverCallback
        );
    }

    @MainThread
    void resolveResourceIdFromPath(
            Path path,
            Integer strokeColor,
            Integer strokeWidth,
            Integer desiredWidth,
            Integer desiredHeight,
            String customResourceIdCacheKey,
            RecordedQueuedItemContext recordedQueuedItemContext,
            ResourceResolverCallback resourceResolverCallback
    ) {
        PathResult result = new PathResult(recordedQueuedItemContext, resourceResolverCallback);
        try {
            // Compose rewrites its drawing cache on each frame. Only transform our own snapshot.
            Path snapshot = new Path(path);
            threadPoolExecutor.execute(() -> {
                try {
                    if (customResourceIdCacheKey != null && result.useCached(customResourceIdCacheKey)) {
                        return;
                    }

                    Bitmap bitmap = pathUtils.convertPathToBitmap(
                            snapshot, strokeColor, desiredWidth, desiredHeight, strokeWidth
                    );
                    if (bitmap == null) return;
                    try {
                        String key = customResourceIdCacheKey;
                        if (key == null) {
                            key = generatePathPixelsKey(bitmap);
                            if (key != null && result.useCached(key)) return;
                        }
                        // Return the bitmap in finally for hits and failed encodes as well.
                        resolvePathHash(webPImageCompression.compressBitmap(bitmap), key, result);
                    } finally {
                        bitmapCachesManager.putInBitmapPool(bitmap);
                    }
                } catch (RuntimeException | OutOfMemoryError e) {
                    logger.e(RESOURCE_RESOLVER_ALIAS, "Failed to resolve path", e);
                } finally {
                    result.finish();
                }
            });
        } catch (RuntimeException | OutOfMemoryError e) {
            // Includes executor rejection. The helper has already started an asynchronous job.
            result.finish();
            logger.e(RESOURCE_RESOLVER_ALIAS, "Failed to schedule path capture", e);
        }
    }

    @WorkerThread
    private String generatePathPixelsKey(Bitmap bitmap) {
        // Include antialiasing, animation state, stroke and color. A custom mapper may supply
        // an oversized canvas; keep encoding it without allocating a second full-size buffer.
        int size = bitmap.getByteCount();
        if (size <= 0 || size > MAX_BITMAP_SIZE_BYTES_WITH_RESOURCE_ENDPOINT) return null;
        ByteBuffer pixels = ByteBuffer.allocate(size);
        bitmap.copyPixelsToBuffer(pixels);
        String hash = md5HashGenerator.generate(pixels.array());
        return hash == null ? null : "path:" + bitmap.getWidth() + "x" + bitmap.getHeight() + ":" + hash;
    }

    private final class PathResult implements ResolveResourceCallback {
        private final RecordedQueuedItemContext context;
        private ResourceResolverCallback callback;
        private String id;

        PathResult(RecordedQueuedItemContext context, ResourceResolverCallback callback) {
            this.context = context;
            this.callback = callback;
        }

        boolean useCached(String key) {
            String cachedId = bitmapCachesManager.getFromResourceCache(key);
            if (cachedId == null || !queueCachedResource(cachedId, context)) return false;
            id = cachedId;
            return true;
        }

        @Override
        public void onResolved(String resourceId, byte[] data) {
            resourceItemCreationHandler.queueItem(resourceId, data, context);
            id = resourceId;
        }

        @Override
        public void onFailed() {
            // A missing ID is reported by finish(), after the bitmap has been returned.
        }

        void finish() {
            ResourceResolverCallback target = callback;
            if (target == null) return;
            callback = null;
            if (id == null) {
                target.onFailure();
            } else {
                target.onSuccess(id);
            }
        }
    }

    private boolean queueCachedResource(String resourceId,
                                        RecordedQueuedItemContext recordedQueuedItemContext) {
        byte[] resourceData = bitmapCachesManager.getResourceData(resourceId);
        if (resourceData == null || resourceData.length == 0) {
            return false;
        }
        resourceItemCreationHandler.queueItem(
                resourceId,
                resourceData,
                recordedQueuedItemContext
        );
        return true;
    }

    public interface BitmapCreationCallback {
        @WorkerThread
        void onReady(Bitmap bitmap);

        @WorkerThread
        void onFailure();
    }

    private static final long THREAD_POOL_MAX_KEEP_ALIVE_MS = 5000L;
    private static final int CORE_DEFAULT_POOL_SIZE = 1;
    private static final int MAX_THREAD_COUNT = 10;
    private static final String RESOURCE_RESOLVER_ALIAS = "resolveResourceId";
    private static final ExecutorService THREADPOOL_EXECUTOR = new ThreadPoolExecutor(
            CORE_DEFAULT_POOL_SIZE,
            MAX_THREAD_COUNT,
            THREAD_POOL_MAX_KEEP_ALIVE_MS,
            TimeUnit.MILLISECONDS,
            new LinkedBlockingDeque<>()
    );
}
