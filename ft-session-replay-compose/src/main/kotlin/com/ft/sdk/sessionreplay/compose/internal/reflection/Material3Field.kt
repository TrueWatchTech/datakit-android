package com.ft.sdk.sessionreplay.compose.internal.reflection

import androidx.compose.foundation.BorderStroke
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.layout.ModifierInfo
import androidx.compose.ui.unit.dp
import java.util.concurrent.ConcurrentHashMap

/** The Material 3 decoration lives on the container, before the label and supporting text. */
internal object Material3Field {
    private const val LINE = Material3Draw.PACKAGE + "IndicatorLineElement"
    private val cacheBlock by lazy {
        getClassSafe("androidx.compose.ui.draw.DrawWithCacheElement", false)
            ?.getDeclaredFieldSafe("onBuildDrawCache", false)
    }
    private val readers = ConcurrentHashMap<Class<*>, TextColorReader>()
    private val lineFields by lazy {
        getClassSafe(LINE, false)?.declaredFields?.associateBy({ it.name }, { it.accessible() }).orEmpty()
    }
    private val palette by lazy {
        getClassSafe(Material3Draw.PACKAGE + "TextFieldColors", false)?.declaredFields
            ?.filter { it.name.endsWith("IndicatorColor") }?.associateBy({ it.name }, { it.accessible() }).orEmpty()
    }

    fun decoration(
        modifiers: List<ModifierInfo>,
        focused: Boolean,
        outline: BorderStroke?,
        hasFieldSlots: Boolean,
        borderShape: Shape?
    ): MaterialControlReader.Decoration? {
        val cache = cacheBlock ?: return null
        val background = modifiers.firstOrNull { cache.declaringClass.isInstance(it.modifier) } ?: return null
        val line = modifiers.firstOrNull { it.modifier.javaClass.name == LINE }?.modifier
        val block = cache.getSafe(background.modifier)
        // The outline and editable slot survive even when R8 merges the cache lambda.
        // Never read a ColorProducer from an unknown draw block.
        if (block == null || Material3Draw.kind(block) != Material3Draw.Kind.FIELD) {
            if (!hasFieldSlots || (outline == null && line == null)) return null
            return MaterialControlReader.Decoration(
                background, outline, line?.let { indicator(it, focused) }, shape = borderShape
            )
        }
        val shape = Material3Draw.read(block, 0) as? Shape ?: borderShape
        val reader = readers.getOrPut(block.javaClass) { TextColorReader(block.javaClass, "f\$1") }
        val color = reader.read(block)?.value?.toLong()
        return MaterialControlReader.Decoration(background, outline, line?.let { indicator(it, focused) }, color, shape)
    }

    private fun indicator(line: Any, focused: Boolean): BorderStroke? {
        val colors = lineFields["colors"]?.getSafe(line) ?: return null
        val enabled = lineFields["enabled"]?.getSafe(line) as? Boolean ?: return null
        val error = lineFields["isError"]?.getSafe(line) as? Boolean ?: return null
        val state = when {
            !enabled -> "disabled"
            error -> "error"
            focused -> "focused"
            else -> "unfocused"
        }
        val field = if (enabled && focused) "focusedIndicatorLineThickness" else "unfocusedIndicatorLineThickness"
        val width = lineFields[field]?.getSafe(line) as? Float ?: return null
        val packed = palette[state + "IndicatorColor"]?.getSafe(colors) as? Long ?: return null
        return BorderStroke(width.dp, Color(packed.toULong()))
    }
}
