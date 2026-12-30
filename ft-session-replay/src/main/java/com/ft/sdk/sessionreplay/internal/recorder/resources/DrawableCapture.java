/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */
package com.ft.sdk.sessionreplay.internal.recorder.resources;

import android.content.res.Resources;
import android.graphics.Bitmap;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.DrawableContainer;
import android.graphics.drawable.DrawableWrapper;
import android.graphics.drawable.InsetDrawable;
import android.graphics.drawable.LayerDrawable;
import android.os.Build;
import android.util.DisplayMetrics;
import android.util.Size;
import android.view.View;

import com.ft.sdk.sessionreplay.resources.DefaultDrawableCopier;
import com.ft.sdk.sessionreplay.resources.DrawableCopier;
import com.ft.sdk.sessionreplay.utils.DrawableUtils;

import java.lang.ref.WeakReference;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/** Description of work for a native image. Only detached inputs are owned by the queue. */
final class DrawableCapture {
    private static final int MAX_WALK = 256;
    private static final int MAX_CALLBACK_DEPTH = 16;
    final Key key;
    private final Drawable detached;
    private final Resources resources;
    private final DisplayMetrics metrics;
    private final DrawableCopier copier;
    private final DrawableUtils utils;

    DrawableCapture(Drawable source, Resources resources, DisplayMetrics metrics, DrawableCopier copier,
                    int width, int height, String customKey, DrawableUtils utils) {
        this.resources = resources;
        this.metrics = metrics;
        this.copier = copier;
        this.utils = utils;
        detached = attached(source) ? null : source;
        key = new Key(source, resources, metrics, copier, width, height, customKey, detached != null);
    }

    private static boolean attached(Drawable source) {
        Drawable.Callback owner = source.getCallback();
        for (int i = 0; i < MAX_CALLBACK_DEPTH && owner instanceof Drawable; i++) {
            owner = ((Drawable) owner).getCallback();
        }
        return owner instanceof View;
    }

    // Bound the walk even for malformed wrapper cycles and very wide layers.
    List<Bitmap> heldBitmaps() {
        if (detached == null) return Collections.emptyList();
        if (detached instanceof BitmapDrawable) {
            Bitmap bitmap = ((BitmapDrawable) detached).getBitmap();
            return bitmap == null ? Collections.emptyList() : Collections.singletonList(bitmap);
        }
        if (!(detached instanceof LayerDrawable) && !(detached instanceof DrawableContainer)
                && !(detached instanceof InsetDrawable)
                && (Build.VERSION.SDK_INT < 23 || !(detached instanceof DrawableWrapper))) {
            return Collections.emptyList();
        }
        ArrayDeque<Drawable> work = new ArrayDeque<>();
        Set<Drawable> seen = Collections.newSetFromMap(new IdentityHashMap<>());
        Set<Bitmap> bitmaps = Collections.newSetFromMap(new IdentityHashMap<>());
        work.add(detached);
        for (int remaining = MAX_WALK; remaining > 0 && !work.isEmpty(); remaining--) {
            Drawable current = work.remove();
            if (!seen.add(current)) continue;
            if (current instanceof BitmapDrawable) {
                Bitmap bitmap = ((BitmapDrawable) current).getBitmap();
                if (bitmap != null && !bitmap.isRecycled()) bitmaps.add(bitmap);
            } else if (current instanceof LayerDrawable) {
                LayerDrawable layers = (LayerDrawable) current;
                int count = Math.min(layers.getNumberOfLayers(), remaining - work.size() - 1);
                for (int i = 0; i < count; i++) {
                    Drawable layer = layers.getDrawable(i);
                    if (layer != null) work.add(layer);
                }
            } else if (current instanceof DrawableContainer) {
                Drawable selected = current.getCurrent();
                if (selected != null) work.add(selected);
            } else if (current instanceof InsetDrawable) {
                Drawable child = ((InsetDrawable) current).getDrawable();
                if (child != null) work.add(child);
            } else if (Build.VERSION.SDK_INT >= 23 && current instanceof DrawableWrapper) {
                Drawable child = ((DrawableWrapper) current).getDrawable();
                if (child != null) work.add(child);
            }
        }
        return new ArrayList<>(bitmaps);
    }

    interface Result extends ResourceResolver.BitmapCreationCallback {
        boolean reserve(long pixels);
        void encoded(byte[] data);
    }

    // Copy on the resource worker. In particular, Material drawables must not share main-thread
    // drawing state. A non-bitmap drawable may complete asynchronously on the raster executor.
    void render(ImageCompression encoder, Result result) {
        Drawable original = key.get();
        Drawable copy = original == null ? null : copier.copy(original, resources);
        if (copy == null) {
            result.onFailure();
            return;
        }
        if (copy instanceof BitmapDrawable) {
            Bitmap source = ((BitmapDrawable) copy).getBitmap();
            if (source != null) {
                if (source.isRecycled() || !key.matchesBitmap(original)) {
                    result.onFailure();
                    return;
                }
                byte[] bytes = encodeBitmap(source, encoder, result);
                if (bytes != null && bytes.length != 0) {
                    result.encoded(bytes);
                    return;
                }
                if (source.isRecycled() || hardware(source) || (source.hasAlpha() && !source.isPremultiplied())) {
                    result.onFailure();
                    return;
                }
            }
        }
        // Never set bounds on the application's instance, even if a custom copier returns it.
        if (copy == original || key.width <= 0 || key.height <= 0) {
            result.onFailure();
            return;
        }
        if (key.defaultCopier) {
            copy.setState(key.state);
            copy.setLevel(key.level);
        }
        Size size = BitmapCapture.scaledSize(key.width, key.height);
        int w = size == null ? key.width : size.getWidth();
        int h = size == null ? key.height : size.getHeight();
        if (!result.reserve(4L * w * h)) {
            result.onFailure();
            return;
        }
        utils.createBitmapOfApproxSizeFromDrawable(copy, w, h, metrics,
                DrawableUtils.MAX_BITMAP_SIZE_BYTES_WITH_RESOURCE_ENDPOINT, Bitmap.Config.ARGB_8888, result);
    }

    private static boolean hardware(Bitmap bitmap) {
        return Build.VERSION.SDK_INT >= 26 && bitmap.getConfig() == Bitmap.Config.HARDWARE;
    }

    private static byte[] encodeBitmap(Bitmap source, ImageCompression encoder, Result result) {
        Size size = BitmapCapture.scaledSize(source.getWidth(), source.getHeight());
        boolean convert = hardware(source)
                || (Build.VERSION.SDK_INT >= 26 && source.getConfig() == Bitmap.Config.RGBA_F16)
                || (source.hasAlpha() && !source.isPremultiplied() && source.getConfig() != Bitmap.Config.ALPHA_8);
        // The worker can borrow the original for a synchronous encode. Compression of an
        // unscaled hardware bitmap already performs its own readback.
        if (size == null) {
            if (hardware(source)) {
                long readback = Math.max(4L * source.getWidth() * source.getHeight(), source.getAllocationByteCount());
                return result.reserve(readback) ? encoder.compressBitmap(source) : null;
            }
            if (!convert) return encoder.compressBitmap(source);
        }
        // Preserve the native drawable scale filter and pixel format, including ALPHA_8.
        long cost = convert ? BitmapCapture.estimateBytes(source) : 4L * size.getWidth() * size.getHeight();
        if (!result.reserve(cost)) return null;
        Bitmap target = null;
        Bitmap readback = null;
        try {
            target = convert ? BitmapCapture.capture(source)
                    : Bitmap.createScaledBitmap(source, size.getWidth(), size.getHeight(), false);
            if (target == null) return null;
            if (!hardware(target)) return encoder.compressBitmap(target);
            readback = target.copy(Bitmap.Config.ARGB_8888, false);
            return readback == null ? null : encoder.compressBitmap(readback);
        } finally {
            if (readback != null) readback.recycle();
            if (target != null && target != source) target.recycle();
        }
    }

    /** Cache keys cannot retain a view, its resources, a custom copier or application pixels. */
    static final class Key extends WeakReference<Drawable> {
        final boolean detached;
        final String custom;
        final int width;
        final int height;
        private final int hash;
        private final int[] state;
        private final int level;
        private final int color;
        private final int density;
        private final BitmapCaptureKey bitmap;
        private final boolean defaultCopier;
        private final WeakReference<DrawableCopier> copier;
        private final ControlDrawableCopier control;
        private final WeakReference<Resources> resources;
        private final WeakReference<DisplayMetrics> metrics;
        private final int[] layers;

        Key(Drawable source, Resources res, DisplayMetrics display, DrawableCopier copier,
            int width, int height, String custom, boolean detached) {
            super(source);
            this.width = width;
            this.height = height;
            this.custom = custom;
            this.detached = detached;
            resources = new WeakReference<>(res);
            metrics = new WeakReference<>(display);
            density = display.densityDpi;
            defaultCopier = copier.getClass() == DefaultDrawableCopier.class;
            control = copier instanceof ControlDrawableCopier ? (ControlDrawableCopier) copier : null;
            this.copier = defaultCopier || control != null ? null : new WeakReference<>(copier);
            int[] drawableState = source.getState();
            state = drawableState.length == 0 ? drawableState : drawableState.clone();
            level = source.getLevel();
            color = source instanceof ColorDrawable ? ((ColorDrawable) source).getColor() : 0;
            Bitmap pixels = source instanceof BitmapDrawable ? ((BitmapDrawable) source).getBitmap() : null;
            if (pixels != null && pixels.isRecycled()) throw new IllegalStateException("Recycled bitmap");
            bitmap = pixels == null ? null : new BitmapCaptureKey(pixels);
            if (source instanceof LayerDrawable) {
                LayerDrawable group = (LayerDrawable) source;
                layers = new int[Math.min(MAX_WALK, group.getNumberOfLayers())];
                for (int i = 0; i < layers.length; i++) layers[i] = System.identityHashCode(group.getDrawable(i));
            } else {
                layers = null;
            }
            hash = ((System.identityHashCode(source) * 31 + width) * 31 + height) * 31
                    + (bitmap == null ? color : bitmap.hashCode());
        }

        boolean matchesBitmap(Drawable source) {
            return bitmap == null || bitmap.matches(((BitmapDrawable) source).getBitmap());
        }

        @Override public int hashCode() { return hash; }

        @Override public boolean equals(Object obj) {
            if (obj == this) return true;
            if (!(obj instanceof Key)) return false;
            Key other = (Key) obj;
            Drawable source = get();
            return source != null && source == other.get() && detached == other.detached
                    && width == other.width && height == other.height && density == other.density
                    && level == other.level && color == other.color && Arrays.equals(state, other.state)
                    && Arrays.equals(layers, other.layers) && Objects.equals(bitmap, other.bitmap)
                    && resources.get() == other.resources.get() && metrics.get() == other.metrics.get()
                    && Objects.equals(custom, other.custom) && defaultCopier == other.defaultCopier
                    && sameCopier(other);
        }

        private boolean sameCopier(Key other) {
            if (defaultCopier) return true;
            if (control != null) return control.matches(other.control);
            DrawableCopier current = copier.get();
            return current != null && other.copier != null && current == other.copier.get();
        }
    }
}
