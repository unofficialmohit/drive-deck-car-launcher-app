package com.drivedeck.plugin.api

/**
 * New in plugin API 7.4: lets a plugin that plays its own sound (a video, see
 * [PluginHost.setPluginAudio]) take the car's media buttons, just like DriveDeck's own music:
 * steering-wheel and Bluetooth keys, the media notification, the car's own media display.
 *
 * Register with [PluginHost.setMediaControls] while playing; while the plugin's audio is on,
 * DriveDeck sends play / pause / next / previous / seek here instead of to its music (or the
 * phone). Call [PluginHost.setMediaControls] again with the same object whenever the title or
 * play state changes, and with null when the player closes. All calls come on the main thread.
 *
 * An older DriveDeck lacks [PluginHost.setMediaControls]: guard the call (runCatching).
 */
abstract class PluginMediaControls {
    open fun play() {}
    open fun pause() {}
    open fun next() {}
    open fun previous() {}
    open fun seekTo(ms: Long) {}

    // Shown on the car's media display and in DriveDeck's media notification.
    open fun title(): String? = null
    open fun subtitle(): String? = null
    open fun isPlaying(): Boolean = false
    open fun positionMs(): Long = 0L
    /** 0 when unknown / live. */
    open fun durationMs(): Long = 0L
}
