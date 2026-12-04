package com.hayeco.flipspaces.spatial

import android.os.Handler
import android.os.Looper
import android.os.SystemClock

/**
 * Unreleased (Jonas: "investigate huge battery usage of Pocket XR"): the Space on the phone's own screen draws only when
 * something changes, instead of the whole screen every refresh. Measured on an Oppo Find N5 with the Space on its
 * screen and nothing moving: the drawing thread took 15 to 20 % of a core, and SurfaceFlinger, the display composer and
 * system_server 35 % more composing those frames.
 *
 * Something to show wakes it: a touch, a command, a pointer signal keep it drawing every refresh for [AWAKE_MS] (fades,
 * the launcher's swipes and the windows' own animations run on); a window's new picture asks for one frame, so a
 * window draws at its own rate. With nothing else, a frame a second ([HEARTBEAT_MS]) catches what changes by itself
 * (a notice running out, an icon loaded). With glasses the Space keeps drawing every refresh: the head moves.
 */
internal object SpaceWake {
    const val AWAKE_MS = 3_000L
    const val HEARTBEAT_MS = 1_000L

    /** Asks the Space's view for a frame (its requestRender); null while the Space draws every refresh. */
    @Volatile var target: (() -> Unit)? = null
        set(value) {
            field = value
            awakeUntilMs = SystemClock.uptimeMillis() + AWAKE_MS
            value?.invoke()
        }

    @Volatile private var awakeUntilMs = 0L
    private val main = Handler(Looper.getMainLooper())
    private val heartbeat = Runnable { target?.invoke() }

    /** Something changed that may animate: drawing every refresh for [AWAKE_MS]. */
    fun poke() {
        val t = target ?: return
        val until = SystemClock.uptimeMillis() + AWAKE_MS
        if (until > awakeUntilMs) awakeUntilMs = until
        t()
    }

    /** One new picture (a window's frame): one frame. */
    fun frame() {
        target?.invoke()
    }

    /** After each frame, on the GL thread: the next one at once while awake, else the heartbeat's. */
    fun afterFrame() {
        val t = target ?: return
        if (SystemClock.uptimeMillis() < awakeUntilMs) {
            t()
        } else {
            main.removeCallbacks(heartbeat)
            main.postDelayed(heartbeat, HEARTBEAT_MS)
        }
    }
}
