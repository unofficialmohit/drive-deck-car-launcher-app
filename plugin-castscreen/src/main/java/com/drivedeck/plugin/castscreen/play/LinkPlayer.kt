package com.drivedeck.plugin.castscreen.play

/**
 * Plays a link a phone sent (DLNA, AirPlay video), full screen, remote-controlled by the
 * phone. VLC (Video plugin) or the built-in ExoPlayer, per settings; made with
 * [com.drivedeck.plugin.castscreen.core.CastEnv.openLink]. Call its methods on the main
 * thread; listener callbacks also come on the main thread.
 */
abstract class LinkPlayer {
    interface Listener {
        fun onPlayingChanged(playing: Boolean) {}
        fun onEnded() {}
        fun onError(message: String) {}
        /** The user closed the player, or another session took the screen: tell the phone it stopped. */
        fun onClosed() {}
    }

    abstract fun play(url: String, title: String, startMs: Long = 0L, headers: Map<String, String> = emptyMap())
    abstract fun pause()
    abstract fun resume()
    abstract fun seekTo(ms: Long)
    /** 0–100. */
    abstract fun setVolume(percent: Int)
    abstract fun positionMs(): Long
    /** 0 when unknown (live or not loaded yet). */
    abstract fun durationMs(): Long
    abstract fun isPlaying(): Boolean
    abstract val isOpen: Boolean
    /** The phone stopped: close the player (doesn't call [Listener.onClosed]). */
    abstract fun stop()
}
