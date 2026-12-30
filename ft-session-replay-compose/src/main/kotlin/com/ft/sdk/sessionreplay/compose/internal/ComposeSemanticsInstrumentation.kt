package com.ft.sdk.sessionreplay.compose.internal

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsModifier
import androidx.compose.ui.semantics.SemanticsPropertyKey
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp

/** Called directly by ft-plugin. Keep this entry point separate from the older image hook. */
internal object ComposeSemanticsInstrumentation {
    private val key = SemanticsPropertyKey<Boolean>("_ft_replay_layout") { parent, _ -> parent }
    private val marker = Modifier.semantics { this[key] = true }

    // Match the actual Compose version's layout elements, even after R8 renaming.
    // Resolve once, without reflecting on internal class names or creating layout nodes.
    private val size = Modifier.size(1.dp).javaClass
    private val fill = Modifier.fillMaxSize().javaClass
    private val padding = Modifier.padding(1.dp).javaClass

    @JvmStatic
    fun mark(modifier: Modifier?): Modifier? {
        // Preserve omitted/null arguments and avoid creating nodes for bare layout scaffolding.
        if (modifier == null || modifier === Modifier) return modifier
        // Do not evaluate semantics lambdas. This also catches privacy overrides, cleared
        // semantics and the same marker forwarded through a custom composable.
        if (modifier.any { it is SemanticsModifier }) return modifier
        // A size-only spacer or a padding-only container has no pixels for Replay.
        if (modifier.all { it.javaClass === size || it.javaClass === fill || it.javaClass === padding }) {
            return modifier
        }
        return marker.then(modifier)
    }
}
