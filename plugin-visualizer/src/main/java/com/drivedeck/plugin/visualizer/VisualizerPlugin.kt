package com.drivedeck.plugin.visualizer

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import com.drivedeck.plugin.api.DriveDeckPlugin
import com.drivedeck.plugin.api.PluginHost
import kotlin.math.min

/**
 * Plugins tab screen: pick a style, see it live, customise it, and choose the
 * one DriveDeck's music player shows.
 */
class VisualizerPlugin : DriveDeckPlugin, PluginHost.Listener {

    private var ctx: Context? = null
    private var host: PluginHost? = null
    private var preview: VisualizerView? = null
    private var styleName: TextView? = null
    private var defaultBtn: TextView? = null
    private var autoSwitch: android.widget.Switch? = null
    private var lyricsSwitch: android.widget.Switch? = null

    private fun lyricsInstalled(c: Context) =
        runCatching { c.packageManager.getPackageInfo("com.drivedeck.plugin.lyrics", 0) }.isSuccess
    private var gearBtn: ImageView? = null
    private var rightScroll: ScrollView? = null
    private var stylePanel: View? = null
    private var settingsPanel: View? = null
    private var delayBlock: View? = null
    private var delayBar: SeekBar? = null
    private var delayValue: TextView? = null
    private val titles = ArrayList<TextView>()
    private val styleChips = ArrayList<TextView>()
    private val colorChips = ArrayList<TextView>()
    private val sliders = ArrayList<Slider>()
    private val labels = ArrayList<TextView>()
    private val cards = ArrayList<View>()
    private var current = 0
    private var params = VizSettings.defaults(0)
    private var dp = 1f

    private class Slider(val bar: SeekBar, val value: TextView, val min: Int, val unit: String, val get: (StyleParams) -> Int)

    override fun createView(context: Context, host: PluginHost): View {
        ctx = context
        this.host = host
        dp = context.resources.displayMetrics.density
        current = VizSettings.lastViewed(context)
        params = VizSettings.params(context, current)

        // ---- left: style chips + live preview
        // Two rows of style chips (scroll sideways for more).
        val chipRow = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        val perRow = (VizSettings.STYLES.size + 1) / 2
        for (r in 0 until 2) {
            val row = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
            for (i in r * perRow until min(VizSettings.STYLES.size, (r + 1) * perRow)) {
                val id = VizSettings.STYLES[i].id
                row.addView(chip(context, VizSettings.STYLES[i].name) { selectStyle(id) }.also { styleChips += it },
                    LinearLayout.LayoutParams(-2, -2).apply { if (i > r * perRow) marginStart = (8 * dp).toInt() })
            }
            chipRow.addView(row, LinearLayout.LayoutParams(-2, -2).apply { if (r > 0) topMargin = (8 * dp).toInt() })
        }
        val chipScroll = HorizontalScrollView(context).apply {
            isHorizontalScrollBarEnabled = false
            addView(chipRow)
        }
        val preview = VisualizerView(context, host).also { preview = it }
        val previewCard = FrameLayout(context).apply {
            val p = (14 * dp).toInt()
            setPadding(p, p, p, p)
            background = GradientDrawable().apply { cornerRadius = 20 * dp }
            addView(preview, FrameLayout.LayoutParams(-1, -1))
            // No permission yet: tapping the preview asks again.
            setOnClickListener {
                if (AudioCapture.status == AudioCapture.Status.NO_PERMISSION) {
                    AudioCapture.release()
                    AudioCapture.acquire(context, host, askAgain = true)
                    preview.message = AudioCapture.problem()
                }
            }
        }.also { cards += it }
        val left = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            addView(chipScroll, LinearLayout.LayoutParams(-1, -2))
            addView(previewCard, LinearLayout.LayoutParams(-1, 0, 1f).apply { topMargin = (12 * dp).toInt() })
        }

        // ---- right: settings for the selected style
        val panel = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            val p = (16 * dp).toInt()
            setPadding(p, p, p, p)
        }
        styleName = TextView(context).apply {
            textSize = 22f
            typeface = Typeface.DEFAULT_BOLD
        }
        val header = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(styleName, LinearLayout.LayoutParams(0, -2, 1f))
            gearBtn = ImageView(context).apply {
                setImageDrawable(context.resources.getDrawable(R.drawable.ic_viz_settings, null))
                contentDescription = "Settings"
                val p = (10 * dp).toInt()
                setPadding(p, p, p, p)
                background = GradientDrawable().apply { shape = GradientDrawable.OVAL }
                setOnClickListener { showSettings(true) }
            }
            addView(gearBtn, LinearLayout.LayoutParams((44 * dp).toInt(), (44 * dp).toInt()))
        }
        panel.addView(header)
        defaultBtn = TextView(context).apply {
            textSize = 15f
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            val h = (10 * dp).toInt()
            setPadding(h, h, h, h)
            background = GradientDrawable().apply { cornerRadius = 22 * dp }
            setOnClickListener {
                VizSettings.setDefaultStyle(context, current)
                renderDefault()
            }
        }
        panel.addView(defaultBtn, LinearLayout.LayoutParams(-1, -2).apply { topMargin = (10 * dp).toInt() })

        panel.addView(label(context, "Colour", (18 * dp).toInt()))
        val colorRows = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        for (row in 0 until 2) {
            val r = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
            for (col in 0 until 3) {
                val i = row * 3 + col
                r.addView(chip(context, VizSettings.COLORS[i]) {
                    params.color = i
                    applyParams()
                }.also {
                    it.setPadding((2 * dp).toInt(), it.paddingTop, (2 * dp).toInt(), it.paddingBottom)
                    colorChips += it
                }, LinearLayout.LayoutParams(0, -2, 1f).apply { if (col > 0) marginStart = (6 * dp).toInt() })
            }
            colorRows.addView(r, LinearLayout.LayoutParams(-1, -2).apply { if (row > 0) topMargin = (6 * dp).toInt() })
        }
        panel.addView(colorRows)

        panel.addView(slider(context, "Sensitivity", 50, 200, "%") { it.sensitivity }.also { it.onChange { v -> params.sensitivity = v } })
        panel.addView(slider(context, "Smoothness", 0, 100, "%") { it.smoothness }.also { it.onChange { v -> params.smoothness = v } })
        panel.addView(slider(context, "Density", VizSettings.MIN_DENSITY, VizSettings.MAX_DENSITY, "") { it.density }.also { it.onChange { v -> params.density = v } })
        panel.addView(slider(context, "Thickness", 1, 10, "") { it.thickness }.also { it.onChange { v -> params.thickness = v } })

        panel.addView(TextView(context).apply {
            text = "Reset this style"
            textSize = 14f
            gravity = Gravity.CENTER
            val p = (12 * dp).toInt()
            setPadding(p, p, p, p)
            setOnClickListener {
                params = VizSettings.defaults(current)
                VizSettings.save(context, current, params)
                applyParams()
            }
        }.also { labels += it }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = (6 * dp).toInt() })

        stylePanel = panel
        settingsPanel = buildSettings(context)
        val right = ScrollView(context).apply {
            isVerticalScrollBarEnabled = false
            addView(panel)
            background = GradientDrawable().apply { cornerRadius = 20 * dp }
        }.also { cards += it }
        rightScroll = right

        val root = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(left, LinearLayout.LayoutParams(0, -1, 1f))
            addView(right, LinearLayout.LayoutParams((270 * dp).toInt(), -1).apply { marginStart = (14 * dp).toInt() })
        }
        selectStyle(current)
        onColorsChanged()
        return root
    }

    // ------------------------------------------------------------------ settings page

    /** Plugin-wide settings, shown in the right panel in place of the style options. */
    private fun buildSettings(context: Context): View {
        val page = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            val p = (16 * dp).toInt()
            setPadding(p, p, p, p)
        }
        // Back row: "‹  Settings"
        page.addView(TextView(context).apply {
            text = "‹  Settings"
            textSize = 22f
            typeface = Typeface.DEFAULT_BOLD
            setPadding(0, (4 * dp).toInt(), 0, (8 * dp).toInt())
            contentDescription = "Back"
            setOnClickListener { showSettings(false) }
        }.also { titles += it })

        // Auto start
        val autoRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, (14 * dp).toInt(), 0, 0)
        }
        val autoText = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        autoText.addView(TextView(context).apply {
            text = "Auto start"
            textSize = 16f
            typeface = Typeface.DEFAULT_BOLD
        }.also { titles += it })
        autoText.addView(TextView(context).apply {
            text = "Automatically start after a fixed interval of no touch"
            textSize = 12f
        }.also { labels += it })
        autoRow.addView(autoText, LinearLayout.LayoutParams(0, -2, 1f))
        autoSwitch = android.widget.Switch(context).apply {
            isChecked = VizSettings.autoOpen(context)
            setOnCheckedChangeListener { _, on ->
                VizSettings.setAutoOpen(context, on)
                renderDelay()
            }
        }
        autoRow.addView(autoSwitch, LinearLayout.LayoutParams(-2, -2).apply { marginStart = (8 * dp).toInt() })
        autoRow.setOnClickListener { autoSwitch?.toggle() }
        page.addView(autoRow)

        // Hide during lyrics: only when the Lyrics plugin is installed.
        if (lyricsInstalled(context)) {
            val row = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, (14 * dp).toInt(), 0, 0)
            }
            val texts = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
            texts.addView(TextView(context).apply {
                text = "Hide during lyrics"
                textSize = 16f
                typeface = Typeface.DEFAULT_BOLD
            }.also { titles += it })
            texts.addView(TextView(context).apply {
                text = "Close the visualizer when you open lyrics"
                textSize = 12f
            }.also { labels += it })
            row.addView(texts, LinearLayout.LayoutParams(0, -2, 1f))
            val sw = android.widget.Switch(context).apply {
                isChecked = VizSettings.hideForLyrics(context)
                setOnCheckedChangeListener { _, on -> VizSettings.setHideForLyrics(context, on) }
            }
            lyricsSwitch = sw
            row.addView(sw, LinearLayout.LayoutParams(-2, -2).apply { marginStart = (8 * dp).toInt() })
            row.setOnClickListener { sw.toggle() }
            page.addView(row)
        }

        // Interval: 10 s – 5 min
        val block = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, (18 * dp).toInt(), 0, 0)
        }
        val head = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        head.addView(label(context, "Start after", 0), LinearLayout.LayoutParams(0, -2, 1f))
        delayValue = TextView(context).apply {
            textSize = 13f
            fontFeatureSettings = "tnum"
        }.also { labels += it }
        head.addView(delayValue)
        block.addView(head)
        val delays = VizSettings.AUTO_DELAYS
        delayBar = SeekBar(context).apply {
            max = delays.size - 1
            progress = closestDelay(VizSettings.autoDelay(context))
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(s: SeekBar, p: Int, fromUser: Boolean) {
                    delayValue?.text = VizSettings.delayText(delays[p])
                    if (fromUser) VizSettings.setAutoDelay(context, delays[p])
                }
                override fun onStartTrackingTouch(s: SeekBar) = Unit
                override fun onStopTrackingTouch(s: SeekBar) = Unit
            })
        }
        block.addView(delayBar, LinearLayout.LayoutParams(-1, (36 * dp).toInt()))
        val ends = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        ends.addView(TextView(context).apply { text = "10 s"; textSize = 11f }.also { labels += it }, LinearLayout.LayoutParams(0, -2, 1f))
        ends.addView(TextView(context).apply { text = "5 min"; textSize = 11f }.also { labels += it })
        block.addView(ends)
        block.addView(TextView(context).apply {
            text = "Shows your music player default on the music screen while music plays. Tap it to close."
            textSize = 12f
            setPadding(0, (14 * dp).toInt(), 0, 0)
        }.also { labels += it })
        delayBlock = block
        page.addView(block)
        renderDelay()
        return page
    }

    private fun closestDelay(seconds: Int): Int {
        val d = VizSettings.AUTO_DELAYS
        var best = 0
        for (i in d.indices) if (kotlin.math.abs(d[i] - seconds) < kotlin.math.abs(d[best] - seconds)) best = i
        return best
    }

    /** The interval only matters while auto start is on. */
    private fun renderDelay() {
        val on = autoSwitch?.isChecked == true
        delayBlock?.alpha = if (on) 1f else 0.4f
        delayBar?.isEnabled = on
        delayBar?.let { delayValue?.text = VizSettings.delayText(VizSettings.AUTO_DELAYS[it.progress]) }
    }

    private fun showSettings(show: Boolean) {
        val scroll = rightScroll ?: return
        val page = (if (show) settingsPanel else stylePanel) ?: return
        if (scroll.getChildAt(0) === page) return
        scroll.removeAllViews()
        scroll.addView(page)
        scroll.scrollTo(0, 0)
    }

    // ------------------------------------------------------------------ building blocks

    private fun chip(context: Context, text: String, onClick: () -> Unit) = TextView(context).apply {
        this.text = text
        textSize = 14f
        gravity = Gravity.CENTER
        isSingleLine = true // never hyphenate ("Ac-cent") in the narrow colour chips
        setPadding((12 * dp).toInt(), (8 * dp).toInt(), (12 * dp).toInt(), (8 * dp).toInt())
        background = GradientDrawable().apply { cornerRadius = 18 * dp }
        setOnClickListener { onClick() }
    }

    private fun label(context: Context, text: String, top: Int) = TextView(context).apply {
        this.text = text.uppercase()
        textSize = 12f
        letterSpacing = 0.12f
        typeface = Typeface.DEFAULT_BOLD
        setPadding(0, top, 0, (8 * dp).toInt())
    }.also { labels += it }

    private class SliderBox(context: Context) : LinearLayout(context) {
        var change: ((Int) -> Unit)? = null
        fun onChange(f: (Int) -> Unit) { change = f }
    }

    private fun slider(context: Context, name: String, min: Int, max: Int, unit: String, get: (StyleParams) -> Int): SliderBox {
        val box = SliderBox(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, (14 * dp).toInt(), 0, 0)
        }
        val head = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        head.addView(label(context, name, 0), LinearLayout.LayoutParams(0, -2, 1f))
        val value = TextView(context).apply {
            textSize = 13f
            fontFeatureSettings = "tnum"
        }.also { labels += it }
        head.addView(value)
        box.addView(head)
        val bar = SeekBar(context).apply {
            this.max = max - min
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(s: SeekBar, p: Int, fromUser: Boolean) {
                    value.text = "${p + min}$unit"
                    if (!fromUser) return
                    box.change?.invoke(p + min)
                    preview?.invalidate()
                }
                override fun onStartTrackingTouch(s: SeekBar) = Unit
                override fun onStopTrackingTouch(s: SeekBar) {
                    ctx?.let { VizSettings.save(it, current, params) }
                }
            })
        }
        box.addView(bar, LinearLayout.LayoutParams(-1, (36 * dp).toInt()))
        sliders += Slider(bar, value, min, unit, get)
        return box
    }

    // ------------------------------------------------------------------ state

    private fun selectStyle(i: Int) {
        val context = ctx ?: return
        current = i
        params = VizSettings.params(context, i)
        VizSettings.setLastViewed(context, i)
        styleName?.text = VizSettings.name(i)
        preview?.style = i
        applyParams(save = false)
        renderDefault()
        restyleChips()
    }

    private fun applyParams(save: Boolean = true) {
        val context = ctx ?: return
        preview?.params = params
        for (s in sliders) {
            val v = s.get(params)
            s.bar.progress = v - s.min
            s.value.text = "$v${s.unit}"
        }
        if (save) VizSettings.save(context, current, params)
        restyleChips()
    }

    private fun renderDefault() {
        val context = ctx ?: return
        val btn = defaultBtn ?: return
        val isDefault = VizSettings.defaultStyle(context) == current
        btn.text = if (isDefault) "✓  Shown in music player" else "Set as music player default"
        btn.isEnabled = !isDefault
        restyleDefault()
    }

    // ------------------------------------------------------------------ colours

    private fun restyleChips() {
        val host = host ?: return
        val accent = host.accentColor()
        styleChips.forEachIndexed { i, c -> paintChip(c, VizSettings.STYLES[i].id == current, accent, host) }
        colorChips.forEachIndexed { i, c -> paintChip(c, i == params.color, accent, host) }
    }

    private fun paintChip(c: TextView, selected: Boolean, accent: Int, host: PluginHost) {
        val bg = c.background as GradientDrawable
        if (selected) {
            bg.setColor(accent)
            bg.setStroke(0, 0)
            c.setTextColor(host.backgroundColor())
        } else {
            bg.setColor(0)
            bg.setStroke((1.2f * dp).toInt().coerceAtLeast(1), (host.textSecondaryColor() and 0x00FFFFFF) or 0x66000000)
            c.setTextColor(host.textPrimaryColor())
        }
    }

    private fun restyleDefault() {
        val host = host ?: return
        val btn = defaultBtn ?: return
        val bg = btn.background as GradientDrawable
        if (btn.isEnabled) {
            bg.setColor(host.accentColor())
            bg.setStroke(0, 0)
            btn.setTextColor(host.backgroundColor())
        } else {
            bg.setColor(0)
            bg.setStroke((1.2f * dp).toInt().coerceAtLeast(1), host.accentColor())
            btn.setTextColor(host.accentColor())
        }
    }

    override fun onColorsChanged() {
        val host = host ?: return
        val accent = host.accentColor()
        for (card in cards) (card.background as GradientDrawable).setColor(host.surfaceColor())
        styleName?.setTextColor(host.textPrimaryColor())
        for (t in titles) t.setTextColor(host.textPrimaryColor())
        gearBtn?.let {
            it.imageTintList = ColorStateList.valueOf(host.textPrimaryColor())
            (it.background as GradientDrawable).setColor((host.textSecondaryColor() and 0x00FFFFFF) or 0x22000000)
        }
        delayBar?.let {
            it.progressTintList = ColorStateList.valueOf(accent)
            it.thumbTintList = ColorStateList.valueOf(accent)
            it.progressBackgroundTintList = ColorStateList.valueOf((host.textSecondaryColor() and 0x00FFFFFF) or 0x55000000)
        }
        for (sw in listOfNotNull(autoSwitch, lyricsSwitch)) sw.let { sw ->
            val states = arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf())
            sw.thumbTintList = ColorStateList(states, intArrayOf(accent, host.textSecondaryColor()))
            sw.trackTintList = ColorStateList(states, intArrayOf((accent and 0x00FFFFFF) or 0x66000000, (host.textSecondaryColor() and 0x00FFFFFF) or 0x44000000))
        }
        for (l in labels) l.setTextColor(host.textSecondaryColor())
        val tint = ColorStateList.valueOf(accent)
        val track = ColorStateList.valueOf((host.textSecondaryColor() and 0x00FFFFFF) or 0x55000000)
        for (s in sliders) {
            s.bar.progressTintList = tint
            s.bar.thumbTintList = tint
            s.bar.progressBackgroundTintList = track
        }
        restyleChips()
        restyleDefault()
        preview?.invalidate()
    }

    override fun onDriveUpdate(speedKmh: Float?, bearing: Float?) = Unit

    // ------------------------------------------------------------------ lifecycle

    override fun onResume() {
        val context = ctx ?: return
        val host = host ?: return
        host.addListener(this)
        AudioCapture.acquire(context, host)
        preview?.message = AudioCapture.problem()
        preview?.running = true
        onColorsChanged()
    }

    override fun onPause() {
        host?.removeListener(this)
        preview?.running = false
        ctx?.let { VizSettings.save(it, current, params) }
        AudioCapture.release()
    }

    override fun onDestroy() {
        ctx = null
        host = null
        preview = null
        styleName = null
        defaultBtn = null
        autoSwitch = null
        lyricsSwitch = null
        gearBtn = null
        rightScroll = null
        stylePanel = null
        settingsPanel = null
        delayBlock = null
        delayBar = null
        delayValue = null
        titles.clear()
        styleChips.clear()
        colorChips.clear()
        sliders.clear()
        labels.clear()
        cards.clear()
    }
}
