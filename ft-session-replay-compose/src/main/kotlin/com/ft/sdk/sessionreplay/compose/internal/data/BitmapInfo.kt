/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.ft.sdk.sessionreplay.compose.internal.data

import android.graphics.Bitmap
import androidx.compose.ui.Alignment
import androidx.compose.ui.layout.ContentScale
import com.ft.sdk.sessionreplay.ImagePrivacy
import com.ft.sdk.sessionreplay.internal.recorder.resources.ImageTypeResolver.IMAGE_DIMEN_CONSIDERED_PII_IN_DP

internal data class BitmapInfo(
    val bitmap: Bitmap,
    val isContextualImage: Boolean,
    val contentScale: ContentScale? = null,
    val alignment: Alignment? = null
)

// Use source dimensions before applying layout, tint or alpha, regardless of the painter type.
internal fun isLargeBitmap(widthPx: Int, heightPx: Int, density: Float): Boolean =
    widthPx / density >= IMAGE_DIMEN_CONSIDERED_PII_IN_DP ||
        heightPx / density >= IMAGE_DIMEN_CONSIDERED_PII_IN_DP

// Keep in sync with DefaultImageWireframeHelper.createImageWireframeByBitmap.
internal fun ImagePrivacy.masksBitmap(contextual: Boolean): Boolean =
    this == ImagePrivacy.MASK_ALL || (this == ImagePrivacy.MASK_LARGE_ONLY && contextual)
