package com.drivedeck.plugin.visualizer

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.audiofx.Visualizer
import android.os.Process
import android.os.SystemClock
import com.drivedeck.plugin.api.PluginHost
import kotlin.math.hypot
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/**
 * One shared audio tap for every visualizer view. It listens to Android's
 * output mix (audio session 0), so it reacts to whatever the unit plays:
 * DriveDeck's own player, Bluetooth music, other apps.
 *
 * Views read [bands] (64 log-spaced bands, 0..1) and [wave] (-1..1) each frame.
 */
internal object AudioCapture {
    const val BANDS = 64
    const val WAVE = 256

    enum class Status { OFF, OK, NO_PERMISSION, UNAVAILABLE }

    val bands = FloatArray(BANDS)
    val wave = FloatArray(WAVE)
    var status = Status.OFF
        private set

    /** Uptime of the last capture; views fade out when data stops (music paused). */
    var lastDataAt = 0L
        private set

    private var viz: Visualizer? = null
    private val raw0 = FloatArray(BANDS)
    private var gain = 0.5f
    private var users = 0
    private var edgesFor = -1
    private val lo = IntArray(BANDS)
    private val hi = IntArray(BANDS)

    private var asked = false

    /** Start listening (shared). Asks for the permission once per run unless [askAgain]. */
    fun acquire(context: Context, host: PluginHost, askAgain: Boolean = false) {
        users++
        if (askAgain) asked = false
        if (viz == null) start(context, host)
    }

    fun release() {
        users = max(0, users - 1)
        if (users == 0) stop()
    }

    /** User-facing reason the visualizer can't run, or null when it can. */
    fun problem(): String? = when (status) {
        Status.NO_PERMISSION -> "Allow audio access to see the visualizer"
        Status.UNAVAILABLE -> "This unit doesn't share its audio with visualizers"
        else -> null
    }

    fun hasPermission(context: Context) =
        context.checkPermission(Manifest.permission.RECORD_AUDIO, Process.myPid(), Process.myUid()) ==
            PackageManager.PERMISSION_GRANTED

    private fun start(context: Context, host: PluginHost) {
        if (!hasPermission(context)) {
            status = Status.NO_PERMISSION
            // Once per run: a "Deny" must not bring the dialog straight back.
            if (!asked) {
                asked = true
                host.requestPermission(Manifest.permission.RECORD_AUDIO)
            }
            return
        }
        status = try {
            val v = Visualizer(0) // 0 = the output mix: everything the unit plays
            v.enabled = false
            val range = Visualizer.getCaptureSizeRange()
            v.captureSize = min(1024, range[1]).coerceAtLeast(range[0])
            v.setDataCaptureListener(listener, Visualizer.getMaxCaptureRate(), true, true)
            v.enabled = true
            viz = v
            Status.OK
        } catch (t: Throwable) {
            Status.UNAVAILABLE
        }
    }

    private fun stop() {
        viz?.let { v ->
            runCatching { v.enabled = false }
            runCatching { v.setDataCaptureListener(null, 0, false, false) }
            runCatching { v.release() }
        }
        viz = null
        status = Status.OFF
        bands.fill(0f)
        wave.fill(0f)
    }

    private val listener = object : Visualizer.OnDataCaptureListener {
        override fun onWaveFormDataCapture(v: Visualizer, data: ByteArray, samplingRate: Int) {
            val n = data.size
            if (n == 0) return
            for (i in 0 until WAVE) {
                val b = data[i * n / WAVE].toInt() and 0xFF
                wave[i] = (b - 128) / 128f
            }
            lastDataAt = SystemClock.uptimeMillis()
        }

        override fun onFftDataCapture(v: Visualizer, fft: ByteArray, samplingRate: Int) {
            val bins = fft.size / 2
            if (bins < 4) return
            if (edgesFor != bins * 31 + samplingRate) computeEdges(bins, samplingRate)
            var loudest = 0f
            for (b in 0 until BANDS) {
                var peak = 0f
                for (k in lo[b]..hi[b]) {
                    val m = hypot(fft[2 * k].toFloat(), fft[2 * k + 1].toFloat())
                    if (m > peak) peak = m
                }
                // Log scale (≈ dB) above a noise floor, gentle tilt so treble isn't drowned by bass.
                val raw = log10(1f + peak) / LOG_FULL * (0.8f + 0.75f * b / BANDS)
                val level = ((raw - FLOOR) / (1f - FLOOR)).coerceIn(0f, 1f)
                raw0[b] = level
                if (level > loudest) loudest = level
            }
            // Automatic gain: the loudest recent band reaches ~95 %, so quiet songs
            // still move and loud ones keep contrast. Falls back slowly (~3 s).
            gain = if (loudest > gain) loudest else gain * 0.985f + loudest * 0.015f
            val g = 0.95f / gain.coerceAtLeast(0.25f)
            for (b in 0 until BANDS) {
                val v = (raw0[b] * g).coerceIn(0f, 1f)
                bands[b] = v * v * (3f - 2f * v) // smoothstep: more contrast between beats and quiet
            }

            lastDataAt = SystemClock.uptimeMillis()
        }
    }

    /** Log-spaced bands from 40 Hz to 10 kHz (Bluetooth audio has little above), each ≥ 1 FFT bin. */
    private fun computeEdges(bins: Int, samplingRateMilliHz: Int) {
        edgesFor = bins * 31 + samplingRateMilliHz
        val nyquist = samplingRateMilliHz / 2000f
        val binHz = nyquist / bins
        var prev = 1
        for (b in 0 until BANDS) {
            val fHi = 40f * (10000f / 40f).pow((b + 1f) / BANDS)
            val end = (fHi / binHz).toInt().coerceIn(prev, bins - 1)
            lo[b] = prev
            hi[b] = end
            prev = min(end + 1, bins - 1)
        }
    }

    private val LOG_FULL = log10(1f + 96f)
    private const val FLOOR = 0.3f
}
