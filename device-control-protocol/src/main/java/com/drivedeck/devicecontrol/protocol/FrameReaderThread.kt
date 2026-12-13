package com.drivedeck.devicecontrol.protocol

import java.io.IOException
import java.net.Socket

/**
 * Reads frames off [socket] on its own thread until the socket closes or
 * [stopReading] is called. Used by both the plugin and the phone app so the read
 * loop (and its error handling) exists in exactly one place.
 */
class FrameReaderThread(
    private val socket: Socket,
    private val onFrame: (Protocol.Frame) -> Unit,
    private val onClosed: (Throwable?) -> Unit,
    // Must reuse whatever buffered DataInputStream the caller already read the
    // handshake frame from — a second, independent Protocol.input() wrapping the
    // same socket stream would buffer-ahead and swallow bytes the first one left
    // unread, silently dropping whatever frame came right after the handshake.
    private val input: java.io.DataInputStream = Protocol.input(socket.getInputStream()),
) : Thread("device-control-reader") {
    @Volatile private var stopped = false

    init {
        isDaemon = true
    }

    override fun run() {
        try {
            while (!stopped) {
                val frame = Protocol.readFrame(input)
                if (stopped) break
                onFrame(frame)
            }
            onClosed(null)
        } catch (e: IOException) {
            if (!stopped) onClosed(e)
        } catch (e: Exception) {
            if (!stopped) onClosed(e)
        }
    }

    fun stopReading() {
        stopped = true
        runCatching { socket.close() }
    }
}
