package com.drivedeck.launcher.ui

import android.view.LayoutInflater
import android.view.View
import android.widget.FrameLayout
import android.widget.TextClock
import android.widget.TextView
import com.drivedeck.launcher.R

/**
 * Full-screen speedometer or clock over the whole launcher.
 * Views are inflated when opened and removed when closed (nothing kept in
 * memory). Tap anywhere, Back or Home closes it.
 */
class FullScreenOverlay(private val host: FrameLayout) {

    enum class Kind { SPEED, CLOCK }

    var kind: Kind? = null
        private set
    val isOpen: Boolean get() = kind != null

    /** Called after opening or closing. */
    var onChange: (() -> Unit)? = null

    var gauge: SpeedGaugeView? = null
        private set
    var heading: TextView? = null
        private set
    var gps: TextView? = null
        private set
    /** Full-screen speedometer view (holds today's trip figures). */
    var speedView: View? = null
        private set

    init {
        host.setOnClickListener { close() }
    }

    fun showSpeed() {
        val v = open(Kind.SPEED, R.layout.view_full_speed)
        gauge = v.findViewById<SpeedGaugeView>(R.id.full_gauge).apply {
            maxDigitsPx = Float.MAX_VALUE // as big as the arc allows
        }
        heading = v.findViewById(R.id.full_heading)
        v.findViewById<TextClock>(R.id.full_speed_clock).apply {
            val pattern = if (com.drivedeck.launcher.settings.SettingsRepository.get(context).current.use24h) "HH:mm" else "h:mm a"
            format12Hour = pattern
            format24Hour = pattern
        }
        gps = v.findViewById(R.id.full_gps)
        speedView = v
    }

    fun showClock(use24h: Boolean) {
        val v = open(Kind.CLOCK, R.layout.view_full_clock)
        v.findViewById<TextClock>(R.id.full_time).apply {
            // With seconds: TextClock ticks every second on its own when the pattern has "ss".
            val pattern = if (use24h) "HH:mm:ss" else "h:mm:ss"
            format12Hour = pattern
            format24Hour = pattern
            // "88:88:88" is about 3.4 em wide in Barlow Semi Condensed (tabular digits,
            // so the width never jumps as seconds change): size it to fit the screen.
            val px = minOf(host.width / 3.8f, host.height * 0.5f)
            if (px > 0f) setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, px)
        }
    }

    /** @return true if something was open. */
    fun close(): Boolean {
        if (kind == null) return false
        kind = null
        onChange?.invoke()
        gauge = null
        heading = null
        gps = null
        speedView = null
        host.animate().cancel()
        host.animate().alpha(0f).setDuration(Motion.SHORT).setInterpolator(Motion.easeOut)
            .withEndAction {
                if (kind == null) {
                    host.removeAllViews()
                    host.visibility = View.GONE
                }
            }
            .start()
        return true
    }

    private fun open(k: Kind, layout: Int): View {
        host.animate().cancel()
        host.removeAllViews()
        val v = LayoutInflater.from(host.context).inflate(layout, host, false)
        Fonts.applyTo(v)
        host.addView(v)
        kind = k
        onChange?.invoke()
        host.alpha = 0f
        host.visibility = View.VISIBLE
        host.animate().alpha(1f).setDuration(Motion.SHORT).setInterpolator(Motion.easeOut).start()
        return v
    }
}
