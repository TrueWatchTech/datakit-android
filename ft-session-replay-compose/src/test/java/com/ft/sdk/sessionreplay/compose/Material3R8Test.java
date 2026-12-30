package com.ft.sdk.sessionreplay.compose;

import com.ft.sdk.sessionreplay.compose.internal.reflection.Material3R8;
import com.ft.sdk.sessionreplay.compose.internal.reflection.MaterialControlReader.Indicator;
import com.ft.sdk.sessionreplay.utils.GlobalBounds;

import org.junit.Test;

import kotlin.jvm.functions.Function0;
import kotlin.jvm.functions.Function1;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/** Java lambdas supply synthetic classes with arbitrary field names and capture order. */
public class Material3R8Test {
    private static final Material3R8 READER = Material3R8.INSTANCE;
    private static final GlobalBounds BAR = new GlobalBounds(0, 0, 200, 6);
    private static final long GREEN = 0xff00827600000000L;
    private static final long TRACK = 0xffb9dccd00000000L;
    private static final long LINE = 0xffe6e8f200000000L;

    private static Object unexpected(Object... ignored) {
        throw new AssertionError("Replay executed a callback");
    }

    private static Function1<Object, Object> stop(long color, int classId) {
        return scope -> unexpected(classId, color);
    }

    private static Function1<Object, Object> bar(long a, long b, int cap, float gap, Function1<Object, Object> marker) {
        Function0<Float> progress = () -> { throw new AssertionError("Replay evaluated progress"); };
        return scope -> unexpected(marker, b, gap, a, progress, cap);
    }

    private static Function1<Object, Object> line(float thickness, long color) {
        return scope -> unexpected(color, thickness);
    }

    @Test public void followsMarkerEvenWhenColorOrderAndValuesChangeOnTheSameClass() {
        Indicator first = READER.linear(bar(GREEN, TRACK, 1, 4f, stop(GREEN, 17)), BAR);
        assertEquals(GREEN, first.getColor());
        assertEquals(TRACK, first.getBackground());
        assertEquals(Long.valueOf(GREEN), first.getStopColor());
        assertEquals(4f, first.getGap(), 0f);
        assertTrue(first.getRounded());
        Indicator next = READER.linear(bar(GREEN, LINE, 0, 0f, stop(LINE, 17)), BAR);
        assertEquals(LINE, next.getColor());
        assertEquals(GREEN, next.getBackground());
        assertEquals(Long.valueOf(LINE), READER.dividerColor(line(1f, LINE), () -> null));
        assertEquals(Long.valueOf(GREEN), READER.dividerColor(line(1f, GREEN), () -> null));
    }

    @Test public void rejectsMissingAmbiguousOrUnrelatedMarker() {
        assertNull(READER.linear(bar(GREEN, TRACK, 1, 4f, null), BAR));
        assertNull(READER.linear(bar(GREEN, TRACK, 1, 4f, stop(LINE, 0)), BAR));
        assertNull(READER.linear(bar(GREEN, GREEN, 1, 4f, stop(GREEN, 0)), BAR));
        assertNull(READER.linear(bar(GREEN, TRACK, 1, 4f, line(1f, GREEN)), BAR));
        assertNull(READER.linear(bar(GREEN, TRACK, 1, 4f, scope -> unexpected()), BAR));
    }

    @Test public void rejectsInvalidStrokeBoundsOrPackedColor() {
        assertNull(READER.linear(bar(GREEN, TRACK, 3, 4f, stop(GREEN, 0)), BAR));
        assertNull(READER.linear(bar(GREEN, TRACK, 1, Float.NaN, stop(GREEN, 0)), BAR));
        assertNull(READER.linear(bar(GREEN, TRACK, 1, -1f, stop(GREEN, 0)), BAR));
        assertNull(READER.linear(bar(GREEN, 15L, 1, 4f, stop(GREEN, 0)), BAR));
        assertNull(READER.linear(bar(GREEN, TRACK, 1, 4f, stop(GREEN, 0)), new GlobalBounds(0, 0, 6, 6)));
        assertEquals(Long.valueOf(TRACK), READER.dividerColor(line(1f, 42L), () -> TRACK));
        assertNull(READER.dividerColor(line(2f, LINE), () -> TRACK));
        assertNull(READER.dividerColor(stop(LINE, 1), () -> TRACK));
        assertNull(READER.dividerColor((Function1<Object, Object>) scope -> unexpected(), () -> TRACK));
    }
}
