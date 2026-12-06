package com.drivedeck.launcher.drive

/**
 * Trip statistics: pure Kotlin (no Android types) so it can be unit tested.
 *
 * One [DayStat] per calendar day the car moved. Days are keyed as yyyymmdd
 * ints (20261206) so they sort naturally and split into year/month/day cheaply.
 */
data class DayStat(
    val day: Int,
    val meters: Double = 0.0,
    /** Time spent moving (≥ [TripRecorder.MOVING_KMH]); parked time doesn't count. */
    val movingMs: Long = 0L,
    val maxKmh: Float = 0f,
    /**
     * Driving time: starts with the first movement, then runs like a clock,
     * short stops (lights, traffic) included. Ends [TripRecorder.STOP_GRACE_MS]
     * after the car last moved, until it moves again.
     */
    val driveMs: Long = 0L,
) {
    /** Older history has no driving time: fall back to time spent moving. */
    val drivingMs: Long get() = maxOf(driveMs, movingMs)
    val year: Int get() = day / 10_000
    val month: Int get() = day / 100 % 100
    val dayOfMonth: Int get() = day % 100
}

/** Totals for any range of days. Average speed = distance ÷ moving time. */
data class TripSummary(
    val meters: Double = 0.0,
    val movingMs: Long = 0L,
    val maxKmh: Float = 0f,
    val days: Int = 0,
) {
    val avgKmh: Float
        get() = if (movingMs <= 0) 0f else (meters / 1000.0 / (movingMs / 3_600_000.0)).toFloat()

    companion object {
        fun of(stats: Iterable<DayStat>): TripSummary {
            var m = 0.0
            var t = 0L
            var max = 0f
            var n = 0
            for (s in stats) {
                if (s.meters <= 0.0) continue
                m += s.meters
                t += s.movingMs
                if (s.maxKmh > max) max = s.maxKmh
                n++
            }
            return TripSummary(m, t, max, n)
        }
    }
}

/**
 * Turns the 1 Hz speed into distance. Distance = speed × time between fixes,
 * which, unlike adding up position jumps, doesn't count GPS wander while
 * parked. Fixes further apart than [MAX_GAP_MS] (tunnel, GPS off) are skipped
 * instead of guessed.
 */
class TripRecorder {
    private var lastMs = Long.MIN_VALUE

    private var lastMovingMs = Long.MIN_VALUE

    data class Step(val meters: Double, val movingMs: Long, val kmh: Float, val driveMs: Long = movingMs)

    /**
     * @param timeMs monotonic fix time.
     * @param speedKmh smoothed true speed (no speedometer correction), null if unknown.
     * @param accuracyM horizontal accuracy, null if unknown.
     * @return the distance driven since the previous fix, or null if nothing to count.
     */
    fun onFix(timeMs: Long, speedKmh: Float?, accuracyM: Float?): Step? {
        val prev = lastMs
        lastMs = timeMs
        val moving = speedKmh != null && speedKmh >= MOVING_KMH && speedKmh <= MAX_KMH
        if (moving) lastMovingMs = timeMs
        if (prev == Long.MIN_VALUE) return null
        val dt = timeMs - prev
        if (dt <= 0 || dt > MAX_GAP_MS) return null
        // Driving time: every second since the car started moving, stops at
        // lights included, until it has been still for STOP_GRACE_MS.
        val driving = lastMovingMs != Long.MIN_VALUE && timeMs - lastMovingMs <= STOP_GRACE_MS
        val accurate = accuracyM == null || accuracyM <= MAX_ACCURACY_M
        if (moving && accurate) {
            return Step(meters = speedKmh!! / 3.6 * dt / 1000.0, movingMs = dt, kmh = speedKmh, driveMs = dt)
        }
        return if (driving) Step(0.0, 0L, 0f, driveMs = dt) else null
    }

    fun reset() {
        lastMs = Long.MIN_VALUE
        lastMovingMs = Long.MIN_VALUE
    }

    companion object {
        const val MOVING_KMH = 3f
        const val MAX_KMH = 300f
        const val MAX_GAP_MS = 5_000L
        /** A stop longer than this (parked) pauses the driving time. */
        const val STOP_GRACE_MS = 5 * 60_000L
        const val MAX_ACCURACY_M = 40f
    }
}

/** All recorded days, with the queries the Trips screen needs. */
class TripBook(stats: Collection<DayStat> = emptyList()) {
    private val byDay = java.util.TreeMap<Int, DayStat>()

    init {
        stats.forEach { if (it.meters > 0) byDay[it.day] = it }
    }

    val isEmpty: Boolean get() = byDay.isEmpty()
    val all: Collection<DayStat> get() = byDay.values
    fun day(day: Int): DayStat? = byDay[day]
    val latestDay: Int? get() = if (byDay.isEmpty()) null else byDay.lastKey()

    fun add(day: Int, step: TripRecorder.Step) {
        val old = byDay[day] ?: DayStat(day)
        byDay[day] = old.copy(
            meters = old.meters + step.meters,
            movingMs = old.movingMs + step.movingMs,
            maxKmh = maxOf(old.maxKmh, step.kmh),
            driveMs = old.driveMs + step.driveMs,
        )
    }

    /** Years that have data, newest first. */
    fun years(): List<Int> = byDay.values.map { it.year }.distinct().sortedDescending()

    /** Months (1–12) of [year] that have data, in calendar order. */
    fun months(year: Int): List<Int> = inYear(year).map { it.month }.distinct().sorted()

    /** Days of [year]/[month] that have data, in calendar order. */
    fun days(year: Int, month: Int): List<Int> = inMonth(year, month).map { it.dayOfMonth }

    fun inYear(year: Int): Collection<DayStat> =
        byDay.subMap(year * 10_000, (year + 1) * 10_000).values

    fun inMonth(year: Int, month: Int): Collection<DayStat> {
        val start = year * 10_000 + month * 100
        return byDay.subMap(start, start + 100).values
    }

    /** km per day of the month, index 0 = day 1. */
    fun dailyMeters(year: Int, month: Int, daysInMonth: Int): DoubleArray {
        val out = DoubleArray(daysInMonth)
        for (s in inMonth(year, month)) if (s.dayOfMonth in 1..daysInMonth) out[s.dayOfMonth - 1] = s.meters
        return out
    }

    /** Distance per month of [year], index 0 = January. */
    fun monthlyMeters(year: Int): DoubleArray {
        val out = DoubleArray(12)
        for (s in inYear(year)) out[s.month - 1] += s.meters
        return out
    }

    /** Distance per year, oldest first, aligned with [years] reversed. */
    fun yearlyMeters(): List<Pair<Int, Double>> =
        years().sorted().map { y -> y to inYear(y).sumOf { it.meters } }

    companion object {
        /** One line per day: day, meters, movingMs, maxKmh (tab separated). */
        fun encode(stats: Collection<DayStat>): String = buildString {
            for (s in stats) {
                append(s.day).append('\t')
                append(String.format(java.util.Locale.US, "%.1f", s.meters)).append('\t')
                append(s.movingMs).append('\t')
                append(String.format(java.util.Locale.US, "%.1f", s.maxKmh)).append('\t')
                append(s.driveMs).append('\n')
            }
        }

        /** Skips damaged lines instead of losing the whole history. */
        fun decode(text: String): List<DayStat> = text.lineSequence().mapNotNull { line ->
            val p = line.split('\t')
            if (p.size < 4) return@mapNotNull null
            val day = p[0].toIntOrNull() ?: return@mapNotNull null
            if (day < 19_700_101 || day > 99_991_231) return@mapNotNull null
            DayStat(
                day = day,
                meters = p[1].toDoubleOrNull() ?: return@mapNotNull null,
                movingMs = p[2].toLongOrNull() ?: return@mapNotNull null,
                maxKmh = p[3].toFloatOrNull() ?: 0f,
                driveMs = p.getOrNull(4)?.toLongOrNull() ?: 0L,
            )
        }.toList()
    }
}
