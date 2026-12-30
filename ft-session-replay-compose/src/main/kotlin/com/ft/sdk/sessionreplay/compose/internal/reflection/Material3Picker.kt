package com.ft.sdk.sessionreplay.compose.internal.reflection

import androidx.compose.ui.layout.ModifierInfo
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.IntOffset
import com.ft.sdk.sessionreplay.compose.internal.reflection.Material3Draw.Kind

/** A Material day exposes the full localized date on its button and clears the numeric label.
 * Only accept short decimal labels corroborated by the picker's public accessibility text.
 * Never record a description, a custom cleared Text, or the result of a callback. */
internal object Material3Picker {
    data class Number(val value: String, val style: TextStyle)
    data class Range(val start: IntOffset, val end: IntOffset, val first: Boolean, val last: Boolean, val color: Long)
    data class Dial(val selector: Long, val selected: Long, val unselected: Long)

    private const val PACKAGE = Material3Draw.PACKAGE
    private const val SIMPLE = "androidx.compose.foundation.text.modifiers.TextStringSimpleElement"
    private const val SEMANTICS = "androidx.compose.ui.semantics.AppendedSemanticsElement"
    private fun field(type: String, name: String) = lazy { getClassSafe(type, false)?.getDeclaredFieldSafe(name, false) }
    private val properties by field(SEMANTICS, "properties")
    private val label by field(SIMPLE, "text")
    private val style by field(SIMPLE, "style")
    private val start by field(PACKAGE + "SelectedRangeInfo", "gridStartCoordinates")
    private val end by field(PACKAGE + "SelectedRangeInfo", "gridEndCoordinates")
    private val first by field(PACKAGE + "SelectedRangeInfo", "firstIsSelectionStart")
    private val last by field(PACKAGE + "SelectedRangeInfo", "lastIsSelectionEnd")
    private val band by field(PACKAGE + "DatePickerColors", "dayInSelectionRangeContainerColor")
    private val selector by field(PACKAGE + "TimePickerColors", "selectorColor")
    private val selected by field(PACKAGE + "TimePickerColors", "clockDialSelectedContentColor")
    private val unselected by field(PACKAGE + "TimePickerColors", "clockDialUnselectedContentColor")

    fun isDay(modifiers: List<ModifierInfo>): Boolean = modifiers.any {
        it.modifier.javaClass.name == SEMANTICS && Material3Draw.kind(properties?.getSafe(it.modifier)) == Kind.DAY
    }

    fun number(child: SemanticsNode, description: String, allowed: IntRange): Number? {
        if (!child.config.isClearingSemantics || child.config.contains(SemanticsProperties.EditableText) ||
            child.config.contains(SemanticsActions.SetText)) return null
        val mods = child.layoutInfo.getModifierInfo()
        if (mods.size != 2 || mods.last().modifier.javaClass.name != SIMPLE) return null
        val text = label?.getSafe(mods.last().modifier) as? String ?: return null
        if (!matches(text, description, allowed)) return null
        return Number(text, style?.getSafe(mods.last().modifier) as? TextStyle ?: return null)
    }

    internal fun matches(text: String, description: String, allowed: IntRange): Boolean {
        if (text.length !in 1..2 || !text.all { it.isDigit() }) return false
        val value = text.toIntOrNull() ?: return false
        if (value !in allowed) return false
        var i = 0
        while (i < description.length) {
            if (!description[i].isDigit()) {
                i++
                continue
            }
            val start = i
            while (i < description.length && description[i].isDigit()) i++
            if (i - start <= 2 && description.substring(start, i).toIntOrNull() == value) return true
        }
        return false
    }

    fun range(draw: Any): Range? {
        if (Material3Draw.kind(draw) != Kind.RANGE_DATES) return null
        val data = Material3Draw.read(draw, 0) ?: return null
        val colors = Material3Draw.read(draw, 1) ?: return null
        return Range(
            unpack(start?.getSafe(data) as? Long ?: return null),
            unpack(end?.getSafe(data) as? Long ?: return null),
            first?.getSafe(data) as? Boolean ?: return null,
            last?.getSafe(data) as? Boolean ?: return null,
            band?.getSafe(colors) as? Long ?: return null
        )
    }

    private fun unpack(value: Long) = IntOffset((value shr 32).toInt(), value.toInt())

    fun dial(draw: Any): Dial? {
        if (Material3Draw.kind(draw) != Kind.DIAL) return null
        val colors = Material3Draw.read(draw, 1) ?: return null
        return Dial(
            selector?.getSafe(colors) as? Long ?: return null,
            selected?.getSafe(colors) as? Long ?: return null,
            unselected?.getSafe(colors) as? Long ?: return null
        )
    }
}
