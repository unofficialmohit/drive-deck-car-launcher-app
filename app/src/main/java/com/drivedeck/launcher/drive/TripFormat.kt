package com.drivedeck.launcher.drive

import java.util.Locale

/** Short text for trip figures: "12.4 km", "1h 05m", "48 km/h". */
object TripFormat {
    fun distance(meters: Double, mph: Boolean): String {
        val v = meters / 1000.0 * if (mph) 0.621371 else 1.0
        return String.format(Locale.getDefault(), if (v < 100) "%.1f %s" else "%.0f %s", v, if (mph) "mi" else "km")
    }

    fun duration(ms: Long): String {
        val min = ms / 60_000
        return if (min < 60) "$min min" else String.format(Locale.getDefault(), "%dh %02dm", min / 60, min % 60)
    }

    fun speed(kmh: Float, mph: Boolean): String {
        val v = if (mph) kmh * 0.621371f else kmh
        return String.format(Locale.getDefault(), "%.0f %s", v, if (mph) "mph" else "km/h")
    }
}
