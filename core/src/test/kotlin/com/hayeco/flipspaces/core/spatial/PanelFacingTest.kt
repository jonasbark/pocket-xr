package com.hayeco.flipspaces.core.spatial

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PanelFacingTest {
    @After fun reset() { PanelFacing.yawDeg = null }

    private val side = SpacePanel(1, "side", "a", "b", yawDeg = 35f, pitchDeg = 10f, curve = 0.8f)

    @Test fun withGlassesAWindowFacesTheHeadAndKeepsItsCurve() {
        val n = side.normal
        val toHead = -side.centreDir
        assertEquals(toHead.x, n.x, 1e-5f)
        assertEquals(toHead.z, n.z, 1e-5f)
        assertTrue(PanelCurve.isCurved(side))
    }

    @Test fun inLocalModeEveryWindowFacesTheViewFlat() {
        PanelFacing.yawDeg = 0f
        val forward = Vec3.direction(0f, 0f)
        // Straight out of the screen, whatever its yaw and pitch: no turn and no tilt.
        assertEquals(-forward.x, side.normal.x, 1e-5f)
        assertEquals(-forward.y, side.normal.y, 1e-5f)
        assertEquals(-forward.z, side.normal.z, 1e-5f)
        assertEquals(1f, side.up.y, 1e-5f)
        assertFalse(PanelCurve.isCurved(side))
        assertEquals(0f, PanelCurve.effective(side), 0f)
    }

    @Test fun theWindowsFollowTheViewWhenItTurns() {
        PanelFacing.yawDeg = 35f
        val forward = Vec3.direction(35f, 0f)
        assertEquals(-forward.x, side.normal.x, 1e-5f)
        assertEquals(-forward.z, side.normal.z, 1e-5f)
    }

    @Test fun fillScreenPutsOneWindowOverTheWholeView() {
        val view = LocalView.frustum(2480, 2248)
        val sized = side.copy(appWidthDp = 900f, appHeightDp = 600f, displayAreaDeg2 = 1200f)
        val f = LocalView.fill(sized, view, 20f)
        assertEquals(20f, f.yawDeg, 1e-4f)
        assertEquals(0f, f.pitchDeg, 1e-4f)
        assertEquals(view.horizontalFovDeg * LocalView.FILL, f.widthDeg, 1e-3f)
        assertEquals(view.verticalFovDeg * LocalView.FILL, f.heightDeg, 1e-3f)
        // Laid out again at the screen's shape, not the app's old size.
        assertEquals(0f, f.appWidthDp, 0f)
        assertEquals(0f, f.appHeightDp, 0f)
        assertEquals(0f, f.displayAreaDeg2, 0f)
        assertEquals(side.distanceM, f.distanceM, 0f)
    }
}
