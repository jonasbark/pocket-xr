package com.hayeco.flipspaces.core.spatial

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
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

    private val view = LocalView.frustum(2480, 2248)

    /** [p]'s left, top, right and bottom on the screen, -1 to 1 (up is 1), seen from a view turned to [yaw]. */
    private fun onScreen(p: SpacePanel, yaw: Float): FloatArray {
        PanelFacing.yawDeg = yaw
        val f = Vec3.direction(yaw, 0f)
        val r = Vec3.direction(yaw + 90f, 0f)
        val tx = kotlin.math.tan(view.horizontalFovDeg * DEG / 2f)
        val ty = kotlin.math.tan(view.verticalFovDeg * DEG / 2f)
        fun sx(v: Vec3) = (v dot r) / (v dot f) / tx
        fun sy(v: Vec3) = v.y / (v dot f) / ty
        val c = p.centre
        val tl = c - p.right * (p.widthM / 2f) + p.up * (p.heightM / 2f)
        val br = c + p.right * (p.widthM / 2f) - p.up * (p.heightM / 2f)
        return floatArrayOf(sx(tl), sy(tl), sx(br), sy(br))
    }

    /**
     * [l], [t], [r], [b] are on the part of the screen snaps share, -1 to 1 (up is 1): the screen less
     * [LocalView.insetsM], so the window's controls, grab band and resize corner stay on the screen.
     */
    private fun assertCovers(snap: LocalView.Snap, l0: Float, t0: Float, r0: Float, b0: Float, yaw: Float = 20f) {
        val sized = side.copy(appWidthDp = 900f, appHeightDp = 600f, displayAreaDeg2 = 1200f)
        val d = LocalView.SNAP_DISTANCE_M
        val halfW = d * kotlin.math.tan(view.horizontalFovDeg * DEG / 2f)
        val halfH = d * kotlin.math.tan(view.verticalFovDeg * DEG / 2f)
        val m = LocalView.insetsM(sized)
        val sl = -1f + m.left / halfW; val sr = 1f - m.right / halfW
        val st = 1f - m.top / halfH; val sb = -1f + m.bottom / halfH
        fun sx(v: Float) = sl + (sr - sl) * (v + 1f) / 2f
        fun sy(v: Float) = sb + (st - sb) * (v + 1f) / 2f
        val l = sx(l0); val r = sx(r0); val t = sy(t0); val b = sy(b0)
        val e = onScreen(LocalView.place(sized, view, yaw, snap), yaw)
        assertEquals("$snap left", l, e[0], 1e-3f)
        assertEquals("$snap top", t, e[1], 1e-3f)
        assertEquals("$snap right", r, e[2], 1e-3f)
        assertEquals("$snap bottom", b, e[3], 1e-3f)
    }

    @Test fun aWindowIsInViewWhileItsMiddleIsOnTheScreen() {
        val p = SpacePanel(1, "Chrome", "pkg", "act", yawDeg = 30f, pitchDeg = 0f)
        val half = view.horizontalFovDeg / 2f
        org.junit.Assert.assertTrue(LocalView.inView(p, view, viewYawDeg = 30f))
        org.junit.Assert.assertTrue(LocalView.inView(p, view, viewYawDeg = 30f - half + 1f))
        org.junit.Assert.assertFalse(LocalView.inView(p, view, viewYawDeg = 30f - half - 1f))
        org.junit.Assert.assertFalse(LocalView.inView(p.copy(yawDeg = 170f), view, viewYawDeg = -170f + half + 1f))
        org.junit.Assert.assertTrue(LocalView.inView(p.copy(yawDeg = 175f), view, viewYawDeg = -175f))
    }

    @Test fun fillScreenLeavesTheWindowsControlsOnTheScreen() {
        val m = LocalView.insetsM(side)
        org.junit.Assert.assertTrue(m.top > 0f && m.left > 0f && m.right > 0f && m.bottom > 0f)
        val ctl = WindowControls.layout(LocalView.place(side, view, 20f, LocalView.Snap.FULL))
        org.junit.Assert.assertTrue("the controls' row fits above", ctl.gapM + ctl.heightM <= m.top)
    }

    @Test fun fillScreenCoversTheWholeView() {
        assertCovers(LocalView.Snap.FULL, -1f, 1f, 1f, -1f)
        val f = LocalView.place(side.copy(appWidthDp = 900f, appHeightDp = 600f, displayAreaDeg2 = 1200f), view, 20f, LocalView.Snap.FULL)
        // Laid out again at the screen's shape, not the app's old size.
        assertEquals(0f, f.appWidthDp, 0f)
        assertEquals(0f, f.appHeightDp, 0f)
        assertEquals(0f, f.displayAreaDeg2, 0f)
    }

    @Test fun halvesAndCornersMeetEdgeToEdge() {
        assertCovers(LocalView.Snap.LEFT, -1f, 1f, 0f, -1f)
        assertCovers(LocalView.Snap.RIGHT, 0f, 1f, 1f, -1f)
        assertCovers(LocalView.Snap.TOP, -1f, 1f, 1f, 0f)
        assertCovers(LocalView.Snap.BOTTOM, -1f, 0f, 1f, -1f)
        assertCovers(LocalView.Snap.TOP_LEFT, -1f, 1f, 0f, 0f)
        assertCovers(LocalView.Snap.TOP_RIGHT, 0f, 1f, 1f, 0f)
        assertCovers(LocalView.Snap.BOTTOM_LEFT, -1f, 0f, 0f, -1f)
        assertCovers(LocalView.Snap.BOTTOM_RIGHT, 0f, 0f, 1f, -1f, yaw = -130f)
    }
}

class LocalEdgeSnapTest {
    @Test
    fun anEdgeTakesItsHalfACornerItsQuarterTheTopTheWholeScreen() {
        assertEquals(LocalView.Snap.LEFT, LocalView.edgeSnap(-0.95f, 0f))
        assertEquals(LocalView.Snap.RIGHT, LocalView.edgeSnap(0.95f, 0.2f))
        assertEquals(LocalView.Snap.FULL, LocalView.edgeSnap(0f, 0.95f))
        assertEquals(LocalView.Snap.TOP_LEFT, LocalView.edgeSnap(-0.95f, 0.95f))
        assertEquals(LocalView.Snap.BOTTOM_RIGHT, LocalView.edgeSnap(0.95f, -0.95f))
    }

    @Test
    fun theMiddleAndTheBottomEdgeAloneDoNotSnap() {
        assertNull(LocalView.edgeSnap(0.5f, -0.3f))
        assertNull(LocalView.edgeSnap(0f, -0.95f))
    }
}

class PanelOrderRaiseOnlyTest {
    @Test
    fun onThePhoneARaisedFartherWindowIsDrawnInFront() {
        val near = SpacePanel(1, "near", "a", "", 0f, 0f, distanceM = 1f)
        val far = SpacePanel(2, "far", "b", "", 0f, 0f, distanceM = 2f)
        try {
            PanelOrder.raiseOnly = false
            assertEquals(listOf(far, near), PanelOrder.backToFront(listOf(near, far)))
            PanelOrder.raiseOnly = true
            assertEquals(listOf(near, far), PanelOrder.backToFront(listOf(near, far)))
        } finally {
            PanelOrder.raiseOnly = false
        }
    }
}

class SpaceLayoutLowerTest {
    @Test
    fun aLoweredWindowIsDrawnFirstAndTheNextOneIsInFront() {
        val a = SpacePanel(1, "a", "a", "", 0f, 0f)
        val b = SpacePanel(2, "b", "b", "", 0f, 0f)
        val c = SpacePanel(3, "c", "c", "", 0f, 0f)
        val lowered = SpaceLayout(panels = listOf(a, b, c)).lower(3)
        assertEquals(listOf(3, 1, 2), lowered.panels.map { it.id })
    }
}
