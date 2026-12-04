package com.hayeco.flipspaces.core.mac

import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.min

/**
 * Unreleased (Mac windows: a Mac's own windows in the Space, from the WindowCast agent on the Mac): one window the agent
 * shares ([id] is the agent's, valid for its run; [bundle] and [title] find it again after a reconnect).
 */
data class MacWindowInfo(
    val id: Int, val app: String, val bundle: String, val title: String, val widthPt: Float, val heightPt: Float,
    /** Unreleased (two Macs at once): which Mac it is on ([MacIds]) and that Mac's name. */
    val mac: Int = 0, val macName: String = "",
) {
    /**
     * Its name in lists and on its Space window: the app, then the title when there is one and it says more than the
     * app's name (App Store's window is titled "App Store" with a no-break space).
     */
    val label: String get() = if (title.isBlank() || plain(title).equals(plain(app), ignoreCase = true)) app else "$app – $title"

    private fun plain(s: String) = s.split(Regex("[\\s\u00A0\u202F]+")).filter { it.isNotEmpty() }.joinToString(" ")
}

/** Unreleased (Mac apps in the launcher, Jonas: "I should be able to launch apps on the connected macbooks"): an app installed on Mac [mac]. */
data class MacAppInfo(val bundle: String, val name: String, val mac: Int = 0)

/** Unreleased (two Macs at once): a Mac the phone knows, by its number ([MacIds]), name, and whether it is connected now. */
data class MacInfo(val index: Int, val name: String, val connected: Boolean) {
    val tag: String get() = MacNames.short(name)
}

/**
 * Unreleased (two Macs at once, Jonas: "ensure I can tell apart macbook air and macbook pro apps"): each agent numbers its
 * own windows, so two Macs can both have a window 23011. On the phone a Mac window's id carries its Mac's number too:
 * the Mac's number times [SPAN], plus the agent's id. Everything keyed by a window id (slots, tiles, the bar) then tells
 * the Macs' windows apart without knowing about Macs.
 */
object MacIds {
    const val SPAN = 100_000_000

    /** Whether an agent's window id fits a phone id; one that does not would land on another Mac's windows. */
    fun fits(agentId: Int): Boolean = agentId in 0 until SPAN

    fun phoneId(mac: Int, agentId: Int): Int {
        require(fits(agentId)) { "agent window id $agentId out of range" }
        return mac * SPAN + agentId
    }
    fun macOf(phoneId: Int): Int = phoneId / SPAN
    fun agentId(phoneId: Int): Int = phoneId % SPAN
}

object MacNames {
    /**
     * A Mac's short name for badges and a window's top row: the model word that tells two of one person's Macs apart
     * ("MacBook Pro von Jonas" is "Pro", "MacBook Air" "Air", "Mac mini" "mini"), else its first word, cut to 8 letters.
     */
    fun short(name: String): String {
        val words = name.split(Regex("[\\s\u00A0]+")).filter { it.isNotEmpty() }
        val model = words.firstOrNull { w -> MODELS.any { it.equals(w, ignoreCase = true) } }
        return (model ?: words.firstOrNull() ?: "Mac").take(8)
    }

    private val MODELS = listOf("Pro", "Air", "mini", "Studio", "iMac", "Neo")
}

/**
 * What a Mac window slot remembers of its window, so it opens the same one next time. Unreleased (two Macs at once):
 * [mac] is the Mac it is on ([MacIds]), -1 for any (a choice an older version kept).
 */
data class MacSlotChoice(val bundle: String, val title: String, val mac: Int = -1)

object MacWindowMatch {
    /**
     * The window for a slot that chose [choice], among [windows], skipping those other slots show ([taken]): the same
     * app and title, else the same app's first free window (a title changes with the document or page). Null when the
     * app has no free window.
     */
    fun find(choice: MacSlotChoice?, windows: List<MacWindowInfo>, taken: Set<Int>): MacWindowInfo? {
        if (choice == null) return null
        val free = windows.filter { it.id !in taken && it.bundle == choice.bundle && (choice.mac < 0 || it.mac == choice.mac) }
        return free.firstOrNull { it.title == choice.title } ?: free.firstOrNull()
    }
}

/**
 * Where the Mac window's picture sits in a [boxW] x [boxH] view: as large as fits, its shape ([contentW] x [contentH])
 * kept, centred. Left, top, width, height.
 */
object MacFit {
    fun fit(boxW: Float, boxH: Float, contentW: Float, contentH: Float): FloatArray {
        if (boxW <= 0f || boxH <= 0f || contentW <= 0f || contentH <= 0f) return floatArrayOf(0f, 0f, boxW.coerceAtLeast(0f), boxH.coerceAtLeast(0f))
        val k = min(boxW / contentW, boxH / contentH)
        val w = contentW * k
        val h = contentH * k
        return floatArrayOf((boxW - w) / 2f, (boxH - h) / 2f, w, h)
    }

    /** A point in the view as 0..1 inside the picture at [rect] (WindowCast's MOUSE coordinates), clamped to it. */
    fun normalised(x: Float, y: Float, rect: FloatArray): Pair<Float, Float> =
        ((x - rect[0]) / rect[2].coerceAtLeast(1f)).coerceIn(0f, 1f) to ((y - rect[1]) / rect[3].coerceAtLeast(1f)).coerceIn(0f, 1f)
}

/** One thing to send the Mac for a touch ([MacTouch]); x and y are view pixels, scrolls are pixels the finger moved. */
sealed interface MacInput {
    data class Move(val x: Float, val y: Float) : MacInput
    data class Down(val x: Float, val y: Float) : MacInput
    data class Up(val x: Float, val y: Float) : MacInput
    data class Scroll(val x: Float, val y: Float, val dx: Float, val dy: Float) : MacInput
}

/**
 * Unreleased (Mac windows): a finger on a Mac window, as WindowCast's phone app reads it. A tap clicks; a finger that
 * moves scrolls the page under it, following the finger; a finger held still for [HOLD_MS] first presses the mouse
 * button, so moving then drags (selects text, moves a slider). A Mac has no touch, and a drag that selected text where
 * a phone scrolls would be the wrong way round.
 */
class MacTouch(private val slopPx: Float) {
    private enum class Mode { NONE, UNDECIDED, SCROLL, DRAG }

    private var mode = Mode.NONE
    private var downX = 0f
    private var downY = 0f
    private var downMs = 0L
    private var lastX = 0f
    private var lastY = 0f

    fun down(x: Float, y: Float, ms: Long): List<MacInput> {
        mode = Mode.UNDECIDED
        downX = x; downY = y; lastX = x; lastY = y; downMs = ms
        return listOf(MacInput.Move(x, y))
    }

    fun move(x: Float, y: Float, ms: Long): List<MacInput> {
        val out = mutableListOf<MacInput>()
        if (mode == Mode.UNDECIDED) {
            if (ms - downMs >= HOLD_MS) {
                mode = Mode.DRAG
                out += MacInput.Down(downX, downY)
            } else if (hypot(x - downX, y - downY) > slopPx) {
                mode = Mode.SCROLL
            } else {
                return out
            }
        }
        when (mode) {
            Mode.SCROLL -> if (abs(x - lastX) > 0f || abs(y - lastY) > 0f) out += MacInput.Scroll(x, y, x - lastX, y - lastY)
            Mode.DRAG -> out += MacInput.Move(x, y)
            else -> Unit
        }
        lastX = x; lastY = y
        return out
    }

    /** The finger held still: a press that has waited [HOLD_MS] turns into a drag at once. */
    fun held(ms: Long): List<MacInput> {
        if (mode != Mode.UNDECIDED || ms - downMs < HOLD_MS) return emptyList()
        mode = Mode.DRAG
        return listOf(MacInput.Down(downX, downY))
    }

    fun up(x: Float, y: Float, ms: Long): List<MacInput> {
        val out = when (mode) {
            Mode.UNDECIDED -> listOf(MacInput.Down(downX, downY), MacInput.Up(downX, downY))
            Mode.DRAG -> listOf(MacInput.Move(x, y), MacInput.Up(x, y))
            else -> emptyList()
        }
        mode = Mode.NONE
        return out
    }

    fun cancel(): List<MacInput> {
        val out = if (mode == Mode.DRAG) listOf(MacInput.Up(lastX, lastY)) else emptyList()
        mode = Mode.NONE
        return out
    }

    companion object {
        const val HOLD_MS = 450L
    }
}

/**
 * Unreleased (Mac windows in the launcher, Jonas, 4 Dec 2026: "once I closed the macOS window, I don't know how to open
 * one again"): what the Mac windows' process (`:mac`, which holds the one link the agent allows) tells the Space, through
 * a small file: whether the Mac is connected, its name, the windows it shares, and which Mac window slot shows which.
 * One line per fact, tab-separated, so a title's own characters cannot break it.
 */
data class MacShared(
    /** Whether any Mac is connected. */
    val connected: Boolean,
    /** The connected Macs' names, for logs and the Mac view's search card. */
    val macName: String,
    val windows: List<MacWindowInfo>,
    /** Slot (0 to 7) to the id of the Mac window it shows. */
    val shown: Map<Int, Int>,
    /** Unreleased (Mac apps in the launcher): the apps installed on the Macs, which the launcher can start. */
    val apps: List<MacAppInfo> = emptyList(),
    /** Unreleased (two Macs at once): every Mac the phone knows. */
    val macs: List<MacInfo> = emptyList(),
) {
    fun mac(index: Int): MacInfo? = macs.firstOrNull { it.index == index }

    fun encode(): String = buildString {
        append("C\t").append(if (connected) 1 else 0).append('\n')
        append("M\t").append(clean(macName)).append('\n')
        for (w in windows) {
            append("W\t").append(w.id).append('\t').append(clean(w.bundle)).append('\t').append(clean(w.app)).append('\t')
                .append(clean(w.title)).append('\t').append(w.widthPt).append('\t').append(w.heightPt).append('\t').append(w.mac)
                .append('\t').append(clean(w.macName)).append('\n')
        }
        for ((slot, id) in shown) append("S\t").append(slot).append('\t').append(id).append('\n')
        for (a in apps) append("A\t").append(clean(a.bundle)).append('\t').append(clean(a.name)).append('\t').append(a.mac).append('\n')
        for (m in macs) append("D\t").append(m.index).append('\t').append(clean(m.name)).append('\t').append(if (m.connected) 1 else 0).append('\n')
    }

    companion object {
        val NONE = MacShared(false, "", emptyList(), emptyMap())

        fun decode(text: String): MacShared {
            var connected = false
            var name = ""
            val windows = ArrayList<MacWindowInfo>()
            val shown = HashMap<Int, Int>()
            val apps = ArrayList<MacAppInfo>()
            val macs = ArrayList<MacInfo>()
            for (line in text.lineSequence()) {
                val f = line.split('\t')
                when (f[0]) {
                    "C" -> connected = f.getOrNull(1) == "1"
                    "M" -> name = f.getOrNull(1).orEmpty()
                    "W" -> if (f.size >= 7) f[1].toIntOrNull()?.let { id ->
                        windows += MacWindowInfo(id, f[3], f[2], f[4], f[5].toFloatOrNull() ?: 1200f, f[6].toFloatOrNull() ?: 800f,
                            f.getOrNull(7)?.toIntOrNull() ?: MacIds.macOf(id), f.getOrNull(8).orEmpty())
                    }
                    "S" -> { val s = f.getOrNull(1)?.toIntOrNull(); val id = f.getOrNull(2)?.toIntOrNull(); if (s != null && id != null) shown[s] = id }
                    "A" -> if (f.size >= 3 && f[1].isNotEmpty()) apps += MacAppInfo(f[1], f[2], f.getOrNull(3)?.toIntOrNull() ?: 0)
                    "D" -> f.getOrNull(1)?.toIntOrNull()?.let { macs += MacInfo(it, f.getOrNull(2).orEmpty(), f.getOrNull(3) == "1") }
                }
            }
            return MacShared(connected, name, windows, shown, apps, macs)
        }

        private fun clean(s: String) = s.replace('\t', ' ').replace('\n', ' ').replace('\r', ' ')
    }
}

/**
 * Unreleased (Mac windows in the launcher): each window the Mac shares is a tile on the launcher's home page, after the
 * pinned apps, with the Mac app's own icon; a tap opens it in a Space window (or brings it to the front, when one already
 * shows it). A tile is an [com.hayeco.flipspaces.core.AppEntry] whose activity name says which Mac window it is.
 */
object MacTile {
    private const val PREFIX = "mac-window:"

    /** The tiles for [shared]: none while the Mac is not connected. One window of an app is named by the app, several by their titles. */
    fun tiles(shared: MacShared, ownPackage: String): List<com.hayeco.flipspaces.core.AppEntry> {
        if (!shared.connected) return emptyList()
        val perApp = shared.windows.groupingBy { it.bundle }.eachCount()
        return shared.windows.map { w ->
            val label = if ((perApp[w.bundle] ?: 0) > 1 && w.title.isNotBlank()) w.title else w.app
            com.hayeco.flipspaces.core.AppEntry(label, ownPackage, "$PREFIX${w.id}:${w.bundle}")
        }
    }

    fun isTile(app: com.hayeco.flipspaces.core.AppEntry): Boolean = app.activityName.startsWith(PREFIX)

    /** The Mac window's id, for a tile. */
    fun idOf(app: com.hayeco.flipspaces.core.AppEntry): Int? =
        app.activityName.takeIf { it.startsWith(PREFIX) }?.removePrefix(PREFIX)?.substringBefore(':')?.toIntOrNull()

    /** The Mac app's bundle id, for its icon. */
    fun bundleOf(app: com.hayeco.flipspaces.core.AppEntry): String =
        app.activityName.removePrefix(PREFIX).substringAfter(':', "")

    /** Unreleased (two Macs at once): which Mac the tile's window is on ([MacIds]). */
    fun macOf(app: com.hayeco.flipspaces.core.AppEntry): Int = idOf(app)?.let(MacIds::macOf) ?: 0

    /**
     * Unreleased (two Macs at once): the Mac a window's or an app's tile comes from ([MacAppTile]), or null for a phone
     * app's tile.
     */
    fun macOfAny(app: com.hayeco.flipspaces.core.AppEntry): Int? = when {
        isTile(app) -> macOf(app)
        MacAppTile.isTile(app) -> MacAppTile.macOf(app)
        else -> null
    }

    /** Unreleased (two Macs at once): each Mac's short name for tiles and windows, while the phone knows two or more. */
    fun tags(shared: MacShared): Map<Int, String> =
        if (shared.macs.size < 2) emptyMap() else shared.macs.associate { it.index to it.tag }

    /** A bundle id as a file name for its icon (letters, digits, dots, dashes and underscores). */
    fun iconFileName(bundle: String): String = bundle.map { if (it.isLetterOrDigit() || it in ".-_") it else '_' }.joinToString("") + ".png"
}

/**
 * Unreleased (Mac apps in the launcher, Jonas: "I should be able to launch apps on the connected macbooks"): each app
 * installed on the connected Mac is a tile among All apps, with its Mac icon; a tap starts it on the Mac and opens its
 * window in a Space window. A tile is an [com.hayeco.flipspaces.core.AppEntry] whose activity name names the app.
 */
object MacAppTile {
    private const val PREFIX = "mac-app:"

    /** The tiles for [shared]: the connected Macs' apps. */
    fun tiles(shared: MacShared, ownPackage: String): List<com.hayeco.flipspaces.core.AppEntry> {
        val live = shared.macs.filter { it.connected }.map { it.index }.toSet()
        return shared.apps.filter { it.mac in live || (shared.macs.isEmpty() && shared.connected) }
            .map { com.hayeco.flipspaces.core.AppEntry(it.name, ownPackage, "$PREFIX${it.mac}|${it.bundle}") }
    }

    fun isTile(app: com.hayeco.flipspaces.core.AppEntry): Boolean = app.activityName.startsWith(PREFIX)

    /** The Mac app's bundle id, for a tile. */
    fun bundleOf(app: com.hayeco.flipspaces.core.AppEntry): String = app.activityName.removePrefix(PREFIX).substringAfter('|')

    /** Which Mac the tile's app is on ([MacIds]). */
    fun macOf(app: com.hayeco.flipspaces.core.AppEntry): Int = app.activityName.removePrefix(PREFIX).substringBefore('|').toIntOrNull() ?: 0
}
