package com.drivedeck.launcher.accent

/**
 * Picks the accent colour for a speed. Pure logic (no Android types) so it
 * is unit-testable; colour blending is injected (ArgbEvaluator in the app).
 *
 * Inside each band the colour is solid. Around each threshold there is a
 * blend zone (±[BLEND_KMH], narrowed when thresholds are close) where the
 * two neighbouring colours mix, so crossing a boundary is a gradual shift,
 * never a flicker.
 */
object AccentEngine {
    const val BLEND_KMH = 6f

    /**
     * @param palette 4 colours: Jade, Glacier, Ember, Signal.
     * @param idle colour when speed colours are off or speed is unknown (copper).
     * @param blend (fraction, from, to) → colour.
     */
    fun target(
        speedKmh: Float?,
        enabled: Boolean,
        t1: Int,
        t2: Int,
        t3: Int,
        palette: IntArray,
        idle: Int,
        blend: (Float, Int, Int) -> Int,
    ): Int {
        if (!enabled || speedKmh == null) return idle
        val v = speedKmh
        return when {
            v <= t1 + half(0, t1, t2) -> zone(v, 0, t1, t2, palette[0], palette[1], blend)
            v <= t2 + half(t1, t2, t3) -> zone(v, t1, t2, t3, palette[1], palette[2], blend)
            v <= t3 + half(t2, t3, Int.MAX_VALUE) -> zone(v, t2, t3, Int.MAX_VALUE, palette[2], palette[3], blend)
            else -> palette[3]
        }
    }

    /** Colour for [v] around boundary [b] (between [prev] and [next]). */
    private fun zone(v: Float, prev: Int, b: Int, next: Int, below: Int, above: Int, blend: (Float, Int, Int) -> Int): Int {
        val h = half(prev, b, next)
        val start = b - h
        return when {
            v <= start -> below
            else -> blend(((v - start) / (2f * h)).coerceIn(0f, 1f), below, above)
        }
    }

    /** Blend half-width: at most BLEND_KMH, and never past halfway to a neighbour. */
    private fun half(prev: Int, b: Int, next: Int): Float {
        val toPrev = (b - prev) / 2f
        val toNext = if (next == Int.MAX_VALUE) Float.MAX_VALUE else (next - b) / 2f
        return minOf(BLEND_KMH, toPrev, toNext)
    }
}
