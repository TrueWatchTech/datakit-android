package com.ft.sdk.sessionreplay.internal.recorder.resources;

import android.graphics.Bitmap;
import android.os.Build;

import java.lang.ref.WeakReference;
import java.util.Objects;

/** A source version, independent of the destination space and of the scaled copy. */
final class BitmapCaptureKey extends WeakReference<Bitmap> {
    private final int identity;
    private final int generation;
    private final int width;
    private final int height;
    private final Bitmap.Config config;
    private final boolean alpha;
    private final boolean premultiplied;
    private final Object colorSpace;

    BitmapCaptureKey(Bitmap bitmap) {
        super(bitmap);
        identity = System.identityHashCode(bitmap);
        generation = bitmap.getGenerationId();
        width = bitmap.getWidth();
        height = bitmap.getHeight();
        config = bitmap.getConfig();
        alpha = bitmap.hasAlpha();
        premultiplied = bitmap.isPremultiplied();
        colorSpace = colorSpace(bitmap);
    }

    private static Object colorSpace(Bitmap bitmap) {
        return Build.VERSION.SDK_INT >= 26 ? bitmap.getColorSpace() : null;
    }

    boolean matches(Bitmap source) {
        return get() == source && !source.isRecycled() && generation == source.getGenerationId()
                && width == source.getWidth() && height == source.getHeight() && config == source.getConfig()
                && alpha == source.hasAlpha() && premultiplied == source.isPremultiplied()
                && Objects.equals(colorSpace, colorSpace(source));
    }

    @Override public int hashCode() {
        return 31 * identity + generation;
    }

    @Override public boolean equals(Object other) {
        if (this == other) return true;
        if (!(other instanceof BitmapCaptureKey)) return false;
        BitmapCaptureKey key = (BitmapCaptureKey) other;
        Bitmap source = get();
        return source != null && source == key.get() && generation == key.generation
                && width == key.width && height == key.height && config == key.config
                && alpha == key.alpha && premultiplied == key.premultiplied
                && Objects.equals(colorSpace, key.colorSpace);
    }
}
