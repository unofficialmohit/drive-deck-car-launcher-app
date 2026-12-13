package com.drivedeck.devicecontrol.protocol

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.projection.MediaProjection
import android.os.Build

/**
 * Captures this device's own app-audio playback (not the mic) via
 * [MediaProjection], tied to the same projection token the screen capture
 * uses. Sent over the wire as raw PCM-16 — no encoder, since LAN bandwidth
 * for audio alone is trivial and this avoids an extra A/V-sync problem.
 * Requires API 29+ and the RECORD_AUDIO permission; callers on lower API
 * levels or without the permission should skip audio entirely and keep the
 * video-only session going.
 */
class AudioCapture(private val projection: MediaProjection) {
    val sampleRate = 48000
    val channelCount = 2
    private var record: AudioRecord? = null
    private var thread: Thread? = null
    @Volatile private var stopped = false

    fun start(onChunk: (ByteArray, Int) -> Unit, onFailure: (Throwable) -> Unit) {
        if (Build.VERSION.SDK_INT < 29) { onFailure(UnsupportedOperationException("needs API 29+")); return }
        val config = android.media.AudioPlaybackCaptureConfiguration.Builder(projection)
            .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
            .addMatchingUsage(AudioAttributes.USAGE_GAME)
            .addMatchingUsage(AudioAttributes.USAGE_UNKNOWN)
            .build()
        val format = AudioFormat.Builder()
            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
            .setSampleRate(sampleRate)
            .setChannelMask(AudioFormat.CHANNEL_IN_STEREO)
            .build()
        val minBuf = AudioRecord.getMinBufferSize(sampleRate, AudioFormat.CHANNEL_IN_STEREO, AudioFormat.ENCODING_PCM_16BIT)
            .coerceAtLeast(4096)
        val rec = try {
            AudioRecord.Builder()
                .setAudioFormat(format)
                .setBufferSizeInBytes(minBuf * 2)
                .setAudioPlaybackCaptureConfig(config)
                .build()
        } catch (e: Exception) {
            onFailure(e)
            return
        }
        record = rec
        rec.startRecording()
        thread = Thread({
            val buf = ByteArray(minBuf)
            try {
                while (!stopped) {
                    val n = rec.read(buf, 0, buf.size)
                    if (n > 0) onChunk(buf, n)
                }
            } catch (e: Exception) {
                if (!stopped) onFailure(e)
            }
        }, "device-control-audio-capture").apply { isDaemon = true; start() }
    }

    fun stop() {
        stopped = true
        runCatching { record?.stop() }
        runCatching { record?.release() }
    }
}

/** Plays back a raw PCM-16 stream fed in via [feed], as sent by [AudioCapture]. */
class AudioPlayer(sampleRate: Int, channelCount: Int) {
    private val channelConfig = if (channelCount >= 2) AudioFormat.CHANNEL_OUT_STEREO else AudioFormat.CHANNEL_OUT_MONO
    private val track: AudioTrack = run {
        val minBuf = AudioTrack.getMinBufferSize(sampleRate, channelConfig, AudioFormat.ENCODING_PCM_16BIT).coerceAtLeast(4096)
        AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build(),
            )
            .setAudioFormat(
                AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT).setSampleRate(sampleRate).setChannelMask(channelConfig).build(),
            )
            .setBufferSizeInBytes(minBuf * 2)
            .setTransferMode(AudioTrack.MODE_STREAM)
            .build()
    }

    fun start() = track.play()
    fun feed(data: ByteArray) { runCatching { track.write(data, 0, data.size) } }
    fun stop() {
        runCatching { track.stop() }
        runCatching { track.release() }
    }
}
