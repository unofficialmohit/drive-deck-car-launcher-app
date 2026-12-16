// Adapted from MiracastReceiver (MIT, weekdayjast) and castku (MIT, yoelkh).
package com.drivedeck.plugin.castscreen.miracast

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.util.Log
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.TimeUnit

/**
 * Miracast audio: AAC (ADTS frames, decoded with MediaCodec) or LPCM (4-byte 0xA0 header +
 * 16-bit big-endian samples) into an AudioTrack, "play on arrival" like the video. A small
 * queue absorbs network bursts; if the backlog (by PTS) grows past [MAX_BACKLOG_US] the
 * oldest audio is skipped so the sound stays in step with the picture.
 * Codec and track live only on the playback thread.
 */
internal class AudioPlayer {
    private class Pes(val codec: TsDemuxer.AudioCodec, val data: ByteArray, val ptsUs: Long)

    private val queue = ArrayBlockingQueue<Pes>(48)
    @Volatile private var running = false
    @Volatile private var released = false
    @Volatile private var resync = false
    private var thread: Thread? = null

    // Playback thread only.
    private var codec: MediaCodec? = null
    private var codecConfig = 0
    private var track: AudioTrack? = null
    private var trackRate = 0
    private var trackChannels = 0
    private val adts = ByteArrayOutputStream(16 * 1024)

    /** Demux thread: queue only. */
    fun onPes(type: TsDemuxer.AudioCodec, data: ByteArray, ptsUs: Long) {
        if (released) return
        if (!running) start()
        val item = Pes(type, data, ptsUs)
        if (!queue.offer(item)) {
            queue.poll()
            queue.offer(item)
            resync = true
        }
    }

    fun onLoss() { resync = true }

    @Synchronized private fun start() {
        if (running || released) return
        running = true
        thread = Thread(::loop, "MiracastAudio").apply { priority = Thread.MAX_PRIORITY - 1; start() }
    }

    @Synchronized fun release() {
        released = true
        running = false
        thread?.interrupt()
        thread = null
        queue.clear()
    }

    private fun loop() {
        try {
            while (running) {
                var item = try { queue.poll(200, TimeUnit.MILLISECONDS) } catch (_: InterruptedException) { null } ?: continue
                val skip = dropCount(listOf(item.ptsUs) + queue.map { it.ptsUs })
                if (skip > 0) {
                    repeat(skip) { queue.poll()?.let { item = it } }
                    resync = true
                }
                try {
                    when (item.codec) {
                        TsDemuxer.AudioCodec.AAC_ADTS -> aac(item.data)
                        TsDemuxer.AudioCodec.LPCM -> lpcm(item.data)
                    }
                } catch (e: Exception) {
                    if (running) Log.w(TAG, "audio decode error: $e")
                    releaseCodec()
                    releaseTrack()
                }
            }
        } finally {
            releaseCodec()
            releaseTrack()
        }
    }

    // ---- AAC ----

    private fun aac(data: ByteArray) {
        if (resync) { resync = false; adts.reset() }
        adts.write(data)
        val buf = adts.toByteArray()
        var pos = 0
        while (pos + 7 <= buf.size) {
            if ((buf[pos].toInt() and 0xFF) != 0xFF || (buf[pos + 1].toInt() and 0xF0) != 0xF0) { pos++; continue }
            val b1 = buf[pos + 1].toInt() and 0xFF
            val b2 = buf[pos + 2].toInt() and 0xFF
            val b3 = buf[pos + 3].toInt() and 0xFF
            val b4 = buf[pos + 4].toInt() and 0xFF
            val b5 = buf[pos + 5].toInt() and 0xFF
            val header = if ((b1 and 0x01) != 0) 7 else 9
            val objectType = ((b2 shr 6) and 0x03) + 1
            val srIndex = (b2 shr 2) and 0x0F
            val channelConfig = ((b2 and 0x01) shl 2) or ((b3 shr 6) and 0x03)
            val frameLength = ((b3 and 0x03) shl 11) or (b4 shl 3) or ((b5 shr 5) and 0x07)
            if (srIndex >= RATES.size || channelConfig == 0 || frameLength <= header) { pos++; continue }
            if (pos + frameLength > buf.size) break
            ensureAac(objectType, srIndex, channelConfig)
            decodeAac(buf, pos + header, frameLength - header)
            pos += frameLength
        }
        adts.reset()
        if (pos < buf.size) adts.write(buf, pos, buf.size - pos)
    }

    private fun ensureAac(objectType: Int, srIndex: Int, channelConfig: Int) {
        val asc = (objectType shl 11) or (srIndex shl 7) or (channelConfig shl 3)
        if (codec != null && asc == codecConfig) return
        releaseCodec()
        val rate = RATES[srIndex]
        val channels = if (channelConfig == 7) 8 else channelConfig
        val format = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, rate, channels).apply {
            if (objectType == 2) setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
            setByteBuffer("csd-0", ByteBuffer.wrap(byteArrayOf((asc shr 8).toByte(), asc.toByte())))
        }
        codec = MediaCodec.createDecoderByType(MediaFormat.MIMETYPE_AUDIO_AAC).apply { configure(format, null, null, 0); start() }
        codecConfig = asc
        ensureTrack(rate, channels)
    }

    private fun decodeAac(buf: ByteArray, offset: Int, length: Int) {
        val mc = codec ?: return
        val started = System.nanoTime()
        while (running) {
            val index = mc.dequeueInputBuffer(10_000)
            if (index >= 0) {
                val input = mc.getInputBuffer(index) ?: return
                input.clear()
                input.put(buf, offset, length)
                mc.queueInputBuffer(index, 0, length, 0, 0)
            }
            drainAac(mc)
            if (index >= 0) return
            if (System.nanoTime() - started > 300_000_000L) { resync = true; return }
        }
    }

    private fun drainAac(mc: MediaCodec) {
        val info = MediaCodec.BufferInfo()
        while (true) {
            val index = mc.dequeueOutputBuffer(info, 0)
            when {
                index >= 0 -> {
                    val out = mc.getOutputBuffer(index)
                    val pcm = ByteArray(info.size)
                    if (out != null) { out.position(info.offset); out.get(pcm) }
                    mc.releaseOutputBuffer(index, false)
                    write(pcm, pcm.size)
                }
                index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                    val f = mc.outputFormat
                    ensureTrack(f.getInteger(MediaFormat.KEY_SAMPLE_RATE), f.getInteger(MediaFormat.KEY_CHANNEL_COUNT))
                }
                index == MediaCodec.INFO_TRY_AGAIN_LATER -> return
            }
        }
    }

    // ---- LPCM ----

    private fun lpcm(data: ByteArray) {
        var offset = 0
        var rate = 48000
        var channels = 2
        if (data.size >= 4 && (data[0].toInt() and 0xFF) == 0xA0) {
            val info = data[3].toInt() and 0xFF
            rate = if (((info shr 3) and 0x07) == 1) 44100 else 48000
            channels = if ((info and 0x07) == 0) 1 else 2
            offset = 4
        }
        val length = (data.size - offset) and 1.inv()
        if (length <= 0) return
        val pcm = ByteArray(length)
        var i = 0
        while (i < length) { // big-endian → little-endian
            pcm[i] = data[offset + i + 1]
            pcm[i + 1] = data[offset + i]
            i += 2
        }
        ensureTrack(rate, channels)
        write(pcm, length)
    }

    // ---- AudioTrack ----

    private fun ensureTrack(rate: Int, channels: Int) {
        if (track != null && rate == trackRate && channels == trackChannels) return
        releaseTrack()
        val mask = if (channels >= 2) AudioFormat.CHANNEL_OUT_STEREO else AudioFormat.CHANNEL_OUT_MONO
        val minBuf = AudioTrack.getMinBufferSize(rate, mask, AudioFormat.ENCODING_PCM_16BIT).coerceAtLeast(2048)
        track = AudioTrack.Builder()
            .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MOVIE).build())
            .setAudioFormat(AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT).setSampleRate(rate).setChannelMask(mask).build())
            // Just enough for the hardware not to underrun: more buffer = sound behind the picture.
            .setBufferSizeInBytes(minBuf * 3 / 2)
            .setTransferMode(AudioTrack.MODE_STREAM)
            .build()
            .also { it.play() }
        trackRate = rate
        trackChannels = channels
    }

    private fun write(pcm: ByteArray, length: Int) {
        val t = track ?: return
        var offset = 0
        while (offset < length && running) {
            val n = t.write(pcm, offset, length - offset, AudioTrack.WRITE_BLOCKING)
            check(n > 0) { "AudioTrack.write $n" }
            offset += n
        }
    }

    private fun releaseCodec() {
        runCatching { codec?.stop() }
        runCatching { codec?.release() }
        codec = null
        codecConfig = 0
    }

    private fun releaseTrack() {
        runCatching { track?.pause(); track?.flush() }
        runCatching { track?.stop() }
        runCatching { track?.release() }
        track = null
        trackRate = 0
        trackChannels = 0
    }

    private companion object {
        const val TAG = "CastScreen/Miracast"
        const val MAX_BACKLOG_US = 250_000L
        const val KEEP_US = 80_000L
        val RATES = intArrayOf(96000, 88200, 64000, 48000, 44100, 32000, 24000, 22050, 16000, 12000, 11025, 8000, 7350)

        /** How many queued PES to skip: only when the PTS span (not the count) shows a real backlog. */
        fun dropCount(pts: List<Long>): Int {
            if (pts.size < 2 || pts.any { it <= 0 } || pts.zipWithNext().any { (a, b) -> b < a }) return 0
            val latest = pts.last()
            if (latest - pts.first() <= MAX_BACKLOG_US) return 0
            return pts.indexOfFirst { latest - it <= KEEP_US }.coerceAtLeast(0)
        }
    }
}
