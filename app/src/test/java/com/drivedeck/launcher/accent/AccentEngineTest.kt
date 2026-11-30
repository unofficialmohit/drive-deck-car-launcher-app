package com.drivedeck.launcher.accent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AccentEngineTest {
    // Use plain numbers as "colours" so blending is easy to check.
    private val palette = intArrayOf(0, 1000, 2000, 3000)
    private val idle = -1
    private val lerp: (Float, Int, Int) -> Int = { f, a, b -> Math.round(a + (b - a) * f) }

    private fun at(v: Float?, enabled: Boolean = true) =
        AccentEngine.target(v, enabled, 30, 60, 90, palette, idle, lerp)

    @Test fun disabledOrUnknownIsIdle() {
        assertEquals(idle, at(50f, enabled = false))
        assertEquals(idle, at(null))
    }

    @Test fun solidInsideBands() {
        assertEquals(0, at(0f))
        assertEquals(0, at(24f))
        assertEquals(1000, at(45f))
        assertEquals(2000, at(75f))
        assertEquals(3000, at(130f))
    }

    @Test fun blendsAcrossBoundaries() {
        assertEquals(500, at(30f))   // exactly halfway at the threshold
        assertEquals(1500, at(60f))
        assertEquals(2500, at(90f))
        assertEquals(1000, at(36f))  // blend zone ends at t + 6
    }

    @Test fun continuousAndMonotonic() {
        var last = at(0f)
        var v = 0f
        while (v < 150f) {
            val c = at(v)
            assertTrue("jump at $v", c >= last && c - last <= 100)
            last = c
            v += 0.5f
        }
    }

    @Test fun closeThresholdsNarrowTheBlend() {
        val c = AccentEngine.target(40f, true, 30, 40, 50, palette, idle, lerp)
        assertEquals(1500, c) // midpoint of a 10 km/h-wide gap still blends cleanly
        val solid = AccentEngine.target(35f, true, 30, 40, 50, palette, idle, lerp)
        assertEquals(1000, solid)
    }
}
