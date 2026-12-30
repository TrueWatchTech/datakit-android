/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */
package com.ft.sdk.sessionreplay.internal.recorder.resources;

import android.graphics.Bitmap;

import java.util.IdentityHashMap;
import java.util.List;

/** Shared between bitmap snapshots and native drawables, guarded by the request manager. */
final class ImageCaptureBudget {
    private static final int MAX_DETACHED = 64;
    private final long limit;
    private final IdentityHashMap<Bitmap, HeldPixels> retained = new IdentityHashMap<>();
    private int detached;
    private long bytes;

    ImageCaptureBudget(long limit) {
        this.limit = limit;
    }

    long reservedBytes() {
        return bytes;
    }

    boolean reserve(long additional) {
        if (additional < 0 || additional > limit - bytes) return false;
        bytes += additional;
        return true;
    }

    // The caller supplies an identity-distinct list. A bitmap shared by layers or
    // by several detached drawables counts only once until the last capture ends.
    boolean retain(List<Bitmap> bitmaps) {
        if (detached >= MAX_DETACHED) return false;
        int count = 0;
        try {
            for (Bitmap bitmap : bitmaps) {
                HeldPixels held = retained.get(bitmap);
                if (held == null) {
                    int allocation = bitmap.getAllocationByteCount();
                    if (allocation < 0 || allocation > limit - bytes) return false;
                    held = new HeldPixels(allocation);
                    retained.put(bitmap, held);
                    bytes += allocation;
                }
                held.references++;
                count++;
            }
            detached++;
            return true;
        } finally {
            if (count != bitmaps.size()) releasePixels(bitmaps, count);
        }
    }

    void release(long cost, List<Bitmap> bitmaps) {
        bytes -= cost;
        if (bitmaps != null) {
            detached--;
            releasePixels(bitmaps, bitmaps.size());
        }
    }

    private void releasePixels(List<Bitmap> bitmaps, int count) {
        for (int i = 0; i < count; i++) {
            Bitmap bitmap = bitmaps.get(i);
            HeldPixels held = retained.get(bitmap);
            if (--held.references == 0) {
                bytes -= held.bytes;
                retained.remove(bitmap);
            }
        }
    }

    private static final class HeldPixels {
        final int bytes;
        int references;

        HeldPixels(int bytes) {
            this.bytes = bytes;
        }
    }
}
