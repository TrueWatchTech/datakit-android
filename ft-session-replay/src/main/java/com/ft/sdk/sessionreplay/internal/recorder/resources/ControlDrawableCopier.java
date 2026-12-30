/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */
package com.ft.sdk.sessionreplay.internal.recorder.resources;

import android.content.res.ColorStateList;
import android.content.res.Resources;
import android.graphics.Rect;
import android.graphics.drawable.Drawable;

import androidx.annotation.RestrictTo;

import com.ft.sdk.sessionreplay.resources.DrawableCopier;

import java.lang.ref.WeakReference;
import java.util.Arrays;
import java.util.Objects;

/** Immutable input for checkable and switch captures. No worker access to the originating view. */
@RestrictTo(RestrictTo.Scope.LIBRARY_GROUP)
public final class ControlDrawableCopier implements DrawableCopier {
    private final WeakReference<Drawable> outer;
    private final int[] state;
    private final ColorStateList tint;
    private final Rect bounds;

    public ControlDrawableCopier(Drawable outer, int[] state, ColorStateList tint, Rect bounds) {
        // Checkable controls copy their complete wrapper even when the helper unwraps a layer.
        this.outer = outer == null ? null : new WeakReference<>(outer);
        this.state = state.clone();
        this.tint = tint;
        this.bounds = bounds == null ? null : new Rect(bounds);
    }

    @Override public Drawable copy(Drawable source, Resources resources) {
        Drawable drawable = outer == null ? source : outer.get();
        Drawable.ConstantState constant = drawable == null ? null : drawable.getConstantState();
        if (constant == null) return null;
        Drawable copy = constant.newDrawable(resources);
        if (copy == null || copy == drawable) return null;
        copy.mutate();
        copy.setState(state);
        if (bounds != null) copy.setBounds(bounds);
        if (tint != null) copy.setTintList(tint);
        return copy;
    }

    boolean matches(ControlDrawableCopier other) {
        if (other == null || tint != other.tint || !Objects.equals(bounds, other.bounds)
                || !Arrays.equals(state, other.state)) return false;
        if (outer == null || other.outer == null) return outer == other.outer;
        Drawable wrapper = outer.get();
        return wrapper != null && wrapper == other.outer.get();
    }
}
