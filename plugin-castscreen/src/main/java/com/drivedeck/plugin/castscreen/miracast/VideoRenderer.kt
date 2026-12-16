// Adapted from MiracastReceiver (MIT, weekdayjast) and castku (MIT, yoelkh).
package com.drivedeck.plugin.castscreen.miracast

import android.util.Log
import android.view.Surface

/**
 * Feeds H.264 access units from [TsDemuxer] to an [AvcDecoder] on the mirror surface,
 * "decode on arrival": no buffering, no clock. Runs on the demux thread.
 *
 *  - Parameter sets (SPS/PPS) travel in-band before each IDR; the decoder is (re)built
 *    from them, and again whenever they change (the phone rotated / Windows changed mode).
 *  - After loss, a decoder stall or a new decoder, frames are dropped until the next
 *    IDR, and [requestIdr] asks the source for one (WFD M13) instead of waiting seconds.
 *  - The surface comes and goes ([surface] null while DriveDeck is hidden): units from the
 *    last IDR are kept briefly so the picture comes back at once when it returns.
 */
internal class VideoRenderer(
    private val surface: () -> Surface?,
    private val requestIdr: () -> Unit,
    private val onFirstFrame: () -> Unit,
    private val onVideoSize: (Int, Int) -> Unit,
) {
    private class Held(val data: ByteArray, val ptsUs: Long)
    // Note: [waitIdr] gates only a fresh decoder (it has no reference picture yet).

    private var decoder: AvcDecoder? = null
    private var configuredSurface: Surface? = null
    private var configuredSps: ByteArray? = null
    private var sps: ByteArray? = null
    private var pps: ByteArray? = null
    private var waitIdr = true
    private val pending = ArrayDeque<Held>()
    private var pendingBytes = 0
    @Volatile private var stopped = false
    private var lastSize = 0 to 0
    private var retryBuildAtMs = 0L

    /**
     * Packets were lost (the damaged frame itself is already dropped by the demuxer). Once
     * the decoder has had a keyframe, keep feeding it: it conceals the damage (a brief smear)
     * until the fresh keyframe asked for here arrives. Waiting for that keyframe instead
     * meant a black screen whenever the link stayed lossy (a busy Wi-Fi Direct channel
     * loses some packet of nearly every keyframe), since phones send one only every few
     * seconds or on request.
     */
    fun onLoss() {
        clearPending()
        if (decoder == null) waitIdr = true
        requestIdr() // rate-limited by the session
    }

    fun onAccessUnit(unit: ByteArray, ptsUs: Long) {
        if (stopped) return
        val idr = captureParameterSets(unit)
        val s = surface()
        if (s == null || !s.isValid) {
            releaseDecoder()
            keepForLater(unit, ptsUs, idr)
            return
        }

        val d = decoder
        if (d != null && s !== configuredSurface && d.setSurface(s)) configuredSurface = s
        val spsChanged = idr && configuredSps != null && !configuredSps.contentEquals(sps)
        if (decoder == null || s !== configuredSurface || spsChanged || decoder?.healthy == false) {
            if (!buildDecoder(s)) {
                if (sps == null || pps == null) requestIdr() // missed the parameter sets: ask again
                return
            }
        }

        if (pending.isNotEmpty()) {
            if (!idr) for (p in pending) decode(p.data, p.ptsUs, containsIdr(p.data))
            clearPending()
        }
        decode(unit, ptsUs, idr)
    }

    private fun decode(unit: ByteArray, ptsUs: Long, idr: Boolean) {
        if (waitIdr) {
            if (!idr) return
            waitIdr = false
        }
        val d = decoder ?: return
        // A low-latency decoder frees an input buffer within a frame; a longer wait means it's
        // stuck or far behind, and resyncing on a fresh IDR beats building up delay.
        val started = System.nanoTime()
        while (!stopped) {
            when (d.queue(unit, ptsUs, 10_000)) {
                1 -> return
                -1 -> break
            }
            if (System.nanoTime() - started > 120_000_000L) break
        }
        if (stopped) return
        Log.w(TAG, "decoder input stalled or failed; resync on next IDR")
        if (!d.healthy) releaseDecoder()
        waitIdr = true
        clearPending()
        requestIdr()
    }

    private fun buildDecoder(s: Surface): Boolean {
        val spsBytes = sps ?: return false
        val ppsBytes = pps ?: return false
        if (android.os.SystemClock.elapsedRealtime() < retryBuildAtMs) return false
        releaseDecoder()
        val (w, h) = AvcDecoder.spsSize(spsBytes) ?: (1920 to 1080)
        if (lastSize != w to h) { lastSize = w to h; onVideoSize(w, h) }
        val d = AvcDecoder.create(s, spsBytes, ppsBytes, w, h, onFirstFrame, onVideoSize) ?: run {
            Log.w(TAG, "no H.264 decoder could start at ${w}x$h")
            retryBuildAtMs = android.os.SystemClock.elapsedRealtime() + 2000
            return false
        }
        decoder = d
        configuredSurface = s
        configuredSps = spsBytes
        waitIdr = true
        // Unless the unit being handled is itself the IDR, ask for a fresh one now.
        requestIdr()
        return true
    }

    private fun keepForLater(unit: ByteArray, ptsUs: Long, idr: Boolean) {
        if (idr) clearPending() else if (pending.isEmpty()) return
        if (pending.size >= MAX_PENDING || unit.size > MAX_PENDING_BYTES - pendingBytes) { clearPending(); return }
        pending.addLast(Held(unit, ptsUs))
        pendingBytes += unit.size
    }

    private fun clearPending() { pending.clear(); pendingBytes = 0 }

    /** Updates SPS/PPS from the unit; true if it holds an IDR slice. */
    private fun captureParameterSets(unit: ByteArray): Boolean {
        var idr = false
        forEachNal(unit) { start, end ->
            when (unit[start].toInt() and 0x1F) {
                5 -> idr = true
                7 -> sps = withStartCode(unit, start, end)
                8 -> pps = withStartCode(unit, start, end)
            }
        }
        return idr
    }

    private fun containsIdr(unit: ByteArray): Boolean {
        var idr = false
        forEachNal(unit) { start, _ -> if ((unit[start].toInt() and 0x1F) == 5) idr = true }
        return idr
    }

    private fun withStartCode(d: ByteArray, start: Int, end: Int): ByteArray {
        val out = ByteArray(4 + end - start)
        out[3] = 1
        System.arraycopy(d, start, out, 4, end - start)
        return out
    }

    private inline fun forEachNal(d: ByteArray, action: (start: Int, end: Int) -> Unit) {
        var i = 0
        var nalStart = -1
        while (i + 3 <= d.size) {
            if (d[i].toInt() == 0 && d[i + 1].toInt() == 0 && d[i + 2].toInt() == 1) {
                if (nalStart >= 0) {
                    // A 4-byte start code leaves one zero at the end of the previous NAL.
                    var end = i
                    if (end > nalStart && d[end - 1].toInt() == 0) end--
                    if (end > nalStart) action(nalStart, end)
                }
                i += 3
                nalStart = i
            } else {
                i++
            }
        }
        if (nalStart in 0 until d.size) action(nalStart, d.size)
    }

    private fun releaseDecoder() {
        decoder?.release()
        decoder = null
        configuredSurface = null
    }

    private val resyncFlag = java.util.concurrent.atomic.AtomicBoolean(false)

    /** Receive thread: packets were dropped wholesale; the demux thread resyncs at its next turn. */
    fun requestResync() = resyncFlag.set(true)

    /** Demux thread. */
    fun takeResync(): Boolean = resyncFlag.getAndSet(false)

    /** Any thread: stop work soon; [release] on the demux thread frees the codec. */
    fun requestStop() { stopped = true }

    fun release() {
        stopped = true
        releaseDecoder()
        clearPending()
    }

    private companion object {
        const val TAG = "CastScreen/Miracast"
        const val MAX_PENDING = 120
        const val MAX_PENDING_BYTES = 8 * 1024 * 1024
    }
}
