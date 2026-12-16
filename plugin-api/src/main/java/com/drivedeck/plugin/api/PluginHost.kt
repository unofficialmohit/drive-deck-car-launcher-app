package com.drivedeck.plugin.api

/** What DriveDeck shares with a plugin. All calls are on the main thread. */
interface PluginHost {
    /** Speed shown on DriveDeck's speedometer, km/h, or null if unknown. */
    fun speedKmh(): Float?

    /** Direction of travel in degrees (0 = north), or null if unknown. */
    fun bearing(): Float?

    /** True when the user chose mph in DriveDeck's settings. */
    fun useMph(): Boolean

    /** Current theme colours (ARGB), so plugins match DriveDeck. */
    fun backgroundColor(): Int
    fun surfaceColor(): Int
    fun textPrimaryColor(): Int
    fun textSecondaryColor(): Int

    /** Live accent: the speed colour when Speed colours is on, else the theme accent. */
    fun accentColor(): Int

    /** API 2: true while DriveDeck's current source (local or Bluetooth) is playing. */
    fun isMusicPlaying(): Boolean

    /**
     * API 2: ask the user for an Android runtime permission DriveDeck declares
     * (e.g. RECORD_AUDIO, which Android requires for audio visualizers). The
     * plugin is paused and resumed around the dialog; re-check in onResume.
     */
    fun requestPermission(permission: String)

    /** API 3: the song playing now (local or Bluetooth), or null when there is none. */
    fun currentTrack(): PluginTrack?

    /** API 3: playback position of [currentTrack] in ms (estimated for Bluetooth). */
    fun positionMs(): Long

    /** API 3: seek the current local song (ignored for Bluetooth). */
    fun seekTo(ms: Long)

    /** API 3: close the full-screen plugin view DriveDeck opened (e.g. lyrics). */
    fun closeScreen()

    /** API 5: length of the song playing now in ms (0 if unknown). */
    fun durationMs(): Long

    /** API 5: transport for DriveDeck's current source, like its own buttons. */
    fun playPause()
    fun next()
    fun previous()

    /**
     * API 5: play [queue] from [start] in DriveDeck's own player (switches the
     * source to local music). [source] resolves URLs, extends the queue and
     * supplies lyrics; DriveDeck keeps it until another queue or a local song plays.
     */
    fun playOnline(queue: List<OnlineTrack>, start: Int, source: OnlineSource)

    /** API 5: add to the online queue, right after the current song if [playNext], else at the end. */
    fun addToOnlineQueue(tracks: List<OnlineTrack>, playNext: Boolean)

    /** API 5: the online queue (empty when a local song or Bluetooth is playing). */
    fun onlineQueue(): List<OnlineTrack>

    /** API 5: index of the current song in [onlineQueue], or -1. */
    fun onlineIndex(): Int

    /** API 5: jump to [index] in the online queue. */
    fun playOnlineAt(index: Int)

    /** API 5: remove [index] from the online queue (not the current song). */
    fun removeFromOnlineQueue(index: Int)

    /** API 5: the online song playing now, or null. */
    fun onlineTrack(): OnlineTrack?

    /** API 5: the provider's lyrics for [onlineTrack]. Blocking: call on a background thread. */
    fun onlineLyrics(): String?

    /** API 5: true when a lyrics plugin is installed and enabled. */
    fun lyricsAvailable(): Boolean

    /** API 5: open the lyrics plugin's screen for the song playing now. */
    fun openLyrics()

    /**
     * API 6: show [view] over all of DriveDeck (speedometer and dock included),
     * e.g. a video. Back calls [onBack] (the plugin decides what to do, usually
     * [closeFullScreen]). DriveDeck closes it itself when the plugin closes.
     */
    fun showFullScreen(view: android.view.View, onBack: Runnable)

    /** API 6: remove the view shown with [showFullScreen]. */
    fun closeFullScreen()

    /**
     * API 6: the plugin plays its own sound (a video). While true, DriveDeck
     * pauses its music player and silences the Bluetooth stream on the unit
     * (nothing is sent to the phone); false restores the Bluetooth stream.
     */
    fun setPluginAudio(active: Boolean)

    /**
     * API 7: a video player provided by another installed plugin (the Video plugin's
     * VLC), or null when none is installed. Show its [VideoController.view] with
     * [showFullScreen] and call [VideoController.release] when done.
     */
    fun videoPlayer(events: VideoEvents): VideoController?

    /** API 7: true when [videoPlayer] would return a player. */
    fun hasVideoPlayer(): Boolean

    /**
     * New in plugin API 7.4: car media buttons go to [controls] while the plugin's audio is on
     * (see [PluginMediaControls]). Call again with the same object when its state changes; null
     * to let go. An older DriveDeck lacks this method: guard the call (runCatching).
     */
    fun setMediaControls(controls: PluginMediaControls?)

    /**
     * API 7: tell Android's media index about a file the plugin saved in shared
     * storage (Music, Movies…), so music and video apps (and DriveDeck) list it.
     */
    fun scanMediaFile(path: String)

    fun addPlaybackListener(listener: PlaybackListener)
    fun removePlaybackListener(listener: PlaybackListener)

    fun addListener(listener: Listener)
    fun removeListener(listener: Listener)

    interface Listener {
        /** New speed / heading (about once a second while driving). */
        fun onDriveUpdate(speedKmh: Float?, bearing: Float?)

        /** Theme or accent colour changed: re-read the colours. */
        fun onColorsChanged()
    }
}
