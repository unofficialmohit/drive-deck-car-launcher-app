package com.drivedeck.devicecontrol.protocol

import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.projection.MediaProjection
import android.os.Handler
import android.os.HandlerThread
import java.util.concurrent.Executors

/**
 * Captures a [MediaProjection] (this device's own screen) to H.264, calling
 * [onFrame] with each encoded buffer. Used by whichever side is being viewed
 * (the head unit when the phone is controlling it; the phone when it's
 * sharing its screen to the unit).
 */
class ScreenEncoder(
    private val projection: MediaProjection,
    private var width: Int,
    private var height: Int,
    private val densityDpi: Int,
    private val onFrame: (presentationTimeUs: Long, keyFrame: Boolean, data: ByteArray, offset: Int, size: Int) -> Unit,
    private val onStopped: (Throwable?) -> Unit,
) {
    private var codec: MediaCodec? = null
    // MediaCodec.release() does not release the input Surface obtained from
    // createInputSurface() — that Surface object holds its own native resources and
    // must be released separately, or it leaks until the GC finalizer gets to it. Left
    // unreleased across enough resize() calls, the OS runs out of codec/surface
    // resources and silently kills the whole MediaProjection session.
    private var inputSurface: android.view.Surface? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var drainThread: Thread? = null
    @Volatile private var stopped = false
    private val callbackThread = HandlerThread("device-control-projection").apply { start() }

    fun start() {
        val c = newCodec()
        val surface = c.createInputSurface()
        c.start()
        codec = c
        inputSurface = surface

        // Android 14+ requires a registered callback before createVirtualDisplay() is
        // called at all, even though it's only used here to clean up if the projection
        // is revoked out from under us.
        projection.registerCallback(object : MediaProjection.Callback() {
            override fun onStop() {
                stop()
                onStopped(null)
            }
        }, Handler(callbackThread.looper))

        virtualDisplay = projection.createVirtualDisplay(
            "DeviceControlEncoder", width, height, densityDpi,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, surface, null, Handler(callbackThread.looper),
        )

        drainThread = Thread({ drainLoop(c) }, "device-control-encoder").apply { isDaemon = true; start() }
    }

    private fun newCodec(): MediaCodec {
        val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, width, height).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
            setInteger(MediaFormat.KEY_BIT_RATE, BITRATE)
            setInteger(MediaFormat.KEY_FRAME_RATE, FRAME_RATE)
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
        }
        val c = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
        c.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        return c
    }

    /**
     * MediaProjection only allows createVirtualDisplay() to be called ONCE per token —
     * calling it again (e.g. naively rebuilding on rotation) throws a SecurityException.
     * Resize the existing VirtualDisplay instead and swap in a freshly-configured codec
     * at the new dimensions, same token, same session.
     */
    fun resize(newWidth: Int, newHeight: Int) {
        val vd = virtualDisplay ?: return
        if (newWidth == width && newHeight == height) return
        width = newWidth
        height = newHeight

        val oldCodec = codec
        val oldSurface = inputSurface
        val oldDrainThread = drainThread
        stopped = true
        oldDrainThread?.join(500)

        val c = newCodec()
        val surface = c.createInputSurface()
        c.start()
        codec = c
        inputSurface = surface

        // Releasing the old codec (and its input surface) before handing the virtual
        // display a new one avoids a case on some OEMs/Android versions where the
        // display keeps mirroring into the old, now-defunct producer and the new
        // surface silently never receives another frame after the first few already
        // in flight.
        runCatching { oldCodec?.stop() }
        runCatching { oldCodec?.release() }
        runCatching { oldSurface?.release() }

        vd.resize(width, height, densityDpi)
        vd.setSurface(surface)

        stopped = false
        drainThread = Thread({ drainLoop(c) }, "device-control-encoder").apply { isDaemon = true; start() }
    }

    private fun drainLoop(c: MediaCodec) {
        val info = MediaCodec.BufferInfo()
        var count = 0
        try {
            while (!stopped) {
                val index = c.dequeueOutputBuffer(info, 100_000)
                if (index >= 0) {
                    val buf = c.getOutputBuffer(index) ?: continue
                    val keyFrame = (info.flags and (MediaCodec.BUFFER_FLAG_KEY_FRAME or MediaCodec.BUFFER_FLAG_CODEC_CONFIG)) != 0
                    val bytes = ByteArray(info.size)
                    buf.position(info.offset)
                    buf.limit(info.offset + info.size)
                    buf.get(bytes)
                    if (info.size > 0) {
                        onFrame(info.presentationTimeUs, keyFrame, bytes, 0, bytes.size)
                        count++
                        if (count <= 3 || count % 100 == 0) android.util.Log.d("ScreenEncoder", "encoded frame #$count size=${bytes.size} key=$keyFrame")
                    }
                    c.releaseOutputBuffer(index, false)
                }
            }
            onStopped(null)
        } catch (e: Exception) {
            if (!stopped) onStopped(e)
        }
    }

    // Does NOT stop the projection itself — callers may recreate a new ScreenEncoder
    // on the same projection token (e.g. to resize after a rotation); the caller owns
    // the projection's lifecycle and must stop it when the session truly ends.
    fun stop() {
        if (stopped) return
        stopped = true
        runCatching { virtualDisplay?.release() }
        runCatching { codec?.stop() }
        runCatching { codec?.release() }
        runCatching { inputSurface?.release() }
        runCatching { callbackThread.quitSafely() }
    }

    companion object {
        private const val BITRATE = 4_000_000
        private const val FRAME_RATE = 20
    }
}

/**
 * Decodes an H.264 stream (frames handed to [feed]) onto [surface]. Used by
 * whichever side is viewing the other (the phone watching the unit; the unit
 * displaying the phone's shared screen).
 */
class ScreenDecoder(private val surface: android.view.Surface, val width: Int, val height: Int) {
    private var codec: MediaCodec? = null
    private val pool = Executors.newSingleThreadExecutor { r -> Thread(r, "device-control-decoder").apply { isDaemon = true } }
    @Volatile private var started = false

    private var fedCount = 0

    fun start() {
        val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, width, height)
        val c = MediaCodec.createDecoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
        c.configure(format, surface, null, 0)
        c.start()
        codec = c
        started = true
        android.util.Log.d("ScreenDecoder", "started decoder ${width}x${height}")
    }

    /** Call from any thread; feeding happens on a dedicated decoder thread. */
    fun feed(presentationTimeUs: Long, data: ByteArray) {
        if (!started) return
        pool.execute {
            val c = codec ?: return@execute
            try {
                val index = c.dequeueInputBuffer(100_000)
                if (index >= 0) {
                    val buf = c.getInputBuffer(index) ?: return@execute
                    buf.clear()
                    buf.put(data)
                    c.queueInputBuffer(index, 0, data.size, presentationTimeUs, 0)
                    fedCount++
                    if (fedCount <= 3 || fedCount % 100 == 0) android.util.Log.d("ScreenDecoder", "fed frame #$fedCount size=${data.size}")
                } else {
                    android.util.Log.w("ScreenDecoder", "no input buffer available (dequeueInputBuffer=$index)")
                }
                val info = MediaCodec.BufferInfo()
                var outIndex = c.dequeueOutputBuffer(info, 0)
                while (outIndex >= 0) {
                    c.releaseOutputBuffer(outIndex, true)
                    outIndex = c.dequeueOutputBuffer(info, 0)
                }
            } catch (e: Exception) {
                android.util.Log.e("ScreenDecoder", "feed() failed", e)
            }
        }
    }

    fun stop() {
        started = false
        pool.execute {
            runCatching { codec?.stop() }
            runCatching { codec?.release() }
        }
        pool.shutdown()
    }
}
