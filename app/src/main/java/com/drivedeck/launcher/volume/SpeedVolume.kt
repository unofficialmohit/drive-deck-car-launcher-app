package com.drivedeck.launcher.volume

import android.content.Context
import android.media.AudioManager
import android.os.SystemClock
import com.drivedeck.launcher.settings.Settings

/**
 * Speed-based volume. Two ways, chosen automatically:
 *
 *  1. Normal units: step STREAM_MUSIC (flags 0, no popup).
 *  2. Units whose firmware pins STREAM_MUSIC (we set it, it snaps back,
 *     e.g. Topway keeps it at 14 and drives the amplifier itself): leave the
 *     stream alone and add the boost as LoudnessEnhancer gain on DriveDeck's
 *     own player and on the head unit's Bluetooth-music audio session.
 */
class SpeedVolume(context: Context) {

    private val audio = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val logic = SpeedVolumeLogic()
    private val gain = BoostGain()
    private val topway = TopwayVolume(context)

    init {
        // Undo a boost left behind by a crash or power-off while driving fast.
        if (topway.applied > 0) topway.setBoost(0)
    }

    /** True once the stream was seen snapping back after we changed it. */
    var pinned = false
        private set

    // Pinned-stream detection
    private var written: Int? = null
    private var valueBeforeWrite = 0
    private var writtenAtMs = 0L

    // Software mode keeps its own "volume" so the logic never fights the firmware.
    private var virtualVolume = 0

    /** Audio sessions to boost in software mode (local player, Bluetooth music). */
    var sessions: Set<Int> = emptySet()

    /** Steps currently added (for the "+2" badge); 0 when off or idle. */
    val boost: Int get() = logic.effectiveBoost

    /** @return true if the boost shown to the user changed. */
    fun update(speedKmh: Float?, settings: Settings): Boolean {
        val before = logic.effectiveBoost
        val now = SystemClock.elapsedRealtime()
        try {
            if (pinned) {
                val t = logic.update(
                    now, speedKmh, virtualVolume, SpeedVolumeLogic.MAX_BOOST,
                    settings.speedVolume, settings.sensitivity, settings.maxBoost,
                )
                if (t != null) virtualVolume = t
                val b = if (settings.speedVolume) logic.effectiveBoost else 0
                if (topway.available) {
                    // Raise the unit's real volume (the number the user sees).
                    topway.setBoost(b)
                } else {
                    gain.apply(b, sessions)
                }
            } else {
                val real = audio.getStreamVolume(AudioManager.STREAM_MUSIC)
                if (detectPinned(real, now)) return logic.effectiveBoost != before
                val t = logic.update(
                    now, speedKmh, real, audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC),
                    settings.speedVolume, settings.sensitivity, settings.maxBoost,
                )
                if (t != null) {
                    valueBeforeWrite = real
                    written = t
                    writtenAtMs = now
                    audio.setStreamVolume(AudioManager.STREAM_MUSIC, t, 0)
                }
            }
        } catch (e: Exception) {
            // Do Not Disturb or a locked-down unit: nothing we can do this tick.
        }
        if (com.drivedeck.launcher.BuildConfig.DEBUG) {
            android.util.Log.d("DriveDeckVol", "speed=$speedKmh pinned=$pinned boost=${logic.effectiveBoost} " +
                "stream=${audio.getStreamVolume(AudioManager.STREAM_MUSIC)} sessions=$sessions topwayUps=${topway.applied}")
        }
        return logic.effectiveBoost != before
    }

    /** Our last write was undone by the firmware within a second → switch to software gain. */
    private fun detectPinned(real: Int, now: Long): Boolean {
        val w = written ?: return false
        if (now - writtenAtMs < PIN_CHECK_MS) return false
        written = null
        if (w != valueBeforeWrite && real == valueBeforeWrite) {
            pinned = true
            logic.reset()
            virtualVolume = 0
            return true
        }
        return false
    }

    fun release() {
        topway.setBoost(0)
        gain.release()
    }

    private companion object {
        const val PIN_CHECK_MS = 800L
    }
}
