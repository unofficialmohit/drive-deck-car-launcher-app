package com.drivedeck.launcher.volume

import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper

/**
 * Topway head units keep the real (user-visible, 0–40) volume in the MCU and
 * pin Android's STREAM_MUSIC at 14.
 *
 * Preferred path: the MCU channel ([TopwayMcu]), one volume step at a time, so
 * a boost level (3 steps) rises 1 → 2 → 3 instead of jumping.
 *
 * Fallback: com.tw.service's voice-assistant broadcast, where each
 * "volumeup"/"volumedown" moves 3 steps at once.
 *
 * Steps we applied are remembered (also in prefs, so a crash or reboot while
 * boosted is undone on the next start) and taken back the same way.
 */
class TopwayVolume(private val context: Context) {

    private val prefs = context.getSharedPreferences("topway_volume", Context.MODE_PRIVATE)
    private val handler = Handler(Looper.getMainLooper())

    val available: Boolean = try {
        context.packageManager.getPackageInfo(PKG, 0); true
    } catch (e: Exception) { false }

    /** Single MCU volume steps currently applied by us. */
    private var appliedSteps: Int = prefs.getInt(KEY_STEPS, 0) + prefs.getInt(KEY_APPLIED_OLD, 0) * STEPS_PER_LEVEL
    private var targetSteps = appliedSteps

    /** Boost levels currently applied (rounded up while stepping). */
    val applied: Int get() = (appliedSteps + STEPS_PER_LEVEL - 1) / STEPS_PER_LEVEL

    init {
        if (prefs.contains(KEY_APPLIED_OLD)) prefs.edit().remove(KEY_APPLIED_OLD).putInt(KEY_STEPS, appliedSteps).apply()
    }

    private val mcu: Boolean get() = TopwayMcu.available

    /**
     * One step up/down. Sets the level directly when the MCU has told us the
     * current volume (no key press, so no volume bar on most firmwares);
     * otherwise presses the volume key once.
     */
    private fun step(up: Boolean): Boolean {
        val v = TopwayMcu.volume
        return if (v != null) TopwayMcu.setVolume(v + if (up) 1 else -1) else TopwayMcu.pressVolume(up)
    }

    /** Move the volume so that [levels] boost levels are applied, one step at a time. */
    fun setBoost(levels: Int) {
        if (!available) return
        val target = levels.coerceAtLeast(0) * STEPS_PER_LEVEL
        if (target == targetSteps && (appliedSteps == target || mcu)) return // already there / on the way
        targetSteps = target
        handler.removeCallbacks(stepper)
        if (!mcu) {
            // No single-step channel: whole levels via the broadcast, as before.
            while (appliedSteps < targetSteps) { send(UP); appliedSteps += STEPS_PER_LEVEL }
            while (appliedSteps > targetSteps) { send(DOWN); appliedSteps -= STEPS_PER_LEVEL }
            save()
        } else {
            stepper.run()
        }
    }

    /** Undo everything now (service shutting down): no time for gentle steps. */
    fun resetNow() {
        if (!available) return
        handler.removeCallbacks(stepper)
        targetSteps = 0
        val m = mcu
        while (appliedSteps > 0) {
            if (m && step(up = false)) {
                appliedSteps--
            } else {
                send(DOWN)
                appliedSteps = (appliedSteps - STEPS_PER_LEVEL).coerceAtLeast(0)
            }
        }
        save()
    }

    private val stepper = object : Runnable {
        override fun run() {
            if (appliedSteps == targetSteps) return
            val up = appliedSteps < targetSteps
            val ok = mcu && step(up)
            if (ok) {
                appliedSteps += if (up) 1 else -1
            } else {
                // Channel failed mid-way: finish with whole levels.
                send(if (up) UP else DOWN)
                appliedSteps = if (up) appliedSteps + STEPS_PER_LEVEL else (appliedSteps - STEPS_PER_LEVEL).coerceAtLeast(0)
            }
            save()
            if (appliedSteps != targetSteps) handler.postDelayed(this, if (up) STEP_UP_MS else STEP_DOWN_MS)
        }
    }

    private fun save() = prefs.edit().putInt(KEY_STEPS, appliedSteps).apply()

    private fun send(type: String) {
        context.sendBroadcast(Intent(ACTION).setPackage(PKG).putExtra("type", type))
    }

    companion object {
        private const val PKG = "com.tw.service"
        private const val ACTION = "com.unisound.unicar.broadcast.action"
        private const val UP = "volumeup"
        private const val DOWN = "volumedown"
        /** One boost level = one "volumeup" broadcast = 3 MCU steps (keeps the old loudness). */
        private const val STEPS_PER_LEVEL = 3
        private const val STEP_UP_MS = 350L
        private const val STEP_DOWN_MS = 600L
        private const val KEY_APPLIED_OLD = "applied"
        private const val KEY_STEPS = "steps"
    }
}
