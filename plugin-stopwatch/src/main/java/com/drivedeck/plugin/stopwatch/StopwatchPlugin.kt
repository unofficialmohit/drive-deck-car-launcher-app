package com.drivedeck.plugin.stopwatch

import android.content.Context
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.SystemClock
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.drivedeck.plugin.api.DriveDeckPlugin
import com.drivedeck.plugin.api.PluginHost

/**
 * Start / stop / lap timer. Keeps running while you visit other DriveDeck
 * screens (state lives in a companion object for as long as DriveDeck runs).
 */
class StopwatchPlugin : DriveDeckPlugin, PluginHost.Listener {

    private var host: PluginHost? = null
    private var time: TextView? = null
    private var start: TextView? = null
    private var lap: TextView? = null
    private var lapList: LinearLayout? = null
    private var lapCard: LinearLayout? = null
    private var lapHeader: TextView? = null
    private var visible = false

    private val tick = object : Runnable {
        override fun run() {
            showTime()
            if (visible && State.running) time?.postDelayed(this, 50)
        }
    }

    override fun createView(context: Context, host: PluginHost): View {
        this.host = host
        val dp = context.resources.displayMetrics.density
        val time = TextView(context).apply {
            textSize = 72f
            maxLines = 1
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
            fontFeatureSettings = "tnum" // fixed-width digits even if DriveDeck swaps the font
            gravity = Gravity.CENTER
        }.also { time = it }
        val start = button(context, dp).also { start = it }
        val lap = button(context, dp).also { lap = it }
        start.setOnClickListener { toggle() }
        lap.setOnClickListener { lapOrReset() }
        val buttons = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            val w = (150 * dp).toInt()
            val h = (60 * dp).toInt()
            addView(lap, LinearLayout.LayoutParams(w, h).apply { marginEnd = (16 * dp).toInt() })
            addView(start, LinearLayout.LayoutParams(w, h))
        }
        val left = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            addView(time, LinearLayout.LayoutParams(-1, -2))
            addView(buttons, LinearLayout.LayoutParams(-2, -2).apply { topMargin = (24 * dp).toInt() })
        }

        // Laps card: hidden until the first lap, so the timer sits centred on its own.
        val header = TextView(context).apply {
            text = "LAPS"
            textSize = 13f
            letterSpacing = 0.15f
            typeface = Typeface.DEFAULT_BOLD
            setPadding(0, 0, 0, (8 * dp).toInt())
        }.also { lapHeader = it }
        val laps = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }.also { lapList = it }
        val scroll = ScrollView(context).apply {
            isVerticalScrollBarEnabled = false
            isVerticalFadingEdgeEnabled = true
            setFadingEdgeLength((24 * dp).toInt())
            addView(laps)
        }
        val card = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            val p = (18 * dp).toInt()
            setPadding(p, p, p, (6 * dp).toInt())
            background = GradientDrawable().apply { cornerRadius = 20 * dp }
            addView(header)
            addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        }.also { lapCard = it }

        val root = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(left, LinearLayout.LayoutParams(0, -1, 1.25f))
            addView(card, LinearLayout.LayoutParams(0, -1, 1f).apply { marginStart = (20 * dp).toInt() })
        }
        onColorsChanged()
        refresh()
        return root
    }

    private fun button(context: Context, dp: Float) = TextView(context).apply {
        textSize = 20f
        typeface = Typeface.DEFAULT_BOLD
        gravity = Gravity.CENTER
        isClickable = true
        isFocusable = true
        background = GradientDrawable().apply { cornerRadius = 30 * dp }
    }

    private fun toggle() {
        val now = SystemClock.elapsedRealtime()
        if (State.running) {
            State.elapsedBefore += now - State.startedAt
            State.running = false
        } else {
            State.startedAt = now
            State.running = true
        }
        refresh()
    }

    private fun lapOrReset() {
        if (State.running) {
            State.laps.add(0, State.elapsed())
        } else {
            State.elapsedBefore = 0
            State.laps.clear()
        }
        refresh()
    }

    private fun refresh() {
        start?.text = if (State.running) "Stop" else "Start"
        lap?.text = if (State.running) "Lap" else "Reset"
        lap?.isEnabled = State.running || State.elapsed() > 0
        lap?.alpha = if (lap?.isEnabled == true) 1f else 0.4f
        showTime()
        renderLaps()
        time?.removeCallbacks(tick)
        if (visible && State.running) time?.post(tick)
    }

    private fun renderLaps() {
        val list = lapList ?: return
        val host = host ?: return
        list.removeAllViews()
        lapCard?.visibility = if (State.laps.isEmpty()) View.GONE else View.VISIBLE
        val n = State.laps.size
        val splits = State.laps.mapIndexed { i, total -> total - (State.laps.getOrNull(i + 1) ?: 0L) }
        val best = if (n > 1) splits.minOrNull() else null
        val dp = list.resources.displayMetrics.density
        // Rows are added after DriveDeck applied its font to our views: borrow it from the timer.
        val face = time?.typeface?.let { Typeface.create(it, Typeface.NORMAL) }
        State.laps.forEachIndexed { i, total ->
            val row = LinearLayout(list.context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, (10 * dp).toInt(), 0, (10 * dp).toInt())
            }
            val cells = listOf(
                Triple("Lap ${n - i}", 0.8f, Gravity.START),
                Triple(format(splits[i]), 1.2f, Gravity.END),
                Triple(format(total), 1.2f, Gravity.END),
            )
            for ((t, w, g) in cells) {
                row.addView(TextView(list.context).apply {
                    text = t
                    textSize = 17f
                    if (face != null) typeface = face
                    fontFeatureSettings = "tnum"
                    maxLines = 1
                    gravity = g
                }, LinearLayout.LayoutParams(0, -2, w))
            }
            row.tag = splits[i] == best
            list.addView(row)
        }
        colorLaps(host)
    }

    /** Latest lap bright, older laps muted, fastest lap in the accent colour. */
    private fun colorLaps(host: PluginHost) {
        val list = lapList ?: return
        for (i in 0 until list.childCount) {
            val row = list.getChildAt(i) as LinearLayout
            val c = when {
                row.tag == true -> host.accentColor()
                i == 0 -> host.textPrimaryColor()
                else -> host.textSecondaryColor()
            }
            for (j in 0 until row.childCount) (row.getChildAt(j) as TextView).setTextColor(c)
        }
    }

    private fun showTime() {
        time?.text = format(State.elapsed())
    }

    private fun format(ms: Long): String {
        val cs = ms / 10 % 100
        val s = ms / 1000 % 60
        val m = ms / 60_000 % 60
        val h = ms / 3_600_000
        return if (h > 0) String.format("%d:%02d:%02d.%02d", h, m, s, cs) else String.format("%02d:%02d.%02d", m, s, cs)
    }

    override fun onResume() {
        visible = true
        host?.addListener(this)
        refresh()
    }

    override fun onPause() {
        visible = false
        time?.removeCallbacks(tick)
        host?.removeListener(this)
    }

    override fun onDestroy() {
        onPause()
        host = null
        time = null
        start = null
        lap = null
        lapList = null
        lapCard = null
        lapHeader = null
    }

    override fun onDriveUpdate(speedKmh: Float?, bearing: Float?) = Unit

    override fun onColorsChanged() {
        val host = host ?: return
        val dp = time?.resources?.displayMetrics?.density ?: 1f
        time?.setTextColor(host.textPrimaryColor())
        (start?.background as? GradientDrawable)?.setColor(host.accentColor())
        start?.setTextColor(host.backgroundColor())
        // Outlined secondary button: visible on every theme (surface ≈ background on dark ones).
        (lap?.background as? GradientDrawable)?.apply {
            setColor(host.surfaceColor())
            setStroke((1.5f * dp).toInt().coerceAtLeast(1), host.textSecondaryColor())
        }
        lap?.setTextColor(host.textPrimaryColor())
        (lapCard?.background as? GradientDrawable)?.setColor(host.surfaceColor())
        lapHeader?.setTextColor(host.textSecondaryColor())
        // Called often while driving (the accent follows speed): recolour, don't rebuild.
        colorLaps(host)
    }

    private object State {
        var running = false
        var startedAt = 0L
        var elapsedBefore = 0L
        val laps = ArrayList<Long>()
        fun elapsed() = elapsedBefore + if (running) SystemClock.elapsedRealtime() - startedAt else 0L
    }
}
