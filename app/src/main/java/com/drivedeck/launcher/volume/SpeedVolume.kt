package com.drivedeck.launcher.volume

import android.content.Context
import android.media.AudioManager
import android.os.SystemClock
import com.drivedeck.launcher.settings.Settings

/**
 * Applies [SpeedVolumeLogic] to STREAM_MUSIC. Flags = 0 → no system volume
 * popup over the driver's screen. Owned by DriveService.
 *
 * Note: some head units route volume through their own amplifier chip and
 * ignore Android's stream volume; on those this feature has no audible effect.
 */
class SpeedVolume(context: Context) {

    private val audio = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val logic = SpeedVolumeLogic()

    /** Steps currently added (for the "+2" badge); 0 when off or idle. */
    val boost: Int get() = logic.effectiveBoost

    /** @return true if the boost shown to the user changed. */
    fun update(speedKmh: Float?, settings: Settings): Boolean {
        val before = logic.effectiveBoost
        val target = try {
            logic.update(
                nowMs = SystemClock.elapsedRealtime(),
                speedKmh = speedKmh,
                currentVolume = audio.getStreamVolume(AudioManager.STREAM_MUSIC),
                maxVolume = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC),
                enabled = settings.speedVolume,
                sensitivity = settings.sensitivity,
                maxBoost = settings.maxBoost,
            )
        } catch (e: Exception) {
            null
        }
        if (target != null) {
            try {
                audio.setStreamVolume(AudioManager.STREAM_MUSIC, target, 0)
            } catch (e: SecurityException) {
                // Do Not Disturb or a locked-down head unit: nothing we can do.
            }
        }
        return logic.effectiveBoost != before
    }
}
