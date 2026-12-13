package com.drivedeck.plugin.pattern

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import com.drivedeck.plugin.api.DriveDeckPlugin
import com.drivedeck.plugin.api.PluginHost

/** Plugins tab: background pattern settings. Changes show on the background at once. */
class PatternPlugin : DriveDeckPlugin, PluginHost.Listener {

    private var host: PluginHost? = null
    private var ctx: Context? = null
    private var dp = 1f
    private val titles = ArrayList<TextView>()
    private val labels = ArrayList<TextView>()
    private val switches = ArrayList<Switch>()
    private val cards = ArrayList<View>()
    /** Choice chips: (chip, selected?) re-read on every repaint. */
    private val chips = ArrayList<Pair<TextView, () -> Boolean>>()
    private var shuffleBtn: TextView? = null
    private var options: LinearLayout? = null
    private var speedRow: View? = null

    override fun createView(context: Context, host: PluginHost): View {
        this.host = host
        ctx = context
        dp = context.resources.displayMetrics.density
        host.addListener(this)

        val page = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(px(24), px(18), px(24), px(24))
        }
        page.addView(text(context, "Background pattern", 24f, bold = true, title = true))
        page.addView(text(context, "Faint icons behind every DriveDeck screen. Changes show right away.", 13f).apply {
            setPadding(0, px(4), 0, px(8))
        })

        val main = card(context)
        page.addView(main, LinearLayout.LayoutParams(-1, -2).apply { topMargin = px(8) })
        toggle(main, "Show pattern", "Plain theme colour when off", PatternSettings.enabled(context)) { on ->
            PatternSettings.setEnabled(context, on); render(); true
        }

        val opts = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        options = opts
        page.addView(opts)

        // Icons
        val icons = card(context)
        opts.addView(icons, LinearLayout.LayoutParams(-1, -2).apply { topMargin = px(12) })
        icons.addView(heading(context, "ICONS · AT LEAST ONE SET"))
        val setRow = flow(context)
        for (s in PatternSettings.SETS) {
            setRow.addView(chip(context, s.name, { PatternSettings.setOn(context, s.key) }) {
                if (!PatternSettings.setSet(context, s.key, !PatternSettings.setOn(context, s.key))) {
                    Toast.makeText(context, "Keep at least one icon set", Toast.LENGTH_SHORT).show()
                }
            })
        }
        icons.addView(setRow)
        icons.addView(text(context, "${PatternSettings.ICON_COUNT} outline icons: " + PatternSettings.SETS.joinToString(" · ") { "${it.name} ${it.drawables.size}" }, 13f).apply {
            setPadding(0, px(10), 0, 0)
        })
        shuffleBtn = text(context, "Shuffle layout", 14f, bold = true).apply {
            setPadding(px(16), px(8), px(16), px(8))
            background = GradientDrawable().apply { cornerRadius = 18 * dp }
            setOnClickListener { PatternSettings.shuffle(context) }
        }
        icons.addView(shuffleBtn, LinearLayout.LayoutParams(-2, -2).apply { topMargin = px(12) })

        // Look
        val look = card(context)
        opts.addView(look, LinearLayout.LayoutParams(-1, -2).apply { topMargin = px(12) })
        choice(look, "DENSITY", PatternSettings.DENSITY, { PatternSettings.density(context) }) { PatternSettings.setDensity(context, it) }
        choice(look, "ICON SIZE", PatternSettings.SIZE, { PatternSettings.size(context) }) { PatternSettings.setSize(context, it) }
        toggle(look, "Random icon sizes", "Mix small and large icons; off keeps them all the same size", PatternSettings.randomSize(context)) { on ->
            PatternSettings.setRandomSize(context, on); true
        }
        choice(look, "VISIBILITY", PatternSettings.VISIBILITY, { PatternSettings.visibility(context) }) { PatternSettings.setVisibility(context, it) }

        // Motion
        val motion = card(context)
        opts.addView(motion, LinearLayout.LayoutParams(-1, -2).apply { topMargin = px(12) })
        toggle(motion, "Animate pattern", "Icons drift slowly across the background (about 15 frames a second)", PatternSettings.animate(context)) { on ->
            PatternSettings.setAnimate(context, on); render(); true
        }
        toggle(motion, "Animate with speed", "Icons drift faster as the car goes faster", PatternSettings.animateSpeed(context)) { on ->
            PatternSettings.setAnimateSpeed(context, on); true
        }
        speedRow = switches.last().parent as? View

        render()
        onColorsChanged()
        return ScrollView(context).apply {
            isFillViewport = true
            addView(page)
        }
    }

    private fun render() {
        val c = ctx ?: return
        val on = PatternSettings.enabled(c)
        options?.alpha = if (on) 1f else 0.4f
        options?.let { setEnabledDeep(it, on) }
        val speed = on && PatternSettings.animate(c)
        speedRow?.alpha = if (speed) 1f else 0.4f
        speedRow?.let { setEnabledDeep(it, speed) }
        paintChips()
    }

    private fun setEnabledDeep(v: View, on: Boolean) {
        v.isEnabled = on
        if (v is android.view.ViewGroup) for (i in 0 until v.childCount) setEnabledDeep(v.getChildAt(i), on)
    }

    // ------------------------------------------------------------------ building blocks

    private fun card(c: Context) = LinearLayout(c).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(px(18), px(8), px(18), px(16))
        background = GradientDrawable().apply { cornerRadius = 18 * dp }
        cards += this
    }

    private fun heading(c: Context, s: String) = text(c, s, 12f, bold = true).apply {
        letterSpacing = 0.12f
        setPadding(0, px(12), 0, px(8))
    }

    /** Chips in rows of up to 5 (enough for 1280-wide units; wraps by row count). */
    private fun flow(c: Context) = LinearLayout(c).apply { orientation = LinearLayout.HORIZONTAL }

    private fun chip(c: Context, label: String, selected: () -> Boolean, onClick: () -> Unit) = TextView(c).apply {
        text = label
        textSize = 14f
        isSingleLine = true
        gravity = Gravity.CENTER
        setPadding(px(14), px(8), px(14), px(8))
        background = GradientDrawable().apply { cornerRadius = 18 * dp }
        layoutParams = LinearLayout.LayoutParams(-2, -2).apply { marginEnd = px(8) }
        setOnClickListener {
            if (!isEnabled) return@setOnClickListener
            onClick()
            paintChips()
        }
        chips += this to selected
    }

    private fun choice(parent: LinearLayout, title: String, names: Array<String>, get: () -> Int, set: (Int) -> Unit) {
        val c = parent.context
        parent.addView(heading(c, title))
        val row = flow(c)
        names.forEachIndexed { i, n -> row.addView(chip(c, n, { get() == i }) { set(i) }) }
        parent.addView(row)
    }

    private fun toggle(parent: LinearLayout, title: String, sub: String, checked: Boolean, onChange: (Boolean) -> Boolean): Switch {
        val c = parent.context
        val row = LinearLayout(c).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, px(12), 0, px(2))
        }
        val texts = LinearLayout(c).apply { orientation = LinearLayout.VERTICAL }
        texts.addView(text(c, title, 16f, bold = true, title = true))
        texts.addView(text(c, sub, 12f))
        row.addView(texts, LinearLayout.LayoutParams(0, -2, 1f))
        val sw = Switch(c)
        sw.isChecked = checked
        var reverting = false
        sw.setOnCheckedChangeListener { _, on ->
            if (reverting) return@setOnCheckedChangeListener
            if (!onChange(on)) { reverting = true; sw.isChecked = !on; reverting = false }
        }
        row.addView(sw, LinearLayout.LayoutParams(-2, -2).apply { marginStart = px(12) })
        row.setOnClickListener { if (sw.isEnabled) sw.toggle() }
        switches += sw
        parent.addView(row)
        return sw
    }

    private fun text(c: Context, s: String, size: Float, bold: Boolean = false, title: Boolean = false) = TextView(c).apply {
        text = s
        textSize = size
        if (bold) typeface = Typeface.DEFAULT_BOLD
        if (title) titles += this else labels += this
    }

    private fun px(v: Int) = (v * dp).toInt()

    private fun paintChips() {
        val h = host ?: return
        val accent = h.accentColor()
        for ((chip, selected) in chips) {
            val bg = chip.background as GradientDrawable
            if (selected()) {
                bg.setColor(accent); bg.setStroke(0, 0)
                chip.setTextColor(h.backgroundColor())
            } else {
                bg.setColor(0)
                bg.setStroke(px(1).coerceAtLeast(1), (h.textSecondaryColor() and 0x00FFFFFF) or 0x66000000)
                chip.setTextColor(h.textPrimaryColor())
            }
        }
    }

    override fun onColorsChanged() {
        val h = host ?: return
        val accent = h.accentColor()
        cards.forEach { (it.background as GradientDrawable).setColor(h.surfaceColor()) }
        titles.forEach { it.setTextColor(h.textPrimaryColor()) }
        labels.forEach { it.setTextColor(h.textSecondaryColor()) }
        val states = arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf())
        for (sw in switches) {
            sw.thumbTintList = ColorStateList(states, intArrayOf(accent, h.textSecondaryColor()))
            sw.trackTintList = ColorStateList(states, intArrayOf((accent and 0x00FFFFFF) or 0x66000000, (h.textSecondaryColor() and 0x00FFFFFF) or 0x44000000))
        }
        shuffleBtn?.let {
            (it.background as GradientDrawable).setStroke(px(1).coerceAtLeast(1), accent)
            it.setTextColor(accent)
        }
        paintChips()
    }

    override fun onDriveUpdate(speedKmh: Float?, bearing: Float?) = Unit
    override fun onResume() = Unit
    override fun onPause() = Unit

    override fun onDestroy() {
        host?.removeListener(this)
        host = null
        ctx = null
        titles.clear(); labels.clear(); switches.clear(); cards.clear(); chips.clear()
    }
}
