package com.drivedeck.launcher.sound

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.sin

/**
 * A clear two-note chime (like a gentle bell), synthesised once in code: no
 * sound files in the APK. Uses navigation-guidance audio (STREAM_MUSIC, or
 * STREAM_ALARM if media is muted) at native 44.1 kHz stereo so head units
 * don't attenuate it down to system key-click volume (-25 dB).
 */
class Chime(context: Context) {
    private val rate = 44_100
    private val track: AudioTrack

    init {
        // E5 then C5 (a falling major third), each fading out like a struck bell.
        val notes = listOf(659.25 to 0.0, 523.25 to 0.22)
        val frames = (rate * 1.1).toInt()
        val buf = FloatArray(frames)
        for ((freq, start) in notes) {
            val s0 = (start * rate).toInt()
            for (i in s0 until frames) {
                val t = (i - s0).toDouble() / rate
                val attack = (t / 0.012).coerceAtMost(1.0) // no click
                val env = attack * exp(-t * 4.2) // bell-like decay
                buf[i] += (env * (sin(2 * PI * freq * t) +
                    0.30 * sin(4 * PI * freq * t) +
                    0.12 * sin(6 * PI * freq * t))).toFloat()
            }
        }
        val peak = buf.maxOf { abs(it) }.coerceAtLeast(1e-6f)
        val scale = 0.90f / peak * Short.MAX_VALUE
        val samples = ShortArray(frames * 2)
        for (i in 0 until frames) {
            val s = (buf[i] * scale).toInt().coerceIn(-32767, 32767).toShort()
            samples[i * 2] = s
            samples[i * 2 + 1] = s
        }
        val am = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
        val mediaMuted = am?.getStreamVolume(AudioManager.STREAM_MUSIC) == 0
        val usage = if (mediaMuted) {
            AudioAttributes.USAGE_ALARM
        } else {
            AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE
        }
        track = AudioTrack(
            AudioAttributes.Builder()
                .setUsage(usage)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                .build(),
            AudioFormat.Builder()
                .setSampleRate(rate)
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
                .build(),
            samples.size * 2,
            AudioTrack.MODE_STATIC,
            AudioManager.AUDIO_SESSION_ID_GENERATE,
        )
        track.write(samples, 0, samples.size)
        track.setVolume(1.0f)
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
