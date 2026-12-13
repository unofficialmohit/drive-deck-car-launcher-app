package com.drivedeck.plugin.visualizer

import android.content.Context
import com.drivedeck.plugin.api.PluginContract

/** Per-style settings the user can change. */
internal class StyleParams(
    var color: Int,       // index into VizSettings.COLORS
    var sensitivity: Int, // 50..200 %
    var smoothness: Int,  // 0..100
    var density: Int,     // 8..64 (bars, points, rings… depending on the style)
    var thickness: Int,   // 1..10
)

/**
 * Styles, colour schemes and saved choices. Stored with DriveDeck's
 * preferences (DriveDeck redirects plugin preferences to its own storage).
 */
internal object VizSettings {
    /** A style: [id] is permanent (saved settings use it), [name] is shown. */
    class Style(val id: Int, val name: String)

    // Display order. Ids of removed styles (4, 12–17) are never reused.
    val STYLES = listOf(
        Style(0, "Bars"), Style(1, "Mirror"), Style(2, "Wave"), Style(3, "Radial"),
        Style(5, "LED"), Style(6, "Mountain"), Style(7, "Dots"), Style(8, "Blob"),
        Style(9, "Ribbons"), Style(10, "Waterfall"), Style(11, "Halo"), Style(18, "Trace"),
        Style(19, "Kaleido"), Style(20, "Cave"), Style(21, "Deep Space"),
    )

    /** Used when nothing (or a removed style) is saved. */
    const val DEFAULT_STYLE = 0 // Bars

    fun name(id: Int): String = STYLES.firstOrNull { it.id == id }?.name ?: name(DEFAULT_STYLE)

    private fun valid(id: Int) = if (STYLES.any { it.id == id }) id else DEFAULT_STYLE
    val COLORS = arrayOf("Accent", "Theme", "Rainbow", "Sunset", "Ocean", "Neon")

    const val MIN_DENSITY = 8
    const val MAX_DENSITY = 64

    private fun prefs(ctx: Context) = ctx.getSharedPreferences("visualizer", Context.MODE_PRIVATE)

    fun defaultStyle(ctx: Context) = valid(prefs(ctx).getInt("default", DEFAULT_STYLE))

    fun setDefaultStyle(ctx: Context, style: Int) = prefs(ctx).edit().putInt("default", style).apply()

    /** DriveDeck reads this to auto-open the visualizer after 10 s idle on the music screen. */
    fun autoOpen(ctx: Context) = ctx.getSharedPreferences(PluginContract.SHARED_PREFS, Context.MODE_PRIVATE)
        .getBoolean(PluginContract.PREF_AUTO_MUSIC_VIEW, true)

    fun setAutoOpen(ctx: Context, on: Boolean) = ctx.getSharedPreferences(PluginContract.SHARED_PREFS, Context.MODE_PRIVATE)
        .edit().putBoolean(PluginContract.PREF_AUTO_MUSIC_VIEW, on).apply()

    fun hideForLyrics(ctx: Context) = ctx.getSharedPreferences(PluginContract.SHARED_PREFS, Context.MODE_PRIVATE)
        .getBoolean(PluginContract.PREF_HIDE_FOR_LYRICS, true)

    fun setHideForLyrics(ctx: Context, on: Boolean) = ctx.getSharedPreferences(PluginContract.SHARED_PREFS, Context.MODE_PRIVATE)
        .edit().putBoolean(PluginContract.PREF_HIDE_FOR_LYRICS, on).apply()

    /** Choices for "Start after", in seconds (10 s – 5 min). */
    val AUTO_DELAYS = intArrayOf(10, 15, 20, 30, 45, 60, 90, 120, 180, 240, 300)

    /** Seconds without a touch before DriveDeck shows the visualizer. */
    fun autoDelay(ctx: Context): Int = ctx.getSharedPreferences(PluginContract.SHARED_PREFS, Context.MODE_PRIVATE)
        .getInt(PluginContract.PREF_AUTO_MUSIC_VIEW_DELAY, PluginContract.AUTO_DELAY_DEFAULT_S)
        .coerceIn(PluginContract.AUTO_DELAY_MIN_S, PluginContract.AUTO_DELAY_MAX_S)

    fun setAutoDelay(ctx: Context, seconds: Int) = ctx.getSharedPreferences(PluginContract.SHARED_PREFS, Context.MODE_PRIVATE)
        .edit().putInt(PluginContract.PREF_AUTO_MUSIC_VIEW_DELAY, seconds).apply()

    fun delayText(seconds: Int): String = when {
        seconds < 60 -> "$seconds s"
        seconds % 60 == 0 -> "${seconds / 60} min"
        else -> "${seconds / 60} min ${seconds % 60} s"
    }

    fun lastViewed(ctx: Context) = valid(prefs(ctx).getInt("viewing", defaultStyle(ctx)))

    fun setLastViewed(ctx: Context, style: Int) = prefs(ctx).edit().putInt("viewing", style).apply()

    fun defaults(style: Int) = when (style) {
        1 -> StyleParams(2, 100, 45, 40, 5)   // Mirror
        2 -> StyleParams(4, 120, 30, 48, 3)   // Wave
        3 -> StyleParams(3, 100, 45, 48, 4)   // Radial
        5 -> StyleParams(5, 100, 35, 20, 6)   // LED
        6 -> StyleParams(4, 100, 55, 32, 3)   // Mountain
        7 -> StyleParams(2, 100, 40, 28, 5)   // Dots
        8 -> StyleParams(3, 110, 60, 40, 3)   // Blob
        9 -> StyleParams(5, 110, 50, 32, 3)   // Ribbons
        10 -> StyleParams(4, 100, 35, 40, 3)  // Waterfall
        11 -> StyleParams(2, 120, 35, 48, 3)  // Halo
        18 -> StyleParams(0, 110, 40, 48, 3)  // Trace
        19 -> StyleParams(2, 120, 40, 32, 3)  // Kaleido
        20 -> StyleParams(3, 110, 50, 40, 3)  // Cave
        21 -> StyleParams(4, 110, 40, 48, 4)  // Deep Space
        else -> StyleParams(0, 100, 45, 32, 6) // Bars
    }

    fun params(ctx: Context, style: Int): StyleParams {
        val p = prefs(ctx)
        val d = defaults(style)
        return StyleParams(
            p.getInt("s${style}_color", d.color).coerceIn(0, COLORS.size - 1),
            p.getInt("s${style}_sens", d.sensitivity).coerceIn(50, 200),
            p.getInt("s${style}_smooth", d.smoothness).coerceIn(0, 100),
            p.getInt("s${style}_density", d.density).coerceIn(MIN_DENSITY, MAX_DENSITY),
            p.getInt("s${style}_thick", d.thickness).coerceIn(1, 10),
        )
    }

    fun save(ctx: Context, style: Int, s: StyleParams) {
        prefs(ctx).edit()
            .putInt("s${style}_color", s.color)
            .putInt("s${style}_sens", s.sensitivity)
            .putInt("s${style}_smooth", s.smoothness)
            .putInt("s${style}_density", s.density)
            .putInt("s${style}_thick", s.thickness)
            .apply()
    }
}
