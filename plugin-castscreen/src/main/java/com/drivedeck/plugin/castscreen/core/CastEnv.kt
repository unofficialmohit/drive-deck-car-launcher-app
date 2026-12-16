package com.drivedeck.plugin.castscreen.core

import android.content.Context
import android.os.Handler
import android.os.Looper
import com.drivedeck.plugin.api.PluginHost
import com.drivedeck.plugin.castscreen.Settings
import com.drivedeck.plugin.castscreen.play.ExoLinkPlayer
import com.drivedeck.plugin.castscreen.play.LinkPlayer
import com.drivedeck.plugin.castscreen.play.MirrorScreen
import com.drivedeck.plugin.castscreen.play.VlcLinkPlayer

/**
 * What the receivers get from the plugin: context, DriveDeck, the screen.
 * One per open Cast Screen (made in createView, ended in onDestroy).
 */
class CastEnv(val ctx: Context, val host: PluginHost) {
    val main = Handler(Looper.getMainLooper())
    @Volatile var closed = false
        private set

    /** Set by the plugin UI: refresh the tiles. */
    internal var onStatus: (() -> Unit)? = null

    fun deviceName(): String = Settings.deviceName(ctx)

    /** Any thread: a receiver's [Receiver.status] changed. */
    fun statusChanged() {
        main.post { if (!closed) onStatus?.invoke() }
    }

    fun post(r: () -> Unit) { main.post { if (!closed) r() } }

    // ------------------------------------------------------------------ the screen

    /** What's on screen now (a mirror or a link): one at a time, the newest wins. */
    private var current: Session? = null

    internal interface Session {
        /** Another session took the screen (or the plugin closed): end without touching the full screen. */
        fun takenOver()
    }

    internal fun claim(s: Session) {
        val old = current
        current = s
        if (old != null && old !== s) runCatching { old.takenOver() }
        host.setPluginAudio(true)
    }

    internal fun release(s: Session) {
        if (current !== s) return
        current = null
        runCatching { host.closeFullScreen() }
        applyAudio()
    }

    /** Sound without a screen (AirPlay music): who is playing. Main thread. */
    private val audioHolders = HashSet<Any>()

    /**
     * Any thread. While anything here (or a screen session) plays, DriveDeck pauses its own
     * music. Use instead of PluginHost.setPluginAudio, so one receiver ending its sound
     * doesn't release another's.
     */
    fun holdAudio(owner: Any, on: Boolean) = main.post {
        if (on) audioHolders += owner else audioHolders -= owner
        if (!closed) applyAudio()
    }

    private fun applyAudio() {
        runCatching { host.setPluginAudio(current != null || audioHolders.isNotEmpty()) }
    }

    /**
     * Main thread. A full-screen surface for a phone's mirrored screen. [onUserClose] runs
     * when the user closes it (back / ✕) or another phone takes the screen: end the session.
     */
    fun openMirror(title: String, onUserClose: () -> Unit): MirrorScreen = MirrorScreen(this, title, onUserClose)

    /** VLC (Video plugin) is used for links if installed and chosen in settings. */
    fun useVlc(): Boolean =
        Settings.player(ctx) == Settings.PLAYER_VLC && runCatching { host.hasVideoPlayer() }.getOrDefault(false)

    /** Main thread. A full-screen player for a link (DLNA, AirPlay video). */
    fun openLink(listener: LinkPlayer.Listener): LinkPlayer =
        (if (useVlc()) VlcLinkPlayer.create(this, listener) else null) ?: ExoLinkPlayer(this, listener)

    internal fun shutdown() {
        closed = true
        current?.let { runCatching { it.takenOver() } }
        current = null
        audioHolders.clear()
        runCatching { host.closeFullScreen() }
        runCatching { host.setPluginAudio(false) }
        main.removeCallbacksAndMessages(null)
    }
}
