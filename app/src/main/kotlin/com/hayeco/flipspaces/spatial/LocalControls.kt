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
 * a bar along the bottom of the phone's screen: Back, the launcher, Recentre, the keyboard and Close. Touch alone has no
 * way to open the launcher, bring the windows back in front after turning the view, or leave.
 *
 * The keyboard button, or the launcher's search card pressed in the Space ([SpaceSession.keyboardWanted]), opens a
 * text field above the phone's keyboard in place of the bar. Typed text goes through [SpaceTypist]: into the launcher's
 * search at once, or to the focused window on Enter.
 *
 * The bar fades out [HIDE_MS] after the last touch, so a window filling the screen is not covered, and any touch on the
 * screen brings it back.
 */
class LocalControls(context: Context, tag: String, back: () -> Unit, close: () -> Unit) : FrameLayout(context) {
    private val typist = SpaceTypist(tag) { Toast.makeText(context, R.string.pad_cannot_type, Toast.LENGTH_SHORT).show() }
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

    /** A touch on the screen or the bar: the bar shows, and fades out again [HIDE_MS] after. */
    fun touched() {
        removeCallbacks(hide)
        if (!open) fade(true)
        postDelayed(hide, HIDE_MS)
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
        addView(control(R.drawable.ic_close, R.string.space_home_close) { close() }, size)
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
        addView(button, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply { bottomMargin = dp(16) })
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
