/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */
package com.ft.sdk.sessionreplay.internal.processor;

import com.ft.sdk.sessionreplay.model.ImageWireframe;
import com.ft.sdk.sessionreplay.model.PlaceholderWireframe;
import com.ft.sdk.sessionreplay.model.ShapeWireframe;
import com.ft.sdk.sessionreplay.model.TextWireframe;
import com.ft.sdk.sessionreplay.model.WebviewWireframe;
import com.ft.sdk.sessionreplay.model.Wireframe;
import com.ft.sdk.sessionreplay.model.WireframeClip;

import java.util.List;
import java.util.Map;

public class WireframeUtils {
    private final BoundsUtils boundsUtils;

    public WireframeUtils() {
        this(new BoundsUtils());
    }

    public WireframeUtils(BoundsUtils boundsUtils) {
        this.boundsUtils = boundsUtils;
    }

    boolean usesStandardBounds() {
        return getClass() == WireframeUtils.class && boundsUtils.getClass() == BoundsUtils.class;
    }

    public WireframeClip resolveWireframeClip(
            Wireframe wireframe,
            List<Wireframe> parents
    ) {
        return resolveWireframeClip(wireframe, parents, null);
    }

    WireframeClip resolveWireframeClip(
            Wireframe wireframe,
            List<Wireframe> parents,
            Map<List<Wireframe>, WireframeBounds> cache
    ) {
        WireframeClip previousClip = clip(wireframe);
        long clipTop = previousClip != null ? previousClip.getTop() : 0L;
        long clipLeft = previousClip != null ? previousClip.getLeft() : 0L;
        long clipRight = previousClip != null ? previousClip.getRight() : 0L;
        long clipBottom = previousClip != null ? previousClip.getBottom() : 0L;

        if (!parents.isEmpty()) {
            WireframeBounds wireframeBounds = boundsUtils.resolveBounds(wireframe);
            WireframeBounds parentBounds = resolveParentsBounds(parents, cache);
            clipTop = Math.max(parentBounds.getTop() - wireframeBounds.getTop(), clipTop);
            clipBottom = Math.max(wireframeBounds.getBottom() - parentBounds.getBottom(), clipBottom);
            clipLeft = Math.max(parentBounds.getLeft() - wireframeBounds.getLeft(), clipLeft);
            clipRight = Math.max(wireframeBounds.getRight() - parentBounds.getRight(), clipRight);
        }

        if (clipTop > 0 || clipBottom > 0 || clipLeft > 0 || clipRight > 0) {
            return new WireframeClip(clipTop, clipBottom, clipLeft, clipRight);
        } else {
            return null;
        }
    }

    private WireframeBounds resolveParentsBounds(
            List<Wireframe> parents,
            Map<List<Wireframe>, WireframeBounds> cache
    ) {
        WireframeBounds cached = cache == null ? null : cache.get(parents);
        if (cached != null) {
            return cached;
        }
        long left = Long.MIN_VALUE, top = Long.MIN_VALUE;
        long right = Long.MAX_VALUE, bottom = Long.MAX_VALUE;
        boolean cacheable = cache != null;
        for (Wireframe parent : parents) {
            WireframeBounds bounds = boundsUtils.resolveBounds(parent);
            left = Math.max(left, bounds.getLeft());
            right = Math.min(right, bounds.getRight());
            top = Math.max(top, bounds.getTop());
            bottom = Math.min(bottom, bounds.getBottom());
            // These two types mutate their clip in place and a mapper can reuse an instance.
            if (parent instanceof TextWireframe || parent instanceof PlaceholderWireframe) {
                cacheable = false;
            }
        }
        WireframeBounds intersection = new WireframeBounds(left, right, top, bottom, right - left, bottom - top);
        if (cacheable) {
            cache.put(parents, intersection);
        }
        return intersection;
    }

    boolean isVisible(Wireframe wireframe, OpaqueCoverers coverers) {
        WireframeBounds bounds = boundsUtils.resolveBounds(wireframe);
        boolean valid = checkWireframeIsValid(wireframe, bounds);
        boolean opaque = wireframe.hasOpaqueBackground();
        if (!valid && !opaque) {
            return false;
        }
        // Even an invalid opaque frame could cover a lower frame in the original forward scan.
        boolean covered = coverers.checkCoveredAndAdd(bounds, opaque, boundsUtils);
        return valid && !covered;
    }

    public boolean checkWireframeIsCovered(
            Wireframe wireframe,
            List<Wireframe> topWireframes
    ) {
        WireframeBounds wireframeBounds = boundsUtils.resolveBounds(wireframe);

        for (Wireframe topWireframe : topWireframes) {
            WireframeBounds topBounds = boundsUtils.resolveBounds(topWireframe);
            if (boundsUtils.isCovering(topBounds, wireframeBounds) && topWireframe.hasOpaqueBackground()) {
                return true;
            }
        }

        return false;
    }

    public boolean checkWireframeIsValid(Wireframe wireframe) {
        return checkWireframeIsValid(wireframe, boundsUtils.resolveBounds(wireframe));
    }

    private boolean checkWireframeIsValid(Wireframe wireframe, WireframeBounds wireframeBounds) {
        return wireframeBounds.getWidth() > 0 &&
                wireframeBounds.getHeight() > 0 &&
                !(wireframe instanceof ShapeWireframe &&
                        ((ShapeWireframe) wireframe).getShapeStyle() == null &&
                        ((ShapeWireframe) wireframe).getBorder() == null);
    }

    private WireframeClip clip(Wireframe wireframe) {
        if (wireframe instanceof ShapeWireframe) {
            return ((ShapeWireframe) wireframe).getClip();
        } else if (wireframe instanceof TextWireframe) {
            return ((TextWireframe) wireframe).getClip();
        } else if (wireframe instanceof ImageWireframe) {
            return ((ImageWireframe) wireframe).getClip();
        } else if (wireframe instanceof PlaceholderWireframe) {
            return ((PlaceholderWireframe) wireframe).getClip();
        } else if (wireframe instanceof WebviewWireframe) {
            return ((WebviewWireframe) wireframe).getClip();
        } else {
            return null;
        }
    }
}
