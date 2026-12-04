package com.hayeco.flipspaces.core.pointer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Unreleased: local mode's touches on the Space drawn on the phone. */
class LocalTouchTest {
    private val w = 1000f
    private val h = 2000f

    @Test
    fun oneFingerPointsAndPressesWhereItIs() {
        val t = LocalTouch()
        assertEquals(listOf(PointerSignal.MoveTo(100f, 200f), PointerSignal.Down(at = Point(100f, 200f))), t.down(0, 100f, 200f, w, h))
        assertEquals(listOf(PointerSignal.MoveTo(150f, 260f)), t.move(mapOf(0 to (150f to 260f))))
        assertEquals(listOf(PointerSignal.MoveTo(150f, 260f), PointerSignal.Up(at = Point(150f, 260f))), t.up(0))
    }

    @Test
    fun aSecondFingerCancelsThePressAndScrollsAtTheMidpoint() {
        val t = LocalTouch()
        t.down(0, 400f, 1000f, w, h)
        val second = t.down(1, 600f, 1000f, w, h)
        assertEquals(listOf(PointerSignal.Cancel, PointerSignal.MoveTo(500f, 1000f)), second)
        // Both move up together by 100 px: a scroll, pad y up.
        val out = t.move(mapOf(0 to (400f to 900f), 1 to (600f to 900f)))
        assertTrue(out.first() == PadSignal.Scroll(0f, 0f, 0f, 0f, Phase.BEGIN))
        val s = out.last() as PadSignal.Scroll
        assertEquals(0.1f, s.dy, 1e-4f)
        assertEquals(0f, s.dx, 1e-4f)
        assertEquals(Phase.UPDATE, s.phase)
        val end = t.up(0).single() as PadSignal.Scroll
        assertEquals(Phase.END, end.phase)
        // The other finger lifting afterwards does nothing.
        assertTrue(t.up(1).isEmpty())
    }

    @Test
    fun fingersSpreadingIsAPinch() {
        val t = LocalTouch()
        t.down(0, 400f, 1000f, w, h)
        t.down(1, 600f, 1000f, w, h)
        val out = t.move(mapOf(0 to (300f to 1000f), 1 to (700f to 1000f)))
        assertEquals(PadSignal.Pinch(1f, Phase.BEGIN), out.first())
        assertEquals(2f, (out.last() as PadSignal.Pinch).factor, 1e-4f)
    }

    @Test
    fun aTwoFingerTapIsARightClick() {
        val t = LocalTouch()
        t.down(0, 400f, 1000f, w, h)
        t.down(1, 600f, 1000f, w, h)
        assertEquals(listOf(PointerSignal.SecondaryTap), t.up(1))
        assertTrue(t.up(0).isEmpty())
        // A new touch starts over.
        assertEquals(2, t.down(0, 10f, 10f, w, h).size)
    }

    @Test
    fun aCancelledPressLetsGoWithoutAClick() {
        val t = LocalTouch()
        t.down(0, 100f, 100f, w, h)
        assertEquals(listOf(PointerSignal.Cancel), t.cancel())
        assertEquals(2, t.down(0, 10f, 10f, w, h).size)
    }
}
