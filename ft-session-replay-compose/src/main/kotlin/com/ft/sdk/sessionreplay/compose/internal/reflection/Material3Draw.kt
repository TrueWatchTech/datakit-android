package com.ft.sdk.sessionreplay.compose.internal.reflection

import androidx.compose.runtime.State
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ModifierInfo
import com.ft.sdk.sessionreplay.compose.internal.reflection.MaterialControlReader.Indicator
import com.ft.sdk.sessionreplay.utils.GlobalBounds
import java.util.concurrent.ConcurrentHashMap

/**
 * Material 3 1.4 uses invokedynamic. D8 names captured arguments f$0, f$1, ...
 * Match the owner and the complete parameter list, never the generated lambda number.
 * Unknown layouts (including rewritten captures after shrinking) use the normal fallback.
 * Only cache metadata. Never run a draw, progress or tick callback.
 */
internal object Material3Draw {
    const val PACKAGE = "androidx.compose.material3."
    private const val CACHE = PACKAGE + "CheckDrawingCache"
    private val checkPath by lazy { getClassSafe(CACHE, false)?.getDeclaredFieldSafe("checkPath", false) }
    private val readers = ConcurrentHashMap<Class<*>, Captures>()
    private val state = State::class.java.name
    private val stroke = Stroke::class.java.name
    private val slider = listOf(
        "long", "long", "long", "long", "float", "float", Function2::class.java.name, Function3::class.java.name
    )

    enum class Kind(val owner: String, val signature: List<String>) {
        CHECKBOX("CheckboxKt", listOf(state, state, stroke, state, state, state, stroke, CACHE)),
        RADIO("RadioButtonKt", listOf(state, state)),
        DIVIDER("DividerKt", listOf("float", "long")),
        SLIDER_STOP("SliderDefaults", listOf(PACKAGE + "SliderColors", "boolean")),
        LINEAR_STOP("ProgressIndicatorKt", listOf("long", "int")),
        CAROUSEL(
            "carousel.CarouselItemScopeImpl",
            listOf(PACKAGE + "carousel.CarouselItemScopeImpl", "androidx.compose.ui.graphics.Shape", "androidx.compose.ui.unit.Density")
        ),
        REFRESH("pulltorefresh.PullToRefreshDefaults", emptyList()),
        RANGE_DATES("DatePickerKt", listOf(PACKAGE + "SelectedRangeInfo", PACKAGE + "DatePickerColors")),
        DIAL("TimePickerKt", listOf(PACKAGE + "AnalogTimePickerState", PACKAGE + "TimePickerColors")),
        DAY("DatePickerKt", listOf(String::class.java.name)),
        SCRIM("ModalBottomSheetKt", listOf("long", state)),
        LINEAR(
            "ProgressIndicatorKt",
            listOf("int", "float", Function0::class.java.name, "long", "long", Function1::class.java.name)
        ),
        CIRCLE(
            "ProgressIndicatorKt",
            listOf(Function0::class.java.name, "int", "float", "float", "long", stroke, "long")
        ),
        MOVING_BAR("ProgressIndicatorKt", listOf("int", "float", state, "long", state, "long", state, state)),
        SPINNER("ProgressIndicatorKt", listOf(state, "int", "float", "float", state, state, "long", stroke, "long")),
        SLIDER("SliderDefaults", listOf("float", PACKAGE + "SliderState") + slider + listOf("boolean", "boolean")),
        RANGE("SliderDefaults", listOf("float", PACKAGE + "RangeSliderState") + slider),
        FIELD(
            "internal.TextFieldImplKt",
            listOf("androidx.compose.ui.graphics.Shape", "androidx.compose.ui.graphics.ColorProducer")
        );

        val prefix = PACKAGE + owner + "\$\$ExternalSyntheticLambda"
    }

    private class Captures(type: Class<*>) {
        val fields = type.declaredFields.filterNot { java.lang.reflect.Modifier.isStatic(it.modifiers) }
            .associateBy { it.name }.let { byName -> List(byName.size) { byName["f\$$it"] } }
        val kind = identify(type.name, fields.map { it?.type?.name })

        init {
            if (kind != null) fields.forEach { it?.isAccessible = true }
        }
    }

    internal fun identify(name: String, signature: List<String?>): Kind? =
        Kind.values().firstOrNull { name.startsWith(it.prefix) && signature == it.signature }

    fun isSurface(modifiers: List<ModifierInfo>): Boolean =
        modifiers.any { it.modifier.javaClass.name == PACKAGE + "MinimumInteractiveModifier" } &&
            modifiers.any { it.modifier.javaClass.name == "androidx.compose.foundation.BackgroundElement" }

    fun kind(draw: Any?): Kind? {
        val type = draw?.javaClass ?: return null
        if (!type.name.startsWith(PACKAGE)) return null
        return try {
            readers.getOrPut(type) { Captures(type) }.kind
        } catch (_: SecurityException) {
            null
        } catch (_: LinkageError) {
            null
        }
    }

    fun read(draw: Any, index: Int): Any? = readers[draw.javaClass]?.fields?.getOrNull(index)?.getSafe(draw)

    private val sliderSteps by lazy { getClassSafe(PACKAGE + "SliderState", false)?.getDeclaredFieldSafe("steps", false) }
    private val rangeSteps by lazy { getClassSafe(PACKAGE + "RangeSliderState", false)?.getDeclaredFieldSafe("steps", false) }

    // Range thumb semantics only describe their own subrange. Read the full
    // step count, without allocating the state's tick array or invoking drawTick.
    fun ticks(draw: Any, range: Boolean): MaterialControlReader.Ticks? {
        val tick = read(draw, 9) as? Function3<*, *, *, *> ?: return null
        if (!tick.javaClass.name.startsWith(PACKAGE + "SliderDefaults\$Track\$")) return null
        val field = if (range) rangeSteps else sliderSteps
        val steps = field?.getSafe(read(draw, 1)) as? Int ?: return null
        if (steps <= 0) return null
        val active = read(draw, 5) as? Long ?: return null
        val inactive = read(draw, 4) as? Long ?: return null
        return MaterialControlReader.Ticks(steps, active, inactive)
    }

    private fun state(draw: Any, index: Int): Float? {
        val value = (read(draw, index) as? State<*>)?.value as? Float ?: return null
        return value.takeIf { it.isFinite() }
    }

    fun indicator(draw: Any, kind: Kind, area: GlobalBounds): Indicator? {
        val circle = kind == Kind.CIRCLE || kind == Kind.SPINNER
        val gap = read(draw, if (circle) 2 else 1) as? Float ?: return null
        if (!gap.isFinite() || gap < 0f) return null
        if (circle) {
            val spinning = kind == Kind.SPINNER
            val track = read(draw, if (spinning) 6 else 4) as? Long ?: return null
            val stroke = read(draw, if (spinning) 7 else 5) as? Stroke ?: return null
            val color = read(draw, if (spinning) 8 else 6) as? Long ?: return null
            if (!spinning) return Indicator(area, color, track, stroke, gap)
            val sweep = state(draw, 0)?.coerceIn(0f, 1f) ?: return null
            val rotation = state(draw, 4) ?: return null
            val offset = state(draw, 5) ?: return null
            return Indicator(area, color, track, stroke, gap, sweep = sweep, startAngle = rotation + offset)
        }
        if (kind != Kind.LINEAR && kind != Kind.MOVING_BAR) return null
        val rounded = read(draw, 0) == 1 // StrokeCap.Round
        val track = read(draw, 3) as? Long ?: return null
        val color = read(draw, if (kind == Kind.LINEAR) 4 else 5) as? Long ?: return null
        val bars = if (kind == Kind.MOVING_BAR) {
            // Read the animated ends of each segment, never call the application's progress callback.
            val head = state(draw, 2) ?: return null
            val tail = state(draw, 4) ?: return null
            val secondHead = state(draw, 6) ?: return null
            val secondTail = state(draw, 7) ?: return null
            listOf(secondTail..secondHead, tail..head)
        } else null
        val stop = if (kind == Kind.LINEAR) read(draw, 5) else null
        val stopColor = if (stop != null && Material3Draw.kind(stop) == Kind.LINEAR_STOP) {
            read(stop, 0) as? Long
        } else null
        return Indicator(area, color, track, null, gap, bars = bars, rounded = rounded, stopColor = stopColor)
    }

    fun checkPath(draw: Any): Path? = checkPath?.getSafe(read(draw, 7)) as? Path
}
