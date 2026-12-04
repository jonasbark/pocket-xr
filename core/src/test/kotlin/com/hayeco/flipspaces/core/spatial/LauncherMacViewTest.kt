package com.hayeco.flipspaces.core.spatial

import com.hayeco.flipspaces.core.AppEntry
import com.hayeco.flipspaces.core.mac.MacAppInfo
import com.hayeco.flipspaces.core.mac.MacAppTile
import com.hayeco.flipspaces.core.mac.MacShared
import com.hayeco.flipspaces.core.mac.MacTile
import com.hayeco.flipspaces.core.mac.MacWindowInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Unreleased (the Mac view): the launcher's All apps pages show only the connected Mac's windows, then its apps. */
class LauncherMacViewTest {
    private val shared = MacShared(
        true, "MacBook", listOf(MacWindowInfo(7, "Safari", "com.apple.Safari", "Start", 1200f, 800f)), emptyMap(),
        listOf(MacAppInfo("com.apple.Safari", "Safari"), MacAppInfo("com.apple.TextEdit", "TextEdit")),
    )
    private val phone = listOf(AppEntry("Chrome", "com.android.chrome", "Main"), AppEntry("Settings", "com.android.settings", "S"))

    private fun launcher() = XrLauncher().apply {
        macTiles = MacTile.tiles(shared, "own")
        setApps(phone + MacAppTile.tiles(shared, "own"))
    }

    @Test
    fun allAppsListsThePhonesAndTheMacsApps() {
        val l = launcher()
        assertEquals(listOf("Chrome", "Safari", "Settings", "TextEdit"), l.matches().map { it.label })
    }

    @Test
    fun theMacViewShowsTheMacsWindowsThenItsAppsAndSearchesThere() {
        val l = launcher()
        l.openMac("MacBook", 0f, 0f, 0L)
        assertEquals("MacBook", l.macView)
        assertEquals(listOf("Safari", "Safari", "TextEdit"), l.matches().map { it.label })
        assertEquals(true, MacTile.isTile(l.matches()[0]))
        l.setQuery("text")
        assertEquals(listOf("TextEdit"), l.matches().map { it.label })
        l.setQuery("chrome")
        assertEquals(emptyList<String>(), l.matches().map { it.label })
    }

    @Test
    fun closingLeavesTheMacView() {
        val l = launcher()
        l.openMac("MacBook", 0f, 0f, 0L)
        l.close(0L)
        l.frame(10_000L)
        assertNull(l.macView)
    }

    @Test
    fun theMacButtonKeepsTheLauncherOpenForTheMacView() {
        val l = launcher()
        l.open(0f, 0f, 0L)
        l.frame(1000L)
        val mac = l.itemsOf(0).filterIsInstance<LauncherItem.Button>().first { it.button == LauncherButton.MAC_WINDOW }
        l.down(Ray(Vec3.ZERO, l.placement.toWorld(mac.cell.cx, mac.cell.cy).normalized()), 0, 1000L)
        val actions = l.input(LauncherInput.Release(false), 0, 1050L)
        assertEquals(listOf<XrLauncherAction>(XrLauncherAction.Button(LauncherButton.MAC_WINDOW)), actions)
        assertEquals(true, l.isOpen)
    }
}
