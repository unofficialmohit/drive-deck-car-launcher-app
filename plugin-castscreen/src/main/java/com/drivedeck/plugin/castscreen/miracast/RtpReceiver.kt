// Adapted from MiracastReceiver (MIT, weekdayjast) and castku (MIT, yoelkh).
package com.drivedeck.plugin.castscreen.miracast

import android.os.SystemClock
import android.util.Log
import android.view.Surface
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetSocketAddress
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.TimeUnit

/**
 * Receives the source's RTP stream (payload type 33: MPEG-2 TS) and plays it.
 *
 * Two threads: the receive thread only takes packets off the socket and queues them (a
 * decoder hiccup must never back up into the kernel's UDP buffer and drop packets); the
 * demux thread reorders by sequence number, demuxes and decodes.
 */
internal class RtpReceiver(
    private val socket: DatagramSocket,
    surface: () -> Surface?,
    requestIdr: () -> Unit,
    onFirstFrame: () -> Unit,
    onVideoSize: (Int, Int) -> Unit,
) {
    private class Packet(val seq: Int, val data: ByteArray, val marker: Boolean, val arrivedMs: Long)

    @Volatile private var running = false
    private val queue = ArrayBlockingQueue<Packet>(512)
    private val renderer = VideoRenderer(surface, requestIdr, onFirstFrame, onVideoSize)
    private val audio = AudioPlayer()
    private val demuxer = TsDemuxer(
        onAccessUnit = renderer::onAccessUnit,
        onVideoLoss = renderer::onLoss,
        onAudioPes = audio::onPes,
        onAudioLoss = audio::onLoss,
    )
    private var rxThread: Thread? = null
    private var demuxThread: Thread? = null

    /** Wall time of the last packet, to notice a source that went silent. */
    @Volatile var lastPacketMs = 0L
        private set
    @Volatile var packets = 0L
        private set

    val port: Int get() = socket.localPort

    fun start() {
        if (running) return
        running = true
        rxThread = Thread(::receive, "MiracastRtp").apply { priority = Thread.MAX_PRIORITY; start() }
        demuxThread = Thread(::demux, "MiracastDemux").apply { priority = Thread.MAX_PRIORITY - 1; start() }
    }

    private fun receive() {
        val buf = ByteArray(65536)
        val packet = DatagramPacket(buf, buf.size)
        while (running) {
            try {
                packet.length = buf.size
                socket.receive(packet)
                val len = packet.length
                val offset = headerLength(buf, len)
                if (offset <= 0 || (buf[1].toInt() and 0x7F) != 33) continue
                val padding = if ((buf[0].toInt() and 0x20) != 0) buf[len - 1].toInt() and 0xFF else 0
                val end = len - padding
                if (end <= offset) continue
                val seq = ((buf[2].toInt() and 0xFF) shl 8) or (buf[3].toInt() and 0xFF)
                val marker = (buf[1].toInt() and 0x80) != 0
                val now = SystemClock.elapsedRealtime()
                lastPacketMs = now
                packets++
                if (!queue.offer(Packet(seq, buf.copyOfRange(offset, end), marker, now))) {
                    // Demux is far behind: drop the backlog and resync on the next IDR.
                    queue.clear()
                    renderer.requestResync()
                }
            } catch (e: Exception) {
                if (running) Log.w(TAG, "RTP receive: $e")
                if (socket.isClosed) break
            }
        }
    }

    private fun demux() {
        val reorder = RtpReorderBuffer(
            onPayload = { bytes, marker ->
                demuxer.feed(bytes, 0, bytes.size)
                if (marker) demuxer.onRtpMarker()
            },
            onGap = { demuxer.onTransportLoss() },
        )
        try {
            while (running) {
                try {
                    if (renderer.takeResync()) { reorder.reset(); demuxer.onTransportLoss() }
                    val p = queue.poll(20, TimeUnit.MILLISECONDS)
                    if (p != null) reorder.offer(p.seq, p.data, p.marker, p.arrivedMs)
                    else reorder.drain(SystemClock.elapsedRealtime())
                } catch (_: InterruptedException) {
                    break
                } catch (e: Exception) {
                    if (running) Log.w(TAG, "demux: $e")
                    demuxer.onTransportLoss()
                }
            }
        } finally {
            renderer.release()
            audio.release()
            demuxer.reset()
        }
    }

    /** RTP header length (fixed 12 + CSRCs + extension), or -1 if not RTP v2. */
    private fun headerLength(d: ByteArray, len: Int): Int {
        if (len < 12 || ((d[0].toInt() shr 6) and 3) != 2) return -1
        var h = 12 + (d[0].toInt() and 0x0F) * 4
        if ((d[0].toInt() and 0x10) != 0) {
            if (len < h + 4) return -1
            h += 4 + (((d[h + 2].toInt() and 0xFF) shl 8) or (d[h + 3].toInt() and 0xFF)) * 4
        }
        return if (h < len) h else -1
    }

    /** Any thread. Returns once the threads have let go of the codec (or after ~1 s). */
    fun stop() {
        if (!running) { runCatching { socket.close() }; return }
        running = false
        renderer.requestStop()
        audio.release()
        runCatching { socket.close() }
        demuxThread?.interrupt()
        runCatching { demuxThread?.join(1000) }
        runCatching { rxThread?.join(300) }
        rxThread = null
        demuxThread = null
    }

    companion object {
        private const val TAG = "CastScreen/Miracast"

        /** Binds the RTP socket: the usual WFD port if free, else any (told to the source in M3/M6). */
        fun openSocket(): DatagramSocket {
            for (p in listOf(19000, 19002, 19004, 0)) {
                val s = runCatching {
                    DatagramSocket(null).apply { bind(InetSocketAddress(p)) }
                }.getOrNull() ?: continue
                // The default buffer (tens of KB) overflows at a few Mbit/s on a busy unit.
                runCatching { s.receiveBufferSize = 2 * 1024 * 1024 }
                return s
            }
            error("no UDP port for RTP")
        }
    }
}
