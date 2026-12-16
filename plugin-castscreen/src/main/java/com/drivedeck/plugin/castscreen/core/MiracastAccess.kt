package com.drivedeck.plugin.castscreen.core

/**
 * How this head unit becomes visible to phones as a Miracast display, and the events
 * of a phone joining. Android lets only system apps advertise as a display, so one of:
 *  - the firmware already advertises one ([Mode.FIRMWARE]): then Android's own Wi-Fi
 *    Direct handles the connection and we only pick up the phone's address;
 *  - our helper runs as the shell (ADB, Shizuku) or root user and advertises for us
 *    ([Mode.HELPER]). It keeps running after Cast Screen closes (until a reboot), paused,
 *    so setup is needed once per boot at most.
 *
 * All callbacks run on the main thread. Implemented in the `setup` package; the
 * Miracast receiver consumes [sessionListener].
 */
abstract class MiracastAccess {
    enum class Mode {
        /** Still finding out (first second or so). */
        CHECKING,
        /** The firmware advertises a Miracast display itself: no setup needed. */
        FIRMWARE,
        /** Our helper is running and allowed: setup done. */
        HELPER,
        /** Not visible yet: one of the setup options is needed. */
        NONE,
    }

    interface SessionListener {
        /** A phone joined the Wi-Fi Direct group; its RTSP server is at [sourceIp]:[rtspPort]. */
        fun onSourceConnected(sourceIp: String, rtspPort: Int, localIp: String, peerName: String?)
        /** The phone left (or the group fell apart). */
        fun onSourceDisconnected()
    }

    /** Set by the Miracast receiver. */
    var sessionListener: SessionListener? = null

    private val listeners = LinkedHashSet<Runnable>()
    fun addListener(l: Runnable) { listeners += l }
    fun removeListener(l: Runnable) { listeners -= l }
    /** Implementations call this (on the main thread) whenever [mode] / [detail] / availability change. */
    protected fun changed() = listeners.toList().forEach { it.run() }

    abstract fun mode(): Mode
    /** One line for settings: "Allowed through Shizuku", "Built-in display found", "Not allowed yet". */
    abstract fun detail(): String

    /** This unit's Android is known to refuse Miracast to apps, even through ADB. */
    open fun blocked(): Boolean = false

    /** Start watching (live status). Called when Cast Screen opens, whether Miracast is on or not. */
    abstract fun start()
    /** Stop advertising (the helper stays, paused) and stop watching. Called when it closes. */
    abstract fun stop()

    /**
     * The Miracast receiver turns this on in its start() and off in its stop(): while on
     * (and allowed), this unit is advertised as a display and phone joins reach
     * [sessionListener]. Remembered if set before access is allowed: advertising begins
     * as soon as it is.
     */
    abstract fun setAdvertising(on: Boolean)

    /** The name phones see; called at start and when it changes in settings. */
    abstract fun setDeviceName(name: String)
    /** End the current phone's connection (leave the Wi-Fi Direct group). */
    abstract fun disconnect()

    // ---- setup options (each reports a short result message) ----

    /** Start the helper through ADB at [host]:[port] (network ADB / `adb tcpip`). */
    abstract fun connectAdb(host: String, port: Int, done: (ok: Boolean, message: String) -> Unit)
    /** Android 11+ Wireless debugging: pair with the code shown on this unit, then connect. */
    abstract fun pairAdb(host: String, pairingPort: Int, code: String, done: (ok: Boolean, message: String) -> Unit)
    /** Wireless debugging already knows this app (paired earlier): [allowPaired] needs no code. */
    abstract fun isPaired(): Boolean
    /** Checks [isPaired] against the unit in the background (no prompt); reports through listeners. */
    abstract fun checkPaired()
    /** Start the helper through Wireless debugging, using the earlier pairing. */
    abstract fun allowPaired(done: (ok: Boolean, message: String) -> Unit)
    abstract fun rootAvailable(): Boolean
    abstract fun useRoot(done: (ok: Boolean, message: String) -> Unit)
    /** Shizuku installed (and running). */
    abstract fun shizukuAvailable(): Boolean
    abstract fun useShizuku(done: (ok: Boolean, message: String) -> Unit)
    /** What to type on a computer with this unit plugged in / on the same network. */
    abstract fun manualCommand(): String
}
