package com.drivedeck.launcher.volume

import android.media.audiofx.LoudnessEnhancer
import android.os.SystemClock

/**
 * Speed boost as gain inside the audio stream (LoudnessEnhancer), for head
 * units whose firmware pins Android's music volume (e.g. Topway: the real
 * volume lives in the amplifier MCU and STREAM_MUSIC is forced back to 14).
 * LoudnessEnhancer has a built-in limiter, so the boost never clips.
 */
class BoostGain {
    private val effects = HashMap<Int, LoudnessEnhancer>()
    private val failedAt = HashMap<Int, Long>()

    /** @param steps boost steps (0 = off) @param sessionIds audio sessions to boost */
    fun apply(steps: Int, sessionIds: Set<Int>) {
        val mB = (steps.coerceAtLeast(0) * MB_PER_STEP)
        // Sessions that went away (player recreated, Bluetooth stopped).
        val gone = effects.keys - sessionIds
        for (id in gone) effects.remove(id)?.let { runCatching { it.release() } }
        for (id in sessionIds) {
            if (id <= 0) continue
            val fx = effects[id] ?: create(id) ?: continue
            try {
                fx.setTargetGain(mB)
                fx.enabled = mB > 0
                if (com.drivedeck.launcher.BuildConfig.DEBUG) android.util.Log.d("DriveDeckVol", "gain session=$id ${mB}mB enabled=${fx.enabled}")
            } catch (e: Exception) {
                effects.remove(id)
                runCatching { fx.release() }
            }
        }
    }

    private fun create(id: Int): LoudnessEnhancer? {
        val last = failedAt[id]
        if (last != null && SystemClock.elapsedRealtime() - last < RETRY_MS) return null
        return try {
            LoudnessEnhancer(id).also { effects[id] = it; failedAt.remove(id) }
        } catch (e: Throwable) {
            if (com.drivedeck.launcher.BuildConfig.DEBUG) android.util.Log.d("DriveDeckVol", "LoudnessEnhancer($id) failed: $e")
            failedAt[id] = SystemClock.elapsedRealtime()
            null
        }
    }

    fun release() {
        for (fx in effects.values) runCatching { fx.release() }
        effects.clear()
    }

    companion object {
        /** 2 dB per boost step: +6 steps = +12 dB. */
        const val MB_PER_STEP = 200
        private const val RETRY_MS = 30_000L
    }
}
