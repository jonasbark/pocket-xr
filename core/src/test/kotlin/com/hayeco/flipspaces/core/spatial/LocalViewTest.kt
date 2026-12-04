package com.hayeco.flipspaces.core.spatial

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Unreleased: local mode's projection on the phone's screen. */
class LocalViewTest {
    @Test
    fun aFoldablesInnerScreenSeesFarMoreThanTheGlassesFitGaveIt() {
        val local = LocalView.frustum(2248, 2480)
        val glassesFit = GlassesOptics.AURA.pictureFrustum(2248, 2480)
        assertEquals(67f, local.horizontalFovDeg, 2f)
        assertTrue(local.horizontalFovDeg > 1.5f * glassesFit.horizontalFovDeg)
    }
}
