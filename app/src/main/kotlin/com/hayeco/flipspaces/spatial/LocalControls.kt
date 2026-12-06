package com.hayeco.flipspaces.spatial

import android.content.Context
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.util.TypedValue
import android.view.Gravity
import android.view.Menu
import android.view.View
import android.view.WindowInsets
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import com.hayeco.flipspaces.R
import com.hayeco.flipspaces.core.pointer.CoverText
import com.hayeco.flipspaces.core.pointer.TextOp
import com.hayeco.flipspaces.core.spatial.LocalView.Snap

/**
 * Unreleased (local mode: the Space on the phone, touched directly): the controls the trackpad gives with glasses, as
 * a bar along the bottom of the phone's screen: Back, the launcher, Recentre, the windows, the keyboard and the Mac. Touch
 * alone has no way to open the launcher or bring the windows back in front after turning the view.
 *
 * The keyboard button, or the launcher's search card pressed in the Space ([SpaceSession.keyboardWanted]), opens a
 * text field above the phone's keyboard in place of the bar. Typed text goes through [SpaceTypist]: into the launcher's
 * search at once, or to the focused window on Enter.
 *
 * The bar fades out [HIDE_MS] after the last touch, so a window filling the screen is not covered, and a touch on the
 * screen above the bar's place brings it back.
 */
class LocalControls(context: Context, tag: String, back: () -> Unit) : FrameLayout(context) {
    private val typist = SpaceTypist(tag, context) { Toast.makeText(context, R.string.pad_cannot_type, Toast.LENGTH_SHORT).show() }
    private var typedSoFar = ""
    private var seen = SpaceSession.keyboardWanted.get()
    private var imeBottom = 0

    val open: Boolean get() = bar.visibility == View.VISIBLE

    private fun control(icon: Int, label: Int, onClick: (View) -> Unit) = ImageButton(context).apply {
        setImageResource(icon)
        setColorFilter(Color.WHITE)
        scaleType = android.widget.ImageView.ScaleType.CENTER_INSIDE
        contentDescription = context.getString(label)
        tooltipText = contentDescription
        val p = dp(12)
        setPadding(p, p, p, p)
        background = android.graphics.drawable.RippleDrawable(
            android.content.res.ColorStateList.valueOf(0x40FFFFFF),
            null,
            GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(Color.WHITE) },
        )
        setOnClickListener {
            touched()
            onClick(it)
        }
    }

    private var menuOpen = false

    private val hide = Runnable { if (!open && !menuOpen) fade(false) }

    /**
     * A touch on the screen or the bar: the bar shows, and fades out again [HIDE_MS] after. Unreleased (Jonas: "when I
     * click somewhere close where the bottom bar should appear, don't make it appear then - I may actually want to use
     * the bottom area for touching"): a touch at [screenY] in the hidden bar's place is for the windows there, so the bar
     * stays hidden; a touch higher up brings it.
     */
    fun touched(screenY: Float? = null) {
        if (screenY != null && button.visibility != View.VISIBLE && screenY >= barZoneTop()) return
        removeCallbacks(hide)
        if (!open) fade(true)
        postDelayed(hide, HIDE_MS)
        removeCallbacks(dockTick)
        post(dockTick)
    }

    /** Where the bar's place starts from the top of the screen, a finger's width above the bar itself. */
    private fun barZoneTop(): Float {
        val at = IntArray(2)
        getLocationOnScreen(at)
        val bar = (button.height.takeIf { it > 0 } ?: dp(64)) + dp(16) + dp(24)
        return (at[1] + height - bar).toFloat()
    }

    private fun fade(on: Boolean) {
        button.animate().cancel()
        if (on) {
            if (button.visibility == View.VISIBLE && button.alpha == 1f) return
            button.visibility = View.VISIBLE
            button.animate().alpha(1f).setDuration(FADE_MS).start()
        } else {
            // Gone once faded, so the windows under it get the touches there.
            button.animate().alpha(0f).setDuration(FADE_MS).withEndAction { button.visibility = View.GONE }.start()
        }
    }

    /**
     * The windows' layouts for how many are open ([com.hayeco.flipspaces.core.spatial.ArrangeLayouts], as the trackpad's
     * Menu lists them) and Close for the focused one: touch has no hover to show a window's own buttons.
     */
    private fun windowsMenu(anchor: View) {
        val state = SpaceSession.state.value
        val menu = android.widget.PopupMenu(android.view.ContextThemeWrapper(context, android.R.style.Theme_DeviceDefault), anchor)
        val choices = com.hayeco.flipspaces.core.spatial.ArrangeLayouts.forCount(state.panels.size)
        choices.forEachIndexed { i, c -> menu.menu.add(0, i, i, c.label) }
        val focused = state.focusedPanelId
        if (focused != null) {
            menu.menu.add(1, SNAP_ITEM + Snap.FULL.ordinal, choices.size, R.string.local_fill_screen)
            // Halves and corners: the focused window beside another, as on a desktop.
            val snaps = menu.menu.addSubMenu(1, Menu.NONE, choices.size + 1, R.string.local_snap)
            SNAPS.forEachIndexed { i, (snap, label) -> snaps.add(2, SNAP_ITEM + snap.ordinal, i, label) }
            menu.menu.add(1, CLOSE_ITEM, choices.size + 2, R.string.spatial_card_close_window)
        }
        menu.setOnMenuItemClickListener { item ->
            val snap = Snap.entries.getOrNull(item.itemId - SNAP_ITEM)
            if (item.hasSubMenu()) {
                return@setOnMenuItemClickListener false
            } else if (snap != null) {
                focused?.let { SpaceSession.send(SpaceCommand.SnapView(it, snap)) }
            } else if (item.itemId == CLOSE_ITEM) {
                focused?.let { SpaceSession.send(SpaceCommand.Remove(it)) }
            } else {
                choices.getOrNull(item.itemId)?.let { SpaceSession.send(SpaceCommand.Arrange(it.kind)) }
            }
            true
        }
        menu.setOnDismissListener {
            menuOpen = false
            touched()
        }
        menuOpen = true
        menu.show()
    }

    // ---- Unreleased (the bar's window icons, Jonas, 4 Dec 2026: "the macOS app switcher (and in fact the one for the
    // Android apps displayed) should be part of the bottom buttons"): a taskbar after the buttons. ----

    /** The windows open in the Space, then the Mac's windows not open yet; scrolls when there are more than fit. */
    private val dock = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
    }
    /**
     * Unreleased (Jonas: "long clicking an app in the bottom bar should allow closing the app"): a finger on the bar's
     * icons. The icons are not rebuilt meanwhile, nor while their menu is open: a Mac that lists its windows again every
     * few seconds rebuilt them under the finger, and the long press never came.
     */
    private var dockHeld = false

    private val dockScroll = object : android.widget.HorizontalScrollView(context) {
        override fun dispatchTouchEvent(e: android.view.MotionEvent): Boolean {
            when (e.actionMasked) {
                android.view.MotionEvent.ACTION_DOWN -> dockHeld = true
                android.view.MotionEvent.ACTION_UP, android.view.MotionEvent.ACTION_CANCEL -> { dockHeld = false; post { refreshDock() } }
            }
            return super.dispatchTouchEvent(e)
        }
    }.apply {
        isHorizontalScrollBarEnabled = false
        addView(dock)
    }
    private val dockDivider = View(context).apply { setBackgroundColor(0x33FFFFFF) }

    /** The Mac's windows, as the Mac windows' process last wrote them ([com.hayeco.flipspaces.mac.MacLink]). */
    private var mac = com.hayeco.flipspaces.core.mac.MacShared.NONE
    private var dockShown: String? = null
    private val icons = HashMap<String, android.graphics.drawable.Drawable?>()

    fun setMac(shared: com.hayeco.flipspaces.core.mac.MacShared) {
        mac = shared
        refreshDock()
    }

    private val dockTick = object : Runnable {
        override fun run() {
            refreshDock()
            if (button.visibility == View.VISIBLE) postDelayed(this, 1000)
        }
    }

    /** One icon per window, rebuilt only when the windows, their focus or the Mac's change. */
    private fun refreshDock() {
        if (dockHeld || menuOpen) return
        val state = SpaceSession.state.value
        val shownMac = mac.shown.values.toSet()
        val macFree = if (mac.connected) mac.windows.filter { it.id !in shownMac } else emptyList()
        val sig = state.panels.sortedBy { it.id }.joinToString { "${it.id}:${it.activityName}:${it.label}" } + "|${state.focusedPanelId}|" +
            macFree.joinToString { "${it.id}:${it.bundle}" } + "|" + mac.shown
        val tags = com.hayeco.flipspaces.core.mac.MacTile.tags(mac)
        if (sig + tags == dockShown) return
        dockShown = sig + tags
        dock.removeAllViews()
        // In the order the windows opened, not the draw order, which a tap changes: an icon stays where it was.
        for (p in state.panels.sortedBy { it.id }) {
            val slot = com.hayeco.flipspaces.mac.MacWindowSlots.slotOf(p.activityName)
            val fromMac = if (slot < 0) null else mac.shown[slot]?.let { tags[com.hayeco.flipspaces.core.mac.MacIds.macOf(it)] }.orEmpty()
            dock.addView(dockIcon(panelIcon(p), p.label, running = true, focused = p.id == state.focusedPanelId, mac = fromMac,
                onLong = { v -> closeMenu(v, p.id) }) { SpaceSession.send(SpaceCommand.ShowWindow(p.id)) })
        }
        if (macFree.isNotEmpty() && state.panels.isNotEmpty()) dock.addView(View(context).apply { setBackgroundColor(0x33FFFFFF) },
            LinearLayout.LayoutParams(dp(1), dp(28)).apply { marginStart = dp(6); marginEnd = dp(6) })
        for (w in macFree) {
            val label = "${context.getString(R.string.mac_window_title)}: ${w.label}"
            dock.addView(dockIcon(macIcon(w.bundle), label, running = false, focused = false, mac = tags[w.mac].orEmpty(),
                onLong = { v -> macCloseMenu(v, w) }) {
                SpaceSession.send(SpaceCommand.OpenMacWindow(w.id))
            })
        }
        val any = dock.childCount > 0
        dockScroll.visibility = if (any) View.VISIBLE else View.GONE
        dockDivider.visibility = if (any) View.VISIBLE else View.GONE
    }

    /**
     * An icon with a dot under it while its window is open in the Space, a bright one for the focused window. A Mac
     * window's icon has a laptop on its corner, so it is not taken for an Android app's: [mac] is null for an app, else
     * its Mac's short name ("Air", "Pro") while the phone knows two Macs, which then shows instead of the laptop.
     */
    private fun dockIcon(icon: android.graphics.drawable.Drawable?, label: String, running: Boolean, focused: Boolean, mac: String?, onLong: ((View) -> Unit)?, onClick: () -> Unit): View {
        val cell = FrameLayout(context)
        val img = android.widget.ImageView(context).apply {
            setImageDrawable(icon ?: context.getDrawable(R.drawable.ic_launcher_foreground))
            scaleType = android.widget.ImageView.ScaleType.FIT_CENTER
            alpha = if (running) 1f else 0.75f
        }
        cell.addView(img, LayoutParams(dp(36), dp(36), Gravity.CENTER))
        if (mac == "") cell.addView(android.widget.ImageView(context).apply { setImageResource(R.drawable.ic_mac_badge) },
            LayoutParams(dp(18), dp(18), Gravity.BOTTOM or Gravity.END).apply { bottomMargin = dp(4); marginEnd = dp(3) })
        else if (mac != null) cell.addView(TextView(context).apply {
            text = mac
            setTextColor(Color.WHITE)
            textSize = 9f
            typeface = android.graphics.Typeface.DEFAULT_BOLD
            setPadding(dp(4), 0, dp(4), 0)
            background = GradientDrawable().apply { cornerRadius = dp(7).toFloat(); setColor(0xE0202024.toInt()); setStroke(dp(1), 0x80FFFFFF.toInt()) }
        }, LayoutParams(-2, dp(14), Gravity.BOTTOM or Gravity.END).apply { bottomMargin = dp(5); marginEnd = dp(1) })
        if (running) cell.addView(View(context).apply {
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(if (focused) Color.WHITE else 0x80FFFFFF.toInt()) }
        }, LayoutParams(dp(if (focused) 6 else 4), dp(if (focused) 6 else 4), Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply { bottomMargin = dp(1) })
        cell.contentDescription = label
        cell.tooltipText = label
        cell.background = android.graphics.drawable.RippleDrawable(
            android.content.res.ColorStateList.valueOf(0x40FFFFFF), null,
            GradientDrawable().apply { cornerRadius = dp(12).toFloat(); setColor(Color.WHITE) },
        )
        cell.setOnClickListener { touched(); onClick() }
        if (onLong != null) cell.setOnLongClickListener { touched(); onLong(it); true }
        cell.layoutParams = LinearLayout.LayoutParams(dp(52), dp(52)).apply { marginStart = dp(1); marginEnd = dp(1) }
        return cell
    }

    /** Long press on a window's icon: Close, as the window's own bar has. */
    private fun closeMenu(anchor: View, panelId: Int) {
        val menu = android.widget.PopupMenu(android.view.ContextThemeWrapper(context, android.R.style.Theme_DeviceDefault), anchor)
        menu.menu.add(0, CLOSE_ITEM, 0, R.string.spatial_card_close_window)
        menu.setOnMenuItemClickListener { SpaceSession.send(SpaceCommand.Remove(panelId)); true }
        menu.setOnDismissListener { menuOpen = false; touched(); refreshDock() }
        menuOpen = true
        menu.show()
    }

    /** Long press on a Mac window the Space does not show: Close, which closes it on its Mac. */
    private fun macCloseMenu(anchor: View, w: com.hayeco.flipspaces.core.mac.MacWindowInfo) {
        val menu = android.widget.PopupMenu(android.view.ContextThemeWrapper(context, android.R.style.Theme_DeviceDefault), anchor)
        val where = mac.mac(w.mac)?.name ?: w.macName
        menu.menu.add(0, CLOSE_ITEM, 0, context.getString(R.string.mac_close_on_mac, com.hayeco.flipspaces.core.mac.MacNames.short(where)))
        menu.setOnMenuItemClickListener { com.hayeco.flipspaces.mac.MacLinkService.closeWindow(context, w.id); true }
        menu.setOnDismissListener { menuOpen = false; touched(); refreshDock() }
        menuOpen = true
        menu.show()
    }

    /** A window's icon: a Mac window's is its Mac app's, an app's its own. */
    private fun panelIcon(p: PanelInfo): android.graphics.drawable.Drawable? {
        val slot = com.hayeco.flipspaces.mac.MacWindowSlots.slotOf(p.activityName)
        if (slot >= 0) {
            val bundle = mac.shown[slot]?.let { id -> mac.windows.firstOrNull { it.id == id } }?.bundle
            if (bundle != null) return macIcon(bundle)
        }
        val key = "${p.packageName}/${p.activityName}"
        return icons.getOrPut(key) {
            val pm = context.packageManager
            runCatching { pm.getActivityIcon(android.content.ComponentName(p.packageName, p.activityName)) }.getOrNull()
                ?: runCatching { pm.getApplicationIcon(p.packageName) }.getOrNull()
        }
    }

    private fun macIcon(bundle: String): android.graphics.drawable.Drawable? = icons.getOrPut("mac:$bundle") {
        val file = java.io.File(com.hayeco.flipspaces.mac.MacSharedFiles.icons(context), com.hayeco.flipspaces.core.mac.MacTile.iconFileName(bundle))
        android.graphics.BitmapFactory.decodeFile(file.path)?.let { android.graphics.drawable.BitmapDrawable(resources, it) }
    }

    /** Back, the launcher, Recentre, the keyboard, Close: the trackpad's buttons a touched Space still needs. */
    private val button = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER
        setPadding(dp(6), dp(4), dp(6), dp(4))
        background = GradientDrawable().apply {
            cornerRadius = dp(28).toFloat()
            setColor(0xB3161619.toInt())
            setStroke(dp(1), 0x33FFFFFF)
        }
        val size = LinearLayout.LayoutParams(dp(52), dp(52)).apply { marginStart = dp(2); marginEnd = dp(2) }
        addView(control(R.drawable.ic_back, R.string.core_cover_back) { back() }, size)
        addView(control(R.drawable.ic_home_new, R.string.space_home_apps) { SpaceSession.send(SpaceCommand.ToggleLauncher) }, size)
        addView(control(R.drawable.ic_cover_recentre, R.string.pad_recentre) { SpaceSession.send(SpaceCommand.Recentre) }, size)
        addView(control(R.drawable.ic_arrange, R.string.local_windows) { windowsMenu(it) }, size)
        addView(control(R.drawable.ic_cover_keyboard, R.string.local_keyboard) { show(true) }, size)
        // Unreleased (Jonas: "make it a permanent button on the bottom bar, replacing the X button"): the Mac view in place of
        // Close; Android's own Home and Back still leave the Space.
        addView(control(R.drawable.ic_mac, R.string.local_mac) { SpaceSession.send(SpaceCommand.OpenMac) }, size)
        addView(dockDivider, LinearLayout.LayoutParams(dp(1), dp(32)).apply { marginStart = dp(6); marginEnd = dp(6) })
        addView(dockScroll, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, dp(52)))
        dockDivider.visibility = View.GONE
        dockScroll.visibility = View.GONE
    }

    private val field = EditText(context).apply {
        setTextColor(Color.WHITE)
        setHintTextColor(0xCCFFFFFF.toInt())
        hint = context.getString(R.string.pad_type_hint)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
        setSingleLine(true)
        background = GradientDrawable().apply {
            cornerRadius = dp(12).toFloat()
            setColor(0xFF2A2A2E.toInt())
        }
        setPadding(dp(12), 0, dp(12), 0)
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_AUTO_CORRECT
        imeOptions = EditorInfo.IME_ACTION_SEND or EditorInfo.IME_FLAG_NO_EXTRACT_UI or EditorInfo.IME_FLAG_NO_FULLSCREEN
        setOnEditorActionListener { _, _, _ ->
            typist.op(TextOp.Enter)
            typedSoFar = ""
            setText("")
            true
        }
        addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable?) {
                val now = s?.toString() ?: ""
                if (now == typedSoFar) return
                CoverText.diff(typedSoFar, now).forEach(typist::op)
                typedSoFar = now
            }
        })
    }

    private val done = TextView(context).apply {
        setText(R.string.pad_done)
        setTextColor(Color.BLACK)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
        gravity = Gravity.CENTER
        setPadding(dp(16), 0, dp(16), 0)
        background = GradientDrawable().apply {
            cornerRadius = dp(12).toFloat()
            setColor(Color.WHITE)
        }
        setOnClickListener { show(false) }
    }

    private val bar = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        setBackgroundColor(0xE6101014.toInt())
        setPadding(dp(12), dp(8), dp(12), dp(8))
        addView(field, LinearLayout.LayoutParams(0, dp(48), 1f))
        addView(done, LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, dp(48)).apply { marginStart = dp(8) })
        visibility = View.GONE
    }

    init {
        addView(button, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply { bottomMargin = dp(16); marginStart = dp(16); marginEnd = dp(16) })
        addView(bar, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT, Gravity.BOTTOM))
        // The window does not resize for the keyboard (the Space's picture would change size): the bar rises over it.
        setOnApplyWindowInsetsListener { _, insets ->
            imeBottom = insets.getInsets(WindowInsets.Type.ime()).bottom
            bar.translationY = -imeBottom.toFloat()
            if (open && imeBottom == 0 && wasUp) show(false)
            wasUp = imeBottom > 0
            insets
        }
        post { touched() }
    }

    /** The keyboard was up: it going down (Back, or the keyboard's own close) closes the field too. */
    private var wasUp = false

    /** The launcher's search card was pressed in the Space since the last look: the keyboard opens. */
    fun poll() {
        val k = SpaceSession.keyboardWanted.get()
        if (k != seen) {
            seen = k
            show(true)
        }
    }

    fun show(on: Boolean) {
        val ime = context.getSystemService(InputMethodManager::class.java)
        if (on) {
            bar.visibility = View.VISIBLE
            button.visibility = View.GONE
            typedSoFar = ""
            field.setText("")
            field.requestFocus()
            field.post { ime?.showSoftInput(field, InputMethodManager.SHOW_IMPLICIT) }
        } else {
            if (!open) return
            // The field closing sends what is still held, without Enter.
            typist.flush(enter = false)
            bar.visibility = View.GONE
            button.visibility = View.VISIBLE
            button.alpha = 1f
            touched()
            ime?.hideSoftInputFromWindow(field.windowToken, 0)
            field.clearFocus()
            wasUp = false
        }
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private companion object {
        /** The windows menu's Close, after the layouts' indexes. */
        const val CLOSE_ITEM = 1000
        /** Fill screen and the snaps: this plus the snap's ordinal. */
        const val SNAP_ITEM = 1100

        val SNAPS = listOf(
            Snap.LEFT to R.string.local_snap_left,
            Snap.RIGHT to R.string.local_snap_right,
            Snap.TOP to R.string.local_snap_top,
            Snap.BOTTOM to R.string.local_snap_bottom,
            Snap.TOP_LEFT to R.string.local_snap_top_left,
            Snap.TOP_RIGHT to R.string.local_snap_top_right,
            Snap.BOTTOM_LEFT to R.string.local_snap_bottom_left,
            Snap.BOTTOM_RIGHT to R.string.local_snap_bottom_right,
        )

        /** How long the bar stays after the last touch. */
        const val HIDE_MS = 4000L
        const val FADE_MS = 250L
    }
}
