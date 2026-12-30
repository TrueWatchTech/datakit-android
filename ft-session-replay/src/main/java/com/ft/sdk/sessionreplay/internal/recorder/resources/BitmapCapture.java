/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */
package com.ft.sdk.sessionreplay.internal.recorder.resources;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Picture;
import android.graphics.Rect;
import android.os.Build;
import android.util.Size;

import androidx.annotation.Nullable;
import androidx.annotation.RequiresApi;

import com.ft.sdk.sessionreplay.utils.DrawableUtils;

/** Captures only the resource pixels. Wireframe geometry always uses the source dimensions. */
final class BitmapCapture {
    private static final int MAX_WEBP_EDGE = 16383;
    private static final int MAX_PIXELS = DrawableUtils.MAX_BITMAP_SIZE_BYTES_WITH_RESOURCE_ENDPOINT / 4;
    private static final int DRAW_EDGE = (int) Math.sqrt(MAX_PIXELS);

    private BitmapCapture() {
    }

    /** Peak SDK-owned pixel storage, including conversions and readback. The caller reserves this before capture. */
    static long estimateBytes(Bitmap source) {
        if (source == null || source.isRecycled()) return Long.MAX_VALUE;
        try {
            return requiredBytes(source);
        } catch (RuntimeException unavailable) {
            // The application may recycle the bitmap between the initial check and a pixel query.
            return Long.MAX_VALUE;
        }
    }

    private static long requiredBytes(Bitmap source) {
        int width = source.getWidth();
        int height = source.getHeight();
        Bitmap.Config config = source.getConfig();
        if (width <= 0 || height <= 0 || config == null) return Long.MAX_VALUE;
        long pixels = (long) width * height;
        if (pixels > Long.MAX_VALUE / 4) return Long.MAX_VALUE;
        long fullBytes = pixels * 4;
        if (requiresOriginalSize(source, config)) {
            // The converter needs the original mask. Canvas cannot draw straight-alpha color pixels.
            if (Math.max(width, height) > MAX_WEBP_EDGE) return Long.MAX_VALUE;
            if (config == Bitmap.Config.ALPHA_8) {
                long rowBytes = Math.max(source.getRowBytes(), (width + 3L) & ~3L);
                return fullBytes + rowBytes * height;
            }
            return fullBytes;
        }

        Size size = scaledSize(width, height);
        long outputBytes = size == null ? fullBytes : 4L * size.getWidth() * size.getHeight();
        if (!isHardware(config)) return outputBytes;
        if (size != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            // Target-size GPU bitmap, readback staging and final ARGB copy.
            return 3 * outputBytes;
        }
        // A full readback holds both a staging buffer and an ARGB copy. Scaling comes after
        // staging has finished and never allocates more pixels than the staging buffer.
        long staging = Math.max(fullBytes, source.getAllocationByteCount());
        return fullBytes > Long.MAX_VALUE - staging ? Long.MAX_VALUE : fullBytes + staging;
    }

    /** Returns an independent bitmap owned by the resolver, or null if the capture failed. */
    @Nullable
    static Bitmap capture(Bitmap source) {
        if (source == null || source.isRecycled()) return null;
        try {
            Bitmap.Config config = source.getConfig();
            if (config == null) return null;
            int width = source.getWidth();
            int height = source.getHeight();
            if (width <= 0 || height <= 0) return null;
            if (requiresOriginalSize(source, config)) {
                if (Math.max(width, height) > MAX_WEBP_EDGE) return null;
                return source.copy(config == Bitmap.Config.ALPHA_8 ? config : Bitmap.Config.ARGB_8888, false);
            }

            Size size = scaledSize(width, height);
            if (size == null) return source.copy(Bitmap.Config.ARGB_8888, false);
            if (!isHardware(config)) return drawSoftware(source, size);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                // A full-size fallback would exceed the target-size reservation.
                return drawHardware(source, size);
            }

            Bitmap readback = source.copy(Bitmap.Config.ARGB_8888, false);
            if (readback == null) return null;
            try {
                return drawSoftware(readback, size);
            } finally {
                readback.recycle();
            }
        } catch (RuntimeException | OutOfMemoryError failed) {
            // A recycled source, failed GPU allocation or copy failure must not break the snapshot.
            return null;
        }
    }

    private static boolean isHardware(Bitmap.Config config) {
        return Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && config == Bitmap.Config.HARDWARE;
    }

    private static boolean requiresOriginalSize(Bitmap source, Bitmap.Config config) {
        return config == Bitmap.Config.ALPHA_8
                || (!isHardware(config) && source.hasAlpha() && !source.isPremultiplied());
    }

    // Match the Drawable drawing limit without overflowing int for a large or very long bitmap.
    @Nullable
    static Size scaledSize(int width, int height) {
        int longEdge = Math.max(width, height);
        int target = (long) width * height > MAX_PIXELS ? DRAW_EDGE : MAX_WEBP_EDGE;
        if (longEdge <= target) return null;
        return new Size(
                Math.max(1, (int) ((long) width * target / longEdge)),
                Math.max(1, (int) ((long) height * target / longEdge))
        );
    }

    private static Bitmap drawSoftware(Bitmap source, Size size) {
        // Drawing directly to ARGB avoids an intermediate RGBA_F16 or full-size copy.
        Bitmap output = Bitmap.createBitmap(size.getWidth(), size.getHeight(), Bitmap.Config.ARGB_8888);
        boolean drawn = false;
        try {
            draw(new Canvas(output), source, size);
            drawn = true;
            return output;
        } finally {
            if (!drawn) output.recycle();
        }
    }

    @RequiresApi(Build.VERSION_CODES.P)
    @Nullable
    private static Bitmap drawHardware(Bitmap source, Size size) {
        Picture picture = new Picture();
        try {
            Canvas recording = picture.beginRecording(size.getWidth(), size.getHeight());
            try {
                draw(recording, source, size);
            } finally {
                picture.endRecording();
            }
            // Only this independent render target crosses the thread boundary. Defer the
            // synchronous GPU readback to the encoder while retaining the full reservation.
            return Bitmap.createBitmap(picture, size.getWidth(), size.getHeight(), Bitmap.Config.HARDWARE);
        } finally {
            // Picture holds the source buffer until its recording is replaced or finalized.
            try {
                picture.beginRecording(1, 1);
                picture.endRecording();
            } catch (IllegalStateException ignored) {
                // A failed recording is still released by the framework when finalized.
            }
        }
    }

    private static void draw(Canvas canvas, Bitmap source, Size size) {
        Rect bounds = new Rect(0, 0, size.getWidth(), size.getHeight());
        canvas.drawBitmap(source, null, bounds, new Paint(Paint.FILTER_BITMAP_FLAG));
    }
}
