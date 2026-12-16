package com.drivedeck.plugin.castscreen.setup

import com.drivedeck.plugin.castscreen.helper.HelperMain
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.nio.charset.StandardCharsets
import java.util.concurrent.Executors

/**
 * Loopback link to the helper (see [HelperMain]): authenticates with the token, keeps
 * reconnecting while started, pings every couple of seconds. Callbacks come on the link's
 * own thread; the owner posts to the main thread.
 */
internal class HelperLink(private val token: String, private val listener: Listener) {
    interface Listener {
        /** [pong] is the latest status (null while down). */
        fun onLinkState(up: Boolean, pong: JSONObject?)
        fun onEvent(type: String, data: JSONObject)
    }

    @Volatile var up = false
        private set
    @Volatile var lastPong: JSONObject? = null
        private set
    @Volatile private var running = false
    @Volatile private var socket: Socket? = null
    @Volatile private var fast = false
    private var reader: Thread? = null
    private val sender = Executors.newSingleThreadExecutor { r -> Thread(r, "helper-send").apply { isDaemon = true } }
    private val lock = Object()

    fun start() {
        if (running) return
        running = true
        reader = Thread(::loop, "helper-link").apply { isDaemon = true; start() }
    }

    /** Pending commands (e.g. "advertise off") still go out before the socket closes. */
    fun stop() {
        running = false
        sender.execute { closeSocket() }
        reader?.interrupt()
        reader = null
    }

    fun shutdown() {
        stop()
        sender.shutdown()
    }

    /** Retry every 500 ms instead of every 2 s (right after a launch). */
    fun hurry() {
        fast = true
        synchronized(lock) { lock.notifyAll() }
    }

    fun send(command: String) {
        if (sender.isShutdown) return
        sender.execute {
            val s = socket ?: return@execute
            runCatching { write(s.getOutputStream(), command) }.onFailure { closeSocket() }
        }
    }

    private fun loop() {
        var lastPing = 0L
        while (running) {
            val s = runCatching { connect() }.getOrNull()
            if (s == null) {
                setUp(false, null)
                pause(if (fast) 500 else 2000)
                continue
            }
            socket = s
            fast = false
            try {
                val input = BufferedReader(InputStreamReader(s.getInputStream(), StandardCharsets.UTF_8))
                s.soTimeout = 3000
                write(s.getOutputStream(), "ping")
                lastPing = System.currentTimeMillis()
                var lastPongAt = System.currentTimeMillis()
                while (running) {
                    val line = try {
                        input.readLine() ?: break
                    } catch (_: java.net.SocketTimeoutException) {
                        null
                    }
                    val now = System.currentTimeMillis()
                    if (line != null) handleLine(line)?.let { if (it == "pong") lastPongAt = now }
                    if (now - lastPing >= 2500) {
                        write(s.getOutputStream(), "ping")
                        lastPing = now
                    }
                    if (now - lastPongAt > 9000) break // stuck helper
                }
            } catch (_: Exception) {
            } finally {
                closeSocket()
                setUp(false, null)
            }
            if (running) pause(500)
        }
        setUp(false, null)
    }

    /** Connects and authenticates; null if the helper isn't there or rejects our token. */
    private fun connect(): Socket? {
        val s = Socket()
        try {
            s.connect(InetSocketAddress("127.0.0.1", HelperMain.PORT), 700)
            s.tcpNoDelay = true
            s.soTimeout = 3000
            write(s.getOutputStream(), "auth $token")
            val reply = readLineRaw(s) ?: run { s.close(); return null }
            if (!reply.startsWith("OK")) { s.close(); return null }
            return s
        } catch (e: Exception) {
            runCatching { s.close() }
            return null
        }
    }

    /** Reads the auth reply byte by byte so nothing after it is swallowed by a buffer. */
    private fun readLineRaw(s: Socket): String? {
        val input = s.getInputStream()
        val sb = StringBuilder()
        while (sb.length < 64) {
            val b = input.read()
            if (b < 0) return null
            if (b == '\n'.code) return sb.toString()
            sb.append(b.toChar())
        }
        return null
    }

    /** Returns the event type. */
    private fun handleLine(line: String): String? {
        if (!line.startsWith("EVT ")) return null
        val rest = line.substring(4)
        val sp = rest.indexOf(' ')
        val type = if (sp < 0) rest else rest.substring(0, sp)
        val data = runCatching { JSONObject(if (sp < 0) "{}" else rest.substring(sp + 1)) }.getOrDefault(JSONObject())
        if (type == "pong") {
            lastPong = data
            setUp(true, data)
        } else {
            listener.onEvent(type, data)
        }
        return type
    }

    private fun setUp(v: Boolean, pong: JSONObject?) {
        val changed = v != up
        up = v
        if (!v) lastPong = null
        if (changed || v) listener.onLinkState(v, pong)
    }

    private fun pause(ms: Long) {
        synchronized(lock) { runCatching { lock.wait(ms) } }
    }

    private fun closeSocket() {
        val s = socket ?: return
        socket = null
        runCatching { s.close() }
    }

    private fun write(out: OutputStream, line: String) {
        synchronized(out) {
            out.write("$line\n".toByteArray(StandardCharsets.UTF_8))
            out.flush()
        }
    }
}
