package com.hayeco.flipspaces.core.spatial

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

    /** How much of the screen a filled window covers, so its edges stay in sight. */
    const val FILL = 0.98f

    /**
     * Unreleased (local mode's "Fill screen"): [panel] straight ahead of the view at [viewYawDeg], as wide and high as
     * [FILL] of [frustum], so on the phone one window is the whole screen. The windows are flat and face the view there
     * ([PanelFacing]), so the angles fill it exactly. The app is laid out again at the screen's shape: its own size is
     * cleared ([SpacePanel.appWidthDp]).
     */
    fun fill(panel: SpacePanel, frustum: ViewFrustum, viewYawDeg: Float): SpacePanel = panel.copy(
        yawDeg = wrapDegrees(viewYawDeg),
        pitchDeg = 0f,
        widthDeg = (frustum.horizontalFovDeg * FILL).coerceIn(PanelLimits.MIN_SIZE_DEG, PanelLimits.MAX_WIDTH_DEG),
        heightDeg = (frustum.verticalFovDeg * FILL).coerceIn(PanelLimits.MIN_SIZE_DEG, PanelLimits.MAX_HEIGHT_DEG),
        curve = 0f,
        appWidthDp = 0f,
        appHeightDp = 0f,
        displayAreaDeg2 = 0f,
    )
}
