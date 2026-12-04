package com.hayeco.flipspaces.core.spatial

/**
 * Unreleased (local mode: the Space on the phone's own screen): windows that face the view, not the head.
 *
 * With glasses each window turns to face the head from its place on the sphere ([SpacePanel.normal]), and may curve
 * round it ([PanelCurve]), so it looks straight on wherever one looks. On the phone's flat screen nobody turns their
 * head: a window off to the side is seen at an angle and its curve bends it, both of which only make it harder to read
 * and to touch. While [yawDeg] is set every window faces the view's forward direction at that yaw, flat, so its
 * picture is a rectangle on the screen like a desktop window.
 */
object PanelFacing {
    /** The view's yaw the windows face, degrees, or null to face the head (the glasses). */
    @Volatile var yawDeg: Float? = null

    /** Whether windows face the view flat ([yawDeg] set). */
    val flat: Boolean get() = yawDeg != null

    /** The direction the windows look out of the screen along, or null when they face the head. */
    fun forward(): Vec3? = yawDeg?.takeIf { it.isFinite() }?.let { Vec3.direction(it, 0f) }
}
