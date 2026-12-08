package com.hayeco.flipspaces.core

import com.hayeco.flipspaces.core.spatial.PlugInBranch

/**
 * Unreleased (a Reddit tester on an XREAL Beam Pro with an XREAL 1S: the Beam Pro's own Air Casting stopped working
 * while Pocket XR was installed, and they asked for "an option for it not to run in background"). The glasses ready
 * service starts at boot, after an update and with the app, and its plug-in watcher opens the Space on the glasses
 * whenever they are plugged in, so the glasses stopped mirroring the phone. Exit Pocket XR ([AfterExit]) only holds until
 * Pocket XR is opened again or the phone restarts; their workaround (kill the "Glasses ready" process, deny notifications)
 * had to be repeated every time.
 *
 * "Open on the glasses when plugged in", in the Menu's Windows and glasses section, on by default, so nothing changes for
 * anyone who leaves it. Off: the ready service never starts (from boot, an update, the app's start or a phone screen), a
 * running one stops with its notification, and a plug-in opens nothing. Opening the Space by hand still works, and the
 * plug-in check's other steps (closing the Space on unplug) are unchanged.
 */
object OpenOnPlugIn {
    /** On, as Pocket XR always behaved. */
    const val DEFAULT = true

    /** Where it is kept (the "space" preferences, beside the Menu's other switches). */
    const val KEY = "open_on_plug_in"

    val LABEL: String get() = UiText.get("core_open_on_plug_in", "Open on the glasses when plugged in")
    val SUBTITLE: String get() = UiText.get(
        "core_open_on_plug_in_subtitle",
        "Off: Pocket XR stays closed when you plug the glasses in, so they show the phone or its own glasses mode. Open it yourself when you want it.",
    )

    /** Whether the glasses ready service starts from [from]: the switch first, then Exit ([AfterExit]). */
    fun readyServiceStarts(on: Boolean, exited: Boolean, from: GlassesReady.From): Boolean =
        on && AfterExit.readyServiceStarts(exited, from)

    /** Whether a running ready service keeps going (and its notification stays). */
    fun readyServiceKeeps(on: Boolean): Boolean = on

    /** The plug-in check's branches that open something on the glasses by themselves. */
    val OPENING = setOf(PlugInBranch.OPEN_FROM_FRONT_SCREEN, PlugInBranch.OPEN_FROM_POINTER_SERVICE, PlugInBranch.OPEN_WITH_SHELL)

    /**
     * Whether the plug-in check goes ahead with [branch]. Off, nothing opens by itself; a Space the user opened that
     * slipped off the glasses ([slippedBack]) still goes back on them, and the other branches are unchanged.
     */
    fun checkGoesAhead(on: Boolean, branch: PlugInBranch, slippedBack: Boolean = false): Boolean =
        on || branch !in OPENING || slippedBack

    /** Whether the phone's main screen, in front, opens the glasses as they are plugged in. */
    fun mainScreenOpens(on: Boolean): Boolean = on

    /** The log line for the ready service not started from [from] with the switch off. */
    fun notStartedLine(from: GlassesReady.From): String =
        "glasses ready service not started (${from.name}): Open on the glasses when plugged in is off"

    /** The log line for a plug-in check that opens nothing because the switch is off. */
    fun notOpenedLine(displayId: Int?): String =
        "plug-in check, display $displayId: Open on the glasses when plugged in is off; not opening anything (open it by hand)"

    /** The log line for the switch chosen [on]. */
    fun chosenLine(on: Boolean): String =
        if (on) "Open on the glasses when plugged in: on; the ready service starts and plug-ins open the glasses"
        else "Open on the glasses when plugged in: off; the ready service and its notification stop, plug-ins open nothing"
}
