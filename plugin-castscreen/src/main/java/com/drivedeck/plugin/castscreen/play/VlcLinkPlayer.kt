package com.drivedeck.plugin.castscreen.play

import com.drivedeck.plugin.api.VideoController
import com.drivedeck.plugin.api.VideoEvents
import com.drivedeck.plugin.api.VideoItem
import com.drivedeck.plugin.castscreen.core.CastEnv

/**
 * Links through the Video plugin's VLC player (its own controls and drive-safety cover).
 * Remote control (pause, seek, volume) needs a Video plugin with plugin API 7.3; an older
 * one plays but ignores those, so the state is also tracked from its events.
 */
internal class VlcLinkPlayer private constructor(private val env: CastEnv) : LinkPlayer(), CastEnv.Session {
    private lateinit var controller: VideoController
    private lateinit var listener: Listener
    private var open = true
    private var started = false
    private var ended = false

    override val isOpen get() = open

    override fun play(url: String, title: String, startMs: Long, headers: Map<String, String>) {
        if (!open) return
        ended = false
        started = false
        controller.play(
            // Every argument, no defaults: the constructor Kotlin makes for defaults takes a Kotlin
            // class that R8 renames in DriveDeck's release build, so it can't be found from here.
            VideoItem(
                key = "cast:$url", title = title, subtitle = "Cast from your phone", url = url,
                audioUrl = null, userAgent = headers["User-Agent"], startMs = startMs.coerceAtLeast(0),
                subtitleUrl = null, hasPrevious = false, hasNext = false,
            ),
        )
    }

    override fun pause() { if (open) runCatching { controller.pause() } }
    override fun resume() { if (open) runCatching { controller.resume() } }
    override fun seekTo(ms: Long) { if (open) runCatching { controller.seekTo(ms) } }
    override fun setVolume(percent: Int) { if (open) runCatching { controller.setVolume(percent) } }
    override fun positionMs(): Long = if (open) runCatching { controller.positionMs() }.getOrDefault(0L) else 0L
    override fun durationMs(): Long = if (open) runCatching { controller.durationMs() }.getOrDefault(0L) else 0L

    override fun isPlaying(): Boolean {
        if (!open || ended) return false
        // API 7.3; an older Video plugin answers false always, so fall back to "started".
        val api = runCatching { controller.isPlaying() }.getOrNull()
        return if (api == true || durationMs() > 0) api == true else started
    }

    override fun stop() {
        if (!open) return
        open = false
        runCatching { controller.release() }
        env.release(this)
    }

    override fun takenOver() {
        if (!open) return
        open = false
        runCatching { controller.release() }
        listener.onClosed()
    }

    companion object {
        fun create(env: CastEnv, listener: Listener): VlcLinkPlayer? {
            val p = VlcLinkPlayer(env)
            p.listener = listener
            val c = runCatching {
                env.host.videoPlayer(object : VideoEvents() {
                    override fun onStarted() { p.started = true; listener.onPlayingChanged(true) }
                    override fun onEnded() { p.ended = true; listener.onPlayingChanged(false); listener.onEnded() }
                    override fun onError(message: String) = listener.onError(message)
                    override fun onClosed() {
                        if (!p.open) return
                        p.open = false
                        env.release(p)
                        listener.onClosed()
                    }
                })
            }.getOrNull() ?: return null
            p.controller = c
            // Our own sessions follow the Video plugin's setting; nothing to override.
            env.claim(p)
            env.host.showFullScreen(c.view, Runnable { runCatching { c.back() } })
            return p
        }
    }
}
