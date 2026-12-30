/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.ft.sdk.sessionreplay.compose.internal

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsConfiguration
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties

/**
 * Checks if the [SemanticsNode] is positioned at the origin (0, 0) in the root coordinate space.
 */
internal fun SemanticsNode.isPositionedAtOrigin(): Boolean {
    return this.positionInRoot == Offset.Zero
}

/** A placed image or backdrop may start at (0, 0) when it covers its entire Compose root. */
internal fun SemanticsNode.fillsNonScrollableRoot(): Boolean {
    val layout = layoutInfo
    if (!layout.isAttached || !layout.isPlaced) return false
    val bounds = boundsInRoot
    if (bounds.isEmpty) return false

    // A lazy list item can also fill the viewport. Check every Compose ancestor.
    var root = this
    while (true) {
        if (root.config.hasScrollSemantics()) return false
        root = root.parent ?: break
    }
    return root !== this && bounds == root.boundsInRoot
}

internal fun SemanticsConfiguration.hasScrollSemantics(): Boolean =
    contains(SemanticsProperties.VerticalScrollAxisRange) ||
        contains(SemanticsProperties.HorizontalScrollAxisRange) ||
        contains(SemanticsActions.ScrollBy)

// Disabled sliders still publish SetProgress. Never invoke it to determine the state.
internal fun SemanticsConfiguration.isAdjustable(): Boolean = contains(SemanticsActions.SetProgress)
