// Adapted from MiracastReceiver (MIT, weekdayjast) and castku (MIT, yoelkh).
package com.drivedeck.plugin.castscreen.miracast

import android.media.MediaCodecList
import android.media.MediaFormat
import android.os.SystemClock
import android.util.Log
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.OutputStream
import java.net.Socket
import java.net.SocketTimeoutException
import java.nio.charset.StandardCharsets
import java.util.Locale

/**
 * Wi-Fi Display RTSP session, sink side. In WFD the SOURCE listens (port 7236) and the
 * sink connects; then each side is both client and server on the one TCP connection:
 *
 * ```
 * M1  source → sink   OPTIONS          we answer, then send M2
 * M2  sink   → source OPTIONS
 * M3  source → sink   GET_PARAMETER    our capabilities (only the keys it asks for)
 * M4  source → sink   SET_PARAMETER    chosen formats + presentation URL
 * M5  source → sink   SET_PARAMETER    wfd_trigger_method: SETUP (also PLAY / PAUSE / TEARDOWN)
 * M6  sink   → source SETUP            our RTP port
 * M7  sink   → source PLAY             RTP starts
 * M13 sink   → source SET_PARAMETER    wfd_idr_request (after loss)
 * M16 source → sink   GET_PARAMETER    empty: keep-alive
 * ```
 * Works with Android sources (AOSP-based: Samsung Smart View, Xiaomi, …) and Windows
 * (which also asks for MS-WFDPE / Intel keys: answered, or "none").
 */
internal class WfdSession(
    private val socket: Socket,
    private val sourceIp: String,
    private val rtpPort: Int,
    private val friendlyName: String,
    private val listener: Listener,
) {
    interface Listener {
        /** PLAY acknowledged: RTP is on its way. */
        fun onPlaying()
    }

    private enum class Pending { OPTIONS, SETUP, PLAY, PAUSE, IDR, TEARDOWN, OTHER }

    private val input = BufferedInputStream(socket.getInputStream(), 16 * 1024)
    private val output: OutputStream = socket.getOutputStream()
    private val pending = HashMap<Int, Pending>()
    private var cseq = 1
    @Volatile private var session = ""
    private var sessionTimeoutS = 60
    private var presentationUrl = ""
    private var sentM2 = false
    @Volatile private var playing = false
    @Volatile private var closed = false
    @Volatile private var endReason: String? = null
    private var lastIdrMs = 0L
    @Volatile private var idrUnsupported = false

    /** Blocks until the session ends; returns why (for the status line). */
    fun run(): String {
        try {
            while (!closed && !socket.isClosed) {
                socket.soTimeout = if (playing) maxOf(75_000, sessionTimeoutS * 1000 + 15_000) else 20_000
                val msg = read() ?: break
                if (msg.startLine.startsWith("RTSP/")) handleResponse(msg) else handleRequest(msg)
            }
        } catch (e: SocketTimeoutException) {
            if (endReason == null) endReason = if (playing) "The phone stopped responding" else "The phone didn't finish connecting"
        } catch (e: Exception) {
            if (!closed && endReason == null) endReason = "Connection lost"
        } finally {
            close()
        }
        return endReason ?: "The phone stopped casting"
    }

    val isPlaying get() = playing

    // ------------------------------------------------------------------ reading

    private class Message(val startLine: String, val headers: Map<String, String>, val body: String) {
        val method get() = startLine.substringBefore(' ')
        val status get() = startLine.split(' ').getOrNull(1)?.toIntOrNull() ?: 0
        fun header(name: String) = headers[name.lowercase(Locale.ROOT)]
        /** Body as "key: value" lines (keys as sent). */
        fun params(): Map<String, String> = body.lineSequence().mapNotNull { line ->
            val c = line.indexOf(':')
            if (c <= 0) null else line.substring(0, c).trim() to line.substring(c + 1).trim()
        }.toMap()
    }

    private fun read(): Message? {
        val head = ByteArrayOutputStream(1024)
        var state = 0 // matched bytes of \r\n\r\n
        while (state < 4) {
            val b = input.read()
            if (b < 0) return null
            head.write(b)
            if (head.size() > 64 * 1024) return null
            state = when {
                b == '\r'.code && (state == 0 || state == 2) -> state + 1
                b == '\n'.code && (state == 1 || state == 3) -> state + 1
                b == '\r'.code -> 1
                else -> 0
            }
        }
        val lines = head.toString("UTF-8").split("\r\n").filter { it.isNotEmpty() }
        if (lines.isEmpty()) return read()
        val headers = HashMap<String, String>()
        for (l in lines.drop(1)) {
            val c = l.indexOf(':')
            if (c > 0) headers[l.substring(0, c).trim().lowercase(Locale.ROOT)] = l.substring(c + 1).trim()
        }
        val length = headers["content-length"]?.toIntOrNull()?.coerceIn(0, 1 shl 20) ?: 0
        val body = ByteArray(length)
        var got = 0
        while (got < length) {
            val n = input.read(body, got, length - got)
            if (n <= 0) return null
            got += n
        }
        return Message(lines[0], headers, String(body, StandardCharsets.UTF_8))
    }

    // ------------------------------------------------------------------ requests from the source

    private fun handleRequest(m: Message) {
        val c = m.header("cseq") ?: "0"
        when (m.method) {
            "OPTIONS" -> { // M1
                reply(c, "Public: org.wfa.wfd1.0, GET_PARAMETER, SET_PARAMETER\r\n")
                if (!sentM2) {
                    sentM2 = true
                    request("OPTIONS * RTSP/1.0", "Require: org.wfa.wfd1.0\r\n", "", Pending.OPTIONS, false) // M2
                }
            }
            "GET_PARAMETER" -> {
                if (m.body.isBlank()) reply(c) // M16 keep-alive
                else reply(c, "Content-Type: text/parameters\r\n", capabilities(m.body)) // M3
            }
            "SET_PARAMETER" -> {
                val p = m.params()
                p.entries.firstOrNull { it.key.equals("wfd_presentation_URL", true) }?.value
                    ?.substringBefore(' ')?.takeIf { it.startsWith("rtsp://") }?.let { presentationUrl = it }
                p["wfd_video_formats"]?.let { Log.i(TAG, "M4 video: $it") }
                p["wfd_audio_codecs"]?.let { Log.i(TAG, "M4 audio: $it") }
                reply(c)
                when (p["wfd_trigger_method"]?.trim()?.uppercase(Locale.ROOT)) {
                    "SETUP" -> request("SETUP ${url()} RTSP/1.0", "Transport: RTP/AVP/UDP;unicast;client_port=$rtpPort\r\n", "", Pending.SETUP, false) // M6
                    "PLAY" -> request("PLAY ${url()} RTSP/1.0", "", "", Pending.PLAY, true)
                    "PAUSE" -> request("PAUSE ${url()} RTSP/1.0", "", "", Pending.PAUSE, true)
                    "TEARDOWN" -> {
                        endReason = "The phone stopped casting"
                        request("TEARDOWN ${url()} RTSP/1.0", "", "", Pending.TEARDOWN, true)
                        close()
                    }
                }
            }
            "TEARDOWN" -> {
                reply(c)
                endReason = "The phone stopped casting"
                close()
            }
            else -> reply(c)
        }
    }

    // ------------------------------------------------------------------ responses to our requests

    private fun handleResponse(m: Message) {
        val kind = synchronized(this) { pending.remove(m.header("cseq")?.toIntOrNull() ?: -1) } ?: Pending.OTHER
        m.header("session")?.let { s ->
            val id = s.substringBefore(';').trim()
            if (id.isNotEmpty() && session.isEmpty()) session = id
            Regex("timeout=(\\d+)").find(s)?.groupValues?.get(1)?.toIntOrNull()?.let { sessionTimeoutS = it.coerceIn(10, 600) }
        }
        val ok = m.status in 200..299
        when (kind) {
            Pending.SETUP -> {
                if (!ok || session.isEmpty()) { endReason = "The phone refused the stream (${m.status})"; close(); return }
                request("PLAY ${url()} RTSP/1.0", "", "", Pending.PLAY, true) // M7
            }
            Pending.PLAY -> if (ok) {
                if (!playing) { playing = true; listener.onPlaying() }
            } else if (!playing) { endReason = "The phone refused to play (${m.status})"; close() }
            Pending.IDR -> if (m.status >= 400) idrUnsupported = true
            Pending.TEARDOWN -> close()
            else -> Unit
        }
    }

    // ------------------------------------------------------------------ capabilities (M3)

    private fun capabilities(requestBody: String): String = buildString {
        for (raw in requestBody.lineSequence()) {
            val key = raw.trim()
            if (key.isEmpty()) continue
            val v = capability(key) ?: continue
            append(key).append(": ").append(v).append("\r\n")
        }
    }

    private fun capability(key: String): String? = when (key) {
        "wfd_video_formats" -> videoFormats
        // LPCM 48 kHz stereo, and AAC 48 kHz stereo (most phones choose AAC).
        "wfd_audio_codecs" -> "LPCM 00000002 00, AAC 00000001 00"
        // Without this the source has nowhere to send the picture.
        "wfd_client_rtp_ports" -> "RTP/AVP/UDP;unicast $rtpPort 0 mode=play"
        "wfd_idr_request_capability" -> "1"
        "wfd_connector_type" -> "05"
        "wfd_uibc_capability" -> "none"
        "microsoft_latency_management_capability" -> "supported"
        "intel_friendly_name" -> friendlyName
        "intel_sink_manufacturer_name" -> "DriveDeck"
        "intel_sink_model_name" -> "Cast Screen"
        "intel_sink_version" -> "1.0"
        "wfd_content_protection", "wfd_display_edid", "wfd_coupled_sink", "wfd_standby_resume_capability",
        "wfd_I2C", "wfd_trigger_method" -> "none"
        else -> if (key.startsWith("microsoft_")) "none" else null // unknown / WFD R2 keys: left out
    }

    // ------------------------------------------------------------------ sending

    private fun url() = presentationUrl.ifEmpty { "rtsp://$sourceIp/wfd1.0/streamid=0" }

    private fun reply(cseq: String, headers: String = "", body: String = "") {
        val sb = StringBuilder("RTSP/1.0 200 OK\r\nCSeq: ").append(cseq).append("\r\n").append(headers)
        if (session.isNotEmpty()) sb.append("Session: ").append(session).append("\r\n")
        appendBody(sb, body)
        send(sb.toString())
    }

    private fun request(line: String, headers: String, body: String, kind: Pending, withSession: Boolean) {
        val n = synchronized(this) { val n = cseq++; pending[n] = kind; n }
        val sb = StringBuilder(line).append("\r\nCSeq: ").append(n).append("\r\n").append(headers)
        if (withSession && session.isNotEmpty()) sb.append("Session: ").append(session).append("\r\n")
        appendBody(sb, body)
        send(sb.toString())
    }

    private fun appendBody(sb: StringBuilder, body: String) {
        if (body.isEmpty()) { sb.append("\r\n"); return }
        val bytes = body.toByteArray(StandardCharsets.UTF_8)
        sb.append("Content-Length: ").append(bytes.size).append("\r\n\r\n").append(body)
    }

    @Synchronized private fun send(s: String) {
        if (closed) return
        try {
            output.write(s.toByteArray(StandardCharsets.UTF_8))
            output.flush()
        } catch (e: Exception) {
            if (endReason == null) endReason = "Connection lost"
            close()
        }
    }

    // ------------------------------------------------------------------ control

    /** Any thread: ask for a fresh keyframe (M13), at most twice a second. */
    fun requestIdr() {
        if (!playing || closed || session.isEmpty() || idrUnsupported) return
        val now = SystemClock.elapsedRealtime()
        synchronized(this) {
            if (now - lastIdrMs < 500) return
            lastIdrMs = now
        }
        request("SET_PARAMETER rtsp://localhost/wfd1.0 RTSP/1.0", "Content-Type: text/parameters\r\n", "wfd_idr_request\r\n", Pending.IDR, true)
    }

    /** Any thread: we're ending (user closed): tell the phone, then hang up. */
    fun teardown() {
        if (closed) return
        endReason = endReason ?: "Stopped"
        if (session.isNotEmpty()) runCatching { request("TEARDOWN ${url()} RTSP/1.0", "", "", Pending.TEARDOWN, true) }
        close()
    }

    fun close() {
        closed = true
        playing = false
        runCatching { socket.close() }
    }

    companion object {
        private const val TAG = "CastScreen/Miracast"

        /**
         * wfd_video_formats: CEA modes this unit's H.264 decoder can take, from 640x480p60
         * (mandatory) up to 1080p30; native = the best of them; Constrained Baseline + Constrained
         * High; level 4.2. The source picks one.
         *
         * 1080p60 is not offered: phones pick the biggest mode, and its bitrate is about double.
         * On a head unit that is also on Wi-Fi or running a hotspot, Wi-Fi Direct shares the
         * radio with it, and that much data loses packets constantly (a smeared or black picture).
         */
        val videoFormats: String by lazy {
            // CEA bit → (w, h, fps)
            val modes = listOf(5 to Triple(1280, 720, 30), 6 to Triple(1280, 720, 60), 7 to Triple(1920, 1080, 30))
            val caps = runCatching {
                MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos
                    .filter { !it.isEncoder && !it.name.endsWith(".secure", true) && it.supportedTypes.any { t -> t.equals(MediaFormat.MIMETYPE_VIDEO_AVC, true) } }
                    .mapNotNull { runCatching { it.getCapabilitiesForType(MediaFormat.MIMETYPE_VIDEO_AVC).videoCapabilities }.getOrNull() }
            }.getOrDefault(emptyList())
            var mask = 0x1L
            var native = 0
            for ((bit, m) in modes) {
                val ok = caps.isEmpty() && m.third == 30 || caps.any { c -> runCatching { c.areSizeAndRateSupported(m.first, m.second, m.third.toDouble()) }.getOrDefault(false) }
                if (ok) { mask = mask or (1L shl bit); native = bit }
            }
            String.format(Locale.ROOT, "%02X 00 03 10 %08X 00000000 00000000 00 0000 0000 00 none none", native shl 3, mask)
        }
    }
}
