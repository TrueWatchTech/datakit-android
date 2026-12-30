package com.ft.sdk.sessionreplay.compose.internal.mappers.semantics

import androidx.annotation.UiThread
import com.ft.sdk.sessionreplay.compose.internal.reflection.getDeclaredFieldSafe
import com.ft.sdk.sessionreplay.recorder.InteropViewCallback
import com.ft.sdk.sessionreplay.recorder.MappingContext

/** Keep the legacy access path, never a callback or context from a previous snapshot. */
internal class InteropCallbackResolver {
    private var fieldOnlyType: Class<*>? = null
    private val field by lazy {
        MappingContext::class.java.getDeclaredFieldSafe("interopViewCallback", isCritical = false)
    }

    @UiThread
    fun resolve(context: MappingContext): InteropViewCallback? {
        if (fieldOnlyType != context.javaClass) {
            try {
                return context.interopViewCallback
            } catch (_: NoSuchMethodError) {
                fieldOnlyType = context.javaClass
            }
        }
        return runCatching { field?.get(context) as? InteropViewCallback }.getOrNull()
    }
}
