package com.drivedeck.launcher.plugin

import com.drivedeck.launcher.R
import com.drivedeck.launcher.ui.Palette
import com.drivedeck.launcher.music.MusicControls
import com.drivedeck.plugin.api.OnlineSource
import com.drivedeck.plugin.api.OnlineTrack
import com.drivedeck.plugin.api.PlaybackListener
import com.drivedeck.plugin.api.PluginHost
import com.drivedeck.plugin.api.PluginTrack

/** DriveDeck's side of [PluginHost]; MainActivity feeds it speed and colour changes. */
object HostBridge : PluginHost {
    private var speed: Float? = null
    private var heading: Float? = null
    private var accent: Int = Palette.color(R.color.accent_copper)
    var mph = false
    var playing = false
    /** Set by MainActivity: shows Android's permission dialog. */
    var permissionRequester: ((String) -> Unit)? = null
    /** Set by MainActivity: the song playing now, its position, seeking, closing a plugin screen. */
    var track: PluginTrack? = null
    var position: () -> Long = { 0L }
    var seeker: (Long) -> Unit = {}
    var screenCloser: () -> Unit = {}
    /** Set by MainActivity (API 5): the player, song length, lyrics plugin. */
    var controls: () -> MusicControls? = { null }
    var duration: () -> Long = { 0L }
    var lyricsCheck: () -> Boolean = { false }
    var lyricsOpener: () -> Unit = {}
    /** Set by MainActivity (API 6). */
    var fullScreenShower: (android.view.View, Runnable) -> Unit = { _, _ -> }
    var fullScreenCloser: () -> Unit = {}
    /** API 7: makes another plugin's video player (null when none is installed). */
    var videoPlayerFactory: (com.drivedeck.plugin.api.VideoEvents) -> com.drivedeck.plugin.api.VideoController? = { null }
    var videoPlayerAvailable: () -> Boolean = { false }
    var pluginAudio: (Boolean) -> Unit = {}
    /** The online song and its source, snapshotted on the main thread for [onlineLyrics]. */
    @Volatile private var onlineNow: OnlineTrack? = null
    @Volatile private var sourceNow: OnlineSource? = null
    private val listeners = ArrayList<PluginHost.Listener>()
    private val playbackListeners = ArrayList<PlaybackListener>()

    override fun speedKmh() = speed
    override fun bearing() = heading
    override fun useMph() = mph
    override fun backgroundColor() = Palette.current.background
    override fun surfaceColor() = Palette.current.surface
    override fun textPrimaryColor() = Palette.current.textPrimary
    override fun textSecondaryColor() = Palette.current.textSecondary
    override fun accentColor() = accent
    override fun isMusicPlaying() = playing
    override fun requestPermission(permission: String) {
        permissionRequester?.invoke(permission)
    }

    override fun currentTrack() = track
    override fun positionMs() = position()
    override fun seekTo(ms: Long) = seeker(ms)
    override fun closeScreen() = screenCloser()

    override fun durationMs() = duration()
    override fun playPause() { controls()?.playPause() }
    override fun next() { controls()?.next() }
    override fun previous() { controls()?.previous() }

    override fun playOnline(queue: List<OnlineTrack>, start: Int, source: OnlineSource) {
        if (queue.isEmpty()) return
        controls()?.playOnline(ArrayList(queue), start.coerceIn(0, queue.size - 1), source)
    }

    override fun addToOnlineQueue(tracks: List<OnlineTrack>, playNext: Boolean) {
        controls()?.addToOnlineQueue(ArrayList(tracks), playNext)
    }

    override fun onlineQueue(): List<OnlineTrack> = controls()?.onlineQueue() ?: emptyList()
    override fun onlineIndex(): Int = controls()?.onlineIndex() ?: -1
    override fun playOnlineAt(index: Int) { controls()?.playOnlineAt(index) }
    override fun removeFromOnlineQueue(index: Int) { controls()?.removeFromOnlineQueue(index) }
    override fun onlineTrack(): OnlineTrack? = onlineNow

    override fun onlineLyrics(): String? {
        val t = onlineNow ?: return null
        val src = sourceNow ?: return null
        return runCatching { src.lyrics(t) }.getOrNull()?.takeIf { it.isNotBlank() }
    }

    override fun lyricsAvailable() = lyricsCheck()
    override fun openLyrics() = lyricsOpener()

    override fun showFullScreen(view: android.view.View, onBack: Runnable) = fullScreenShower(view, onBack)
    override fun closeFullScreen() = fullScreenCloser()
    override fun setPluginAudio(active: Boolean) = pluginAudio(active)
    override fun setMediaControls(controls: com.drivedeck.plugin.api.PluginMediaControls?) {
        val music = this.controls() // (the property, not the parameter)
        runCatching { music?.setPluginMedia(controls) }
    }
    override fun videoPlayer(events: com.drivedeck.plugin.api.VideoEvents) =
        runCatching { videoPlayerFactory(events) }.getOrNull()
    override fun hasVideoPlayer() = videoPlayerAvailable()
    var appContext: android.content.Context? = null
    override fun scanMediaFile(path: String) {
        val c = appContext ?: return
        runCatching { android.media.MediaScannerConnection.scanFile(c, arrayOf(path), null, null) }
    }

    override fun addPlaybackListener(listener: PlaybackListener) {
        if (listener !in playbackListeners) playbackListeners += listener
    }

    override fun removePlaybackListener(listener: PlaybackListener) {
        playbackListeners -= listener
    }

    /** Main thread: the song, play state or online queue changed. */
    fun playbackChanged(local: Boolean) {
        val c = controls()
        // Bluetooth is the source: no online song is playing, even if its queue is kept.
        onlineNow = if (local) c?.onlineTrack() else null
        sourceNow = if (local) c?.onlineSource() else null
        for (l in playbackListeners.toList()) runCatching { l.onPlaybackChanged() }
    }

    /** Listeners registered now; with [removeListenersSince] a closed plugin's leftovers are dropped. */
    fun listenerMark(): Pair<Set<Any>, Set<Any>> = listeners.toHashSet<Any>() to playbackListeners.toHashSet<Any>()

    fun removeListenersSince(mark: Pair<Set<Any>, Set<Any>>) {
        listeners.removeAll { it !in mark.first }
        playbackListeners.removeAll { it !in mark.second }
    }

    override fun addListener(listener: PluginHost.Listener) {
        if (listener !in listeners) listeners += listener
    }

    override fun removeListener(listener: PluginHost.Listener) {
        listeners -= listener
    }

    fun clearListeners() {
        listeners.clear()
        playbackListeners.clear()
    }

    fun updateDrive(kmh: Float?, bearing: Float?) {
        if (kmh == speed && bearing == heading) return
        speed = kmh
        heading = bearing
        for (l in listeners.toList()) runCatching { l.onDriveUpdate(kmh, bearing) }
    }

    fun updateAccent(color: Int) {
        if (color == accent) return
        accent = color
        colorsChanged()
    }

    fun colorsChanged() {
        for (l in listeners.toList()) runCatching { l.onColorsChanged() }
    }
}
