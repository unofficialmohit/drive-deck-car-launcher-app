package com.drivedeck.launcher.drive

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SpeedEstimatorTest {

    @Test fun noFixShowsDashes() {
        val e = SpeedEstimator()
        assertNull(e.speedKmh(0))
        assertEquals(GpsStatus.SEARCHING, e.status(0))
    }

    @Test fun firstDopplerFixIsUsedDirectly() {
        val e = SpeedEstimator()
        e.onFix(1_000, 0.0, 0.0, speedMps = 10f, bearingDeg = 90f, accuracyM = 5f)
        assertEquals(36f, e.speedKmh(1_000)!!, 0.01f)
        assertEquals(GpsStatus.FIXED, e.status(1_000))
    }

    @Test fun dopplerSmoothingIsLight() {
        val e = SpeedEstimator()
        e.onFix(1_000, 0.0, 0.0, 0f, null, 5f)
        e.onFix(2_000, 0.0, 0.0, 100f / 3.6f, null, 5f) // raw 100 km/h
        assertEquals(80f, e.speedKmh(2_000)!!, 0.01f) // alpha 0.8: keeps up within ~1 s
    }

    @Test fun jitterBelow2KmhShowsZero() {
        val e = SpeedEstimator()
        e.onFix(1_000, 0.0, 0.0, 1.5f / 3.6f, null, 5f)
        assertEquals(0f, e.speedKmh(1_000)!!, 0f)
    }

    @Test fun tunnelHoldsLastSpeedThenDashes() {
        val e = SpeedEstimator()
        e.onFix(1_000, 0.0, 0.0, 20f, null, 5f) // 72 km/h
        assertEquals(GpsStatus.FIXED, e.status(3_999))
        assertFalse(e.isHeld(3_999))
        // 3 s without a fix: GPS lost, speed held (shown dimmed)
        assertEquals(GpsStatus.LOST, e.status(4_000))
        assertTrue(e.isHeld(4_000))
        assertEquals(72f, e.speedKmh(10_999)!!, 0.01f)
        // 10 s without a fix: "--"
        assertNull(e.speedKmh(11_000))
        assertFalse(e.isHeld(11_000))
    }

    @Test fun newFixAfterTunnelResumesLive() {
        val e = SpeedEstimator()
        e.onFix(1_000, 0.0, 0.0, 20f, null, 5f)
        e.onFix(8_000, 0.0, 0.0, 20f, null, 5f)
        assertFalse(e.isHeld(8_000))
        assertEquals(GpsStatus.FIXED, e.status(8_000))
    }

    @Test fun derivesSpeedFromDistanceWhenNoDoppler() {
        val e = SpeedEstimator()
        // ~0.0001° latitude ≈ 11.1 m per second ≈ 40 km/h
        e.onFix(1_000, 0.0, 0.0, null, null, 3f)
        e.onFix(2_000, 0.0001, 0.0, null, null, 3f)
        assertEquals(40f, e.speedKmh(2_000)!!, 0.5f)
    }

    @Test fun parkedDriftWithinAccuracyIsZero() {
        val e = SpeedEstimator()
        e.onFix(1_000, 0.0, 0.0, null, null, 20f)
        e.onFix(2_000, 0.00005, 0.0, null, null, 20f) // 5.5 m drift, 20 m accuracy
        assertEquals(0f, e.speedKmh(2_000)!!, 0f)
    }

    @Test fun bearingIgnoredWhenStill() {
        val e = SpeedEstimator()
        e.onFix(1_000, 0.0, 0.0, 0f, 123f, 5f)
        assertNull(e.bearing(1_000))
        e.onFix(2_000, 0.0, 0.0, 20f, 45f, 5f)
        assertEquals(45f, e.bearing(2_000)!!, 0.01f)
    }

    @Test fun poorFixLowSpeedIsParked() {
        val e = SpeedEstimator()
        // Indoors: ±33 m, receiver reports 4 km/h of jitter → 0
        e.onFix(1_000, 0.0, 0.0, 4f / 3.6f, null, 33f)
        e.onFix(2_000, 0.0, 0.0, 5f / 3.6f, null, 33f)
        assertEquals(0f, e.speedKmh(2_000)!!, 0f)
        // Same poor accuracy but really moving (30 km/h) → trusted
        val m = SpeedEstimator()
        m.onFix(1_000, 0.0, 0.0, 30f / 3.6f, null, 33f)
        assertEquals(30f, m.speedKmh(1_000)!!, 0.01f)
    }

    @Test fun compassLabels() {
        assertEquals("N", SpeedEstimator.compass(0f))
        assertEquals("N", SpeedEstimator.compass(350f))
        assertEquals("NE", SpeedEstimator.compass(45f))
        assertEquals("S", SpeedEstimator.compass(181f))
        assertEquals("NW", SpeedEstimator.compass(-45f))
    }
}
