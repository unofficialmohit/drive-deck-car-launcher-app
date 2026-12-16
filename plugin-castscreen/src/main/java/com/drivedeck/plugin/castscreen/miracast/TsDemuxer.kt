// Adapted from MiracastReceiver (MIT, weekdayjast) and castku (MIT, yoelkh).
package com.drivedeck.plugin.castscreen.miracast

import android.util.Log
import java.io.ByteArrayOutputStream

/**
 * MPEG-2 transport stream demuxer for Wi-Fi Display: RTP payload type 33 carries
 * 188-byte TS packets. PAT → PMT → H.264 video PID (stream_type 0x1B) and an audio PID
 * (0x0F AAC / 0x83 LPCM). Video PES payloads are Annex B access units.
 *
 * Video PES usually have an unbounded length, so a frame normally ends only when the
 * next one starts (one frame of delay). Sources that set the RTP marker bit on the last
 * packet of each frame (Windows does) let us finish the frame at once: [onRtpMarker]
 * learns whether this stream's markers really line up with frame ends before trusting
 * them, and falls back if they stop doing so.
 */
internal class TsDemuxer(
    private val onAccessUnit: (data: ByteArray, ptsUs: Long) -> Unit,
    private val onVideoLoss: () -> Unit,
    private val onAudioPes: (codec: AudioCodec, data: ByteArray, ptsUs: Long) -> Unit,
    private val onAudioLoss: () -> Unit,
) {
    enum class AudioCodec { AAC_ADTS, LPCM }

    private var pmtPid = -1
    private var videoPid = -1
    private var audioPid = -1
    private var audioCodec = AudioCodec.AAC_ADTS

    private val videoPes = PesAssembler("video") { data, pts -> onAccessUnit(data, pts) }
    private val audioPes = PesAssembler("audio") { data, pts -> onAudioPes(audioCodec, data, pts) }

    // Marker-bit learning (video only).
    private var markersInPes = 0
    private var videoSinceMarker = false
    private var markerGood = 0
    private var markerTrusted = false
    /** In the RTP packet being fed, a new video frame started after an unfinished one. */
    private var frameSplitInPacket = false

    /** One RTP payload. */
    fun feed(data: ByteArray, offset: Int, length: Int) {
        frameSplitInPacket = false
        var pos = offset
        val end = offset + length
        while (pos + TS_PACKET_SIZE <= end) {
            if (data[pos] != SYNC_BYTE) { pos++; continue }
            handlePacket(data, pos)
            pos += TS_PACKET_SIZE
        }
    }

    /** The RTP packet just fed had its marker bit set. */
    fun onRtpMarker() {
        markersInPes++
        videoSinceMarker = false
        // A marker after a frame boundary inside the same packet belongs to the earlier frame.
        if (markerTrusted && !frameSplitInPacket) videoPes.flushIfUnbounded()
    }

    private fun handlePacket(data: ByteArray, start: Int) {
        val b1 = data[start + 1].toInt() and 0xFF
        val b2 = data[start + 2].toInt() and 0xFF
        val b3 = data[start + 3].toInt() and 0xFF
        if ((b1 and 0x80) != 0) return // transport_error_indicator
        val unitStart = (b1 and 0x40) != 0
        val pid = ((b1 and 0x1F) shl 8) or b2
        val adaptation = (b3 shr 4) and 0x03
        if (adaptation == 0 || adaptation == 2) return
        var payloadStart = start + 4
        if (adaptation == 3) payloadStart = start + 5 + (data[start + 4].toInt() and 0xFF)
        val payloadEnd = start + TS_PACKET_SIZE
        if (payloadStart >= payloadEnd) return
        val continuity = b3 and 0x0F

        when (pid) {
            0 -> parsePat(data, payloadStart, payloadEnd, unitStart)
            pmtPid -> parsePmt(data, payloadStart, payloadEnd, unitStart)
            videoPid -> {
                when (videoPes.checkContinuity(continuity)) {
                    Continuity.DUPLICATE -> return
                    Continuity.GAP -> onVideoLoss()
                    Continuity.OK -> Unit
                }
                if (unitStart) {
                    if (videoPes.isPending) frameSplitInPacket = true
                    learnMarker()
                }
                videoSinceMarker = true
                videoPes.onPacket(data, payloadStart, payloadEnd, unitStart)
            }
            audioPid -> {
                when (audioPes.checkContinuity(continuity)) {
                    Continuity.DUPLICATE -> return
                    Continuity.GAP -> onAudioLoss()
                    Continuity.OK -> Unit
                }
                audioPes.onPacket(data, payloadStart, payloadEnd, unitStart)
            }
        }
    }

    /** At each new video PES: did the previous one end with exactly one marker, on its last packet? */
    private fun learnMarker() {
        if (videoPes.started) {
            val clean = markersInPes == 1 && !videoSinceMarker
            if (markerTrusted) {
                if (markersInPes == 0) { markerTrusted = false; markerGood = 0; Log.i(TAG, "RTP markers stopped matching frames") }
            } else if (clean) {
                if (++markerGood >= 10) { markerTrusted = true; Log.i(TAG, "RTP markers end frames: low-latency framing on") }
            } else {
                markerGood = 0
            }
        }
        markersInPes = 0
    }

    private fun parsePat(data: ByteArray, start: Int, end: Int, unitStart: Boolean) {
        if (pmtPid >= 0) return
        var pos = start
        if (unitStart) pos += 1 + (data[pos].toInt() and 0xFF)
        if (pos + 12 > end || (data[pos].toInt() and 0xFF) != 0x00) return
        val sectionLength = ((data[pos + 1].toInt() and 0x0F) shl 8) or (data[pos + 2].toInt() and 0xFF)
        var entry = pos + 8
        val loopEnd = minOf(pos + 3 + sectionLength - 4, end)
        while (entry + 4 <= loopEnd) {
            val program = ((data[entry].toInt() and 0xFF) shl 8) or (data[entry + 1].toInt() and 0xFF)
            val pid = ((data[entry + 2].toInt() and 0x1F) shl 8) or (data[entry + 3].toInt() and 0xFF)
            if (program != 0) { pmtPid = pid; return }
            entry += 4
        }
    }

    private fun parsePmt(data: ByteArray, start: Int, end: Int, unitStart: Boolean) {
        if (videoPid >= 0) return
        var pos = start
        if (unitStart) pos += 1 + (data[pos].toInt() and 0xFF)
        if (pos + 12 > end || (data[pos].toInt() and 0xFF) != 0x02) return
        val sectionLength = ((data[pos + 1].toInt() and 0x0F) shl 8) or (data[pos + 2].toInt() and 0xFF)
        val programInfoLength = ((data[pos + 10].toInt() and 0x0F) shl 8) or (data[pos + 11].toInt() and 0xFF)
        var entry = pos + 12 + programInfoLength
        val loopEnd = minOf(pos + 3 + sectionLength - 4, end)
        while (entry + 5 <= loopEnd) {
            val type = data[entry].toInt() and 0xFF
            val pid = ((data[entry + 1].toInt() and 0x1F) shl 8) or (data[entry + 2].toInt() and 0xFF)
            val esInfo = ((data[entry + 3].toInt() and 0x0F) shl 8) or (data[entry + 4].toInt() and 0xFF)
            when (type) {
                STREAM_H264 -> if (videoPid < 0) videoPid = pid
                STREAM_AAC, STREAM_LPCM -> if (audioPid < 0) {
                    audioPid = pid
                    audioCodec = if (type == STREAM_LPCM) AudioCodec.LPCM else AudioCodec.AAC_ADTS
                }
            }
            entry += 5 + esInfo
        }
        Log.i(TAG, "TS: video pid $videoPid, audio pid $audioPid ($audioCodec)")
    }

    fun reset() {
        pmtPid = -1; videoPid = -1; audioPid = -1
        videoPes.reset(); audioPes.reset()
        markersInPes = 0; markerGood = 0; markerTrusted = false
    }

    /** A gap at the RTP level, found before the payloads after it. */
    fun onTransportLoss() {
        videoPes.reset()
        audioPes.reset()
        onVideoLoss()
        onAudioLoss()
    }

    private enum class Continuity { OK, DUPLICATE, GAP }

    private class PesAssembler(private val name: String, private val onUnit: (ByteArray, Long) -> Unit) {
        private val buffer = ByteArrayOutputStream(256 * 1024)
        private var pts = 0L
        private var pending = false
        private var expected = 0
        private var lastCc = -1
        /** A PES has begun since the last reset (for marker learning). */
        var started = false
            private set

        fun checkContinuity(cc: Int): Continuity {
            if (cc == lastCc) return Continuity.DUPLICATE
            val gap = lastCc >= 0 && cc != (lastCc + 1) % 16
            lastCc = cc
            if (!gap) return Continuity.OK
            discard()
            return Continuity.GAP
        }

        fun onPacket(data: ByteArray, start: Int, end: Int, unitStart: Boolean) {
            var pos = start
            if (unitStart) {
                flush()
                if (pos + 9 > end) return
                if (data[pos].toInt() != 0 || data[pos + 1].toInt() != 0 || (data[pos + 2].toInt() and 0xFF) != 1) return
                val packetLength = ((data[pos + 4].toInt() and 0xFF) shl 8) or (data[pos + 5].toInt() and 0xFF)
                val flags2 = data[pos + 7].toInt() and 0xFF
                val headerLength = data[pos + 8].toInt() and 0xFF
                if ((flags2 and 0x80) != 0 && pos + 14 <= end) pts = readPts(data, pos + 9)
                expected = if (packetLength > 0) packetLength - 3 - headerLength else 0
                pending = true
                started = true
                pos += 9 + headerLength
                if (pos >= end) return
            }
            if (!pending) return
            buffer.write(data, pos, end - pos)
            if (expected > 0 && buffer.size() >= expected) flush()
        }

        val isPending get() = pending

        fun flushIfUnbounded() { if (pending && expected == 0) flush() }

        private fun readPts(d: ByteArray, p: Int): Long {
            val b0 = d[p].toLong() and 0xFF
            val b1 = d[p + 1].toLong() and 0xFF
            val b2 = d[p + 2].toLong() and 0xFF
            val b3 = d[p + 3].toLong() and 0xFF
            val b4 = d[p + 4].toLong() and 0xFF
            val pts90k = ((b0 and 0x0E) shl 29) or (b1 shl 22) or ((b2 and 0xFE) shl 14) or (b3 shl 7) or ((b4 and 0xFE) shr 1)
            return pts90k * 1000 / 90
        }

        private fun flush() {
            if (!pending || buffer.size() == 0) { discard(); return }
            val unit = buffer.toByteArray()
            discard()
            onUnit(unit, pts)
        }

        private fun discard() { buffer.reset(); pending = false }

        fun reset() { lastCc = -1; started = false; discard() }
    }

    private companion object {
        const val TAG = "CastScreen/Miracast"
        const val TS_PACKET_SIZE = 188
        const val SYNC_BYTE = 0x47.toByte()
        const val STREAM_H264 = 0x1B
        const val STREAM_AAC = 0x0F
        const val STREAM_LPCM = 0x83
    }
}
