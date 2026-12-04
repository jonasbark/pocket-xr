package com.hayeco.flipspaces.core.mac

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MacWindowsTest {
    private val safari1 = MacWindowInfo(11, "Safari", "com.apple.Safari", "Start", 1200f, 800f)
    private val safari2 = MacWindowInfo(12, "Safari", "com.apple.Safari", "Docs", 1200f, 800f)
    private val notes = MacWindowInfo(20, "Notes", "com.apple.Notes", "", 900f, 700f)

    @Test fun aSlotFindsItsWindowByAppAndTitle() {
        assertEquals(12, MacWindowMatch.find(MacSlotChoice("com.apple.Safari", "Docs"), listOf(safari1, safari2, notes), emptySet())?.id)
    }

    @Test fun aRenamedWindowIsFoundByItsApp() {
        assertEquals(11, MacWindowMatch.find(MacSlotChoice("com.apple.Safari", "Gone"), listOf(safari1, safari2), emptySet())?.id)
    }

    @Test fun aWindowAnotherSlotShowsIsNotTaken() {
        assertEquals(12, MacWindowMatch.find(MacSlotChoice("com.apple.Safari", "Start"), listOf(safari1, safari2), setOf(11))?.id)
        assertNull(MacWindowMatch.find(MacSlotChoice("com.apple.Safari", "Start"), listOf(safari1, safari2), setOf(11, 12)))
        assertNull(MacWindowMatch.find(null, listOf(safari1), emptySet()))
    }

    @Test fun theLabelSkipsAnEmptyTitle() {
        assertEquals("Notes", notes.label)
        assertEquals("Safari – Docs", safari2.label)
        // The Mac titles App Store's window with a no-break space: the same name, said once.
        assertEquals("App Store", MacWindowInfo(9, "App Store", "com.apple.AppStore", "App\u00A0Store", 1000f, 700f).label)
    }

    @Test fun thePictureFitsTheViewKeepingItsShape() {
        val r = MacFit.fit(1000f, 1000f, 1600f, 800f)
        assertEquals(0f, r[0], 1e-3f)
        assertEquals(250f, r[1], 1e-3f)
        assertEquals(1000f, r[2], 1e-3f)
        assertEquals(500f, r[3], 1e-3f)
        val (x, y) = MacFit.normalised(500f, 500f, r)
        assertEquals(0.5f, x, 1e-4f)
        assertEquals(0.5f, y, 1e-4f)
        // Outside the picture: clamped to its edge.
        assertEquals(0f, MacFit.normalised(500f, 100f, r).second, 0f)
    }

    @Test fun aTapClicks() {
        val t = MacTouch(10f)
        t.down(100f, 100f, 0)
        assertEquals(listOf(MacInput.Down(100f, 100f), MacInput.Up(100f, 100f)), t.up(102f, 101f, 120))
    }

    @Test fun aMovingFingerScrollsWithItAndNeverPresses() {
        val t = MacTouch(10f)
        t.down(100f, 100f, 0)
        assertTrue(t.move(104f, 104f, 30).isEmpty())
        assertEquals(listOf(MacInput.Scroll(100f, 130f, 0f, 30f)), t.move(100f, 130f, 60))
        assertEquals(listOf(MacInput.Scroll(100f, 120f, 0f, -10f)), t.move(100f, 120f, 90))
        assertTrue(t.up(100f, 120f, 120).isEmpty())
    }

    @Test fun aHeldFingerDrags() {
        val t = MacTouch(10f)
        t.down(100f, 100f, 0)
        assertEquals(listOf(MacInput.Down(100f, 100f)), t.held(MacTouch.HOLD_MS))
        assertEquals(listOf(MacInput.Move(150f, 100f)), t.move(150f, 100f, 600))
        assertEquals(listOf(MacInput.Move(160f, 100f), MacInput.Up(160f, 100f)), t.up(160f, 100f, 700))
    }
}

class MacSharedTest {
    private val safari1 = MacWindowInfo(1, "Safari", "com.apple.Safari", "Docs\tand tabs", 1200f, 800f)
    private val safari2 = MacWindowInfo(2, "Safari", "com.apple.Safari", "News", 1000f, 700f)
    private val notes = MacWindowInfo(3, "Notes", "com.apple.Notes", "Notes", 900f, 600f)

    @org.junit.Test
    fun survivesTheFileWithTabsInTitles() {
        val shared = MacShared(true, "MacBook Pro", listOf(safari1, notes), mapOf(0 to 3))
        val back = MacShared.decode(shared.encode())
        org.junit.Assert.assertEquals(true, back.connected)
        org.junit.Assert.assertEquals("MacBook Pro", back.macName)
        org.junit.Assert.assertEquals(listOf(safari1.copy(title = "Docs and tabs"), notes), back.windows)
        org.junit.Assert.assertEquals(mapOf(0 to 3), back.shown)
        org.junit.Assert.assertEquals(MacShared.NONE, MacShared.decode(""))
    }

    @org.junit.Test
    fun tilesNameOneWindowByItsAppAndSeveralByTheirTitles() {
        val tiles = MacTile.tiles(MacShared(true, "Mac", listOf(safari1, safari2, notes), emptyMap()), "pkg")
        org.junit.Assert.assertEquals(listOf("Docs\tand tabs", "News", "Notes"), tiles.map { it.label })
        org.junit.Assert.assertTrue(tiles.all { MacTile.isTile(it) })
        org.junit.Assert.assertEquals(listOf(1, 2, 3), tiles.map { MacTile.idOf(it) })
        org.junit.Assert.assertEquals("com.apple.Notes", MacTile.bundleOf(tiles[2]))
        org.junit.Assert.assertFalse(MacTile.isTile(com.hayeco.flipspaces.core.AppEntry("Chrome", "com.android.chrome", "Main")))
    }

    @org.junit.Test
    fun noTilesWhileTheMacIsAway() {
        org.junit.Assert.assertTrue(MacTile.tiles(MacShared(false, "Mac", listOf(notes), emptyMap()), "pkg").isEmpty())
    }

    @org.junit.Test
    fun iconFileNamesAreSafe() {
        org.junit.Assert.assertEquals("com.apple.Safari.png", MacTile.iconFileName("com.apple.Safari"))
        org.junit.Assert.assertEquals("a_b_c.png", MacTile.iconFileName("a/b c"))
    }

    @Test
    fun theMacsAppsGoThroughTheSharedFileAndBecomeTiles() {
        val apps = listOf(MacAppInfo("com.apple.TextEdit", "TextEdit"), MacAppInfo("com.apple.Safari", "Safari\tBeta"))
        val shared = MacShared(true, "MacBook", listOf(notes), emptyMap(), apps)
        val back = MacShared.decode(shared.encode())
        assertEquals(listOf(MacAppInfo("com.apple.TextEdit", "TextEdit"), MacAppInfo("com.apple.Safari", "Safari Beta")), back.apps)
        val tiles = MacAppTile.tiles(back, "own.pkg")
        assertEquals(listOf("TextEdit", "Safari Beta"), tiles.map { it.label })
        assertTrue(tiles.all { MacAppTile.isTile(it) && !MacTile.isTile(it) })
        assertEquals("com.apple.TextEdit", MacAppTile.bundleOf(tiles[0]))
        assertEquals(emptyList<Any>(), MacAppTile.tiles(back.copy(connected = false), "own.pkg"))
    }

    // Unreleased (two Macs at once, Jonas: "ensure I can tell apart macbook air and macbook pro apps").

    @Test
    fun macNamesShortenToTheModel() {
        assertEquals("Pro", MacNames.short("MacBook Pro von Jonas"))
        assertEquals("Air", MacNames.short("Jonas’s MacBook Air"))
        assertEquals("mini", MacNames.short("Mac mini"))
        assertEquals("Studio", MacNames.short("Mac Studio (2))"))
        assertEquals("Büro", MacNames.short("Büro"))
        assertEquals("Mac", MacNames.short(""))
    }

    @Test
    fun phoneIdsKeepTwoMacsWindowsApart() {
        val pro = MacIds.phoneId(0, 23011)
        val air = MacIds.phoneId(1, 23011)
        org.junit.Assert.assertNotEquals(pro, air)
        assertEquals(1, MacIds.macOf(air))
        assertEquals(23011, MacIds.agentId(air))
        assertEquals(0, MacIds.macOf(pro))
    }

    @Test
    fun twoMacsGoThroughTheSharedFileWithTheirWindowsAndApps() {
        val proWin = MacWindowInfo(MacIds.phoneId(0, 5), "Safari", "com.apple.Safari", "Pro page", 1000f, 700f, 0, "MacBook Pro")
        val airWin = MacWindowInfo(MacIds.phoneId(1, 5), "Safari", "com.apple.Safari", "Air page", 1000f, 700f, 1, "MacBook Air")
        val apps = listOf(MacAppInfo("com.apple.Safari", "Safari", 0), MacAppInfo("com.apple.Safari", "Safari", 1))
        val macs = listOf(MacInfo(0, "MacBook Pro", true), MacInfo(1, "MacBook Air", true))
        val back = MacShared.decode(MacShared(true, "MacBook Pro, MacBook Air", listOf(proWin, airWin), mapOf(0 to airWin.id), apps, macs).encode())
        assertEquals(listOf(proWin, airWin), back.windows)
        assertEquals(apps, back.apps)
        assertEquals(macs, back.macs)
        assertEquals(mapOf(0 to airWin.id), back.shown)
        val appTiles = MacAppTile.tiles(back, "pkg")
        assertEquals(listOf(0, 1), appTiles.map { MacAppTile.macOf(it) })
        assertTrue(appTiles.all { MacAppTile.bundleOf(it) == "com.apple.Safari" })
        org.junit.Assert.assertNotEquals(appTiles[0].key, appTiles[1].key)
        val winTiles = MacTile.tiles(back, "pkg")
        assertEquals(listOf(0, 1), winTiles.map { MacTile.macOfAny(it) })
        assertEquals(mapOf(0 to "Pro", 1 to "Air"), MacTile.tags(back))
        assertEquals(emptyMap<Int, String>(), MacTile.tags(back.copy(macs = macs.take(1))))
        org.junit.Assert.assertNull(MacTile.macOfAny(com.hayeco.flipspaces.core.AppEntry("Chrome", "com.android.chrome", "Main")))
    }

    @Test
    fun aMacThatIsAwayHasNoAppTiles() {
        val apps = listOf(MacAppInfo("a", "A", 0), MacAppInfo("b", "B", 1))
        val shared = MacShared(true, "Pro", emptyList(), emptyMap(), apps, listOf(MacInfo(0, "Pro", true), MacInfo(1, "Air", false)))
        assertEquals(listOf("A"), MacAppTile.tiles(shared, "pkg").map { it.label })
    }

    @Test
    fun anOlderAppTileIsOnTheFirstMac() {
        val old = com.hayeco.flipspaces.core.AppEntry("Safari", "pkg", "mac-app:com.apple.Safari")
        assertEquals("com.apple.Safari", MacAppTile.bundleOf(old))
        assertEquals(0, MacAppTile.macOf(old))
    }

    @Test
    fun aSlotOnOneMacFindsItsWindowOnlyThere() {
        val pro = MacWindowInfo(MacIds.phoneId(0, 7), "Notes", "com.apple.Notes", "List", 800f, 600f, 0)
        val air = MacWindowInfo(MacIds.phoneId(1, 7), "Notes", "com.apple.Notes", "List", 800f, 600f, 1)
        assertEquals(air, MacWindowMatch.find(MacSlotChoice("com.apple.Notes", "List", 1), listOf(pro, air), emptySet()))
        assertEquals(pro, MacWindowMatch.find(MacSlotChoice("com.apple.Notes", "List"), listOf(pro, air), emptySet()))
        org.junit.Assert.assertNull(MacWindowMatch.find(MacSlotChoice("com.apple.Notes", "List", 1), listOf(pro), emptySet()))
    }

    @Test
    fun anAgentIdTooBigForAPhoneIdIsRefused() {
        org.junit.Assert.assertFalse(MacIds.fits(MacIds.SPAN))
        org.junit.Assert.assertFalse(MacIds.fits(-1))
        assertTrue(MacIds.fits(MacIds.SPAN - 1))
        org.junit.Assert.assertThrows(IllegalArgumentException::class.java) { MacIds.phoneId(0, MacIds.SPAN + 5) }
    }
}
