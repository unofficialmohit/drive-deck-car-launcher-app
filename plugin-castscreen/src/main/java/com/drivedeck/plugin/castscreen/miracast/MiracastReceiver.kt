// Adapted from MiracastReceiver (MIT, weekdayjast) and castku (MIT, yoelkh).
package com.drivedeck.plugin.castscreen.miracast

import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.Surface
import com.drivedeck.plugin.castscreen.Settings
import com.drivedeck.plugin.castscreen.core.CastEnv
import com.drivedeck.plugin.castscreen.core.MiracastAccess
import com.drivedeck.plugin.castscreen.core.Net
import com.drivedeck.plugin.castscreen.core.Receiver
import com.drivedeck.plugin.castscreen.core.State
import com.drivedeck.plugin.castscreen.core.Status
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * Miracast (Wi-Fi Display) sink. [MiracastAccess] makes this unit visible and reports a
 * phone joining the Wi-Fi Direct group; then we connect to the phone's RTSP server
 * ([WfdSession]), receive its RTP stream ([RtpReceiver]) and show it full screen
 * ([com.drivedeck.plugin.castscreen.play.MirrorScreen]). One phone at a time: a new one
 * replaces the old.
 */
class MiracastReceiver(private val env: CastEnv, private val access: MiracastAccess) : Receiver, MiracastAccess.SessionListener {
    override val protocol = Settings.MIRACAST

    // Main thread.
    private var running = false
    private var session: Session? = null
    private var error: String? = null
    private val clearError = Runnable { error = null; env.statusChanged() }
    private val accessListener = Runnable { env.statusChanged() }
    private var cachedAddress: String? = null
    private var addressAtMs = 0L

    override fun start() {
        if (running) return
        running = true
        error = null
        access.sessionListener = this
        access.addListener(accessListener)
        runCatching { access.setAdvertising(true) }
        env.statusChanged()
    }

    override fun stop() {
        if (!running) return
        running = false
        session?.let { it.end(teardown = true); runCatching { access.disconnect() } }
        session = null
        runCatching { access.setAdvertising(false) }
        if (access.sessionListener === this) access.sessionListener = null
        access.removeListener(accessListener)
        env.main.removeCallbacks(clearError)
        error = null
        env.statusChanged()
    }

    /** Wi-Fi Direct has its own group, independent of the LAN. */
    override fun onNetworkChanged() = Unit

    override fun status(): Status {
        if (!running) return Status.OFF
        session?.let { s ->
            return Status(State.CONNECTED, if (s.playing) "Casting from ${s.peer}" else "Connecting to ${s.peer}…", address())
        }
        error?.let { return Status(State.ERROR, it, address()) }
        return when (runCatching { access.mode() }.getOrDefault(MiracastAccess.Mode.NONE)) {
            MiracastAccess.Mode.NONE -> Status(State.NEEDS_SETUP, if (runCatching { access.blocked() }.getOrDefault(false)) "Not supported by this unit's Android" else "Needs setup")
            MiracastAccess.Mode.CHECKING -> Status(State.STARTING, "Checking…")
            else -> Status(State.LISTENING, "Listening", address())
        }
    }

    /** "192.168.49.1:7236 · Wi-Fi Direct" once a group exists, else the generic line. */
    private fun address(): String {
        val now = SystemClock.elapsedRealtime()
        if (cachedAddress == null || now - addressAtMs > 3000) {
            addressAtMs = now
            val ip = Net.addresses().firstOrNull { it.first.startsWith("p2p") }?.second
            cachedAddress = if (ip != null) "$ip:$WFD_PORT · Wi-Fi Direct" else "Wi-Fi Direct · port $WFD_PORT"
        }
        return cachedAddress!!
    }

    // ------------------------------------------------------------------ MiracastAccess events

    override fun onSourceConnected(sourceIp: String, rtspPort: Int, localIp: String, peerName: String?) {
        if (Looper.myLooper() != Looper.getMainLooper()) { env.post { onSourceConnected(sourceIp, rtspPort, localIp, peerName) }; return }
        if (!running) return
        val current = session
        // Same phone, already on it: the same address, or a late report with none (or the
        // address our own scan already found).
        if (current != null && !current.ended &&
            (current.sourceIp == sourceIp || sourceIp.isBlank() || current.connectedIp == sourceIp)) return
        // Another phone in the same group: replace (no disconnect, it would drop the new one too).
        current?.end(teardown = true)
        env.main.removeCallbacks(clearError)
        error = null
        val peer = peerName?.trim()?.takeIf { it.isNotEmpty() } ?: sourceIp.ifBlank { "phone" }
        session = Session(sourceIp.trim(), if (rtspPort in 1..65535) rtspPort else WFD_PORT, localIp.trim(), peer).also { it.start() }
        env.statusChanged()
    }

    override fun onSourceDisconnected() {
        if (Looper.myLooper() != Looper.getMainLooper()) { env.post { onSourceDisconnected() }; return }
        session?.end(teardown = false)
    }

    /** Main thread: a session's thread finished. */
    private fun finished(s: Session, reason: String) {
        if (session === s) session = null
        s.screen.close()
        if (running && !s.endedByUs && !s.everPlayed) {
            error = reason
            env.main.removeCallbacks(clearError)
            env.main.postDelayed(clearError, 8000)
            // Let the phone try again from a clean group.
            runCatching { access.disconnect() }
        }
        env.statusChanged()
    }

    // ------------------------------------------------------------------ one phone

    private inner class Session(val sourceIp: String, val rtspPort: Int, val localIp: String, val peer: String) {
        @Volatile var ended = false
        @Volatile var endedByUs = false
        @Volatile var playing = false
        @Volatile var everPlayed = false
        @Volatile private var surface: Surface? = null
        @Volatile private var wfd: WfdSession? = null
        @Volatile private var socket: Socket? = null
        /** The phone's address once connected (found by scanning if it wasn't known). */
        @Volatile var connectedIp: String? = null
        @Volatile private var firstFrame = false
        @Volatile private var rtpRef: RtpReceiver? = null
        val screen = env.openMirror("Cast Screen · $peer") { userClosed() }
        private val thread = Thread(::run, "MiracastSession")

        fun start() {
            screen.setMessage("Connecting to $peer…", busy = true)
            screen.setSurfaceListener { s ->
                surface = s
                if (s != null) wfd?.let { w -> Thread { w.requestIdr() }.start() } // picture back: fresh keyframe
            }
            thread.start()
        }

        private fun run() {
            var reason = "The phone stopped casting"
            var rtp: RtpReceiver? = null
            try {
                rtp = RtpReceiver(
                    RtpReceiver.openSocket(),
                    surface = { surface },
                    requestIdr = { wfd?.requestIdr() },
                    onFirstFrame = { firstFrame = true; screen.onFirstFrame() },
                    onVideoSize = { w, h -> screen.setVideoSize(w, h) },
                ).also { it.start() }
                rtpRef = rtp
                val s = connect()
                if (s == null) {
                    reason = "Couldn't reach $peer"
                    return
                }
                socket = s
                if (ended) { runCatching { s.close() }; return }
                val ip = s.inetAddress?.hostAddress ?: sourceIp
                connectedIp = ip
                Log.i(TAG, "RTSP connected to $ip:$rtspPort (reported: '${sourceIp}')")
                val w = WfdSession(s, ip, rtp.port, env.deviceName(), object : WfdSession.Listener {
                    override fun onPlaying() {
                        playing = true
                        everPlayed = true
                        screen.setMessage("Waiting for the picture…", busy = true)
                        env.statusChanged()
                        env.main.postDelayed(::checkPicture, 5000)
                    }
                })
                wfd = w
                if (ended) { w.close(); return }
                reason = w.run()
            } catch (e: Exception) {
                Log.w(TAG, "session: $e")
                reason = "Couldn't start: ${e.message ?: e.javaClass.simpleName}"
            } finally {
                ended = true
                playing = false
                rtp?.stop()
                runCatching { socket?.close() }
                env.post { finished(this, reason) }
            }
        }

        /**
         * Main thread, 5 s after PLAY and then every 5 s until the first frame: say why the
         * screen is still black instead of spinning forever.
         */
        private fun checkPicture() {
            if (ended || firstFrame) return
            val rtp = rtpRef ?: return
            val sincePacket = SystemClock.elapsedRealtime() - rtp.lastPacketMs
            val text = when {
                rtp.packets == 0L -> "No video is reaching this unit from $peer.\nTry casting again."
                sincePacket > 3000 -> "$peer stopped sending video.\nUnlock the phone or open the app to cast again."
                else -> "Receiving from $peer, waiting for a full picture…\nApps with protected video (Netflix, Prime…) stay black on any receiver."
            }
            Log.i(TAG, "no picture yet: ${rtp.packets} packets, last ${sincePacket} ms ago")
            screen.setMessage(text, busy = rtp.packets > 0L && sincePacket <= 3000)
            wfd?.let { w -> Thread { w.requestIdr() }.start() }
            env.main.postDelayed(::checkPicture, 5000)
        }

        /**
         * The phone's RTSP server: it may take a moment to listen after joining. A reported
         * address that doesn't answer may be stale (a previous phone's): after a few seconds,
         * alternate with scanning the group's subnet. Phones give up after about 30 s.
         */
        private fun connect(): Socket? {
            val begin = SystemClock.elapsedRealtime()
            val deadline = begin + 25_000
            val known = sourceIp.takeIf { isIpv4(it) && it != "0.0.0.0" }
            var round = 0
            while (!ended && SystemClock.elapsedRealtime() < deadline) {
                val useKnown = known != null && (SystemClock.elapsedRealtime() - begin < 4000 || round % 2 == 0)
                val s = if (useKnown) tryConnect(known!!, 1500) else scan()
                if (s != null) return s
                round++
                try { Thread.sleep(300) } catch (_: InterruptedException) { return null }
            }
            Log.w(TAG, "RTSP: no answer from ${known ?: "the group"} on port $rtspPort")
            return null
        }

        private fun tryConnect(ip: String, timeoutMs: Int): Socket? {
            for (bindLocal in listOf(true, false)) {
                if (bindLocal && !isIpv4(localIp)) continue
                val s = Socket()
                try {
                    if (bindLocal) s.bind(InetSocketAddress(InetAddress.getByName(localIp), 0))
                    s.tcpNoDelay = true
                    s.connect(InetSocketAddress(ip, rtspPort), timeoutMs)
                    return s
                } catch (_: Exception) {
                    runCatching { s.close() }
                    if (ended) return null
                }
            }
            return null
        }

        /**
         * Source address unknown: probe the Wi-Fi Direct /24 for its RTSP port. The connection
         * that answers IS the session (a source accepts only one: no probe-then-reconnect).
         */
        private fun scan(): Socket? {
            val base = (localIp.takeIf { isIpv4(it) } ?: Net.addresses().firstOrNull { it.first.startsWith("p2p") }?.second)
                ?.substringBeforeLast('.') ?: return null
            val self = localIp.substringAfterLast('.').toIntOrNull()
            val pool = Executors.newFixedThreadPool(64)
            try {
                // Android's group owner hands out .2–.254; the owner itself is usually .1.
                for (chunk in (1..254).filter { it != self }.chunked(64)) {
                    if (ended) return null
                    val found = pool.invokeAll(chunk.map { host ->
                        Callable {
                            val s = Socket()
                            try { s.connect(InetSocketAddress("$base.$host", rtspPort), 350); s } catch (_: Exception) { runCatching { s.close() }; null }
                        }
                    }).mapNotNull { runCatching { it.get() }.getOrNull() }
                    if (found.isNotEmpty()) {
                        found.drop(1).forEach { runCatching { it.close() } }
                        return found[0].apply { tcpNoDelay = true }
                    }
                }
            } finally {
                pool.shutdownNow()
                runCatching { pool.awaitTermination(1, TimeUnit.SECONDS) }
            }
            return null
        }

        /** Any thread. [teardown]: tell the phone we're leaving (off the main thread). */
        fun end(teardown: Boolean) {
            if (endedByUs) return
            endedByUs = true
            ended = true
            screen.close()
            val w = wfd
            val s = socket
            Thread {
                if (teardown && w != null) w.teardown() else w?.close()
                runCatching { s?.close() }
            }.start()
        }

        /** The user closed the picture (or another cast took the screen). */
        private fun userClosed() {
            end(teardown = true)
            runCatching { access.disconnect() }
        }
    }

    private companion object {
        const val TAG = "CastScreen/Miracast"
        const val WFD_PORT = 7236

        fun isIpv4(s: String): Boolean =
            s.matches(Regex("\\d{1,3}(\\.\\d{1,3}){3}")) && runCatching { InetAddress.getByName(s) is Inet4Address }.getOrDefault(false)
    }
}
