package com.hayeco.flipspaces.mac

import android.app.Activity
import android.app.ActivityManager
import android.graphics.Color
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.text.InputType
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.hayeco.flipspaces.Log
import com.hayeco.flipspaces.R
import com.hayeco.flipspaces.core.mac.MacFit
import com.hayeco.flipspaces.core.mac.MacInput
import com.hayeco.flipspaces.core.mac.MacNames
import com.hayeco.flipspaces.core.mac.MacSlotChoice
import com.hayeco.flipspaces.core.mac.MacTouch
import com.hayeco.flipspaces.core.mac.MacWindowInfo
import com.hayeco.flipspaces.core.mac.MacWindowMatch

/**
 * Unreleased (Mac windows): one of the Mac's own windows in the Space, streamed by the WindowCast agent on the Mac
 * (WindowCast's PROTOCOL.md). It opens like an app, from the launcher's Mac window button; each one is its own task
 * ([MacWindowSlots]) and all share one link to the Mac ([MacLink]).
 *
 * - With no Mac yet: Macs on the Wi-Fi are listed ([MacFinder]), or an address is typed.
 * - With the Mac: its windows are listed; a tap shows one here, and the same window comes back next time
 *   ([MacSlotStore]).
 * - The Mac window takes this window's shape (RESIZE), and its picture fills it, its shape kept ([MacFit]).
 * - A tap clicks, a moving finger scrolls, a held finger drags ([MacTouch]); a mouse moves, clicks, right-clicks and
 *   scrolls; a keyboard types, with Ctrl or Meta as Cmd ([KeyMap]). Back goes to the window list.
 */
open class MacWindowActivity : Activity(), SurfaceHolder.Callback, MacLink.Sink {
    /** Which Mac window this is ([MacWindowSlots]): 0 here, 1 to 7 in [MacWindow2Activity] to [MacWindow8Activity]. */
    protected open val slot: Int get() = 0

    private val main = Handler(Looper.getMainLooper())
    private val store by lazy { MacSlotStore(this, slot) }
    private val finder by lazy { MacFinder(this) { found = it; if (window == null) render() } }
    private var found: List<MacFinder.Mac> = emptyList()

    private lateinit var root: FrameLayout
    private lateinit var surface: SurfaceView
    private lateinit var page: ScrollView
    private lateinit var pageBody: LinearLayout
    private var addressField: EditText? = null
    private var surfaceReady = false

    /** The Mac window shown, or null while a list shows. */
    private var window: MacWindowInfo? = null
    private var decoder: Decoder? = null
    @Volatile private var codec = -1
    @Volatile private var pixelW = 0
    @Volatile private var pixelH = 0
    @Volatile private var pointW = 0f
    @Volatile private var pointH = 0f
    private var rect = floatArrayOf(0f, 0f, 1f, 1f)
    private var lastKeyframeAsk = 0L
    private var sentBox = 0 to 0
    private var sentShape = 0 to 0
    private var scrollAccX = 0f
    private var scrollAccY = 0f
    private val touch by lazy { MacTouch(ViewConfiguration.get(this).scaledTouchSlop.toFloat()) }

    private val changed: () -> Unit = { render() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Log.i(MacLink.TAG, "Mac window ${slot + 1} opened")
        root = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
        surface = SurfaceView(this).apply {
            holder.addCallback(this@MacWindowActivity)
            visibility = View.GONE
            isFocusable = true
            isFocusableInTouchMode = true
        }
        root.addView(surface, FrameLayout.LayoutParams(1, 1))
        pageBody = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            val pad = dp(24)
            setPadding(pad, pad, pad, pad)
        }
        page = ScrollView(this).apply { isFillViewport = true; addView(pageBody, ViewGroup.LayoutParams(-1, -2)) }
        root.addView(page, FrameLayout.LayoutParams(-1, -1))
        // On the phone's own screen the page stays clear of the status and navigation bars (in the Space there are none).
        page.setOnApplyWindowInsetsListener { v, insets ->
            val bars = insets.getInsets(android.view.WindowInsets.Type.systemBars() or android.view.WindowInsets.Type.displayCutout())
            v.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }
        root.addOnLayoutChangeListener { _, l, t, r, b, ol, ot, or, ob -> if (r - l != or - ol || b - t != ob - ot) sizeChanged() }
        setContentView(root)
        surface.setOnTouchListener { _, e -> onSurfaceTouch(e) }
        surface.setOnHoverListener { _, e -> onSurfaceHover(e) }
        surface.setOnGenericMotionListener { _, e -> onSurfaceGeneric(e) }
        MacLink.listeners += changed
        MacLink.attach(this)
        render()
    }

    override fun onStart() {
        super.onStart()
        window?.let { MacLink.pause(it.id, false); MacLink.keyframe(it.id) }
    }

    override fun onResume() {
        super.onResume()
        // A launcher tile may have chosen this slot's window ([MacSlotStore]) while it showed the list.
        if (window == null) render()
    }

    override fun onStop() {
        window?.let { MacLink.pause(it.id, true) }
        super.onStop()
    }

    override fun onDestroy() {
        MacLink.listeners -= changed
        finder.stop()
        MacLink.release(slot)
        decoder?.stop()
        decoder = null
        MacLink.detach()
        Log.i(MacLink.TAG, "Mac window ${slot + 1} closed")
        super.onDestroy()
    }

    /**
     * Back, while a Mac window shows, goes to the Mac's window list; on the list or the connect page it closes this
     * window as usual. Android 13+ sends a back gesture only to a registered callback, so one is registered while a Mac
     * window shows; a Back key (the Space sends one) comes through [dispatchKeyEvent].
     */
    private var backCallback: Any? = null

    private fun backToList() {
        if (window == null) return
        Log.i(MacLink.TAG, "Mac window ${slot + 1}: Back, to the window list")
        store.choice = null
        stopWindow()
        render()
    }

    private fun watchBack(on: Boolean) {
        if (android.os.Build.VERSION.SDK_INT < 33 || on == (backCallback != null)) return
        if (on) {
            val cb = android.window.OnBackInvokedCallback { backToList() }
            backCallback = cb
            onBackInvokedDispatcher.registerOnBackInvokedCallback(android.window.OnBackInvokedDispatcher.PRIORITY_DEFAULT, cb)
        } else {
            onBackInvokedDispatcher.unregisterOnBackInvokedCallback(backCallback as android.window.OnBackInvokedCallback)
            backCallback = null
        }
    }

    // What shows: the connect page, the window list, or a Mac window.

    private fun render() {
        if (isFinishing || isDestroyed) return
        val w = window
        if (MacLink.state != MacLink.State.CONNECTED || (adding && w == null)) {
            if (w != null) stopWindow()
            showConnect()
            return
        }
        finder.stop()
        if (w != null) {
            // The Mac window went away (closed on the Mac, or a new agent run): the list again.
            if (MacLink.windows.none { it.id == w.id }) { stopWindow(); showPicker() }
            return
        }
        val again = MacWindowMatch.find(store.choice, MacLink.windows, MacLink.takenExcept(slot))
        if (again != null) showWindow(again) else showPicker()
    }

    private fun showConnect() {
        finder.start()
        // While the link retries, the page stays as it is (a rebuild would take the keyboard from the address field).
        val error = MacLink.lastError
        val pairing = MacLink.pairing
        val status = when {
            pairing != null && pairing.needsPhone -> getString(R.string.mac_pairing_compare, pairing.name, pairing.code)
            pairing != null -> getString(R.string.mac_pairing, pairing.name, pairing.code)
            MacLink.refused != null -> MacLink.refused!!.let { getString(R.string.mac_refused, it.first, it.second) }
            MacLink.state != MacLink.State.IDLE && error != null -> getString(R.string.mac_down, error)
            MacLink.state == MacLink.State.CONNECTING -> getString(R.string.mac_connecting, MacLink.host ?: "")
            else -> getString(R.string.mac_connect_hint)
        }
        val known = MacLink.macs
        val compare = pairing?.takeIf { it.needsPhone }
        val shown = "$status|$compare|${found.joinToString()}|$known|$adding"
        if (page.visibility == View.VISIBLE && shown == connectShown) return
        connectShown = shown
        page.visibility = View.VISIBLE
        surface.visibility = View.GONE
        pageBody.removeAllViews()
        title(getString(R.string.mac_connect_title))
        text(status)
        if (compare != null) {
            // Unreleased (pairing): the phone's side of the comparison, for exactly the Mac and code shown; until it is
            // answered that Mac isn't trusted.
            button(getString(R.string.mac_codes_match)) { MacLink.confirmPairing(compare.mac, compare.code, true) }
            button(getString(R.string.mac_codes_differ)) { MacLink.confirmPairing(compare.mac, compare.code, false) }
        }
        for (mac in found) button(mac.name.ifBlank { mac.address }) { adding = false; MacLink.connect(mac.address, mac.port, mac.name) }
        val typed = addressField?.text?.toString() ?: MacLink.host ?: ""
        val field = EditText(this).apply {
            hint = getString(R.string.mac_address_hint)
            setText(typed)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            imeOptions = EditorInfo.IME_ACTION_GO
            setSingleLine()
            setTextColor(Color.WHITE)
            setHintTextColor(0x88FFFFFF.toInt())
            setBackgroundColor(0x22FFFFFF)
            setPadding(dp(12), dp(12), dp(12), dp(12))
            setOnEditorActionListener { _, _, _ -> connectTyped(); true }
        }
        addressField = field
        pageBody.addView(field, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(16) })
        button(getString(R.string.mac_connect)) { connectTyped() }
        // Unreleased (two Macs at once): the Macs known, each to forget; back to the windows while one is connected.
        for (m in known) button(getString(R.string.mac_forget, m.name)) { MacLink.forget(m.index); render() }
        if (adding && MacLink.state == MacLink.State.CONNECTED) button(getString(android.R.string.cancel)) { adding = false; render() }
    }

    private var connectShown: String? = null

    /** Unreleased (two Macs at once): "Another Mac" shows the connect page while a Mac is connected, to add one. */
    private var adding = false

    private fun connectTyped() {
        val t = addressField?.text?.toString()?.trim().orEmpty()
        if (t.isEmpty()) return
        val colon = t.lastIndexOf(':')
        val port = if (colon > 0 && t.count { it == ':' } == 1) t.substring(colon + 1).toIntOrNull() else null
        adding = false
        MacLink.connect(if (port != null) t.substring(0, colon) else t, port ?: MacLink.DEFAULT_PORT)
    }

    private fun showPicker() {
        connectShown = null
        page.visibility = View.VISIBLE
        surface.visibility = View.GONE
        pageBody.removeAllViews()
        addressField = null
        title(getString(R.string.mac_pick_title, MacLink.macName ?: MacLink.host ?: ""))
        // Unreleased (Mac apps in the launcher): an app started from the launcher shows here once its window is listed.
        store.choice?.let { c ->
            val name = MacLink.apps.firstOrNull { it.bundle == c.bundle && (c.mac < 0 || it.mac == c.mac) }?.name ?: c.bundle
            text(getString(R.string.mac_waiting_for_app, name))
        }
        val taken = MacLink.takenExcept(slot)
        val free = MacLink.windows.filter { it.id !in taken }
        if (free.isEmpty()) text(getString(R.string.mac_no_windows))
        // Unreleased (two Macs at once): with two Macs connected, each window says which Mac it is on.
        val many = MacLink.macs.count { it.connected } > 1
        for (w in free) button(if (many) "${MacNames.short(w.macName)} · ${w.label}" else w.label) {
            store.choice = MacSlotChoice(w.bundle, w.title, w.mac)
            showWindow(w)
        }
        button(getString(R.string.mac_other_mac)) {
            adding = true
            render()
        }
    }

    private fun showWindow(w: MacWindowInfo) {
        Log.i(MacLink.TAG, "Mac window ${slot + 1} shows ${w.label} (${w.id})")
        window = w
        codec = -1
        pixelW = 0; pixelH = 0
        pointW = w.widthPt; pointH = w.heightPt
        sentBox = 0 to 0
        sentShape = 0 to 0
        page.visibility = View.GONE
        surface.visibility = View.VISIBLE
        surface.requestFocus()
        setTaskDescription(ActivityManager.TaskDescription(w.label))
        MacLink.claim(slot, w.id, this)
        watchBack(true)
        layoutSurface()
        subscribe()
        main.removeCallbacks(shape)
        main.postDelayed(shape, SHAPE_MS)
    }

    private fun stopWindow() {
        window = null
        watchBack(false)
        main.removeCallbacks(shape)
        MacLink.release(slot)
        decoder?.stop()
        decoder = null
        setTaskDescription(ActivityManager.TaskDescription(getString(R.string.mac_window_title)))
    }

    // Size: the stream's box is this window's pixels; the Mac window takes its shape in points.

    private fun sizeChanged() {
        layoutSurface()
        subscribe()
        main.removeCallbacks(shape)
        main.postDelayed(shape, SHAPE_MS)
    }

    private fun subscribe() {
        val w = window ?: return
        val box = root.width to root.height
        if (box.first <= 0 || box.second <= 0 || box == sentBox) return
        if (sentBox == 0 to 0) MacLink.subscribe(w.id, box.first, box.second) else MacLink.viewport(w.id, box.first, box.second)
        sentBox = box
    }

    /** The Mac window takes this window's shape, at the phone's density (a point per dp). */
    private val shape = Runnable {
        val w = window ?: return@Runnable
        val d = resources.displayMetrics.density
        val wPt = (root.width / d).toInt()
        val hPt = (root.height / d).toInt()
        if (wPt < 200 || hPt < 150 || wPt to hPt == sentShape) return@Runnable
        sentShape = wPt to hPt
        Log.i(MacLink.TAG, "Mac window ${slot + 1}: ${w.label} to $wPt x $hPt points")
        MacLink.resize(w.id, wPt.toFloat(), hPt.toFloat())
    }

    private fun layoutSurface() {
        val cw = if (pixelW > 0) pixelW.toFloat() else pointW
        val ch = if (pixelH > 0) pixelH.toFloat() else pointH
        rect = MacFit.fit(root.width.toFloat(), root.height.toFloat(), cw, ch)
        val lp = surface.layoutParams as FrameLayout.LayoutParams
        val nw = rect[2].toInt().coerceAtLeast(1)
        val nh = rect[3].toInt().coerceAtLeast(1)
        if (lp.width != nw || lp.height != nh || lp.leftMargin != rect[0].toInt() || lp.topMargin != rect[1].toInt()) {
            lp.width = nw; lp.height = nh; lp.leftMargin = rect[0].toInt(); lp.topMargin = rect[1].toInt()
            surface.layoutParams = lp
        }
        // Touches come in the surface's own coordinates.
        rect = floatArrayOf(0f, 0f, nw.toFloat(), nh.toFloat())
    }

    // Pictures, from the link's reader thread.

    override fun onConfig(pixelW: Int, pixelH: Int, pointW: Float, pointH: Float, codec: Int) {
        val shapeChanged = pixelW != this.pixelW || pixelH != this.pixelH
        val codecChanged = codec != this.codec
        this.pixelW = pixelW; this.pixelH = pixelH; this.pointW = pointW; this.pointH = pointH; this.codec = codec
        main.post {
            if (window == null) return@post
            if (shapeChanged) layoutSurface()
            startDecoder(restart = codecChanged)
        }
    }

    private fun startDecoder(restart: Boolean) {
        val id = window?.id ?: return
        if (!surfaceReady || pixelW <= 0 || codec < 0) return
        val d = decoder
        if (d != null && d.isRunning && !restart && d.resize(pixelW, pixelH)) return
        val nd = d ?: Decoder { main.post { window?.let { startDecoder(restart = true) } } }
        decoder = nd
        nd.start(surface.holder.surface, pixelW, pixelH, Decoder.mimeFor(codec))
        MacLink.keyframe(id)
    }

    override fun onFrame(keyframe: Boolean, ptsUs: Long, data: ByteArray, offset: Int, length: Int) {
        val d = decoder ?: return
        if (!d.feed(data, offset, length, keyframe, ptsUs)) {
            val now = SystemClock.uptimeMillis()
            if (now - lastKeyframeAsk > 300) {
                lastKeyframeAsk = now
                window?.let { MacLink.keyframe(it.id) }
            }
        }
    }

    override fun onClosed() {
        main.post {
            if (window == null) return@post
            store.choice = null
            stopWindow()
            render()
        }
    }

    override fun surfaceCreated(holder: SurfaceHolder) {
        surfaceReady = true
        val d = decoder
        if (d != null && d.isRunning && d.setOutputSurface(holder.surface)) window?.let { MacLink.keyframe(it.id) }
        else startDecoder(restart = true)
    }

    override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) = Unit

    override fun surfaceDestroyed(holder: SurfaceHolder) {
        surfaceReady = false
        decoder?.stop()
        decoder = null
    }

    // Input.

    private fun send(input: MacInput) {
        val id = window?.id ?: return
        when (input) {
            is MacInput.Move -> at(input.x, input.y) { x, y -> MacLink.mouse(id, Connection.MOUSE_MOVE, x, y) }
            is MacInput.Down -> at(input.x, input.y) { x, y -> MacLink.mouse(id, Connection.MOUSE_DOWN, x, y) }
            is MacInput.Up -> at(input.x, input.y) { x, y -> MacLink.mouse(id, Connection.MOUSE_UP, x, y) }
            is MacInput.Scroll -> scroll(id, input.x, input.y, input.dx, input.dy)
        }
    }

    private inline fun at(x: Float, y: Float, f: (Float, Float) -> Unit) {
        val (nx, ny) = MacFit.normalised(x, y, rect)
        f(nx, ny)
    }

    /** Scroll that follows the finger: pixels here to the Mac's points, the remainder kept (the Mac takes whole points). */
    private fun scroll(id: Int, x: Float, y: Float, dxPx: Float, dyPx: Float) {
        val k = rect[2] / pointW.coerceAtLeast(1f)
        scrollAccX += dxPx / k
        scrollAccY += dyPx / k
        val dx = scrollAccX.toInt()
        val dy = scrollAccY.toInt()
        scrollAccX -= dx
        scrollAccY -= dy
        if (dx == 0 && dy == 0) return
        at(x, y) { nx, ny -> MacLink.mouse(id, Connection.MOUSE_SCROLL, nx, ny, dx.toFloat(), dy.toFloat()) }
    }

    private val hold = Runnable { touch.held(SystemClock.uptimeMillis()).forEach(::send) }

    private fun onSurfaceTouch(e: MotionEvent): Boolean {
        if (window == null) return false
        if (e.isFromSource(android.view.InputDevice.SOURCE_MOUSE)) return onMouse(e)
        val t = e.eventTime
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                scrollAccX = 0f; scrollAccY = 0f
                touch.down(e.x, e.y, t).forEach(::send)
                main.postDelayed(hold, MacTouch.HOLD_MS)
            }
            MotionEvent.ACTION_MOVE -> touch.move(e.x, e.y, t).forEach(::send)
            MotionEvent.ACTION_UP -> { main.removeCallbacks(hold); touch.up(e.x, e.y, t).forEach(::send) }
            MotionEvent.ACTION_CANCEL -> { main.removeCallbacks(hold); touch.cancel().forEach(::send) }
        }
        return true
    }

    /** A mouse (or the Space's pointer): the left button presses and drags, the right one right-clicks; ⌘ and ⇧ held on a keyboard go with the click. */
    private fun onMouse(e: MotionEvent): Boolean {
        val id = window?.id ?: return false
        val mods = KeyMap.modifiers(e.metaState)
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN ->
                if (e.buttonState and MotionEvent.BUTTON_SECONDARY != 0) at(e.x, e.y) { x, y -> MacLink.mouse(id, Connection.MOUSE_RIGHT, x, y, 0f, 0f, mods) }
                else at(e.x, e.y) { x, y -> MacLink.mouse(id, Connection.MOUSE_DOWN, x, y, 0f, 0f, mods) }
            MotionEvent.ACTION_MOVE -> at(e.x, e.y) { x, y -> MacLink.mouse(id, Connection.MOUSE_MOVE, x, y, 0f, 0f, mods) }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL ->
                if (e.buttonState and MotionEvent.BUTTON_SECONDARY == 0) at(e.x, e.y) { x, y -> MacLink.mouse(id, Connection.MOUSE_UP, x, y, 0f, 0f, mods) }
        }
        return true
    }

    private fun onSurfaceHover(e: MotionEvent): Boolean {
        val id = window?.id ?: return false
        if (e.actionMasked == MotionEvent.ACTION_HOVER_MOVE || e.actionMasked == MotionEvent.ACTION_HOVER_ENTER) {
            at(e.x, e.y) { x, y -> MacLink.mouse(id, Connection.MOUSE_MOVE, x, y) }
        }
        return true
    }

    /** The wheel: a notch is [WHEEL_PT] points, the page moving as a finger would move it. */
    private fun onSurfaceGeneric(e: MotionEvent): Boolean {
        val id = window?.id ?: return false
        if (e.actionMasked != MotionEvent.ACTION_SCROLL) return false
        val dx = -e.getAxisValue(MotionEvent.AXIS_HSCROLL) * WHEEL_PT
        val dy = e.getAxisValue(MotionEvent.AXIS_VSCROLL) * WHEEL_PT
        at(e.x, e.y) { x, y -> MacLink.mouse(id, Connection.MOUSE_SCROLL, x, y, dx, dy) }
        return true
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        val id = window?.id ?: return super.dispatchKeyEvent(event)
        val kc = event.keyCode
        if (kc == KeyEvent.KEYCODE_BACK) {
            if (event.action == KeyEvent.ACTION_UP && !event.isCanceled) backToList()
            return true
        }
        if (KeyEvent.isModifierKey(kc)) return true
        val mods = KeyMap.modifiers(event)
        val special = KeyMap.special(kc)
        // Shortcuts and keys that type nothing go as presses and releases, so a held arrow or Delete repeats on the
        // Mac as it does here, and a key can be held down (games, push to talk).
        val code = when {
            mods and (KeyMap.CMD or KeyMap.OPT) != 0 -> KeyMap.any(kc)
            special >= 0 -> special
            else -> -1
        }
        if (code >= 0) {
            val phase = when {
                event.action == KeyEvent.ACTION_UP -> Connection.KEY_UP
                event.repeatCount > 0 -> Connection.KEY_REPEAT
                else -> Connection.KEY_DOWN
            }
            if (event.action == KeyEvent.ACTION_DOWN || event.action == KeyEvent.ACTION_UP) MacLink.keyEvent(id, code, mods, phase)
            return true
        }
        if (event.action != KeyEvent.ACTION_DOWN) return true
        val ch = event.unicodeChar
        if (ch != 0) MacLink.text(id, String(Character.toChars(ch)))
        else KeyMap.any(kc).takeIf { it >= 0 }?.let { MacLink.key(id, it, mods) }
        return true
    }

    // The page's views.

    private fun title(s: String) {
        pageBody.addView(TextView(this).apply {
            text = s
            textSize = 22f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
        }, LinearLayout.LayoutParams(-1, -2))
    }

    private fun text(s: String) {
        pageBody.addView(TextView(this).apply {
            text = s
            textSize = 15f
            setTextColor(0xCCFFFFFF.toInt())
            gravity = Gravity.CENTER
        }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(12) })
    }

    private fun button(s: String, onClick: () -> Unit) {
        pageBody.addView(Button(this).apply {
            text = s
            isAllCaps = false
            setOnClickListener { onClick() }
        }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private companion object {
        const val SHAPE_MS = 600L
        const val WHEEL_PT = 40f
    }
}

class MacWindow2Activity : MacWindowActivity() { override val slot: Int get() = 1 }
class MacWindow3Activity : MacWindowActivity() { override val slot: Int get() = 2 }
class MacWindow4Activity : MacWindowActivity() { override val slot: Int get() = 3 }
class MacWindow5Activity : MacWindowActivity() { override val slot: Int get() = 4 }
class MacWindow6Activity : MacWindowActivity() { override val slot: Int get() = 5 }
class MacWindow7Activity : MacWindowActivity() { override val slot: Int get() = 6 }
class MacWindow8Activity : MacWindowActivity() { override val slot: Int get() = 7 }
