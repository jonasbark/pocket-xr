package com.hayeco.flipspaces.core.pointer

import kotlin.math.abs
import kotlin.math.hypot

/**
 * Unreleased (local mode: the Space on the phone with no glasses): touches on the Space drawn on the phone's
 * own screen, turned into the Space's [PointerSignal]s. Pure, no clock of its own.
 *
 * - One finger is direct: the pointer goes where the finger is ([PointerSignal.MoveTo], in the screen's pixels, the
 *   unit hand positions use) and presses there. In a window that is a touch in the app (tap, drag to scroll or select),
 *   on a title bar it picks the window up, as a pinch would.
 * - Two fingers are the trackpad's two finger gestures at their midpoint: the first finger's press is cancelled, then
 *   a scroll ([PadSignal.Scroll]: over a window it scrolls it, over empty space it turns the view, which is how one looks
 *   around without glasses) or a pinch ([PadSignal.Pinch]), decided as [TrackpadInterpreter] decides. Lifted without
 *   either, it is a right click ([PointerSignal.SecondaryTap]).
 * - More fingers change nothing until every finger is up.
 */
class LocalTouch {
    private enum class State { IDLE, ONE, TWO, DONE }
    private enum class Two { UNDECIDED, SCROLL, PINCH }

    private data class P(val x: Float, val y: Float)

    private var state = State.IDLE
    private val down = LinkedHashMap<Int, P>()
    private val starts = HashMap<Int, P>()
    private var two = Two.UNDECIDED
    private var twoBegun = false
    private var twoIds: Pair<Int, Int>? = null
    private var twoStartDist = 0f
    private var twoStartMid = P(0f, 0f)
    private var w = 1f
    private var h = 1f

    /** A finger [id] landed at [x], [y] on a [width] x [height] screen, in pixels. */
    fun down(id: Int, x: Float, y: Float, width: Float, height: Float): List<PointerSignal> {
        w = width.coerceAtLeast(1f)
        h = height.coerceAtLeast(1f)
        down[id] = P(x, y)
        starts[id] = P(x, y)
        val out = mutableListOf<PointerSignal>()
        when (state) {
            State.IDLE -> {
                state = State.ONE
                out += PointerSignal.MoveTo(x, y)
                out += PointerSignal.Down(at = Point(x, y))
            }
            State.ONE -> {
                out += PointerSignal.Cancel
                startTwo(out)
            }
            State.TWO, State.DONE -> Unit
        }
        return out
    }

    /** Fingers moved; [moved] holds each finger's id and new position in pixels. */
    fun move(moved: Map<Int, Pair<Float, Float>>): List<PointerSignal> {
        for ((id, p) in moved) if (id in down) down[id] = P(p.first, p.second)
        val out = mutableListOf<PointerSignal>()
        when (state) {
            State.ONE -> down.values.firstOrNull()?.let { out += PointerSignal.MoveTo(it.x, it.y) }
            State.TWO -> moveTwo(out)
            State.IDLE, State.DONE -> Unit
        }
        return out
    }

    /** Finger [id] lifted. */
    fun up(id: Int): List<PointerSignal> {
        val out = mutableListOf<PointerSignal>()
        val p = down[id]
        when (state) {
            State.ONE -> if (p != null) {
                out += PointerSignal.MoveTo(p.x, p.y)
                out += PointerSignal.Up(at = Point(p.x, p.y))
            }
            State.TWO -> if (twoIds?.let { id == it.first || id == it.second } == true) {
                endTwo(out)
                state = State.DONE
            }
            State.IDLE, State.DONE -> Unit
        }
        down.remove(id)
        starts.remove(id)
        if (down.isEmpty()) state = State.IDLE else if (state == State.ONE) state = State.DONE
        return out
    }

    /** Android cancelled the gesture (the system took it): whatever was pressed lets go without a click. */
    fun cancel(): List<PointerSignal> {
        val out = mutableListOf<PointerSignal>()
        when (state) {
            State.ONE -> out += PointerSignal.Cancel
            State.TWO -> if (twoBegun) out += when (two) {
                Two.SCROLL -> PadSignal.Scroll(0f, 0f, 0f, 0f, Phase.END)
                else -> PadSignal.Pinch(1f, Phase.END)
            }
            State.IDLE, State.DONE -> Unit
        }
        down.clear()
        starts.clear()
        state = State.IDLE
        twoBegun = false
        return out
    }

    /** Pad units, as the trackpad's: x across the screen's half width, y up. */
    private fun ux(px: Float) = 2f * px / w
    private fun uy(py: Float) = -2f * py / h

    private fun startTwo(out: MutableList<PointerSignal>) {
        val (a, b) = down.entries.take(2).map { it.key to it.value }.let { it[0] to it[1] }
        twoIds = a.first to b.first
        state = State.TWO
        two = Two.UNDECIDED
        twoBegun = false
        twoStartDist = dist(a.second, b.second)
        twoStartMid = mid(a.second, b.second)
        out += PointerSignal.MoveTo(twoStartMid.x, twoStartMid.y)
    }

    private fun moveTwo(out: MutableList<PointerSignal>) {
        val (ia, ib) = twoIds ?: return
        val a = down[ia] ?: return
        val b = down[ib] ?: return
        val m = mid(a, b)
        val midX = ux(m.x - twoStartMid.x)
        val midY = uy(m.y - twoStartMid.y)
        val d = dist(a, b)
        if (two == Two.UNDECIDED) {
            val sa = starts[ia] ?: a
            val sb = starts[ib] ?: b
            val ma = sq(ux(a.x - sa.x)) + sq(uy(a.y - sa.y))
            val mb = sq(ux(b.x - sb.x)) + sq(uy(b.y - sb.y))
            if (ma >= TrackpadInterpreter.DECIDE_SQ && mb >= TrackpadInterpreter.DECIDE_SQ) {
                two = if (TrackpadInterpreter.decideIsPinch(twoStartDist, d, midX, midY)) Two.PINCH else Two.SCROLL
            }
        }
        when (two) {
            Two.SCROLL -> {
                if (!twoBegun && hypot(midX, midY) > TrackpadInterpreter.START_TRAVEL) {
                    twoBegun = true
                    out += PadSignal.Scroll(0f, 0f, 0f, 0f, Phase.BEGIN)
                }
                if (twoBegun) out += scroll(midX, midY, Phase.UPDATE)
            }
            Two.PINCH -> {
                if (!twoBegun && abs(d - twoStartDist) > TrackpadInterpreter.START_TRAVEL) {
                    twoBegun = true
                    out += PadSignal.Pinch(1f, Phase.BEGIN)
                }
                if (twoBegun) out += PadSignal.Pinch(d / twoStartDist.coerceAtLeast(1e-3f), Phase.UPDATE)
            }
            Two.UNDECIDED -> Unit
        }
    }

    private fun endTwo(out: MutableList<PointerSignal>) {
        val (ia, ib) = twoIds ?: return
        val a = down[ia]
        val b = down[ib]
        if (!twoBegun) {
            out += PointerSignal.SecondaryTap
        } else if (a != null && b != null) {
            val m = mid(a, b)
            when (two) {
                Two.SCROLL -> out += scroll(ux(m.x - twoStartMid.x), uy(m.y - twoStartMid.y), Phase.END)
                Two.PINCH -> out += PadSignal.Pinch(dist(a, b) / twoStartDist.coerceAtLeast(1e-3f), Phase.END)
                Two.UNDECIDED -> Unit
            }
        }
        twoBegun = false
    }

    private fun scroll(x: Float, y: Float, phase: Phase) = PadSignal.Scroll(
        (TrackpadInterpreter.SCROLL_SPEED * x).coerceIn(-1f, 1f),
        (-TrackpadInterpreter.SCROLL_SPEED * y).coerceIn(-1f, 1f),
        x, y, phase,
    )

    /** Distance in pad units, so the pinch's start travel is the trackpad's. */
    private fun dist(a: P, b: P) = hypot(ux(a.x - b.x), uy(a.y - b.y))
    private fun mid(a: P, b: P) = P((a.x + b.x) / 2f, (a.y + b.y) / 2f)
    private fun sq(v: Float) = v * v
}
