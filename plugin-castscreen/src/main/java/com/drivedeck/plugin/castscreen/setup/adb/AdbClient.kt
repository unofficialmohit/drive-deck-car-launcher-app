package com.drivedeck.plugin.castscreen.setup.adb

import java.io.DataInputStream
import java.io.IOException
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketTimeoutException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.StandardCharsets

/**
 * A minimal ADB host: connects to this unit's own adbd (network ADB or Wireless debugging),
 * authenticates with [AdbKey] and runs one shell command. Classic ADB (TCP + RSA AUTH) and
 * Android 11+ TLS (adbd answers CNXN with STLS; the client certificate is the paired key).
 * Blocking: call off the main thread.
 */
internal class AdbClient private constructor(private var socket: Socket, private val key: AdbKey) : AutoCloseable {
    private var input: DataInputStream = DataInputStream(socket.getInputStream())
    private var output: OutputStream = socket.getOutputStream()
    private var maxData = 4096

    class AuthPending : IOException("Waiting for “Allow debugging” on this unit")

    private class Msg(val cmd: Int, val arg0: Int, val arg1: Int, val data: ByteArray)

    /**
     * CNXN → (AUTH token → signature → [public key, wait for the user]) or (STLS → TLS) → CNXN.
     * [onPrompt] runs when the "Allow debugging?" dialog should be on screen.
     */
    private fun handshake(host: String, onPrompt: () -> Unit, promptTimeoutMs: Int) {
        send(A_CNXN, A_VERSION, MAX_PAYLOAD, "host::features=shell_v2,cmd\u0000".toByteArray(StandardCharsets.UTF_8))
        var sentSignature = false
        var sentKey = false
        while (true) {
            val m = read()
            when (m.cmd) {
                A_CNXN -> { maxData = m.arg1.coerceIn(1024, MAX_PAYLOAD); return }
                A_STLS -> {
                    send(A_STLS, A_STLS_VERSION, 0, ByteArray(0))
                    val tls = Tls.client(socket, host, key, needExporter = false)
                    tls.startHandshake()
                    socket = tls
                    input = DataInputStream(tls.inputStream)
                    output = tls.outputStream
                }
                A_AUTH -> {
                    if (m.arg0 != AUTH_TOKEN) throw IOException("unexpected AUTH type ${m.arg0}")
                    if (!sentSignature) {
                        sentSignature = true
                        send(A_AUTH, AUTH_SIGNATURE, 0, key.sign(m.data))
                    } else if (!sentKey) {
                        sentKey = true
                        send(A_AUTH, AUTH_RSAPUBLICKEY, 0, (key.adbPublicKey() + "\u0000").toByteArray(StandardCharsets.UTF_8))
                        onPrompt()
                        socket.soTimeout = promptTimeoutMs
                    } else {
                        throw IOException("This unit refused the debugging key")
                    }
                }
                else -> Unit
            }
        }
    }

    /** Runs [command] with sh and returns its output (the helper launch returns at once). */
    fun shell(command: String, timeoutMs: Int = 15_000): String {
        socket.soTimeout = timeoutMs
        val local = 1
        send(A_OPEN, local, 0, "shell:$command\u0000".toByteArray(StandardCharsets.UTF_8))
        val out = StringBuilder()
        var remote = 0
        try {
            while (true) {
                val m = read()
                when (m.cmd) {
                    A_OKAY -> remote = m.arg0
                    A_WRTE -> {
                        out.append(String(m.data, StandardCharsets.UTF_8))
                        send(A_OKAY, local, m.arg0, ByteArray(0))
                    }
                    A_CLSE -> {
                        if (remote != 0) runCatching { send(A_CLSE, local, remote, ByteArray(0)) }
                        return out.toString()
                    }
                    else -> Unit
                }
            }
        } catch (e: SocketTimeoutException) {
            return out.toString()
        }
    }

    private fun send(cmd: Int, arg0: Int, arg1: Int, data: ByteArray) {
        val h = ByteBuffer.allocate(24).order(ByteOrder.LITTLE_ENDIAN)
        var sum = 0
        for (b in data) sum += b.toInt() and 0xff
        h.putInt(cmd).putInt(arg0).putInt(arg1).putInt(data.size).putInt(sum).putInt(cmd.inv())
        synchronized(this) {
            output.write(h.array())
            if (data.isNotEmpty()) output.write(data)
            output.flush()
        }
    }

    private fun read(): Msg {
        val h = ByteArray(24)
        input.readFully(h)
        val b = ByteBuffer.wrap(h).order(ByteOrder.LITTLE_ENDIAN)
        val cmd = b.int
        val a0 = b.int
        val a1 = b.int
        val len = b.int
        b.int // checksum (not checked by modern adbd either)
        val magic = b.int
        if (magic != cmd.inv()) throw IOException("bad ADB packet")
        if (len < 0 || len > 1 shl 20) throw IOException("bad ADB length")
        val data = ByteArray(len)
        input.readFully(data)
        return Msg(cmd, a0, a1, data)
    }

    override fun close() {
        runCatching { socket.close() }
    }

    companion object {
        private const val A_CNXN = 0x4e584e43
        private const val A_AUTH = 0x48545541
        private const val A_OPEN = 0x4e45504f
        private const val A_OKAY = 0x59414b4f
        private const val A_CLSE = 0x45534c43
        private const val A_WRTE = 0x45545257
        private const val A_STLS = 0x534c5453
        private const val A_VERSION = 0x01000001
        private const val A_STLS_VERSION = 0x01000000
        private const val MAX_PAYLOAD = 256 * 1024
        private const val AUTH_TOKEN = 1
        private const val AUTH_SIGNATURE = 2
        private const val AUTH_RSAPUBLICKEY = 3

        /**
         * Connects and authenticates. [onPrompt]: the unit is now showing "Allow debugging?"
         * (first time only); the user has [promptTimeoutMs] to accept.
         */
        fun connect(host: String, port: Int, key: AdbKey, onPrompt: () -> Unit = {}, promptTimeoutMs: Int = 60_000): AdbClient {
            val s = Socket()
            s.connect(InetSocketAddress(host, port), 5000)
            s.tcpNoDelay = true
            s.soTimeout = 10_000
            val c = AdbClient(s, key)
            try {
                c.handshake(host, onPrompt, promptTimeoutMs)
            } catch (e: SocketTimeoutException) {
                c.close()
                throw IOException("No answer from ADB at $host:$port (debugging prompt not accepted?)")
            } catch (e: Exception) {
                c.close()
                throw e
            }
            return c
        }
    }
}
