// Adapted from MiracastReceiver (MIT, weekdayjast).
package com.drivedeck.plugin.castscreen.miracast

/**
 * Single-consumer jitter window over RTP sequence numbers: a late or duplicate packet
 * isn't a 65535-packet loss, and a real gap is reported once, where it happened.
 */
internal class RtpReorderBuffer(
    private val onPayload: (bytes: ByteArray, marker: Boolean) -> Unit,
    private val onGap: (lost: Int) -> Unit,
    private val maxPackets: Int = 64,
    private val maxDelayMs: Long = 30,
) {
    private class Pending(val bytes: ByteArray, val marker: Boolean, val arrivedMs: Long)
    private val pending = HashMap<Int, Pending>()
    private var expected = -1

    fun offer(sequence: Int, payload: ByteArray, marker: Boolean, nowMs: Long) {
        val seq = sequence and 0xffff
        if (expected < 0) expected = seq
        if (distance(seq) >= 0x8000 || pending.containsKey(seq)) return
        pending[seq] = Pending(payload, marker, nowMs)
        drain(nowMs)
    }

    fun drain(nowMs: Long) {
        while (pending.isNotEmpty()) {
            val ready = pending.remove(expected)
            if (ready != null) {
                expected = (expected + 1) and 0xffff
                onPayload(ready.bytes, ready.marker)
                continue
            }
            val nearest = pending.keys.minByOrNull(::distance) ?: return
            val oldest = pending.values.minOf { it.arrivedMs }
            if (pending.size < maxPackets && distance(nearest) < maxPackets && nowMs - oldest < maxDelayMs) return
            val lost = distance(nearest)
            expected = nearest
            onGap(lost)
        }
    }

    fun reset() { pending.clear(); expected = -1 }

    private fun distance(sequence: Int) = (sequence - expected) and 0xffff
}
