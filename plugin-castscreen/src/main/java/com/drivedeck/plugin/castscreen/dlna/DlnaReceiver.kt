// Adapted from MiracastReceiver (MIT, weekdayjast): dlna/DlnaMediaRenderer.kt (renderer state).
package com.drivedeck.plugin.castscreen.dlna

import com.drivedeck.plugin.castscreen.Settings
import com.drivedeck.plugin.castscreen.core.CastEnv
import com.drivedeck.plugin.castscreen.core.Net
import com.drivedeck.plugin.castscreen.core.Receiver
import com.drivedeck.plugin.castscreen.core.State
import com.drivedeck.plugin.castscreen.core.Status
import com.drivedeck.plugin.castscreen.play.LinkPlayer
import java.util.UUID

/**
 * DLNA / UPnP media renderer: apps on the same network (video apps, browsers, media
 * servers) find this unit over SSDP and send it links, which play through
 * [CastEnv.openLink] (VLC or ExoPlayer) while the app remote-controls them.
 *
 * Threads: SOAP requests arrive on the server's threads; everything touching the player
 * is posted to the main thread. The renderer state is guarded by [lock].
 */
class DlnaReceiver(private val env: CastEnv) : Receiver {
    override val protocol = Settings.DLNA

    @Volatile private var status = Status.OFF
    override fun status() = status

    /** One start..stop. Main thread. */
    private var run: Run? = null

    private class Run {
        val done = java.util.concurrent.CountDownLatch(1)
        @Volatile var cancelled = false
        @Volatile var ssdp: Ssdp? = null
        @Volatile var server: DlnaServer? = null
    }

    private val udn: String by lazy {
        val p = Settings.prefs(env.ctx)
        p.getString(KEY_UDN, null) ?: UUID.randomUUID().toString().also { p.edit().putString(KEY_UDN, it).apply() }
    }

    // ------------------------------------------------------------------ renderer state

    private val lock = Any()
    private var uri = ""
    private var metadata = ""
    private var title: String? = null
    private var nextUri = ""
    private var nextMetadata = ""
    private var transport = NO_MEDIA
    private var positionMs = 0L
    private var durationMs = 0L
    private var volume = 100
    private var muted = false
    /** The sender set the volume: apply it to each new player. */
    private var volumeSet = false

    /** Main thread only. */
    private var player: LinkPlayer? = null
    /** What [player] was last told to play (main thread). */
    private var playing: String? = null

    // ------------------------------------------------------------------ Receiver

    override fun start() {
        if (run != null) return
        val r = Run()
        run = r
        setStatus(Status.STARTING)
        val ip = Net.localIp()
        if (ip == null) {
            setStatus(Status(State.ERROR, "No network"))
            return
        }
        val multicast = Net.MulticastLock(env.ctx, "dlna")
        Thread({
            try {
                multicast.acquire()
                val server = DlnaServer(udn, ip, renderer).also { it.start() }
                r.server = server
                val ssdp = Ssdp(udn, ip, server.port).also { it.start() }
                r.ssdp = ssdp
                if (r.cancelled) { shutdown(r, multicast); return@Thread }
                env.post {
                    if (run === r) setStatus(listening(ip, server.port))
                }
                // Stays alive only to close everything on stop (network: not on main).
                r.done.await()
                shutdown(r, multicast)
            } catch (e: Exception) {
                shutdown(r, multicast)
                env.post {
                    if (run === r) setStatus(Status(State.ERROR, if (e is java.net.BindException) "Port in use" else "Can't start"))
                }
            }
        }, "DLNA-start").apply { isDaemon = true; start() }
    }

    private fun shutdown(r: Run, multicast: Net.MulticastLock) {
        runCatching { r.ssdp?.close() }
        runCatching { r.server?.close() }
        multicast.release()
    }

    override fun stop() {
        val r = run ?: return
        run = null
        r.cancelled = true
        r.done.countDown()
        closePlayer()
        synchronized(lock) {
            uri = ""; metadata = ""; title = null; nextUri = ""; nextMetadata = ""
            transport = NO_MEDIA; positionMs = 0; durationMs = 0
        }
        env.main.removeCallbacks(poll)
        setStatus(Status.OFF)
    }

    private fun setStatus(s: Status) {
        status = s
        env.statusChanged()
    }

    private fun listening(ip: String, port: Int) = Status(State.LISTENING, "Listening", "$ip:$port")

    /** Back to "Listening" after a link ends (main thread). */
    private fun idleStatus() {
        val s = run?.server ?: return
        val ip = status.address?.substringBefore(':') ?: Net.localIp() ?: return
        setStatus(listening(ip, s.port))
    }

    // ------------------------------------------------------------------ DlnaRenderer (server threads)

    private val renderer = object : DlnaRenderer {
        override fun deviceName() = env.deviceName()
        override fun state(): DlnaRenderer.State = synchronized(lock) {
            DlnaRenderer.State(uri, metadata, transport, positionMs, durationMs, volume, muted)
        }
        override fun onSetUri(uri: String, metadata: String) = avSetUri(uri, metadata)
        override fun onSetNextUri(uri: String, metadata: String) = avSetNextUri(uri, metadata)
        override fun onPlay() = avPlay()
        override fun onPause() = avPause()
        override fun onStop() = avStop()
        override fun onSeek(ms: Long) = avSeek(ms)
        override fun onSetVolume(volume: Int) = avSetVolume(volume)
        override fun onSetMute(muted: Boolean) = avSetMute(muted)
    }

    private fun avSetUri(uri: String, metadata: String) {
        synchronized(lock) {
            this.uri = uri
            this.metadata = metadata
            title = DlnaXml.title(metadata)
            nextUri = ""; nextMetadata = ""
            positionMs = 0; durationMs = 0
            transport = STOPPED
        }
        // Already showing a link: switch to the new one at once.
        onMain { if (player?.isOpen == true) startPlaying() }
        changed()
    }

    private fun avSetNextUri(uri: String, metadata: String) {
        synchronized(lock) { nextUri = uri; nextMetadata = metadata }
    }

    private fun avPlay() {
        if (synchronized(lock) { uri.isBlank() }) return
        synchronized(lock) { transport = PLAYING }
        onMain {
            val p = player
            val current = synchronized(lock) { uri }
            if (p == null || !p.isOpen || playing != current) startPlaying() else p.resume()
        }
        changed()
    }

    private fun avPause() {
        synchronized(lock) { if (uri.isNotBlank()) transport = PAUSED else return }
        onMain { player?.pause() }
        changed()
    }

    private fun avStop() {
        synchronized(lock) {
            transport = if (uri.isBlank()) NO_MEDIA else STOPPED
            positionMs = 0
        }
        onMain { closePlayer(); idleStatus() }
        changed()
    }

    private fun avSeek(ms: Long) {
        synchronized(lock) { if (uri.isBlank()) return; positionMs = ms }
        onMain { player?.seekTo(ms) }
    }

    private fun avSetVolume(volume: Int) {
        synchronized(lock) { this.volume = volume; volumeSet = true }
        onMain { applyVolume() }
        run?.server?.notifyChanged(RC)
    }

    private fun avSetMute(muted: Boolean) {
        synchronized(lock) { this.muted = muted; volumeSet = true }
        onMain { applyVolume() }
        run?.server?.notifyChanged(RC)
    }

    private fun changed() {
        run?.server?.notifyChanged(AV)
    }

    /** Runs [block] on the main thread while this run is still the current one. */
    private fun onMain(block: () -> Unit) {
        val r = run ?: return
        env.post { if (run === r) block() }
    }

    // ------------------------------------------------------------------ player (main thread)

    private fun startPlaying() {
        val (u, t) = synchronized(lock) { uri to (title ?: "Video from your phone") }
        if (u.isBlank()) return
        val p = player?.takeIf { it.isOpen } ?: env.openLink(listener).also { player = it }
        playing = u
        synchronized(lock) { transport = TRANSITIONING; positionMs = 0; durationMs = 0 }
        p.play(u, t)
        applyVolume()
        setStatus(Status(State.CONNECTED, "Playing: $t", status.address))
        env.main.removeCallbacks(poll)
        env.main.postDelayed(poll, POLL_MS)
        changed()
    }

    private fun applyVolume() {
        val p = player?.takeIf { it.isOpen } ?: return
        val (set, v) = synchronized(lock) { volumeSet to (if (muted) 0 else volume) }
        if (set) p.setVolume(v)
    }

    private fun closePlayer() {
        env.main.removeCallbacks(poll)
        val p = player
        player = null
        playing = null
        if (p?.isOpen == true) p.stop()
    }

    /** The player is gone (closed by the user, taken over, ended, failed): tell the sender. */
    private fun playerGone(endedNaturally: Boolean) {
        env.main.removeCallbacks(poll)
        if (!endedNaturally) { player = null; playing = null }
        synchronized(lock) {
            transport = if (uri.isBlank()) NO_MEDIA else STOPPED
            if (!endedNaturally) positionMs = 0
        }
        changed()
    }

    private val listener = object : LinkPlayer.Listener {
        override fun onPlayingChanged(playing: Boolean) {
            if (run == null || player == null) return
            // Buffering also reports "not playing": only a start is trusted here; pauses
            // come from the sender (or show up in the next poll as no progress).
            if (playing) {
                val wasPlaying = synchronized(lock) { (transport == PLAYING).also { transport = PLAYING } }
                if (!wasPlaying) changed()
            }
        }

        override fun onEnded() {
            if (run == null) return
            val next = synchronized(lock) { nextUri to nextMetadata }
            if (next.first.isNotBlank()) {
                avSetUri(next.first, next.second)
                avPlay()
                return
            }
            playerGone(endedNaturally = true)
        }

        override fun onError(message: String) {
            if (run == null) return
            playerGone(endedNaturally = true)
        }

        override fun onClosed() {
            if (run == null) return
            player = null
            playing = null
            playerGone(endedNaturally = false)
            idleStatus()
        }
    }

    /** Position for GetPositionInfo, while a link is open. */
    private val poll = object : Runnable {
        override fun run() {
            val p = player?.takeIf { it.isOpen } ?: return
            val pos = p.positionMs()
            val dur = p.durationMs()
            var event = false
            synchronized(lock) {
                if (dur > 0 && dur != durationMs) event = true
                positionMs = pos
                durationMs = dur
                if (transport == TRANSITIONING && p.isPlaying()) { transport = PLAYING; event = true }
            }
            if (event) changed()
            env.main.postDelayed(this, POLL_MS)
        }
    }

    private companion object {
        const val KEY_UDN = "dlna_udn"
        const val POLL_MS = 1000L
        const val AV = "AVTransport"
        const val RC = "RenderingControl"
        const val STOPPED = "STOPPED"
        const val PLAYING = "PLAYING"
        const val PAUSED = "PAUSED_PLAYBACK"
        const val TRANSITIONING = "TRANSITIONING"
        const val NO_MEDIA = "NO_MEDIA_PRESENT"
    }
}
