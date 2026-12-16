// Adapted from MiracastReceiver (MIT, weekdayjast) and castku (MIT, yoelkh).
package com.drivedeck.plugin.castscreen.miracast

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaFormat
import android.os.Build
import android.util.Log
import android.view.Surface
import java.nio.ByteBuffer

/**
 * Hardware H.264 decoder straight to a [Surface], tuned for latency: a `.lowlatency`
 * codec if the chip has one, KEY_LOW_LATENCY (API 30) and vendor low-latency keys
 * (dropped if the codec refuses them), realtime priority, every frame rendered as soon
 * as it's out. Input on the caller's thread; output on its own thread.
 */
internal class AvcDecoder private constructor(
    private val codec: MediaCodec,
    val name: String,
    private val onFirstFrame: () -> Unit,
    private val onSize: (Int, Int) -> Unit,
) {
    @Volatile var healthy = true
        private set
    @Volatile private var running = true
    private var firstFrameSent = false
    private val output = Thread({ drain() }, "MiracastVideoOut").apply { priority = Thread.MAX_PRIORITY }

    init { output.start() }

    /** 1 = queued, 0 = no input buffer within [timeoutUs], -1 = broken / too big (drop + resync). */
    fun queue(unit: ByteArray, ptsUs: Long, timeoutUs: Long): Int {
        if (!healthy) return -1
        return try {
            val index = codec.dequeueInputBuffer(timeoutUs)
            if (index < 0) return 0
            val buf = codec.getInputBuffer(index) ?: return -1
            buf.clear()
            if (unit.size > buf.capacity()) {
                codec.queueInputBuffer(index, 0, 0, 0, 0)
                return -1
            }
            buf.put(unit)
            codec.queueInputBuffer(index, 0, unit.size, ptsUs.coerceAtLeast(0), 0)
            1
        } catch (e: Exception) {
            healthy = false
            -1
        }
    }

    private fun drain() {
        val info = MediaCodec.BufferInfo()
        while (running) {
            try {
                val index = codec.dequeueOutputBuffer(info, 20_000)
                when {
                    index >= 0 -> {
                        codec.releaseOutputBuffer(index, info.size > 0)
                        if (info.size > 0 && !firstFrameSent) { firstFrameSent = true; onFirstFrame() }
                    }
                    index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> publishSize(codec.outputFormat)
                }
            } catch (e: IllegalStateException) {
                if (running) healthy = false
                break
            } catch (e: Exception) {
                break
            }
        }
    }

    private fun publishSize(f: MediaFormat) {
        runCatching {
            var w = f.getInteger(MediaFormat.KEY_WIDTH)
            var h = f.getInteger(MediaFormat.KEY_HEIGHT)
            if (f.containsKey("crop-right") && f.containsKey("crop-left")) {
                w = f.getInteger("crop-right") - f.getInteger("crop-left") + 1
                h = f.getInteger("crop-bottom") - f.getInteger("crop-top") + 1
            }
            if (w in 16..8192 && h in 16..8192) onSize(w, h)
        }
    }

    /** Point output at a new surface without a new decoder (API 23+); false = rebuild. */
    fun setSurface(surface: Surface): Boolean = runCatching { codec.setOutputSurface(surface); true }.getOrDefault(false)

    fun release() {
        running = false
        runCatching { output.join(300) }
        runCatching { codec.stop() }
        runCatching { codec.release() }
    }

    companion object {
        private const val TAG = "CastScreen/Miracast"
        private const val AVC = MediaFormat.MIMETYPE_VIDEO_AVC

        /** Best first: low-latency variants, then hardware, then software. */
        private val candidates: List<String> by lazy {
            runCatching {
                MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos
                    .filter { !it.isEncoder && it.supportedTypes.any { t -> t.equals(AVC, true) } && !it.name.endsWith(".secure", true) }
                    .sortedBy { rank(it) }
                    .map { it.name }
            }.getOrDefault(emptyList())
        }

        private fun rank(info: MediaCodecInfo): Int {
            val n = info.name.lowercase()
            val software = if (Build.VERSION.SDK_INT >= 29) info.isSoftwareOnly
            else n.startsWith("omx.google.") || n.startsWith("c2.android.")
            return when {
                software -> 3
                n.contains("lowlatency") || n.contains("low_latency") || n.contains("low-latency") -> 0
                else -> 1
            }
        }

        fun create(
            surface: Surface, sps: ByteArray, pps: ByteArray, width: Int, height: Int,
            onFirstFrame: () -> Unit, onSize: (Int, Int) -> Unit,
        ): AvcDecoder? {
            val names = candidates.take(5).ifEmpty { listOf("") }
            for (name in names) {
                for (extras in listOf(true, false)) {
                    val codec = runCatching {
                        if (name.isEmpty()) MediaCodec.createDecoderByType(AVC) else MediaCodec.createByCodecName(name)
                    }.getOrNull() ?: break
                    try {
                        codec.configure(format(sps, pps, width, height, extras), surface, null, 0)
                        codec.start()
                        Log.i(TAG, "decoder ${codec.name} ${width}x$height (low-latency keys: $extras)")
                        return AvcDecoder(codec, codec.name, onFirstFrame, onSize)
                    } catch (e: Exception) {
                        runCatching { codec.release() }
                    }
                }
            }
            return null
        }

        private fun format(sps: ByteArray, pps: ByteArray, w: Int, h: Int, extras: Boolean) =
            MediaFormat.createVideoFormat(AVC, w, h).apply {
                setByteBuffer("csd-0", ByteBuffer.wrap(sps))
                setByteBuffer("csd-1", ByteBuffer.wrap(pps))
                setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, maxOf(1 shl 20, w * h))
                if (extras) {
                    if (Build.VERSION.SDK_INT >= 30) setInteger(MediaFormat.KEY_LOW_LATENCY, 1)
                    setInteger("vendor.qti-ext-dec-low-latency.enable", 1)
                    setInteger("vendor.low-latency.enable", 1)
                    setInteger("vendor.rtc-ext-dec-low-latency.enable", 1)
                    setInteger(MediaFormat.KEY_PRIORITY, 0) // realtime
                }
            }

        /** Width × height from an SPS (with or without start code), cropping applied. */
        fun spsSize(sps: ByteArray): Pair<Int, Int>? = runCatching {
            val start = when {
                sps.size > 4 && sps[0].toInt() == 0 && sps[1].toInt() == 0 && sps[2].toInt() == 0 && sps[3].toInt() == 1 -> 4
                sps.size > 3 && sps[0].toInt() == 0 && sps[1].toInt() == 0 && sps[2].toInt() == 1 -> 3
                else -> 0
            }
            val r = Bits(unescape(sps, start + 1))
            val profile = r.bits(8)
            r.bits(16) // constraints + level
            r.ue() // sps id
            var chroma = 1
            var separate = 0
            if (profile in setOf(100, 110, 122, 244, 44, 83, 86, 118, 128, 138, 139, 134, 135)) {
                chroma = r.ue()
                if (chroma == 3) separate = r.bits(1)
                r.ue(); r.ue(); r.bits(1)
                if (r.bits(1) == 1) repeat(if (chroma != 3) 8 else 12) { i -> if (r.bits(1) == 1) r.skipScaling(if (i < 6) 16 else 64) }
            }
            r.ue() // log2_max_frame_num
            when (r.ue()) {
                0 -> r.ue()
                1 -> { r.bits(1); r.se(); r.se(); repeat(r.ue()) { r.se() } }
            }
            r.ue(); r.bits(1)
            val wMbs = r.ue() + 1
            val hMap = r.ue() + 1
            val frameMbsOnly = r.bits(1)
            if (frameMbsOnly == 0) r.bits(1)
            r.bits(1)
            var cl = 0; var cr = 0; var ct = 0; var cb = 0
            if (r.bits(1) == 1) { cl = r.ue(); cr = r.ue(); ct = r.ue(); cb = r.ue() }
            val arrayType = if (separate == 1) 0 else chroma
            val subW = if (arrayType == 1 || arrayType == 2) 2 else 1
            val subH = if (arrayType == 1) 2 else 1
            val unitX = if (arrayType == 0) 1 else subW
            val unitY = (if (arrayType == 0) 1 else subH) * (2 - frameMbsOnly)
            val w = wMbs * 16 - (cl + cr) * unitX
            val h = hMap * 16 * (2 - frameMbsOnly) - (ct + cb) * unitY
            if (w in 16..8192 && h in 16..8192) w to h else null
        }.getOrNull()

        /** Removes emulation-prevention bytes (00 00 03). */
        private fun unescape(d: ByteArray, from: Int): ByteArray {
            val out = java.io.ByteArrayOutputStream(d.size)
            var zeros = 0
            for (i in from until d.size) {
                val b = d[i].toInt() and 0xFF
                if (zeros >= 2 && b == 3) { zeros = 0; continue }
                out.write(b)
                zeros = if (b == 0) zeros + 1 else 0
            }
            return out.toByteArray()
        }

        private class Bits(private val d: ByteArray) {
            private var pos = 0
            fun bit(): Int {
                val b = (d[pos ushr 3].toInt() ushr (7 - (pos and 7))) and 1
                pos++
                return b
            }
            fun bits(n: Int): Int { var v = 0; repeat(n) { v = (v shl 1) or bit() }; return v }
            fun ue(): Int {
                var zeros = 0
                while (bit() == 0) if (++zeros > 31) error("ue overflow")
                return if (zeros == 0) 0 else (1 shl zeros) - 1 + bits(zeros)
            }
            fun se(): Int { val k = ue(); return if (k % 2 == 1) (k + 1) / 2 else -(k / 2) }
            fun skipScaling(size: Int) {
                var last = 8; var next = 8
                repeat(size) {
                    if (next != 0) next = (last + se() + 256) % 256
                    if (next != 0) last = next
                }
            }
        }
    }
}
