package com.drivedeck.launcher.volume

/**
 * Speed-based volume rules. Pure Kotlin (no Android) → unit tested.
 *
 *  - base   = the level the driver chose.
 *  - boost  = speed / step (step = 30/20/15 km/h for Low/Medium/High),
 *             capped at maxBoost (1–6).
 *  - target = base + boost, clamped to the stream maximum.
 *  - At most one step up every 2 s; down even more slowly (one step / 4 s).
 *  - 5 km/h hysteresis: a boost level is only dropped once speed is 5 km/h
 *    below the speed that earned it, so cruising at a boundary never "pumps".
 *  - If the current volume differs from what we last set, the driver turned
 *    the knob: new base = current − current boost. We never fight the driver.
 *  - Disabled → go straight back to base, then stay out of the way.
 *
 * Call [update] about once a second.
 */
class SpeedVolumeLogic(
    private val upIntervalMs: Long = 2_000L,
    private val downIntervalMs: Long = 4_000L,
    private val hysteresisKmh: Float = 5f,
) {
    enum class Sensitivity(val stepKmh: Int) { LOW(30), MEDIUM(20), HIGH(15) }

    /** Driver's chosen level; null until we have seen the stream once. */
    var base: Int? = null
        private set

    /** Boost level the logic is aiming at (before clamping). */
    var boostLevel = 0
        private set

    /** Volume we last wrote, used to detect knob changes. */
    private var lastSet: Int? = null
    private var lastStepMs = Long.MIN_VALUE / 2

    /** Steps actually added on top of base right now (after clamping). 0 when inactive. */
    val effectiveBoost: Int
        get() {
            val b = base ?: return 0
            val s = lastSet ?: return 0
            return (s - b).coerceAtLeast(0)
        }

    /**
     * @return the volume to set now, or null to leave it alone.
     */
    fun update(
        nowMs: Long,
        speedKmh: Float?,
        currentVolume: Int,
        maxVolume: Int,
        enabled: Boolean,
        sensitivity: Sensitivity,
        maxBoost: Int,
    ): Int? {
        if (!enabled) return disable(currentVolume)

        val b0 = base
        if (b0 == null) {
            // First look at the stream: whatever is playing now is the base.
            base = currentVolume
            lastSet = currentVolume
            boostLevel = 0
        } else if (lastSet != null && currentVolume != lastSet) {
            // Driver changed the volume by hand → adopt it, keep the boost.
            val boostNow = (lastSet!! - b0).coerceAtLeast(0)
            base = (currentVolume - boostNow).coerceIn(0, maxVolume)
            lastSet = currentVolume
            lastStepMs = nowMs // give the driver a moment before we move again
            return null
        }

        val desired = if (speedKmh == null) boostLevel // no GPS: hold
        else desiredBoost(speedKmh, sensitivity.stepKmh, maxBoost.coerceIn(1, MAX_BOOST))

        if (desired > boostLevel && nowMs - lastStepMs >= upIntervalMs) {
            boostLevel++
            lastStepMs = nowMs
        } else if (desired < boostLevel && nowMs - lastStepMs >= downIntervalMs) {
            boostLevel--
            lastStepMs = nowMs
        }

        val target = (base!! + boostLevel).coerceIn(0, maxVolume)
        if (target == currentVolume) {
            lastSet = target
            return null
        }
        lastSet = target
        return target
    }

    /** Boost level for [speedKmh], with hysteresis relative to the current level. */
    fun desiredBoost(speedKmh: Float, stepKmh: Int, maxBoost: Int): Int {
        var d = boostLevel.coerceAtMost(maxBoost)
        while (d < maxBoost && speedKmh >= (d + 1) * stepKmh) d++
        while (d > 0 && speedKmh < d * stepKmh - hysteresisKmh) d--
        return d
    }

    /** Forget everything (e.g. after switching from the real stream to software gain). */
    fun reset() {
        base = null
        lastSet = null
        boostLevel = 0
        lastStepMs = Long.MIN_VALUE / 2
    }

    private fun disable(currentVolume: Int): Int? {
        val b = base ?: return null
        val s = lastSet
        base = null
        lastSet = null
        boostLevel = 0
        // Only restore if the volume is still what we set (driver didn't move it).
        return if (s != null && currentVolume == s && currentVolume != b) b else null
    }

    companion object {
        const val MAX_BOOST = 6
    }
}
