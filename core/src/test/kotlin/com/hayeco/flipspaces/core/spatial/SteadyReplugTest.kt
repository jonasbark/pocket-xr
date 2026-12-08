package com.hayeco.flipspaces.core.spatial

import org.junit.Assert.assertEquals
import org.junit.Test

/** 1.4.2: Steady mode comes back after the glasses are unplugged and plugged in again (Mike, 10 November 2026). */
class SteadyReplugTest {
    @Test
    fun ultrawideOffJustAfterANewLinkIsAReplug() {
        assertEquals(SteadyMode.Dropped.REPLUG, SteadyMode.dropped(100_000L, null, linkOpenedMs = 98_000L))
        // Even with a drop moments ago: the re-plug that Ultrawide itself causes is not the user's second press.
        assertEquals(SteadyMode.Dropped.REPLUG, SteadyMode.dropped(100_000L, 95_000L, linkOpenedMs = 99_000L))
    }

    /** Unreleased (Jonas, XREAL One Pro): Ultrawide turned off in the glasses' menu re-plugs their display, not USB. */
    @Test
    fun aDisplayThatCameBackWhileTheGlassesStayedOnUsbIsTheUsersWayOut() {
        // Off USB 5 s before: a real re-plug, put back.
        assertEquals(SteadyMode.Dropped.REPLUG, SteadyMode.dropped(100_000L, null, linkOpenedMs = 98_000L, usbUnpluggedMs = 95_000L))
        // On USB for minutes: the user's own way out.
        assertEquals(SteadyMode.Dropped.LEAVE, SteadyMode.dropped(400_000L, null, linkOpenedMs = 398_000L, usbUnpluggedMs = 100_000L))
        // Never off USB in this run.
        assertEquals(SteadyMode.Dropped.LEAVE, SteadyMode.dropped(400_000L, null, linkOpenedMs = 398_000L, usbUnpluggedMs = Long.MIN_VALUE / 2))
    }

    @Test
    fun onAnOldLinkItIsTheButtonAsBefore() {
        val long = 100_000L - SteadyMode.REPLUG_MS - 1L
        assertEquals(SteadyMode.Dropped.BACK_IN, SteadyMode.dropped(100_000L, null, linkOpenedMs = long))
        assertEquals(SteadyMode.Dropped.LEAVE, SteadyMode.dropped(100_000L, 90_000L, linkOpenedMs = long))
    }

    /** 1.6.29: Steve Fenwick's 1S restarted at each Ultrawide on and came back without it; put-backs 30 to 125 s apart. */
    @Test
    fun aSecondPutBackSoonAfterTheFirstIsTheRestartLoop() {
        assertEquals(false, SteadyMode.replugLoop(100_000L, null))
        assertEquals(true, SteadyMode.replugLoop(133_000L, 100_000L))
        assertEquals(true, SteadyMode.replugLoop(225_000L, 100_000L))
        assertEquals(false, SteadyMode.replugLoop(100_000L + SteadyMode.REPLUG_LOOP_MS, 100_000L))
    }
}
