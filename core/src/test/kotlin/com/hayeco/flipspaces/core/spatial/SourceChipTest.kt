package com.hayeco.flipspaces.core.spatial

import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Unreleased (Jonas: "show the remote icon next to the back icon on top of the window"): the Mac window's source chip. */
class SourceChipTest {
    private val mac = SpacePanel(id = 1, label = "Safari", packageName = "pkg", activityName = "Mac1", yawDeg = 0f, pitchDeg = 0f, widthDeg = 40f, heightDeg = 25f, distanceM = 1.5f)

    @Test
    fun theChipSitsRightOfBackAndLeftOfMoveOnTheControlsRow() {
        val l = WindowControls.layout(mac)
        val chip = WindowControls.sourceChip(mac, l, 3)
        assertNotNull(chip)
        chip!!
        val back = l.of(WindowControls.Control.BACK)
        val move = l.of(WindowControls.Control.MOVE)
        assertTrue(chip[0] > back.u1)
        assertTrue(chip[2] < move.u0)
        assertTrue(chip[1] == back.v0 && chip[3] == back.v1)
        // Aiming at the chip hits no control.
        assertTrue(l.places.none { it.u0 < chip[2] && it.u1 > chip[0] && it.v0 < chip[3] && it.v1 > chip[1] })
    }

    @Test
    fun aNarrowWindowHasNoChipRatherThanOneOverMove() {
        val narrow = mac.copy(widthDeg = 8f)
        assertNull(WindowControls.sourceChip(narrow, WindowControls.layout(narrow), 6))
    }
}
