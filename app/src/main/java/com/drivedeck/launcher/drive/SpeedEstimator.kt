package com.drivedeck.launcher.drive

import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Turns raw GPS fixes into a calm, readable speed and heading.
 * Pure Kotlin (no Android types) so it can be unit tested.
 *
 * Rules:
 *  - Use the receiver's Doppler speed when available, else distance / time
 *    between consecutive fixes.
 *  - Exponential smoothing: alpha 0.8 for the receiver's Doppler speed (already
 *    accurate, so the number keeps up with the car within ~1 s), 0.35 for
 *    speeds derived from position jumps (much noisier).
 *  - Below 2 km/h show 0 (removes parked jitter). With a poor fix
 *    (accuracy worse than 25 m) anything under 6 km/h counts as parked.
 *  - No fix for 3 s → GPS "lost", but the last speed is HELD (shown dimmed)
 *    until 10 s without a fix: short tunnels and underpasses don't flash "--".
 *  - No fix for 10 s → speed unknown ("--").
 */
class SpeedEstimator(
    private val alpha: Float = 0.35f,
    private val dopplerAlpha: Float = 0.8f,
    private val zeroBelowKmh: Float = 2f,
    private val staleAfterMs: Long = 3_000L,
    private val holdUntilMs: Long = 10_000L,
) {
    private var lastFixMs = NO_FIX
    private var lastLat = 0.0
    private var lastLon = 0.0
    private var smoothed = 0f
    private var hasSample = false
    private var lastBearing: Float? = null
    private var lastAccuracy: Float? = null

    val hasEverFixed: Boolean get() = lastFixMs != NO_FIX

    /** Last known position (kept while LOST so the map can show where we were). */
    val latitude: Double? get() = if (hasEverFixed) lastLat else null
    val longitude: Double? get() = if (hasEverFixed) lastLon else null

    /**
     * @param timeMs monotonic fix time (elapsedRealtime-based).
     * @param speedMps receiver speed, or null if the fix has none.
     * @param bearingDeg receiver bearing, or null if the fix has none.
     * @param accuracyM horizontal accuracy, or null.
     */
    fun onFix(
        timeMs: Long,
        lat: Double,
        lon: Double,
        speedMps: Float?,
        bearingDeg: Float?,
        accuracyM: Float?,
    ) {
        val first = lastFixMs == NO_FIX
        val dtSec = (timeMs - lastFixMs) / 1000f
        if (!first && dtSec <= 0f) return // duplicate or out-of-order fix

        val distanceM = if (first) 0.0 else distanceMeters(lastLat, lastLon, lat, lon)

        val doppler = speedMps != null && speedMps >= 0f
        val rawKmh: Float? = when {
            // Poor fix (indoors, parked under a roof): low Doppler speeds are noise.
            speedMps != null && speedMps >= 0f && accuracyM != null &&
                accuracyM > POOR_ACCURACY_M && speedMps * 3.6f < POOR_FIX_NOISE_KMH -> 0f
            speedMps != null && speedMps >= 0f -> speedMps * 3.6f
            first -> null
            dtSec > MAX_GAP_SEC -> null // too long ago to derive a speed
            // Movement smaller than the fix uncertainty is noise, not driving.
            accuracyM != null && distanceM < accuracyM * 0.5f -> 0f
            else -> (distanceM / dtSec * 3.6).toFloat()
        }

        if (rawKmh != null && rawKmh <= MAX_PLAUSIBLE_KMH) {
            // The first real sample seeds the filter instead of blending with 0.
            val a = if (doppler) dopplerAlpha else alpha
            smoothed = if (!hasSample) rawKmh else a * rawKmh + (1f - a) * smoothed
            hasSample = true
        }

        // Heading: trust the receiver only when actually moving.
        lastBearing = when {
            bearingDeg != null && smoothed >= MIN_BEARING_KMH -> normalize(bearingDeg)
            !first && smoothed >= MIN_BEARING_KMH && distanceM > maxOf(accuracyM ?: 0f, 5f) ->
                bearingDegrees(lastLat, lastLon, lat, lon)
            else -> lastBearing
        }

        lastFixMs = timeMs
        lastLat = lat
        lastLon = lon
        lastAccuracy = accuracyM
    }

    /** Speed to display at [nowMs]: live, held (see [isHeld]) or null = "--". */
    fun speedKmh(nowMs: Long): Float? {
        if (!isFresh(nowMs) && !isHeld(nowMs)) return null
        return if (smoothed < zeroBelowKmh) 0f else smoothed
    }

    /** True while the fix is lost but the last speed is still shown (tunnel). */
    fun isHeld(nowMs: Long): Boolean =
        lastFixMs != NO_FIX && hasSample && !isFresh(nowMs) && nowMs - lastFixMs < holdUntilMs

    fun bearing(nowMs: Long): Float? = if (isFresh(nowMs)) lastBearing else null

    fun accuracy(nowMs: Long): Float? = if (isFresh(nowMs)) lastAccuracy else null

    fun isFresh(nowMs: Long): Boolean =
        lastFixMs != NO_FIX && nowMs - lastFixMs < staleAfterMs

    fun status(nowMs: Long): GpsStatus = when {
        isFresh(nowMs) -> GpsStatus.FIXED
        hasEverFixed -> GpsStatus.LOST
        else -> GpsStatus.SEARCHING
    }

    /** Forget everything (e.g. GPS turned off). */
    fun reset() {
        lastFixMs = NO_FIX
        smoothed = 0f
        hasSample = false
        lastBearing = null
        lastAccuracy = null
    }

    companion object {
        private const val NO_FIX = Long.MIN_VALUE
        private const val MAX_GAP_SEC = 10f
        private const val MAX_PLAUSIBLE_KMH = 300f
        private const val MIN_BEARING_KMH = 5f
        private const val POOR_ACCURACY_M = 25f
        private const val POOR_FIX_NOISE_KMH = 6f
        private const val EARTH_RADIUS_M = 6_371_000.0

        fun distanceMeters(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
            val p1 = Math.toRadians(lat1)
            val p2 = Math.toRadians(lat2)
            val dp = p2 - p1
            val dl = Math.toRadians(lon2 - lon1)
            val a = sin(dp / 2) * sin(dp / 2) + cos(p1) * cos(p2) * sin(dl / 2) * sin(dl / 2)
            return 2 * EARTH_RADIUS_M * atan2(sqrt(a), sqrt(1 - a))
        }

        fun bearingDegrees(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Float {
            val p1 = Math.toRadians(lat1)
            val p2 = Math.toRadians(lat2)
            val dl = Math.toRadians(lon2 - lon1)
            val y = sin(dl) * cos(p2)
            val x = cos(p1) * sin(p2) - sin(p1) * cos(p2) * cos(dl)
            return normalize(Math.toDegrees(atan2(y, x)).toFloat())
        }

        fun normalize(deg: Float): Float = ((deg % 360f) + 360f) % 360f

        private val COMPASS = arrayOf("N", "NE", "E", "SE", "S", "SW", "W", "NW")

        /** 8-point compass label for a bearing. */
        fun compass(deg: Float): String = COMPASS[((normalize(deg) + 22.5f) / 45f).toInt() % 8]
    }
}
