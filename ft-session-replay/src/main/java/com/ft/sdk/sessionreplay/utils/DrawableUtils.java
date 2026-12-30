package com.ft.sdk.sessionreplay.utils;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.PorterDuff;
import android.graphics.drawable.Drawable;
import android.util.DisplayMetrics;

import androidx.annotation.WorkerThread;

import com.ft.sdk.sessionreplay.internal.recorder.resources.BitmapCachesManager;
import com.ft.sdk.sessionreplay.internal.recorder.resources.ResourceResolver;
import com.ft.sdk.sessionreplay.internal.wrappers.BitmapWrapper;
import com.ft.sdk.sessionreplay.internal.wrappers.CanvasWrapper;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.RejectedExecutionException;

public class DrawableUtils {

    private static final String TAG = "DrawableUtils";
    private final InternalLogger internalLogger;
    private final BitmapCachesManager bitmapCachesManager;
    private final ExecutorService executorService;
    private final BitmapWrapper bitmapWrapper;
    private final CanvasWrapper canvasWrapper;

    public DrawableUtils(
            InternalLogger internalLogger,
            BitmapCachesManager bitmapCachesManager,
            ExecutorService executorService
    ) {
        this.internalLogger = internalLogger;
        this.bitmapCachesManager = bitmapCachesManager;
        this.executorService = executorService;
        this.bitmapWrapper = new BitmapWrapper(internalLogger);
        this.canvasWrapper = new CanvasWrapper(internalLogger);
    }

    /**
     * This method attempts to create a bitmap from a drawable, such that the bitmap file size will
     * be equal or less than a given size. It does so by modifying the dimensions of the
     * bitmap, since the file size of a bitmap can be known by the formula width * height * color depth.
     */
    @WorkerThread
    public void createBitmapOfApproxSizeFromDrawable(
            Drawable drawable,
            int drawableWidth,
            int drawableHeight,
            DisplayMetrics displayMetrics,
            int requestedSizeInBytes,
            Bitmap.Config config,
            ResourceResolver.BitmapCreationCallback bitmapCreationCallback
    ) {
        try {
            executorService.execute(() -> {
                Bitmap bitmap = null;
                boolean drawn = false;
                try {
                    int[] size = getScaledWidthAndHeight(drawableWidth, drawableHeight, requestedSizeInBytes);
                    bitmap = getBitmapBySize(displayMetrics, size[0], size[1], config);
                    if (bitmap != null) {
                        bitmap.setHasAlpha(true);
                        Canvas canvas = canvasWrapper.createCanvas(bitmap);
                        if (canvas != null) {
                            canvas.drawColor(Color.TRANSPARENT, PorterDuff.Mode.CLEAR);
                            drawable.setBounds(0, 0, canvas.getWidth(), canvas.getHeight());
                            drawable.draw(canvas);
                            drawn = true;
                        }
                    }
                } catch (RuntimeException | OutOfMemoryError error) {
                    internalLogger.w(TAG, "Cannot draw replay image", error, true);
                }
                if (drawn) {
                    bitmapCreationCallback.onReady(bitmap);
                } else {
                    try {
                        if (bitmap != null) bitmapCachesManager.putInBitmapPool(bitmap);
                    } finally {
                        bitmapCreationCallback.onFailure();
                    }
                }
            });
        } catch (RejectedExecutionException rejected) {
            internalLogger.w(TAG, "Cannot schedule drawable rendering", rejected, true);
            bitmapCreationCallback.onFailure();
        }
    }

    @WorkerThread
    public Bitmap createScaledBitmap(Bitmap bitmap, int requestedSizeInBytes) {
        int[] widthHeight = getScaledWidthAndHeight(bitmap.getWidth(), bitmap.getHeight(), requestedSizeInBytes);
        return bitmapWrapper.createScaledBitmap(bitmap, widthHeight[0], widthHeight[1], false);
    }

    public interface ResizeBitmapCallback {
        @WorkerThread
        void onSuccess(Bitmap bitmap);

        @WorkerThread
        void onFailure();
    }

    private int[] getScaledWidthAndHeight(int drawableWidth, int drawableHeight, int requestedSizeInBytes) {
        int width = drawableWidth;
        int height = drawableHeight;
        if (width <= 0 || height <= 0 || requestedSizeInBytes < ARGB_8888_PIXEL_SIZE_BYTES) {
            return new int[]{0, 0};
        }
        long pixels = (long) width * height;
        if (pixels > requestedSizeInBytes / ARGB_8888_PIXEL_SIZE_BYTES) {
            double bitmapRatio = (double) width / height;
            double totalMaxPixels = (double) requestedSizeInBytes / ARGB_8888_PIXEL_SIZE_BYTES;
            int maxSize = (int) Math.sqrt(totalMaxPixels);
            width = maxSize;
            height = maxSize;

            if (bitmapRatio > 1) { // width > height
                height = (int) (maxSize / bitmapRatio);
            } else {
                width = (int) (maxSize * bitmapRatio);
            }
        }

        return new int[]{Math.max(1, width), Math.max(1, height)};
    }

    private Bitmap getBitmapBySize(DisplayMetrics displayMetrics, int width, int height, Bitmap.Config config) {
        Bitmap cachedBitmap = bitmapCachesManager.getBitmapByProperties(width, height, config);
        return cachedBitmap != null
                ? cachedBitmap
                : bitmapWrapper.createBitmap(displayMetrics, width, height, config);
    }

    public static final int MAX_BITMAP_SIZE_BYTES_WITH_RESOURCE_ENDPOINT = 10 * 1024 * 1024; // 10MB
    private static final int ARGB_8888_PIXEL_SIZE_BYTES = 4;
}
