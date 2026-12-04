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
}
