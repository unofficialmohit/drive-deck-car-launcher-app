package com.drivedeck.plugin.castscreen

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.InputType
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.Switch
import android.widget.TextView
import com.drivedeck.plugin.api.PluginHost

/** DriveDeck-style building blocks (same look as the YouTube / Video plugins). */
internal class Ui(val c: Context, val h: PluginHost) {
    val dp = c.resources.displayMetrics.density
    fun px(v: Int) = (v * dp).toInt()
    private val switches = ArrayList<Switch>()

    /** Text colour at low alpha: a surface that works on light and dark themes. */
    fun soft() = (h.textPrimaryColor() and 0x00FFFFFF) or 0x16000000

    fun card(radiusDp: Float = 20f) = GradientDrawable().apply { cornerRadius = radiusDp * dp; setColor(soft()) }

    fun sectionTitle(text: String) = TextView(c).apply {
        this.text = text
        textSize = 14f
        typeface = Typeface.DEFAULT_BOLD
        isAllCaps = true
        setTextColor(h.textSecondaryColor())
        setPadding(0, px(22), 0, px(4))
    }

    fun note(text: String) = TextView(c).apply {
        this.text = text
        textSize = 13f
        setTextColor(h.textSecondaryColor())
    }

    fun title(text: String, size: Float = 16f) = TextView(c).apply {
        this.text = text
        textSize = size
        typeface = Typeface.DEFAULT_BOLD
        setTextColor(h.textPrimaryColor())
    }

    fun switchRow(title: String, sub: String, on: Boolean, onChange: (Boolean) -> Unit): View {
        val row = LinearLayout(c).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(0, px(10), 0, px(4)) }
        val texts = LinearLayout(c).apply { orientation = LinearLayout.VERTICAL }
        texts.addView(title(title))
        texts.addView(TextView(c).apply { text = sub; textSize = 12f; setTextColor(h.textSecondaryColor()) })
        row.addView(texts, LinearLayout.LayoutParams(0, -2, 1f))
        val sw = Switch(c).apply { isChecked = on; setOnCheckedChangeListener { _, checked -> onChange(checked) } }
        switches += sw
        row.addView(sw, LinearLayout.LayoutParams(-2, -2).apply { marginStart = px(8) })
        row.setOnClickListener { sw.toggle() }
        applySwitchColors()
        return row
    }

    fun applySwitchColors() {
        val accent = h.accentColor()
        val states = arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf())
        for (sw in switches) {
            sw.thumbTintList = ColorStateList(states, intArrayOf(accent, h.textSecondaryColor()))
            sw.trackTintList = ColorStateList(states, intArrayOf((accent and 0x00FFFFFF) or 0x66000000, (h.textSecondaryColor() and 0x00FFFFFF) or 0x44000000))
        }
    }

    fun forgetSwitches() = switches.clear()

    fun chip(label: String, onClick: () -> Unit) = TextView(c).apply {
        text = label
        textSize = 14f
        typeface = Typeface.DEFAULT_BOLD
        isSingleLine = true
        ellipsize = TextUtils.TruncateAt.END
        gravity = Gravity.CENTER
        setPadding(px(14), 0, px(14), 0)
        setOnClickListener { onClick() }
    }

    fun styleChip(chip: TextView, selected: Boolean) {
        chip.isSelected = selected
        chip.setTextColor(if (selected) h.backgroundColor() else h.textPrimaryColor())
        chip.background = GradientDrawable().apply { cornerRadius = 20 * dp; setColor(if (selected) h.accentColor() else soft()) }
    }

    fun choiceRow(labels: List<String>, selected: Int, onPick: (Int) -> Unit): View {
        val row = LinearLayout(c).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, px(8), 0, 0) }
        val chips = ArrayList<TextView>()
        labels.forEachIndexed { i, label ->
            val ch = chip(label) {
                onPick(i)
                chips.forEachIndexed { j, x -> styleChip(x, j == i) }
            }
            chips += ch
            styleChip(ch, i == selected)
            row.addView(ch, LinearLayout.LayoutParams(-2, px(40)).apply { marginEnd = px(8) })
        }
        return row
    }

    /** A filled accent button (dimmed and inert while disabled). */
    fun button(label: String, onClick: () -> Unit) = TextView(c).apply {
        text = label
        textSize = 15f
        typeface = Typeface.DEFAULT_BOLD
        gravity = Gravity.CENTER
        isSingleLine = true
        setPadding(px(18), 0, px(18), 0)
        setTextColor(h.backgroundColor())
        background = GradientDrawable().apply { cornerRadius = 22 * dp; setColor(h.accentColor()) }
        setOnClickListener { if (isEnabled) onClick() }
    }

    fun setEnabledLook(v: View, enabled: Boolean) {
        v.isEnabled = enabled
        v.alpha = if (enabled) 1f else 0.38f
    }

    fun field(hint: String, value: String, numeric: Boolean = false, onDone: (String) -> Unit = {}) = EditText(c).apply {
        setText(value)
        this.hint = hint
        textSize = 16f
        isSingleLine = true
        inputType = if (numeric) InputType.TYPE_CLASS_NUMBER else InputType.TYPE_CLASS_TEXT
        imeOptions = EditorInfo.IME_ACTION_DONE or EditorInfo.IME_FLAG_NO_EXTRACT_UI
        setTextColor(h.textPrimaryColor())
        setHintTextColor(h.textSecondaryColor())
        setPadding(px(14), 0, px(14), 0)
        background = GradientDrawable().apply { cornerRadius = 12 * dp; setColor(soft()) }
        setOnEditorActionListener { v, _, _ -> onDone(v.text.toString()); hideKeyboard(this); clearFocus(); true }
        setOnFocusChangeListener { _, has -> if (!has) onDone(text.toString()) }
    }

    fun hideKeyboard(v: View) {
        (c.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager)?.hideSoftInputFromWindow(v.windowToken, 0)
    }

    fun dot(color: Int) = View(c).apply {
        background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(color) }
    }

    fun vertical(padH: Int = 0, padV: Int = 0) = LinearLayout(c).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(px(padH), px(padV), px(padH), px(padV))
    }

    fun horizontal() = LinearLayout(c).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }

    fun lp(w: Int, h: Int, weight: Float = 0f) = LinearLayout.LayoutParams(w, h, weight)

    companion object {
        const val MATCH = ViewGroup.LayoutParams.MATCH_PARENT
        const val WRAP = ViewGroup.LayoutParams.WRAP_CONTENT
    }
}
