package com.drivedeck.launcher.sound

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.sin

/**
 * A soft two-note chime (like a gentle bell), synthesised once in code: no
 * sound files in the APK. Sine tones with a smooth attack and slow decay, at
 * moderate volume, so a repeated warning stays calm instead of shrill.
 */
class Chime {
    private val rate = 22_050
    private val track: AudioTrack
    private val samples: ShortArray

    init {
        // E5 then C5 (a falling major third), each fading out like a struck bell.
        val notes = listOf(659.25 to 0.0, 523.25 to 0.22)
        val len = (rate * 1.1).toInt()
        val buf = FloatArray(len)
        for ((freq, start) in notes) {
            val s0 = (start * rate).toInt()
            for (i in s0 until len) {
                val t = (i - s0).toDouble() / rate
                val attack = (t / 0.012).coerceAtMost(1.0)          // no click
                val env = attack * exp(-t * 4.5)                       // bell-like decay
                // Fundamental + a quiet octave for warmth.
                buf[i] += (env * (sin(2 * PI * freq * t) + 0.18 * sin(4 * PI * freq * t))).toFloat()
            }
        }
        samples = ShortArray(len) { (buf[it] * 0.32f * Short.MAX_VALUE).toInt().coerceIn(-32767, 32767).toShort() }
        track = AudioTrack(
            AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_ASSISTANCE_SONIFICATION)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                .build(),
            AudioFormat.Builder()
                .setSampleRate(rate)
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                .build(),
            samples.size * 2, AudioTrack.MODE_STATIC, android.media.AudioManager.AUDIO_SESSION_ID_GENERATE,
        )
        track.write(samples, 0, samples.size)
    }

    fun play() {
        if (com.drivedeck.launcher.BuildConfig.DEBUG) android.util.Log.d("DriveDeckLimit", "chime")
        runCatching {
            track.stop()
            track.reloadStaticData()
            track.play()
        }
    }

    fun release() = runCatching { track.release() }
}
