package com.ft.sdk.sessionreplay.compose.internal.reflection

import androidx.compose.ui.graphics.painter.Painter
import kotlinx.coroutines.flow.StateFlow

// Coil is optional. Cache the public accessors, never the state or bitmap of an individual request.
internal class CoilStatePainter(private val asyncClass: Class<*>?) {
    private val getState = asyncClass?.getDeclaredMethodSafe("getState", isCritical = false)
    private val getPainter = asyncClass?.let { getClassSafe("${it.name}\$State", isCritical = false) }
        ?.getDeclaredMethodSafe("getPainter", isCritical = false)

    fun resolve(asyncPainter: Any?): Painter? {
        if (asyncClass?.isInstance(asyncPainter) != true || getState == null || getPainter == null) return null
        return try {
            // The drawn painter can be a crossfade. The state holds the actual image in both
            // Coil 2 (State) and Coil 3 (StateFlow<State>), including a loading/error placeholder.
            val state = getState.invoke(asyncPainter)
            val current = if (state is StateFlow<*>) state.value else state
            if (current == null) null else getPainter.invoke(current) as? Painter
        } catch (_: ReflectiveOperationException) {
            null
        } catch (_: IllegalArgumentException) {
            null
        }
    }
}
