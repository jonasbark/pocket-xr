package com.hayeco.flipspaces.spatial

import android.content.Context
import android.os.SystemClock
import android.view.KeyCharacterMap
import android.view.KeyEvent
import com.hayeco.flipspaces.Log
import com.hayeco.flipspaces.core.pointer.TextOp

/**
 * Unreleased (local mode's keyboard): text typed on the phone, sent to the Space. The launcher's search gets each key
 * at once. Text for the focused window is held until Enter and then sent in one go (0.5.82: a key sent to a window's
 * display moves that display to the top, which takes focus and closes the phone's keyboard after every key). Shared by
 * the trackpad's text field and the local Space's.
 *
 * Unreleased (typing in any language): a Mac window gets the text itself, each step at once (its agent types any
 * script and emoji; Android's key map has no keys for those). The keyboard's own corrections and the words a Chinese,
 * Japanese or Korean keyboard composes arrive as deletes and new text, which the Mac shows as they happen.
 */
class SpaceTypist(private val tag: String, private val context: Context? = null, private val cannotType: () -> Unit) {
    private val held = StringBuilder()

    /** Characters typed for the window and not sent yet. */
    val holding: Boolean get() = held.isNotEmpty()

    /** One text step: the launcher's search when it is open, else held for the focused window. */
    fun op(op: TextOp) {
        if (!SpaceSession.active) {
            Log.i(tag, "keyboard: ${op.javaClass.simpleName.lowercase()} not sent, the Space is not up")
            return
        }
        val launcher = SpaceSession.state.value.launcherOpen
        // 0.5.18: one line per send, its size only (never the text).
        Log.i(
            tag,
            "keyboard: " + when (op) {
                is TextOp.Type -> "%d characters typed".format(java.util.Locale.ROOT, op.text.length)
                TextOp.Delete -> "delete"
                TextOp.Enter -> "enter"
            } + if (launcher) " into the launcher's search" else " for the focused window (held until Enter)",
        )
        val macSlot = if (launcher || context == null) -1 else macSlot()
        if (macSlot >= 0) {
            when (op) {
                is TextOp.Type -> com.hayeco.flipspaces.mac.MacLinkService.text(context!!, macSlot, op.text)
                TextOp.Delete -> com.hayeco.flipspaces.mac.MacLinkService.key(context!!, macSlot, MAC_DELETE)
                TextOp.Enter -> com.hayeco.flipspaces.mac.MacLinkService.key(context!!, macSlot, MAC_RETURN)
            }
            return
        }
        when (op) {
            is TextOp.Type -> if (launcher) {
                op.text.forEach { SpaceSession.send(SpaceCommand.LauncherKey(it)) }
            } else {
                held.append(op.text)
            }
            TextOp.Delete -> if (launcher) {
                SpaceSession.send(SpaceCommand.LauncherKey(null))
            } else if (held.isNotEmpty()) {
                held.setLength(held.length - 1)
            } else {
                key(KeyEvent.KEYCODE_DEL)
            }
            TextOp.Enter -> if (!launcher) flush(enter = true)
        }
    }

    /** Sends what is held to the focused window, then Enter if [enter]. */
    fun flush(enter: Boolean) {
        if (held.isEmpty() && !enter) return
        if (!SpaceSession.active) {
            held.clear()
            return
        }
        if (held.isNotEmpty()) {
            val events = KeyCharacterMap.load(KeyCharacterMap.VIRTUAL_KEYBOARD).getEvents(held.toString().toCharArray())
            if (events == null) {
                cannotType()
            } else {
                events.forEach { SpaceSession.send(SpaceCommand.PanelKey(it.action, it.keyCode, it.metaState, it.repeatCount, it.downTime)) }
            }
            Log.i(tag, "keyboard: ${held.length} characters sent to the focused window${if (enter) ", then Enter" else ""}")
            held.clear()
        }
        if (enter) key(KeyEvent.KEYCODE_ENTER)
    }

    /** The Mac window slot ([com.hayeco.flipspaces.mac.MacWindowSlots]) of the focused window, or -1. */
    private fun macSlot(): Int {
        val s = SpaceSession.state.value
        val panel = s.panels.firstOrNull { it.id == s.focusedPanelId } ?: return -1
        return com.hayeco.flipspaces.mac.MacWindowSlots.slotOf(panel.activityName)
    }

    private companion object {
        /** macOS key codes: Delete (backspace) and Return. */
        const val MAC_DELETE = 51
        const val MAC_RETURN = 36
    }

    /** One key pressed and let go in the focused window. */
    fun key(code: Int) {
        val t = SystemClock.uptimeMillis()
        SpaceSession.send(SpaceCommand.PanelKey(KeyEvent.ACTION_DOWN, code, 0, 0, t))
        SpaceSession.send(SpaceCommand.PanelKey(KeyEvent.ACTION_UP, code, 0, 0, t))
    }
}
