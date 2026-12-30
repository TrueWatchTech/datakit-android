package com.ft.replay.r8test

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.SemanticsModifier
import androidx.compose.ui.unit.dp
import com.ft.sdk.sessionreplay.compose.sessionReplayHide
import com.ft.sdk.sessionreplay.model.ShapeWireframe

private val fallback = Modifier.size(28.dp, 12.dp).background(Color(0xff112233))

// Do not reference the SDK hook here. Its only callers must come from the plugin.
@Composable
internal fun ReplayLayouts(alternate: Boolean) {
    Row(Modifier.size(120.dp, 16.dp)) {
        Box(Modifier.size(24.dp, 12.dp).background(Color(0xff345678), RoundedCornerShape(4.dp)))
        Spacer(Modifier.size(18.dp, 4.dp).background(Color(0xff543210)))
        Forward(Modifier.size(22.dp, 12.dp).border(1.dp, Color(0xff228866)), alternate)
        DefaultLayout()
        Box(Modifier.sessionReplayHide(true)) {
            Box(Modifier.size(8.dp).background(Color(0xff456789)))
        }
    }
}

@Composable
private fun Forward(modifier: Modifier, alternate: Boolean) {
    ForwardedLayout(modifier, if (alternate) Color(0xff225588) else Color(0xff884422))
}

@Composable
private fun ForwardedLayout(modifier: Modifier, color: Color) {
    val count = modifier.foldIn(0) { total, element -> total + if (element is SemanticsModifier) 1 else 0 }
    check(count == if (BuildConfig.INSTRUMENT_SEMANTICS) 1 else 0) { "Forwarded semantics count: $count" }
    Box(modifier.background(color))
}

@Composable
private fun DefaultLayout(modifier: Modifier = fallback, optional: Modifier? = null) {
    check(modifier === fallback && optional == null) { "Changed a custom default" }
    Box(modifier)
}

internal fun verifyLayouts(shapes: List<ShapeWireframe>, alternate: Boolean) {
    fun shape(color: String) = shapes.single { it.shapeStyle?.backgroundColor == color }
    check(shape("#345678ff").shapeStyle?.cornerRadius?.toFloat() == 4f)
    check(shape("#543210ff").height in 3L..4L)
    check(shape(if (alternate) "#225588ff" else "#884422ff").width in 21L..22L)
    check(shapes.any { it.border?.color == "#228866ff" }) { "Missing forwarded border" }
    check(shape("#112233ff").width in 27L..28L)
    check(shapes.none { it.shapeStyle?.backgroundColor == "#456789ff" }) { "Hidden child exposed" }
}
