package com.hayeco.flipspaces.mac

import android.content.Context
import com.hayeco.flipspaces.core.mac.MacSlotChoice

/**
 * Unreleased (Mac windows): several Mac windows in the Space at once. A Space window is an app's task, opened by its
 * activity's name with no extras, so each Mac window is its own activity ([MacWindowActivity], [MacWindow2Activity] to
 * [MacWindow8Activity]) with its own task; all of them share one process (`:mac`) and one link to the Mac ([MacLink]).
 */
object MacWindowSlots {
    const val COUNT = 8

    private val activities = listOf(
        MacWindowActivity::class.java.name,
        MacWindow2Activity::class.java.name,
        MacWindow3Activity::class.java.name,
        MacWindow4Activity::class.java.name,
        MacWindow5Activity::class.java.name,
        MacWindow6Activity::class.java.name,
        MacWindow7Activity::class.java.name,
        MacWindow8Activity::class.java.name,
    )

    /** The slot (0 to [COUNT] - 1) of a Mac window activity's class name, or -1 for any other. */
    fun slotOf(activityName: String): Int = activities.indexOf(activityName)

    fun activity(slot: Int): String = activities[slot]
}

/**
 * Which Mac window a slot shows, kept so it comes back after a restart (the Mac's window ids change). A plain file, not
 * preferences: the Space's process writes it too, when a launcher tile opens a Mac window in this slot.
 */
class MacSlotStore(context: Context, slot: Int) {
    private val file = java.io.File(context.filesDir, "mac_slot_$slot")

    var choice: MacSlotChoice?
        get() = runCatching { file.readText() }.getOrNull()?.split('\n')?.takeIf { it.size >= 2 && it[0].isNotEmpty() }?.let { MacSlotChoice(it[0], it[1], it.getOrNull(2)?.toIntOrNull() ?: -1) }
        set(value) {
            if (value == null) file.delete()
            else runCatching { file.writeText("${value.bundle.replace('\n', ' ')}\n${value.title.replace('\n', ' ')}\n${value.mac}") }
        }
}

/** Where the Mac windows' process leaves what the Space shows as launcher tiles ([com.hayeco.flipspaces.core.mac.MacShared]). */
object MacSharedFiles {
    fun state(context: Context) = java.io.File(context.filesDir, "mac_shared")
    fun icons(context: Context) = java.io.File(context.filesDir, "mac_icons")
}
