package com.drivedeck.plugin.castscreen.core

/** What a receiver is doing, as shown on its tile. */
enum class State {
    /** Turned off in settings. */
    OFF,
    STARTING,
    /** Discoverable: waiting for a phone. */
    LISTENING,
    /** A phone is casting. */
    CONNECTED,
    /** Can't listen until something is set up (Miracast without permission). */
    NEEDS_SETUP,
    ERROR,
}

/**
 * @param text one short line: "Listening", "Casting from Galaxy S23", "Wi-Fi is off".
 * @param address where it listens, "192.168.1.20:7000" (null when not listening).
 */
data class Status(val state: State, val text: String, val address: String? = null) {
    companion object {
        val OFF = Status(State.OFF, "Off")
        val STARTING = Status(State.STARTING, "Starting…")
    }
}

/**
 * One protocol (AirPlay, Miracast, DLNA). Runs only while Cast Screen is open:
 * [start] when the plugin opens (if enabled), [stop] when it closes or is turned off.
 *
 * Rules for implementations:
 *  - [start] and [stop] are called on the main thread and must return at once (do the
 *    work on your own threads) and be safe to call twice.
 *  - [stop] releases every socket, thread, lock, decoder and native resource, and ends any
 *    session on screen.
 *  - Call [CastEnv.statusChanged] whenever [status] changes (from any thread).
 *  - Show sessions only through [CastEnv.openMirror] / [CastEnv.openLink].
 */
interface Receiver {
    /** [com.drivedeck.plugin.castscreen.Settings.AIRPLAY] / MIRACAST / DLNA. */
    val protocol: String
    fun start()
    fun stop()
    fun status(): Status

    /**
     * The head unit's network changed (Wi-Fi joined / lost, hotspot on / off) while
     * running: rebind to the new address. Main thread; debounced by the hub.
     */
    fun onNetworkChanged() { stop(); start() }
}
