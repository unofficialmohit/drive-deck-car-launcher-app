package com.drivedeck.launcher.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ThemesTest {
    private val day = 6 * 60      // 06:00
    private val night = 18 * 60   // 18:00

    @Test fun skyColoursByTimeOfDay() {
        // Afternoon is warm (red > blue), evening is blue (blue > red).
        val afternoon = Themes.skyAt(0.65f)
        assertTrue((afternoon ushr 16 and 0xFF) > (afternoon and 0xFF))
        val evening = Themes.skyAt(0.83f)
        assertTrue((evening and 0xFF) > (evening ushr 16 and 0xFF))
        assertTrue(Themes.luminance(Themes.skyAt(1f)) < 0.05)
    }

    @Test fun tenThemes() = assertEquals(10, AppTheme.values().size)

    @Test fun dayProgressHandlesWindowAndWrap() {
        assertEquals(0f, Themes.dayProgress(day, night, day)!!, 0.001f)
        assertEquals(0.5f, Themes.dayProgress(day, night, 12 * 60)!!, 0.001f)
        assertNull(Themes.dayProgress(day, night, 20 * 60))
        assertNull(Themes.dayProgress(day, night, 3 * 60))
        // Window across midnight: 22:00–02:00
        assertEquals(0.5f, Themes.dayProgress(22 * 60, 2 * 60, 0)!!, 0.001f)
        assertNull(Themes.dayProgress(22 * 60, 2 * 60, 12 * 60))
    }

    @Test fun dayNightSwitches() {
        assertTrue(Themes.palette(AppTheme.DAY_NIGHT, false, day, night, 10 * 60).isLight)
        assertEquals(Palette.DEFAULT, Themes.palette(AppTheme.DAY_NIGHT, false, day, night, 22 * 60))
    }

    @Test fun pureBlackOnlyForBlackThemes() {
        assertEquals(0xFF000000.toInt(), Themes.palette(AppTheme.DEFAULT, true, day, night, 0).background)
        assertEquals(0xFF000000.toInt(), Themes.palette(AppTheme.TIME_BASED, true, day, night, 23 * 60).background)
        assertEquals(Themes.LIGHT, Themes.palette(AppTheme.LIGHT, true, day, night, 0))
        assertFalse(Themes.palette(AppTheme.OCEAN, true, day, night, 0).background == 0xFF000000.toInt())
    }

    @Test fun timeBasedFollowsSkyAndKeepsContrast() {
        for (m in day until night step 10) {
            val p = Themes.palette(AppTheme.TIME_BASED, false, day, night, m)
            val bg = Themes.luminance(p.background)
            // Text always on the opposite side of the background (contrast ≥ 3:1).
            val fg = Themes.luminance(p.textPrimary)
            val contrast = (maxOf(bg, fg) + 0.05) / (minOf(bg, fg) + 0.05)
            assertTrue("contrast $contrast at $m", contrast >= 3.0)
        }
        assertTrue(Themes.palette(AppTheme.TIME_BASED, false, day, night, day).isLight)
        assertEquals(Themes.NIGHT_SKY, Themes.palette(AppTheme.TIME_BASED, false, day, night, 21 * 60))
    }
}
