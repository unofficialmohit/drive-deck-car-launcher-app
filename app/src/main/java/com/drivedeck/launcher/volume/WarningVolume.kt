package com.drivedeck.launcher.volume

import android.content.Context
import android.media.AudioManager
import android.os.Handler
import android.os.Looper

/**
 * Makes the speed-limit warning audible when the music is turned right down:
 * raises the volume to a floor just for the chime, then puts it back (only if
 * nobody touched the volume in the meantime). Never lowers anything.
 *
 * Topway units: the real volume is the MCU's 0–40 ([TopwayMcu]); others:
 * STREAM_MUSIC (the chime plays as navigation guidance, which follows it).
 */
class WarningVolume(context: Context) {
    private val audio = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val handler = Handler(Looper.getMainLooper())
    private var restore: Runnable? = null

    init {
        // Learn the MCU volume early, so the first warning doesn't wait for it.
        if (TopwayMcu.available) TopwayMcu.requestVolume()
    }

    /** Runs [play] at an audible volume. */
    fun play(play: () -> Unit) {
        restore?.let { handler.removeCallbacks(it); it.run() }
        if (TopwayMcu.available) {
            TopwayMcu.requestVolume() // fresh value for next time (the knob may have moved)
            val before = TopwayMcu.volume
            if (before != null && !TopwayMcu.muted && before < TOPWAY_FLOOR) {
                TopwayMcu.setVolume(TOPWAY_FLOOR)
                schedule { if (TopwayMcu.volume == TOPWAY_FLOOR) TopwayMcu.setVolume(before) }
            }
        } else {
            val max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
            val before = audio.getStreamVolume(AudioManager.STREAM_MUSIC)
            val floor = (max * STREAM_FLOOR).toInt().coerceAtLeast(1)
            if (before in 1 until floor) {
                runCatching { audio.setStreamVolume(AudioManager.STREAM_MUSIC, floor, 0) }
                schedule {
                    if (audio.getStreamVolume(AudioManager.STREAM_MUSIC) == floor) {
                        runCatching { audio.setStreamVolume(AudioManager.STREAM_MUSIC, before, 0) }
                    }
                }
            }
        }
        play()
    }

    private fun schedule(block: () -> Unit) {
        val r = object : Runnable {
            override fun run() {
                if (restore === this) restore = null
                block()
            }
        }
        restore = r
        handler.postDelayed(r, CHIME_MS)
    }

    fun release() {
        restore?.let { handler.removeCallbacks(it); it.run() }
    }

    private companion object {
        /** MCU volume (of 40) the warning is played at, at least. */
        const val TOPWAY_FLOOR = 15
        /** Same for STREAM_MUSIC, as a fraction of its maximum. */
        const val STREAM_FLOOR = 0.4f
        /** Chime length plus a little tail. */
        const val CHIME_MS = 1_300L
    }
}
