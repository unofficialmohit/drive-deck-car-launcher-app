package com.drivedeck.launcher.ui

import com.drivedeck.launcher.ui.Palette.Colors

/** The 10 themes, in Settings order. Stored by [ordinal]: only append new ones. */
enum class AppTheme(val supportsPureBlack: Boolean = false, val usesDayTime: Boolean = false) {
    DEFAULT(supportsPureBlack = true),
    DAY_NIGHT(supportsPureBlack = true, usesDayTime = true),
    LIGHT,
    TIME_BASED(supportsPureBlack = true, usesDayTime = true),
    OCEAN,
    ROSE,
    CRIMSON,
    FOREST,
    SUNFLOWER,
    VIOLET,
}

/**
 * Works out the palette for a theme at a given time of day. Pure Kotlin so it
 * can be unit tested.
 */
object Themes {

    private fun c(v: Long) = v.toInt()

    val LIGHT = legible(Colors(
        background = c(0xFFF2F1EE), surface = c(0xFFFFFFFF), raised = c(0xFFE6E4DF), hairline = c(0xFFD3D0C9),
        textPrimary = c(0xFF16181C), textSecondary = c(0xFF555C66), textMuted = c(0xFF8C929B),
        accent = c(0xFFB8742E),
        // Darker speed colours so they stay readable on white.
        jade = c(0xFF0E9F6E), glacier = c(0xFF1C7FD1), ember = c(0xFFD9700F), signal = c(0xFFD92D45),
        isLight = true,
    ))

    /** AMOLED: true black surfaces, neutral greys (no blue tint). */
    private fun pureBlack(base: Colors) = base.copy(
        background = c(0xFF000000), surface = c(0xFF0A0A0A), raised = c(0xFF161616), hairline = c(0xFF242424),
    )

    private val STATIC = mapOf(
        AppTheme.OCEAN to Colors(
            c(0xFF07101C), c(0xFF0D1A2B), c(0xFF142438), c(0xFF1F3350),
            c(0xFFE6EEF8), c(0xFF8DA2BD), c(0xFF52688A), accent = c(0xFF4DA3FF),
        ),
        AppTheme.ROSE to Colors(
            c(0xFF14080F), c(0xFF1F0E18), c(0xFF2B1522), c(0xFF3D1F31),
            c(0xFFF8E8EF), c(0xFFC293AA), c(0xFF80566B), accent = c(0xFFFF6FA8),
        ),
        AppTheme.CRIMSON to Colors(
            c(0xFF140708), c(0xFF1F0C0E), c(0xFF2C1215), c(0xFF3F1B1F),
            c(0xFFF8E6E6), c(0xFFC29092), c(0xFF805255), accent = c(0xFFFF4D57),
        ),
        AppTheme.FOREST to Colors(
            c(0xFF06120B), c(0xFF0C1C12), c(0xFF12271A), c(0xFF1B3726),
            c(0xFFE6F4EA), c(0xFF8FB39B), c(0xFF52745E), accent = c(0xFF3DDC84),
        ),
        AppTheme.SUNFLOWER to Colors(
            c(0xFF141005), c(0xFF1E180A), c(0xFF2A2210), c(0xFF3B3119),
            c(0xFFFAF3DC), c(0xFFC4B47E), c(0xFF80734B), accent = c(0xFFFFC93C),
        ),
        AppTheme.VIOLET to Colors(
            c(0xFF0E0915), c(0xFF170F22), c(0xFF21162F), c(0xFF302143),
            c(0xFFF0E9FA), c(0xFFA897C2), c(0xFF6A5984), accent = c(0xFFA87BFF),
        ),
    )

    /**
     * @param nowMin minutes since local midnight.
     * @param dayStartMin / dayEndMin the user's day window (may wrap past midnight).
     */
    fun palette(theme: AppTheme, pureBlack: Boolean, dayStartMin: Int, dayEndMin: Int, nowMin: Int): Colors {
        val dark = if (pureBlack && theme.supportsPureBlack) pureBlack(Palette.DEFAULT) else Palette.DEFAULT
        return when (theme) {
            AppTheme.DEFAULT -> dark
            AppTheme.LIGHT -> LIGHT
            AppTheme.DAY_NIGHT -> if (dayProgress(dayStartMin, dayEndMin, nowMin) != null) LIGHT else dark
            AppTheme.TIME_BASED -> timeBased(dayProgress(dayStartMin, dayEndMin, nowMin), if (pureBlack) dark else NIGHT_SKY)
            else -> STATIC.getValue(theme)
        }
    }

    /** Swatch shown next to each theme in Settings: (background, accent). */
    fun swatch(theme: AppTheme): Pair<Int, Int> = when (theme) {
        AppTheme.DEFAULT -> Palette.DEFAULT.background to Palette.DEFAULT.accent
        AppTheme.LIGHT -> LIGHT.background to LIGHT.accent
        AppTheme.DAY_NIGHT -> LIGHT.background to Palette.DEFAULT.background
        AppTheme.TIME_BASED -> c(0xFFFFC978) to c(0xFF1C3A6B)
        else -> STATIC.getValue(theme).let { it.raised to it.accent }
    }

    /**
     * 0 at the start of the day window, 1 at its end, null at night. A window
     * like 22:00–06:00 wraps past midnight; start == end means "always day".
     */
    fun dayProgress(startMin: Int, endMin: Int, nowMin: Int): Float? {
        val len = ((endMin - startMin) % DAY + DAY) % DAY
        if (len == 0) return 0f
        val into = ((nowMin - startMin) % DAY + DAY) % DAY
        return if (into < len) into.toFloat() / len else null
    }

    /** Night colours for the time-based theme: deep navy sky (Pure black → true black). */
    val NIGHT_SKY = Colors(
        background = c(0xFF070D1C), surface = c(0xFF0D1628), raised = c(0xFF142036), hairline = c(0xFF1F2E4A),
        textPrimary = Palette.DEFAULT.textPrimary, textSecondary = c(0xFF8D9BB3), textMuted = c(0xFF56637A),
        accent = Palette.DEFAULT.accent,
    )

    /**
     * Sky colours through the user's day window (0 = day starts, 1 = day ends).
     * Blended smoothly between neighbours, so the screen drifts with the day.
     */
    private val SKY = arrayOf(
        0.00f to c(0xFFFFE3D3), // dawn: soft peach
        0.15f to c(0xFFFFF4E2), // morning: warm cream
        0.35f to c(0xFFFFF6CF), // late morning: pale sunshine
        0.50f to c(0xFFFFE7A3), // noon: light yellow
        0.65f to c(0xFFFFC978), // afternoon: yellow-orange
        0.75f to c(0xFFF4A574), // late afternoon: apricot
        0.83f to c(0xFFAFCDEB), // evening: light blue
        0.91f to c(0xFF4F7DB5), // dusk: blue
        1.00f to c(0xFF1C3A6B), // twilight: dark blue (then night)
    )

    /** Background colour of the sky at [t] in 0..1. */
    fun skyAt(t: Float): Int {
        val x = t.coerceIn(0f, 1f)
        for (k in 1 until SKY.size) {
            val (t1, c1) = SKY[k]
            if (x <= t1) {
                val (t0, c0) = SKY[k - 1]
                return mix(c0, c1, (x - t0) / (t1 - t0))
            }
        }
        return SKY.last().second
    }

    /**
     * Follows the colour of the sky: peach dawn, cream morning, yellow noon,
     * yellow-orange afternoon, light blue evening, deepening blue at dusk, then
     * night. Text flips between dark and light for the best contrast, and cards,
     * lines and secondary text are derived from the live background.
     */
    fun timeBased(progress: Float?, night: Colors): Colors {
        if (progress == null) return night
        val sky = skyAt(progress)
        // Pick whichever text set contrasts more with this background.
        val lb = luminance(sky)
        val useLightText = contrast(lb, luminance(night.textPrimary)) >= contrast(lb, luminance(LIGHT.textPrimary))
        val text = if (useLightText) night else LIGHT
        // Mid-tone skies (the blues around dusk) suit neither text colour: deepen
        // or lighten them until the text reads easily.
        val bg = push(sky, text.textPrimary, MIN_TEXT, towardWhite = !useLightText)
        // Everything else is derived from the live background so cards, lines and
        // secondary text stay visible at every shade of grey in between.
        val white = 0xFFFFFFFF.toInt()
        val black = 0xFF000000.toInt()
        val surface: Int
        val raised: Int
        val hairline: Int
        if (useLightText) {
            surface = mix(bg, white, 0.05f)
            raised = mix(bg, white, 0.09f)
            hairline = mix(bg, white, 0.16f)
        } else {
            surface = mix(bg, white, 0.55f)
            raised = mix(bg, black, 0.06f)
            hairline = mix(bg, black, 0.16f)
        }
        return legible(
            Colors(
                background = bg,
                surface = surface,
                raised = raised,
                hairline = hairline,
                textPrimary = text.textPrimary,
                textSecondary = mix(text.textPrimary, bg, 0.30f),
                textMuted = mix(text.textPrimary, bg, 0.50f),
                accent = text.accent,
                jade = text.jade, glacier = text.glacier, ember = text.ember, signal = text.signal,
                isLight = !useLightText,
            ),
        )
    }

    /**
     * Safety net for readable colours on this background: secondary text
     * ≥ 4.5:1, accent ≥ 3.5:1, muted text and speed colours ≥ 3:1 (WCAG).
     * Colours that already pass are returned unchanged.
     */
    internal fun legible(c: Colors): Colors {
        val bg = c.background
        val lighter = !c.isLight // dark background: fix by lightening
        fun fix(color: Int, min: Double) = push(color, bg, min, towardWhite = lighter)
        return c.copy(
            textSecondary = fix(c.textSecondary, 4.5),
            textMuted = fix(c.textMuted, 3.0),
            accent = fix(c.accent, 3.5),
            jade = fix(c.jade, 3.0),
            glacier = fix(c.glacier, 3.0),
            ember = fix(c.ember, 3.0),
            signal = fix(c.signal, 3.0),
        )
    }

    /** Moves [color] towards white/black in small steps until it contrasts [min]:1 with [other]. */
    private fun push(color: Int, other: Int, min: Double, towardWhite: Boolean): Int {
        val target = if (towardWhite) 0xFFFFFFFF.toInt() else 0xFF000000.toInt()
        val lo = luminance(other)
        var c = color
        var i = 0
        while (contrast(luminance(c), lo) < min && i < 40) {
            c = mix(c, target, 0.06f)
            i++
        }
        return c
    }

    /** Main text on the time-based sky: comfortably readable at a glance while driving. */
    private const val MIN_TEXT = 7.5

    // Plain-Kotlin colour maths (no android.graphics) so the engine is unit-testable.
    private fun mix(a: Int, b: Int, t: Float): Int {
        fun ch(shift: Int) = ((a ushr shift and 0xFF) * (1 - t) + (b ushr shift and 0xFF) * t + 0.5f).toInt() shl shift
        return ch(24) or ch(16) or ch(8) or ch(0)
    }

    private fun contrast(a: Double, b: Double) = (maxOf(a, b) + 0.05) / (minOf(a, b) + 0.05)

    /** WCAG relative luminance, 0 (black) … 1 (white). */
    fun luminance(color: Int): Double {
        fun lin(v: Int): Double {
            val s = v / 255.0
            return if (s <= 0.03928) s / 12.92 else Math.pow((s + 0.055) / 1.055, 2.4)
        }
        return 0.2126 * lin(color ushr 16 and 0xFF) + 0.7152 * lin(color ushr 8 and 0xFF) + 0.0722 * lin(color and 0xFF)
    }

    private const val DAY = 24 * 60
}
