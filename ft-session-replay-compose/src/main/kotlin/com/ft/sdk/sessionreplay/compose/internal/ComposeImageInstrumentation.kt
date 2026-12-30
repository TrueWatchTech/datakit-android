package com.ft.sdk.sessionreplay.compose.internal

import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsConfiguration
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.SemanticsPropertyKey
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.semantics.semantics

// Keep decorative images out of accessibility labels and roles. Only Replay interprets this key.
private val imageKey = SemanticsPropertyKey<Boolean>("_ft_replay_image") { parent, _ -> parent }

/** Called directly from ft-plugin. A defaulted Modifier is passed as null by the Compose compiler. */
internal object ComposeImageInstrumentation {
    private val marker = Modifier.semantics { this[imageKey] = true }

    @JvmStatic
    fun mark(modifier: Modifier?, contentDescription: String?): Modifier {
        val original = modifier ?: Modifier
        return if (contentDescription == null) original.then(marker) else original
    }
}

internal fun SemanticsConfiguration.replayRole(): Role? =
    getOrNull(SemanticsProperties.Role) ?: if (!isClearingSemantics && contains(imageKey)) Role.Image else null
