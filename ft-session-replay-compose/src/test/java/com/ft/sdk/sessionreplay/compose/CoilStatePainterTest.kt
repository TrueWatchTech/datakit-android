package com.ft.sdk.sessionreplay.compose

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.painter.ColorPainter
import androidx.compose.ui.graphics.painter.Painter
import com.ft.sdk.sessionreplay.compose.internal.reflection.CoilStatePainter
import com.ft.sdk.sessionreplay.compose.internal.utils.ReflectionUtils
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

class CoilStatePainterTest {
    private val red = ColorPainter(Color.Red)
    private val blue = ColorPainter(Color.Blue)

    private class Direct(var state: State) {
        class State(val painter: Painter?)
    }

    private class Flow {
        interface State { val painter: Painter? }
        class Image(override val painter: Painter?) : State
        val state = MutableStateFlow<State>(Image(null))
    }

    private class Broken {
        class State(val painter: Painter?)
        val state: State get() = error("unavailable")
    }

    @Test fun directStateTracksChangesAndClearsThePreviousImage() {
        val resolver = CoilStatePainter(Direct::class.java)
        val request = Direct(Direct.State(red))
        assertSame(red, resolver.resolve(request))
        request.state = Direct.State(blue)
        assertSame(blue, resolver.resolve(request))
        request.state = Direct.State(null)
        assertNull(resolver.resolve(request))
    }

    @Test fun flowUsesTheCurrentStateWithoutCollectingIt() {
        val resolver = CoilStatePainter(Flow::class.java)
        val request = Flow()
        assertNull(resolver.resolve(request))
        request.state.value = Flow.Image(red)
        assertSame(red, resolver.resolve(request))
        request.state.value = Flow.Image(blue)
        assertSame(blue, resolver.resolve(request))
    }

    @Test fun unavailableOrIncompatibleCoilDoesNotBreakOtherPainters() {
        assertNull(CoilStatePainter(null).resolve(red))
        assertNull(CoilStatePainter(Direct::class.java).resolve(Flow()))
        assertNull(CoilStatePainter(Broken::class.java).resolve(Broken()))
        assertSame(red, ReflectionUtils().unwrapAsyncPainter(red))
    }
}
