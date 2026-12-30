package com.ft.sdk.sessionreplay.compose.internal.reflection

import androidx.compose.runtime.CompositionLocal
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.LayoutInfo
import java.lang.reflect.Field

/** Optional Material defaults when the actual draw parameters are no longer available.
 * Cache reflection metadata only. Nested themes and live theme changes are per layout. */
internal object Material3Theme {
    private val local by lazy {
        getClassSafe(Material3Draw.PACKAGE + "ColorSchemeKt", false)
            ?.getDeclaredFieldSafe("LocalColorScheme", false)
    }
    private val locals by lazy {
        ComposeReflection.LayoutNodeClass?.getDeclaredMethodSafe("getCompositionLocalMap", false)
    }
    private val lookup by lazy {
        getClassSafe("androidx.compose.runtime.CompositionLocalMap", false)
            ?.getDeclaredMethod("get", CompositionLocal::class.java)
    }
    private val scheme by lazy { getClassSafe(Material3Draw.PACKAGE + "ColorScheme", false) }
    private val primary by lazy { field("primary") }
    private val onPrimary by lazy { field("onPrimary") }
    private val secondaryContainer by lazy { field("secondaryContainer") }
    private val outlineVariant by lazy { field("outlineVariant") }

    private fun field(name: String) = scheme?.getDeclaredFieldSafe(name, false)

    fun colors(layout: LayoutInfo): Colors? = try {
        read(layout)
    } catch (_: ReflectiveOperationException) {
        null
    } catch (_: RuntimeException) {
        null
    } catch (_: LinkageError) {
        null
    }

    private fun read(layout: LayoutInfo): Colors? {
        val map = locals?.invoke(layout) as? Map<*, *> ?: return null
        val key = local?.getSafe(null) ?: return null
        // Do not evaluate a default provider on a tree that has no Material 3 theme.
        if (!map.containsKey(key)) return null
        val value = lookup?.invoke(map, key) ?: return null
        return Colors(value)
    }

    class Colors(private val value: Any) {
        val primary get() = color(Material3Theme.primary)
        val onPrimary get() = color(Material3Theme.onPrimary)
        val secondaryContainer get() = color(Material3Theme.secondaryContainer)
        val outlineVariant get() = color(Material3Theme.outlineVariant)

        private fun color(field: Field?): Color? {
            val packed = field?.getSafe(value) as? Long ?: return null
            return Color(packed.toULong()).takeUnless { it == Color.Unspecified }
        }
    }
}
