/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */
package com.ft.sdk.sessionreplay.compose.internal.mappers.semantics
import com.ft.sdk.sessionreplay.model.*

import androidx.compose.ui.semantics.SemanticsNode
import com.ft.sdk.sessionreplay.compose.internal.reflection.MaterialControlReader
import com.ft.sdk.sessionreplay.compose.internal.data.SemanticsWireframe
import com.ft.sdk.sessionreplay.compose.internal.data.UiContext
import com.ft.sdk.sessionreplay.compose.internal.utils.SemanticsUtils
import com.ft.sdk.sessionreplay.utils.AsyncJobStatusCallback
import com.ft.sdk.sessionreplay.utils.ColorStringFormatter

internal class TabSemanticsNodeMapper(
    colorStringFormatter: ColorStringFormatter,
    semanticsUtils: SemanticsUtils = SemanticsUtils()
) : AbstractSemanticsNodeMapper(colorStringFormatter, semanticsUtils) {

    private val controls = MaterialControlReader(semanticsUtils)

    override fun map(
        semanticsNode: SemanticsNode,
        parentContext: UiContext,
        asyncJobStatusCallback: AsyncJobStatusCallback
    ): SemanticsWireframe {
        val frames = resolveModifierWireframes(semanticsNode, parentContext)
        controls.navigationIndicator(semanticsNode, parentContext)?.let { (bounds, color) ->
            frames.add(
                ShapeWireframe(
                    resolveId(semanticsNode, frames.size), bounds.x, bounds.y, bounds.width, bounds.height,
                    null, ShapeStyle(convertColor(color), null, bounds.height / 2), null
                )
            )
        }
        // The row already paints its background. Painting it again darkens translucent tabs.
        for ((bounds, color) in controls.tabStrips(semanticsNode, parentContext)) {
            frames.add(
                ShapeWireframe(
                    resolveId(semanticsNode, frames.size), bounds.x, bounds.y, bounds.width, bounds.height,
                    null, ShapeStyle(convertColor(color), null, null), null
                )
            )
        }
        return SemanticsWireframe(frames, parentContext)
    }
}
