package com.drivedeck.plugin.castscreen.setup.adb

import java.io.DataInputStream
import java.io.IOException
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.nio.ByteBuffer
import java.nio.charset.StandardCharsets
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Android 11+ Wireless debugging pairing ("Pair device with pairing code"), the client side of
 * adb's pairing_connection / pairing_auth: TLS 1.3, SPAKE2 with code + TLS exporter as the
 * password, then our ADB public key exchanged under AES-128-GCM. Afterwards adbd trusts
 * [AdbKey] for TLS connections. Blocking: call off the main thread.
 */
internal object AdbPairing {
    class WrongCode : IOException("Wrong pairing code (or it expired): try a new one")

    private const val HEADER_VERSION = 1
    private const val TYPE_SPAKE2 = 0
    private const val TYPE_PEER_INFO = 1
    private const val PEER_INFO_SIZE = 8192
    private const val ADB_RSA_PUB_KEY = 0
    private val CLIENT_NAME = "adb pair client\u0000".toByteArray(StandardCharsets.US_ASCII)
    private val SERVER_NAME = "adb pair server\u0000".toByteArray(StandardCharsets.US_ASCII)
    private const val EXPORT_LABEL = "adb-label\u0000"
    private val HKDF_INFO = "adb pairing_auth aes-128-gcm key".toByteArray(StandardCharsets.US_ASCII)

    fun pair(host: String, port: Int, code: String, key: AdbKey) {
        val plain = Socket()
        plain.connect(InetSocketAddress(host, port), 5000)
        plain.tcpNoDelay = true
        plain.soTimeout = 15_000
        val tls = try {
            Tls.client(plain, host, key, needExporter = true).also { it.startHandshake() }
        } catch (e: Exception) {
            runCatching { plain.close() }
            throw IOException("Couldn't reach the pairing service at $host:$port (${e.message})", e)
        }
        tls.use { s ->
            val ekm = Tls.exportKeyingMaterial(s, EXPORT_LABEL, 64)
            val password = code.trim().toByteArray(StandardCharsets.UTF_8) + ekm
            val spake = Spake2(alice = true, myName = CLIENT_NAME, theirName = SERVER_NAME)
            val input = DataInputStream(s.inputStream)
            val out = s.outputStream

            writePacket(out, TYPE_SPAKE2, spake.generateMsg(password))
            val theirMsg = readPacket(input, TYPE_SPAKE2)
            val shared = try {
                spake.processMsg(theirMsg)
            } catch (e: Exception) {
                throw WrongCode()
            }
            val aesKey = hkdf(shared, HKDF_INFO, 16)

            val info = ByteArray(PEER_INFO_SIZE)
            info[0] = ADB_RSA_PUB_KEY.toByte()
            val pub = key.adbPublicKey().toByteArray(StandardCharsets.UTF_8)
            pub.copyInto(info, 1, 0, minOf(pub.size, PEER_INFO_SIZE - 2))
            writePacket(out, TYPE_PEER_INFO, gcm(Cipher.ENCRYPT_MODE, aesKey, 0, info))

            val theirInfo = readPacket(input, TYPE_PEER_INFO)
            try {
                gcm(Cipher.DECRYPT_MODE, aesKey, 0, theirInfo)
            } catch (e: Exception) {
                throw WrongCode() // a different code gives a different key: the tag fails
            }
        }
    }

    private fun writePacket(out: OutputStream, type: Int, payload: ByteArray) {
        val h = ByteBuffer.allocate(6) // big-endian length, as adb writes it (htonl)
        h.put(HEADER_VERSION.toByte()).put(type.toByte()).putInt(payload.size)
        out.write(h.array())
        out.write(payload)
        out.flush()
    }

    private fun readPacket(input: DataInputStream, expectType: Int): ByteArray {
        val h = ByteArray(6)
        try {
            input.readFully(h)
        } catch (e: java.io.EOFException) {
            throw WrongCode() // adbd hangs up when the exchange fails
        }
        val b = ByteBuffer.wrap(h)
        val version = b.get().toInt()
        val type = b.get().toInt()
        val len = b.int
        if (version != HEADER_VERSION || type != expectType || len <= 0 || len > 2 * PEER_INFO_SIZE) {
            throw IOException("Unexpected answer from the pairing service")
        }
        return ByteArray(len).also { input.readFully(it) }
    }

    /** AES-128-GCM with adb's nonce: the 64-bit message counter, little-endian, zero-padded to 12. */
    private fun gcm(mode: Int, key: ByteArray, counter: Long, data: ByteArray): ByteArray {
        val nonce = ByteArray(12)
        for (i in 0 until 8) nonce[i] = (counter ushr (8 * i)).toByte()
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(mode, SecretKeySpec(key, "AES"), GCMParameterSpec(128, nonce))
        return c.doFinal(data)
    }

    /** HKDF-SHA256 with an empty salt (= 32 zero bytes for HMAC). */
    private fun hkdf(ikm: ByteArray, info: ByteArray, length: Int): ByteArray {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(ByteArray(32), "HmacSHA256"))
        val prk = mac.doFinal(ikm)
        mac.init(SecretKeySpec(prk, "HmacSHA256"))
        val out = ByteArray(length)
        var t = ByteArray(0)
        var pos = 0
        var i = 1
        while (pos < length) {
            mac.update(t)
            mac.update(info)
            mac.update(i.toByte())
            t = mac.doFinal()
            val n = minOf(t.size, length - pos)
            t.copyInto(out, pos, 0, n)
            pos += n
            i++
        }
        return out
    }
}
