package com.hayeco.flipspaces.core.spatial

import kotlin.math.atan2
import kotlin.math.sqrt
import kotlin.math.tan

/**
 * Unreleased (local mode: the Space on the phone's own screen with no glasses): the phone's projection. The glasses'
 * optics ([GlassesOptics.pictureFrustum]) fit the phone's picture into a glasses panel, which leaves a 2248 x 2480 inner
 * screen about 37 degrees of view, so one window filled it. On the phone the whole screen is the view, [DIAGONAL_FOV_DEG]
 * on its diagonal, so windows sit in it at the size a glasses wearer sees them, with room around.
 */
object LocalView {
    /** The view on the screen's diagonal: on the Find N5's inner screen about 67 by 72 degrees. */
    const val DIAGONAL_FOV_DEG = 90f

    fun frustum(width: Int, height: Int): ViewFrustum = ViewFrustum(width.coerceAtLeast(1), height.coerceAtLeast(1), DIAGONAL_FOV_DEG)

    /** How near a screen edge a dragged window's drop snaps it ([edgeSnap]): the outer 12 % of each half of the view. */
    const val EDGE_SHARE = 0.88f

    /**
     * Unreleased (local mode: "I can't snap a window by moving it to an edge"): where a window dragged by its bar is
     * let go, [x] and [y] from the view's middle as shares of its half width and height (right and up positive),
     * as on a desktop: the left or right edge takes that half, a corner its quarter, the top edge the whole screen.
     * The bottom edge alone is the bar's, so nothing; elsewhere null, the window stays where it was dropped.
     */
    fun edgeSnap(x: Float, y: Float): Snap? {
        val left = x <= -EDGE_SHARE
        val right = x >= EDGE_SHARE
        val top = y >= EDGE_SHARE
        val bottom = y <= -EDGE_SHARE
        return when {
            top && left -> Snap.TOP_LEFT
            top && right -> Snap.TOP_RIGHT
            bottom && left -> Snap.BOTTOM_LEFT
            bottom && right -> Snap.BOTTOM_RIGHT
            left -> Snap.LEFT
            right -> Snap.RIGHT
            top -> Snap.FULL
            else -> null
        }
    }

    /**
     * Unreleased (local mode): a part of the phone's screen a window can be snapped to, as fractions of the screen
     * from its top left corner.
     */
    enum class Snap(val left: Float, val top: Float, val right: Float, val bottom: Float) {
        FULL(0f, 0f, 1f, 1f),
        LEFT(0f, 0f, 0.5f, 1f),
        RIGHT(0.5f, 0f, 1f, 1f),
        TOP(0f, 0f, 1f, 0.5f),
        BOTTOM(0f, 0.5f, 1f, 1f),
        TOP_LEFT(0f, 0f, 0.5f, 0.5f),
        TOP_RIGHT(0.5f, 0f, 1f, 0.5f),
        BOTTOM_LEFT(0f, 0.5f, 0.5f, 1f),
        BOTTOM_RIGHT(0.5f, 0.5f, 1f, 1f),
    }

    /** How far in front of the view snapped windows sit: all on one flat plane, so they meet edge to edge. */
    const val SNAP_DISTANCE_M = PanelLimits.DEFAULT_DISTANCE

    /**
     * Unreleased (local mode's Fill screen and snaps): [panel] over [snap]'s part of [frustum], seen from a view
     * turned to [viewYawDeg]. The windows are flat and face the view there ([PanelFacing]), so every snapped window
     * lies on the plane [SNAP_DISTANCE_M] ahead, and its direction, distance and angles are worked out from its
     * rectangle on that plane. The app is laid out again at the new shape: its own size is cleared
     * ([SpacePanel.appWidthDp]).
     */
    /**
     * Unreleased (the bar's window icons): whether [panel]'s middle is on the screen looking along [viewYawDeg], so a tap
     * on its icon only raises it; one off the screen is brought in front instead.
     */
    fun inView(panel: SpacePanel, frustum: ViewFrustum, viewYawDeg: Float): Boolean =
        kotlin.math.abs(wrapDegrees(panel.yawDeg - viewYawDeg)) < frustum.horizontalFovDeg / 2f

    /** Margins on the snap plane, metres: what a snapped window leaves free at each screen edge ([insetsM]). */
    data class Insets(val left: Float, val top: Float, val right: Float, val bottom: Float)

    /**
     * Unreleased (Jonas: "when I snapped a window to maximize it, it's really difficult to make the window smaller again
     * or moving it"): a window's Move pill and buttons float above it, an app's Wide view below it, and the grab band and
     * resize corner just outside its sides. Filling the screen edge to edge put them all off it. Snaps share the screen
     * less these margins: the controls' row (at its largest) at the top, and for apps at the bottom, the grab band at
     * the sides (and at the bottom of Pocket XR's own windows).
     */
    fun insetsM(panel: SpacePanel): Insets {
        val d = SNAP_DISTANCE_M
        val controls = (1f + WindowControls.GAP_SHARE) * WindowControls.MAX_HEIGHT_PER_M * d * 1.1f
        val band = d * tan((PanelHitTester.FRAME_INSET_DEG + PanelHitTester.FRAME_DEG) * DEG)
        return Insets(band, controls, band, if (panel.isApp) controls else band)
    }

    /**
     * Unreleased (Jonas, head tracking off on the glasses: "I can drag windows out of the view field on top - it then
     * shows faded out corner on top"): with the view fixed, [panel] moved just far enough to be wholly on screen (with its
     * controls row above and grab band around, [insetsM]) about the view's centre [viewYawDeg], [viewPitchDeg]; a
     * window larger than the screen is centred on it that way. Its size and distance stay.
     */
    fun keepInView(panel: SpacePanel, frustum: ViewFrustum, viewYawDeg: Float, viewPitchDeg: Float): SpacePanel {
        val m = insetsM(panel)
        fun deg(sizeM: Float) = atan2(sizeM, SNAP_DISTANCE_M) * RAD
        fun fit(at: Float, size: Float, centre: Float, half: Float, lowM: Float, highM: Float): Float {
            val lo = centre - half + deg(lowM) + size / 2f
            val hi = centre + half - deg(highM) - size / 2f
            return if (lo <= hi) at.coerceIn(lo, hi) else (lo + hi) / 2f
        }
        val yawOff = wrapDegrees(panel.yawDeg - viewYawDeg)
        val yaw = fit(yawOff, panel.widthDeg, 0f, frustum.horizontalFovDeg / 2f, m.left, m.right)
        val pitch = fit(panel.pitchDeg, panel.heightDeg, viewPitchDeg, frustum.verticalFovDeg / 2f, m.bottom, m.top)
        if (yaw == yawOff && pitch == panel.pitchDeg) return panel
        return panel.copy(yawDeg = wrapDegrees(viewYawDeg + yaw), pitchDeg = pitch.coerceIn(-PanelLimits.MAX_PITCH, PanelLimits.MAX_PITCH))
    }

    fun place(panel: SpacePanel, frustum: ViewFrustum, viewYawDeg: Float, snap: Snap): SpacePanel {
        val d = SNAP_DISTANCE_M
        // The screen's half width and height on the plane, and the part of it snaps share ([insetsM]).
        val halfW = d * tan(frustum.horizontalFovDeg * DEG / 2f)
        val halfH = d * tan(frustum.verticalFovDeg * DEG / 2f)
        val m = insetsM(panel)
        val left = -halfW + m.left
        val right = halfW - m.right
        val top = halfH - m.top
        val bottom = -halfH + m.bottom
        val x = left + (right - left) * (snap.left + snap.right) / 2f
        val y = top - (top - bottom) * (snap.top + snap.bottom) / 2f
        val wM = (right - left) * (snap.right - snap.left)
        val hM = (top - bottom) * (snap.bottom - snap.top)
        val dist = sqrt(d * d + x * x + y * y)
        return panel.copy(
            yawDeg = wrapDegrees(viewYawDeg + atan2(x, d) * RAD),
            pitchDeg = (atan2(y, sqrt(d * d + x * x)) * RAD).coerceIn(-PanelLimits.MAX_PITCH, PanelLimits.MAX_PITCH),
            distanceM = dist,
            widthDeg = PadWindowMath.angleFor(wM, dist).coerceIn(PanelLimits.MIN_SIZE_DEG, PanelLimits.MAX_WIDTH_DEG),
            heightDeg = PadWindowMath.angleFor(hM, dist).coerceIn(PanelLimits.MIN_SIZE_DEG, PanelLimits.MAX_HEIGHT_DEG),
            curve = 0f,
            appWidthDp = 0f,
            appHeightDp = 0f,
            displayAreaDeg2 = 0f,
        )
    }
}
