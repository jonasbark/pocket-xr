package com.hayeco.flipspaces.spatial

import android.content.Context
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.WindowInsets
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import com.hayeco.flipspaces.R
import com.hayeco.flipspaces.core.pointer.CoverText
import com.hayeco.flipspaces.core.pointer.TextOp

/**
 * Unreleased (local mode: the Space on the phone, touched directly): the phone's keyboard for the Space, as the
 * trackpad's text field gives it with glasses. A small keyboard button sits in the corner; it, or the launcher's search
 * card pressed in the Space ([SpaceSession.keyboardWanted]), opens a text field above the phone's keyboard. Typed text
 * goes through [SpaceTypist]: into the launcher's search at once, or to the focused window on Enter.
 */
class LocalKeyboard(context: Context, tag: String) : FrameLayout(context) {
    private val typist = SpaceTypist(tag) { Toast.makeText(context, R.string.pad_cannot_type, Toast.LENGTH_SHORT).show() }
    private var typedSoFar = ""
    private var seen = SpaceSession.keyboardWanted.get()
    private var imeBottom = 0

    val open: Boolean get() = bar.visibility == View.VISIBLE

    private val button = TextView(context).apply {
        text = "⌨"
        contentDescription = context.getString(R.string.local_keyboard)
        setTextColor(Color.WHITE)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 22f)
        gravity = Gravity.CENTER
        background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(0x66000000)
            setStroke(dp(1), 0x55FFFFFF)
        }
        setOnClickListener { show(true) }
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
        addView(button, LayoutParams(dp(52), dp(52), Gravity.BOTTOM or Gravity.END).apply { setMargins(0, 0, dp(20), dp(20)) })
        addView(bar, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT, Gravity.BOTTOM))
        // The window does not resize for the keyboard (the Space's picture would change size): the bar rises over it.
        setOnApplyWindowInsetsListener { _, insets ->
            imeBottom = insets.getInsets(WindowInsets.Type.ime()).bottom
            bar.translationY = -imeBottom.toFloat()
            if (open && imeBottom == 0 && wasUp) show(false)
            wasUp = imeBottom > 0
            insets
        }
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
            ime?.hideSoftInputFromWindow(field.windowToken, 0)
            field.clearFocus()
            wasUp = false
        }
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
}
