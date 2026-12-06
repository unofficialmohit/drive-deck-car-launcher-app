package com.drivedeck.launcher.drive

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TripStatsTest {

    @Test fun recorderCountsSpeedTimesTime() {
        val r = TripRecorder()
        assertNull(r.onFix(0, 72f, 5f)) // first fix only anchors
        val s = r.onFix(1_000, 72f, 5f)!! // 72 km/h = 20 m/s for 1 s
        assertEquals(20.0, s.meters, 0.001)
        assertEquals(1_000L, s.movingMs)
    }

    @Test fun recorderIgnoresParkedPoorAndGaps() {
        val r = TripRecorder()
        r.onFix(0, 50f, 5f)
        val stop = r.onFix(1_000, 1f, 5f)!!      // stopped at lights: no distance, still driving time
        assertEquals(0.0, stop.meters, 0.0)
        assertEquals(1_000L, stop.driveMs)
        assertEquals(0.0, r.onFix(2_000, 50f, 80f)!!.meters, 0.0) // poor fix: no distance
        assertNull(r.onFix(10_000, 50f, 5f))     // 8 s gap (tunnel): not guessed
        assertTrue(r.onFix(11_000, 50f, 5f) != null)
    }

    @Test fun drivingTimeStartsWithMovementAndPausesWhenParked() {
        val r = TripRecorder()
        r.onFix(0, 0f, 5f)
        assertNull(r.onFix(1_000, 0f, 5f)) // never moved yet: no driving time
        assertEquals(1_000L, r.onFix(2_000, 30f, 5f)!!.driveMs)
        var t = 2_000L
        var still = 0L
        while (t < 2_000L + TripRecorder.STOP_GRACE_MS + 10_000L) {
            t += 1_000
            still += r.onFix(t, 0f, 5f)?.driveMs ?: 0L
        }
        assertEquals(TripRecorder.STOP_GRACE_MS, still) // parked: stops after the grace period
    }

    @Test fun driveTimeRoundTrips() {
        val d = DayStat(20261206, 1000.0, 60_000L, 50f, driveMs = 90_000L)
        assertEquals(90_000L, TripBook.decode(TripBook.encode(listOf(d))).single().driveMs)
        assertEquals(0L, TripBook.decode("20261206\t1000.0\t60000\t50.0").single().driveMs)
    }

    @Test fun averageSpeedIsDistanceOverMovingTime() {
        val sum = TripSummary.of(
            listOf(
                DayStat(20261201, meters = 60_000.0, movingMs = 3_600_000L, maxKmh = 90f), // 60 km in 1 h
                DayStat(20261202, meters = 20_000.0, movingMs = 1_800_000L, maxKmh = 110f), // 20 km in 30 min
            ),
        )
        assertEquals(80_000.0, sum.meters, 0.01)
        assertEquals(53.33f, sum.avgKmh, 0.01f) // 80 km / 1.5 h
        assertEquals(110f, sum.maxKmh)
        assertEquals(2, sum.days)
    }

    @Test fun bookListsOnlyDatesWithData() {
        val b = TripBook(
            listOf(
                DayStat(20251230, 5_000.0, 600_000),
                DayStat(20261103, 8_000.0, 600_000),
                DayStat(20261205, 1_000.0, 60_000),
                DayStat(20261206, 2_000.0, 60_000),
                DayStat(20261207, 0.0, 0), // empty day: dropped
            ),
        )
        assertEquals(listOf(2026, 2025), b.years())
        assertEquals(listOf(11, 12), b.months(2026))
        assertEquals(listOf(5, 6), b.days(2026, 12))
        assertEquals(20261206, b.latestDay)
        val daily = b.dailyMeters(2026, 12, 31)
        assertEquals(1_000.0, daily[4], 0.01)
        assertEquals(0.0, daily[0], 0.01)
        assertEquals(3_000.0, b.monthlyMeters(2026)[11], 0.01)
        assertEquals(listOf(2025 to 5_000.0, 2026 to 11_000.0), b.yearlyMeters())
    }

    @Test fun addAccumulatesAndKeepsMax() {
        val b = TripBook()
        b.add(20261206, TripRecorder.Step(100.0, 1_000, 40f))
        b.add(20261206, TripRecorder.Step(50.0, 1_000, 60f))
        val d = b.day(20261206)!!
        assertEquals(150.0, d.meters, 0.01)
        assertEquals(2_000L, d.movingMs)
        assertEquals(60f, d.maxKmh)
    }

    @Test fun encodeDecodeRoundTripSkipsDamagedLines() {
        val stats = listOf(DayStat(20261206, 12_345.6, 987_654, 88.5f))
        val text = TripBook.encode(stats) + "garbage\n2026\tx\n"
        val back = TripBook.decode(text)
        assertEquals(1, back.size)
        assertEquals(20261206, back[0].day)
        assertEquals(12_345.6, back[0].meters, 0.05)
        assertEquals(987_654L, back[0].movingMs)
    }
}
