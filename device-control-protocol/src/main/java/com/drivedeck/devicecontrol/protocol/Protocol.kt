package com.drivedeck.devicecontrol.protocol

import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.io.InputStream
import java.io.OutputStream

/**
 * Wire format shared by the Device Control plugin (head unit) and the Device
 * Control phone app. Plain TCP, one connection per session, length-prefixed
 * binary frames (no TLS, no ADB): both sides are on the same Wi-Fi and the
 * user approves each capture on-screen, so nothing here needs to be encrypted
 * or authenticated beyond "connected to the right IP".
 *
 * Frame on the wire: [1 byte type][4 byte big-endian length][payload].
 */
object Protocol {
    const val PORT = 48721
    /** mDNS/NSD service type the head unit advertises itself under. */
    const val SERVICE_TYPE = "_drivedeckdc._tcp."
    const val SERVICE_NAME_PREFIX = "DriveDeck-"

    object Type {
        const val HELLO: Byte = 1
        const val HELLO_ACK: Byte = 2
        const val VIDEO_CONFIG: Byte = 3
        const val VIDEO_FRAME: Byte = 4
        const val TOUCH: Byte = 5
        const val GLOBAL_KEY: Byte = 6
        const val PING: Byte = 7
        const val PONG: Byte = 8
        const val BYE: Byte = 9
        const val AUDIO_CONFIG: Byte = 10
        const val AUDIO_FRAME: Byte = 11
    }

    /** What the connecting side wants from the socket. */
    object Role {
        /** "Show me your screen and let me control it." */
        const val VIEW_PEER: Byte = 0
        /** "I'm about to stream you my own screen." */
        const val SHOW_PEER: Byte = 1
    }

    object TouchAction {
        const val DOWN: Byte = 0
        const val MOVE: Byte = 1
        const val UP: Byte = 2
        const val CANCEL: Byte = 3
    }

    object GlobalKey {
        const val BACK: Byte = 0
        const val HOME: Byte = 1
    }

    // ------------------------------------------------------------------ framing

    @Throws(java.io.IOException::class)
    fun writeFrame(out: OutputStream, type: Byte, payload: ByteArray) {
        val d = if (out is DataOutputStream) out else DataOutputStream(out)
        synchronized(out) {
            d.writeByte(type.toInt())
            d.writeInt(payload.size)
            d.write(payload)
            d.flush()
        }
    }

    class Frame(val type: Byte, val payload: ByteArray)

    /** Blocks until a full frame arrives. Throws EOFException when the peer closed the socket. */
    @Throws(java.io.IOException::class)
    fun readFrame(input: DataInputStream): Frame {
        val type = input.readByte()
        val len = input.readInt()
        if (len < 0 || len > MAX_FRAME) throw EOFException("Bad frame length $len")
        val payload = ByteArray(len)
        input.readFully(payload)
        return Frame(type, payload)
    }

    fun input(stream: InputStream): DataInputStream = DataInputStream(stream.buffered(64 * 1024))

    private const val MAX_FRAME = 8 * 1024 * 1024

    // ------------------------------------------------------------------ messages

    fun hello(deviceName: String, role: Byte): ByteArray {
        val nameBytes = deviceName.toByteArray(Charsets.UTF_8)
        return buffer(1 + 2 + nameBytes.size) {
            writeByte(role.toInt())
            writeShort(nameBytes.size)
            write(nameBytes)
        }
    }

    class Hello(val role: Byte, val deviceName: String)

    fun parseHello(payload: ByteArray): Hello {
        val d = DataInputStream(payload.inputStream())
        val role = d.readByte()
        val len = d.readUnsignedShort()
        val name = ByteArray(len).also { d.readFully(it) }.toString(Charsets.UTF_8)
        return Hello(role, name)
    }

    fun helloAck(ok: Boolean, message: String): ByteArray {
        val msgBytes = message.toByteArray(Charsets.UTF_8)
        return buffer(1 + 2 + msgBytes.size) {
            writeByte(if (ok) 1 else 0)
            writeShort(msgBytes.size)
            write(msgBytes)
        }
    }

    class HelloAck(val ok: Boolean, val message: String)

    fun parseHelloAck(payload: ByteArray): HelloAck {
        val d = DataInputStream(payload.inputStream())
        val ok = d.readByte().toInt() != 0
        val len = d.readUnsignedShort()
        val msg = ByteArray(len).also { d.readFully(it) }.toString(Charsets.UTF_8)
        return HelloAck(ok, msg)
    }

    fun videoConfig(width: Int, height: Int, mime: String): ByteArray {
        val mimeBytes = mime.toByteArray(Charsets.UTF_8)
        return buffer(4 + 4 + 2 + mimeBytes.size) {
            writeInt(width)
            writeInt(height)
            writeShort(mimeBytes.size)
            write(mimeBytes)
        }
    }

    class VideoConfig(val width: Int, val height: Int, val mime: String)

    fun parseVideoConfig(payload: ByteArray): VideoConfig {
        val d = DataInputStream(payload.inputStream())
        val w = d.readInt()
        val h = d.readInt()
        val len = d.readUnsignedShort()
        val mime = ByteArray(len).also { d.readFully(it) }.toString(Charsets.UTF_8)
        return VideoConfig(w, h, mime)
    }

    /** [keyFrame] also covers codec-config buffers (SPS/PPS), which must reach the decoder first. */
    fun videoFrame(presentationTimeUs: Long, keyFrame: Boolean, data: ByteArray, offset: Int, size: Int): ByteArray =
        buffer(9 + size) {
            writeLong(presentationTimeUs)
            writeByte(if (keyFrame) 1 else 0)
            write(data, offset, size)
        }

    class VideoFrame(val presentationTimeUs: Long, val keyFrame: Boolean, val data: ByteArray)

    fun parseVideoFrame(payload: ByteArray): VideoFrame {
        val d = DataInputStream(payload.inputStream())
        val pts = d.readLong()
        val key = d.readByte().toInt() != 0
        val data = payload.copyOfRange(9, payload.size)
        return VideoFrame(pts, key, data)
    }

    /** [x]/[y] are normalized 0..1 against the source device's screen, resolution-independent. */
    fun touch(action: Byte, x: Float, y: Float): ByteArray = buffer(9) {
        writeByte(action.toInt())
        writeInt(java.lang.Float.floatToIntBits(x))
        writeInt(java.lang.Float.floatToIntBits(y))
    }

    class Touch(val action: Byte, val x: Float, val y: Float)

    fun parseTouch(payload: ByteArray): Touch {
        val d = DataInputStream(payload.inputStream())
        val action = d.readByte()
        val x = java.lang.Float.intBitsToFloat(d.readInt())
        val y = java.lang.Float.intBitsToFloat(d.readInt())
        return Touch(action, x, y)
    }

    /** Raw PCM-16, sent once before the first [AUDIO_FRAME]. */
    fun audioConfig(sampleRate: Int, channelCount: Int): ByteArray = buffer(8) {
        writeInt(sampleRate)
        writeInt(channelCount)
    }

    class AudioConfig(val sampleRate: Int, val channelCount: Int)

    fun parseAudioConfig(payload: ByteArray): AudioConfig {
        val d = DataInputStream(payload.inputStream())
        return AudioConfig(d.readInt(), d.readInt())
    }

    /** A chunk of raw PCM-16 samples, interleaved if stereo. */
    fun audioFrame(data: ByteArray, offset: Int, size: Int): ByteArray = buffer(size) { write(data, offset, size) }

    fun globalKey(key: Byte): ByteArray = byteArrayOf(key)
    fun parseGlobalKey(payload: ByteArray): Byte = payload[0]

    private inline fun buffer(capacity: Int, block: DataOutputStream.() -> Unit): ByteArray {
        val bytes = java.io.ByteArrayOutputStream(capacity)
        DataOutputStream(bytes).apply(block)
        return bytes.toByteArray()
    }
}
