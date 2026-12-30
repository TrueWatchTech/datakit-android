/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */
package com.ft.sdk.sessionreplay.material.internal;

import android.content.res.ColorStateList;
import android.graphics.Rect;
import android.graphics.RectF;
import android.view.View;

import androidx.annotation.RestrictTo;
import androidx.annotation.UiThread;

import com.ft.sdk.sessionreplay.ImagePrivacy;
import com.ft.sdk.sessionreplay.internal.recorder.mapper.ImageViewMapper;
import com.ft.sdk.sessionreplay.internal.utils.ImageViewUtils;
import com.ft.sdk.sessionreplay.model.ShapeStyle;
import com.ft.sdk.sessionreplay.model.ShapeWireframe;
import com.ft.sdk.sessionreplay.model.Wireframe;
import com.ft.sdk.sessionreplay.recorder.MappingContext;
import com.ft.sdk.sessionreplay.resources.DefaultDrawableCopier;
import com.ft.sdk.sessionreplay.utils.AsyncJobStatusCallback;
import com.ft.sdk.sessionreplay.utils.ColorStringFormatter;
import com.ft.sdk.sessionreplay.utils.DrawableToColorMapperFactory;
import com.ft.sdk.sessionreplay.utils.GlobalBounds;
import com.ft.sdk.sessionreplay.utils.Utils;
import com.ft.sdk.sessionreplay.utils.ViewBoundsResolver;
import com.ft.sdk.sessionreplay.utils.ViewIdentifierResolver;
import com.google.android.material.floatingactionbutton.FloatingActionButton;

/** The border drawable can share state with the live FAB. Read its shape on the UI thread instead. */
@RestrictTo(RestrictTo.Scope.LIBRARY_GROUP)
public final class FloatingActionButtonWireframeMapper extends ImageViewMapper {

    public FloatingActionButtonWireframeMapper(ViewIdentifierResolver ids,
                                               ColorStringFormatter colors,
                                               ViewBoundsResolver bounds) {
        super(ImageViewUtils.get(), new DefaultDrawableCopier(), ids, colors, bounds,
                DrawableToColorMapperFactory.getDefault());
    }

    @UiThread
    @Override
    protected Wireframe resolveBackgroundAsImageWireframe(
            View view, GlobalBounds bounds, int width, int height,
            MappingContext context, AsyncJobStatusCallback jobs
    ) {
        if (!(view instanceof FloatingActionButton) || view.getBackground() == null
                || context.getImagePrivacy() == ImagePrivacy.MASK_ALL) {
            return super.resolveBackgroundAsImageWireframe(view, bounds, width, height, context, jobs);
        }
        FloatingActionButton fab = (FloatingActionButton) view;
        ColorStateList tint = fab.getBackgroundTintList();
        Rect content = new Rect();
        fab.getMeasuredContentRect(content);
        float density = context.getSystemInformation().getScreenDensity();
        if (tint == null || content.isEmpty() || density <= 0f) {
            return super.resolveBackgroundAsImageWireframe(view, bounds, width, height, context, jobs);
        }

        // Preserve the old background ID and let ImageViewMapper handle the icon separately.
        Long id = viewIdentifierResolver.resolveChildUniqueIdentifier(fab, PREFIX_BACKGROUND_DRAWABLE + 0);
        if (id == null) return null;
        int color = tint.getColorForState(fab.getDrawableState(), tint.getDefaultColor());
        float radius = fab.getShapeAppearanceModel().getTopLeftCornerSize().getCornerSize(new RectF(content));
        ShapeStyle style = new ShapeStyle(colorStringFormatter.formatColorAsHexString(color),
                fab.getAlpha(), Math.round(radius / density));
        return new ShapeWireframe(id,
                bounds.getX() + Utils.densityNormalized(content.left, density),
                bounds.getY() + Utils.densityNormalized(content.top, density),
                Utils.densityNormalized(content.width(), density),
                Utils.densityNormalized(content.height(), density), null, style, null);
    }
}
