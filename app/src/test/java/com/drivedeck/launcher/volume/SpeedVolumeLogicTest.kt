package com.drivedeck.launcher.volume

import com.drivedeck.launcher.volume.SpeedVolumeLogic.Sensitivity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SpeedVolumeLogicTest {

    private val max = 15

    /** Tiny simulated audio stream: applies whatever the logic returns. */
    private class Stream(var volume: Int)

    private fun SpeedVolumeLogic.tick(
        t: Long,
        speed: Float?,
        stream: Stream,
        enabled: Boolean = true,
        sens: Sensitivity = Sensitivity.MEDIUM,
        maxBoost: Int = 3,
        maxVol: Int = 15,
    ): Int? {
        val r = update(t, speed, stream.volume, maxVol, enabled, sens, maxBoost)
        if (r != null) stream.volume = r
        return r
    }

    /** Drives at [speed] from t0 for [seconds], one tick per second. */
    private fun SpeedVolumeLogic.drive(t0: Long, seconds: Int, speed: Float?, s: Stream, sens: Sensitivity = Sensitivity.MEDIUM, maxBoost: Int = 3): Long {
        var t = t0
        repeat(seconds) {
            tick(t, speed, s, sens = sens, maxBoost = maxBoost)
            t += 1_000
        }
        return t
    }

    @Test fun firstTickAdoptsCurrentVolumeAsBase() {
        val l = SpeedVolumeLogic()
        val s = Stream(7)
        assertNull(l.tick(0, 0f, s))
        assertEquals(7, l.base)
        assertEquals(0, l.effectiveBoost)
    }

    @Test fun boostIsSpeedOverStep_medium() {
        val l = SpeedVolumeLogic()
        val s = Stream(7)
        l.drive(0, 20, 45f, s) // 45 / 20 = 2 steps
        assertEquals(9, s.volume)
        assertEquals(2, l.effectiveBoost)
    }

    @Test fun sensitivitySteps() {
        assertEquals(1, SpeedVolumeLogic().desiredBoost(45f, Sensitivity.LOW.stepKmh, 6))
        assertEquals(2, SpeedVolumeLogic().desiredBoost(45f, Sensitivity.MEDIUM.stepKmh, 6))
        assertEquals(3, SpeedVolumeLogic().desiredBoost(45f, Sensitivity.HIGH.stepKmh, 6))
    }

    @Test fun cappedByMaxBoost() {
        val l = SpeedVolumeLogic()
        val s = Stream(5)
        l.drive(0, 30, 150f, s, maxBoost = 2)
        assertEquals(7, s.volume)
    }

    @Test fun clampedToStreamMax() {
        val l = SpeedVolumeLogic()
        val s = Stream(14)
        l.drive(0, 30, 150f, s, maxBoost = 6)
        assertEquals(max, s.volume)
    }

    @Test fun atMostOneStepEveryTwoSeconds() {
        val l = SpeedVolumeLogic()
        val s = Stream(5)
        l.tick(0, 0f, s) // base
        l.tick(1_000, 100f, s) // +1 (first step allowed immediately)
        assertEquals(6, s.volume)
        l.tick(2_000, 100f, s) // 1 s later: no change
        assertEquals(6, s.volume)
        l.tick(3_000, 100f, s) // 2 s later: +1
        assertEquals(7, s.volume)
    }

    @Test fun hysteresisHoldsBoostNearBoundary() {
        val l = SpeedVolumeLogic()
        val s = Stream(5)
        var t = l.drive(0, 10, 41f, s) // 2 steps
        assertEquals(7, s.volume)
        t = l.drive(t, 10, 37f, s) // below 40 but within 5 km/h → hold
        assertEquals(7, s.volume)
        l.drive(t, 10, 34f, s) // more than 5 below → drop to 1
        assertEquals(6, s.volume)
    }

    @Test fun rampsDownSlowly() {
        val l = SpeedVolumeLogic()
        val s = Stream(5)
        var t = l.drive(0, 20, 80f, s) // +3
        assertEquals(8, s.volume)
        l.tick(t, 0f, s); t += 1_000
        assertEquals(7, s.volume) // first step down
        repeat(3) { l.tick(t, 0f, s); t += 1_000 }
        assertEquals(7, s.volume) // waits 4 s between down-steps
        l.tick(t, 0f, s)
        assertEquals(6, s.volume)
    }

    @Test fun manualKnobBecomesNewBase() {
        val l = SpeedVolumeLogic()
        val s = Stream(5)
        var t = l.drive(0, 20, 45f, s) // base 5 + 2 = 7
        assertEquals(7, s.volume)
        s.volume = 10 // driver turns it up
        assertNull(l.tick(t, 45f, s)); t += 1_000
        assertEquals(8, l.base) // 10 − 2
        t = l.drive(t, 10, 45f, s)
        assertEquals(10, s.volume) // not fought
        l.drive(t, 40, 0f, s)
        assertEquals(8, s.volume) // stopping returns to the NEW base
    }

    @Test fun noGpsHoldsCurrentBoost() {
        val l = SpeedVolumeLogic()
        val s = Stream(5)
        val t = l.drive(0, 20, 45f, s)
        l.drive(t, 20, null, s)
        assertEquals(7, s.volume)
    }

    @Test fun disablingReturnsToBase() {
        val l = SpeedVolumeLogic()
        val s = Stream(5)
        val t = l.drive(0, 20, 45f, s)
        assertEquals(7, s.volume)
        l.tick(t, 45f, s, enabled = false)
        assertEquals(5, s.volume)
        assertEquals(0, l.effectiveBoost)
    }

    @Test fun disablingAfterManualChangeKeepsDriversLevel() {
        val l = SpeedVolumeLogic()
        val s = Stream(5)
        val t = l.drive(0, 20, 45f, s)
        s.volume = 12 // driver set it, then turned the feature off before the next tick
        l.tick(t, 45f, s, enabled = false)
        assertEquals(12, s.volume)
    }
}
