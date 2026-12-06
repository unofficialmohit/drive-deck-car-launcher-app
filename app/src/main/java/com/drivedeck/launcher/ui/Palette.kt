package com.drivedeck.launcher.ui

import androidx.core.graphics.ColorUtils
import com.drivedeck.launcher.R

/**
 * The app's live colours. Every screen reads its colours from here (code via
 * [color], XML-inflated views through [ThemeInflater]), so switching theme, or
 * the time-based theme changing every minute, recolours the UI in place
 * without restarting the activity.
 */
object Palette {

    data class Colors(
        val background: Int,
        val surface: Int,
        val raised: Int,
        val hairline: Int,
        val textPrimary: Int,
        val textSecondary: Int,
        val textMuted: Int,
        /** Calm accent used when speed colours are off (copper in the default theme). */
        val accent: Int,
        val jade: Int = JADE,
        val glacier: Int = GLACIER,
        val ember: Int = EMBER,
        val signal: Int = SIGNAL,
        val isLight: Boolean = false,
    )

    /** The original theme; XML resources hold exactly these values. */
    val DEFAULT = Colors(
        background = 0xFF0A0C0F.toInt(), surface = 0xFF12161B.toInt(), raised = 0xFF1A2027.toInt(),
        hairline = 0xFF262D36.toInt(), textPrimary = 0xFFEDE8E0.toInt(), textSecondary = 0xFF8A939E.toInt(),
        textMuted = 0xFF565F6B.toInt(), accent = 0xFFE0A96D.toInt(),
    )

    @Volatile
    var current: Colors = DEFAULT
        private set

    /** @return true if anything changed. */
    fun set(colors: Colors): Boolean {
        if (colors == current) return false
        current = colors
        return true
    }

    /** Current value for one of the app's colour resources. */
    fun color(id: Int): Int {
        val c = current
        return when (id) {
            R.color.background -> c.background
            R.color.surface -> c.surface
            R.color.raised -> c.raised
            R.color.hairline -> c.hairline
            R.color.text_primary -> c.textPrimary
            R.color.text_secondary -> c.textSecondary
            R.color.text_muted -> c.textMuted
            R.color.accent_copper -> c.accent
            R.color.speed_jade -> c.jade
            R.color.speed_glacier -> c.glacier
            R.color.speed_ember -> c.ember
            R.color.speed_signal -> c.signal
            R.color.pressed_overlay -> ColorUtils.setAlphaComponent(c.textPrimary, 0x14)
            else -> c.textPrimary
        }
    }

    /** Speed colours in order (jade, glacier, ember, signal). */
    fun speedColors(): IntArray = current.let { intArrayOf(it.jade, it.glacier, it.ember, it.signal) }

    private const val JADE = 0xFF2EE6A6.toInt()
    private const val GLACIER = 0xFF39B8FF.toInt()
    private const val EMBER = 0xFFFF9A3C.toInt()
    private const val SIGNAL = 0xFFFF4D5E.toInt()
}
