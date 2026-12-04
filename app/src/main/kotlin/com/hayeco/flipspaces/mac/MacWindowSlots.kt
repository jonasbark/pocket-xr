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

/** Which Mac window a slot shows, kept so it comes back after a restart (the Mac's window ids change). */
class MacSlotStore(context: Context, private val slot: Int) {
    private val prefs = context.getSharedPreferences("mac_slots", Context.MODE_PRIVATE)

    var choice: MacSlotChoice?
        get() = prefs.getString("bundle_$slot", null)?.let { MacSlotChoice(it, prefs.getString("title_$slot", "") ?: "") }
        set(value) {
            val e = prefs.edit()
            if (value == null) e.remove("bundle_$slot").remove("title_$slot")
            else e.putString("bundle_$slot", value.bundle).putString("title_$slot", value.title)
            e.apply()
        }
}
