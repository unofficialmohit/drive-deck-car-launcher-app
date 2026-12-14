package com.drivedeck.plugin.youtube

import android.content.Context
import com.drivedeck.plugin.api.PluginHost
import java.io.File

/**
 * The play queue and the full-screen player. Main thread. Related videos are added to
 * the queue as each video starts, so playback keeps going like on YouTube.
 */
internal object Session {
    val queue = ArrayList<Video>()
    var index = -1
        private set
    /** Downloaded files to play instead of streams, by video id. */
    private val local = HashMap<String, File>()

    private var ctx: Context? = null
    private var host: PluginHost? = null
    private var screen: Screen? = null
    private var details: Details? = null
    /** Quality picked in the player for this session (else the setting). */
    private var heightOverride = 0
    private var loadToken = 0
    /** Changes whenever something new plays or the player closes: stops a pending retry. */
    private var waitToken = 0
    /** The current video plays from a downloaded file (no network involved). */
    private var playingFile = false
    /** Fresh links were already fetched once for this video after the server refused one. */
    private var linkRefreshed = false
    /** Retries while connected (a weak signal) for this video, and where the last one was. */
    private var netRetries = 0
    private var netRetryPos = 0L
    private const val MAX_NET_RETRIES = 5
    private val listeners = ArrayList<() -> Unit>()
    /** Shown in the plugin when something fails. */
    var onMessage: ((String) -> Unit)? = null

    fun attach(c: Context, h: PluginHost) { ctx = c; host = h }

    fun addListener(l: () -> Unit) { listeners += l }
    fun removeListener(l: () -> Unit) { listeners -= l }
    private fun changed() = listeners.toList().forEach { runCatching { it() } }

    val current get() = queue.getOrNull(index)
    val isOpen get() = screen != null

    // ------------------------------------------------------------------ queue

    /** Plays [list] from [start]; related videos follow. */
    fun play(list: List<Video>, start: Int) {
        queue.clear(); queue.addAll(list)
        index = -1
        playAt(start)
    }

    fun playFile(v: Video, file: File) {
        local[v.id] = file
        play(listOf(v), 0)
    }

    fun playNext(v: Video) {
        if (index < 0) { play(listOf(v), 0); return }
        val old = queue.indices.firstOrNull { it != index && queue[it].id == v.id }
        if (old != null) { queue.removeAt(old); if (old < index) index-- }
        queue.add((index + 1).coerceAtMost(queue.size), v)
        changed()
    }

    fun add(v: Video) {
        if (index < 0) { play(listOf(v), 0); return }
        if (queue.none { it.id == v.id }) queue.add(v)
        changed()
    }

    fun remove(i: Int) {
        if (i !in queue.indices || i == index) return
        queue.removeAt(i)
        if (i < index) index--
        changed()
    }

    fun clearUpcoming() {
        while (queue.size > index + 1) queue.removeAt(queue.size - 1)
        changed()
    }

    fun next() {
        if (index + 1 < queue.size) playAt(index + 1) else onMessage?.invoke("End of the queue")
    }

    fun previous() {
        val pos = screen?.positionMs() ?: 0L
        if (pos > 5000 || index <= 0) reload(0) else playAt(index - 1)
    }

    // ------------------------------------------------------------------ playing

    fun playAt(i: Int, startMs: Long = 0L) {
        val c = ctx ?: return
        val v = queue.getOrNull(i) ?: return
        if (i != index) {
            heightOverride = 0
            linkRefreshed = false
            netRetries = 0
        }
        index = i
        waitToken++
        if (Settings.saveHistory(c)) Watched.add(c, v)
        details = null
        val s = screen ?: open() ?: return
        s.loading(v.title, v.channel)
        changed()
        val token = ++loadToken
        val file = local[v.id]
        playingFile = file != null && file.exists()
        if (file != null && file.exists()) {
            s.play(fileItem(v, file))
            queueRelated(c, v)
            return
        }
        Bg.run {
            val d = runCatching { Sources.details(c, v.id) }
            Bg.main.post {
                if (token != loadToken || screen == null) return@post
                d.onSuccess { det ->
                    details = det
                    // The list entry may lack details (duration…): take the fuller one.
                    if (queue.getOrNull(index)?.id == det.video.id && det.video.title.isNotBlank()) queue[index] = det.video
                    if (Settings.saveHistory(c) && det.video.title.isNotBlank()) Watched.add(c, det.video)
                    start(det, startMs)
                    addRelated(det)
                    changed()
                }.onFailure { e ->
                    if (!Connectivity.connected() || Connectivity.isNetworkError(e)) {
                        waitAndResume(startMs)
                        return@post
                    }
                    val msg = "Couldn't load this video: ${Connectivity.describe(e)}"
                    screen?.showError(msg)
                    onMessage?.invoke(msg)
                }
            }
        }
    }

    private fun start(d: Details, startMs: Long) {
        val c = ctx ?: return
        waitToken++
        val maxH = heightOverride.takeIf { it > 0 } ?: Settings.playQuality(c)
        val choice = Pick.forPlay(d, maxH, Settings.preferAvc(c))
        if (choice.video == null && choice.audio == null && choice.hls == null) {
            screen?.showError("No playable streams for this video")
            return
        }
        val v = d.video
        screen?.play(
            Playable(
                key = v.id, title = v.title, subtitle = subtitle(v),
                videoUrl = choice.video?.url, videoManifest = choice.video?.manifest,
                audioUrl = choice.audio?.url, audioManifest = choice.audio?.manifest,
                hls = choice.hls, headers = d.headers,
                caption = if (Settings.captions(c)) Pick.caption(d) else null,
                startMs = startMs, hasPrevious = index > 0, hasNext = index + 1 < queue.size,
                heights = Pick.heights(d), height = choice.height,
            ),
        )
    }

    private fun fileItem(v: Video, f: File) = Playable(
        key = v.id, title = v.title, subtitle = "Downloaded · ${v.channel}",
        videoUrl = if (f.extension == "mp4") Uriish.file(f) else null, videoManifest = null,
        audioUrl = if (f.extension != "mp4") Uriish.file(f) else null, audioManifest = null,
        hls = null, headers = emptyMap(), caption = null, startMs = 0L,
        hasPrevious = index > 0, hasNext = index + 1 < queue.size, heights = emptyList(), height = 0,
    )

    private fun subtitle(v: Video): String {
        val parts = listOfNotNull(v.channel.ifBlank { null }, if (queue.size > 1) "${index + 1} of ${queue.size}" else null)
        return parts.joinToString(" · ")
    }

    private fun reload(startMs: Long) {
        val d = details
        if (d != null && d.video.id == current?.id) start(d, startMs) else playAt(index, startMs)
    }

    /** Related videos join the queue when it's about to run out. */
    private fun addRelated(d: Details) {
        val c = ctx ?: return
        if (!Settings.autoQueue(c) || queue.size - index > 3) return
        val have = queue.map { it.id }.toHashSet()
        val add = d.related.filter { !it.live && it.id !in have }.take(10)
        if (add.isEmpty()) return
        queue.addAll(add)
        changed()
    }

    private fun queueRelated(c: Context, v: Video) {
        if (!Settings.autoQueue(c) || queue.size - index > 3) return
        Bg.run {
            val d = runCatching { Sources.details(c, v.id) }.getOrNull() ?: return@run
            Bg.main.post { if (current?.id == v.id) addRelated(d) }
        }
    }

    // ------------------------------------------------------------------ the player

    private val events = object : ScreenEvents {
        override fun onEnded() {
            // A stream that lost its connection can "end" early (VLC): pick it up again instead.
            val pos = screen?.positionMs() ?: 0L
            val total = (current?.durationSec ?: 0L) * 1000
            if (!playingFile && total > 60_000 && pos in 1 until total - 15_000) {
                waitAndResume(pos)
                return
            }
            if (ctx?.let { Settings.autoNext(it) } != false && index + 1 < queue.size) playAt(index + 1)
        }
        override fun onNext() = next()
        override fun onPrevious() = previous()
        override fun onClosed() {
            screen = null
            loadToken++
            waitToken++
            changed()
        }
        override fun onError(message: String, kind: ErrorKind) {
            val pos = screen?.positionMs() ?: 0L
            if (!playingFile && (kind == ErrorKind.NETWORK || !Connectivity.connected())) {
                waitAndResume(pos)
                return
            }
            // The server refused the link (they expire after some hours): fetch fresh ones once.
            if (!playingFile && kind == ErrorKind.LINK && !linkRefreshed) {
                linkRefreshed = true
                details = null
                playAt(index, pos)
                return
            }
            // One retry at the lowest quality with sound and picture together, then give up.
            val d = details
            if (d != null && heightOverride != -1) {
                heightOverride = -1
                val muxed = d.videos.filter { !it.videoOnly }.minByOrNull { it.height }
                if (muxed != null) {
                    val pos = screen?.positionMs() ?: 0L
                    screen?.play(
                        Playable(d.video.id, d.video.title, subtitle(d.video), muxed.url, null, null, null, null, d.headers, null, pos,
                            index > 0, index + 1 < queue.size, Pick.heights(d), muxed.height),
                    )
                    return
                }
            }
            screen?.showError("Playback failed ($message)")
            onMessage?.invoke("Playback failed ($message)")
        }
        override fun onQuality(height: Int, positionMs: Long) {
            heightOverride = height
            reload(positionMs)
        }
        override fun onCaptions(on: Boolean, positionMs: Long) = reload(positionMs)
    }

    private fun open(): Screen? {
        val c = ctx ?: return null
        val h = host ?: return null
        val vlcWanted = when (Settings.player(c)) {
            PlayerChoice.AUTO, PlayerChoice.VLC -> runCatching { h.hasVideoPlayer() }.getOrDefault(false)
            PlayerChoice.EXO -> false
        }
        val s: Screen = (if (vlcWanted) VlcScreen.create(h, events, Settings.driveSpeed(c)) else null) ?: ExoScreen(c, h, events)
        screen = s
        h.showFullScreen(s.view, Runnable { s.back() })
        return s
    }

    /**
     * The connection dropped: say so on the player, and once Android reports a
     * network again, carry on from [positionMs]. A few tries when it seems
     * connected but the stream still breaks (a weak signal), then give up.
     */
    private fun waitAndResume(positionMs: Long) {
        val s = screen ?: return
        if (Connectivity.connected()) {
            if (positionMs > netRetryPos + 60_000) netRetries = 0 // it played on fine for a while
            netRetryPos = positionMs
            if (++netRetries > MAX_NET_RETRIES) {
                val msg = "Playback stopped: the internet connection is too weak. Pick the video again to retry."
                s.showError(msg)
                onMessage?.invoke(msg)
                return
            }
            s.showError("Connection problem. Trying again…")
        } else {
            s.showError("No internet connection.\nThe video will continue when you're back online.")
        }
        val token = waitToken
        val check = object : Runnable {
            override fun run() {
                if (token != waitToken || screen !== s) return
                if (!Connectivity.connected()) { Bg.main.postDelayed(this, 2_000); return }
                reload(positionMs)
            }
        }
        Bg.main.postDelayed(check, 3_000)
    }

    /** Closes the player (the plugin is going away). */
    fun close() {
        loadToken++
        waitToken++
        screen?.let { s -> screen = null; runCatching { s.release() } }
        changed()
    }

    fun detach() {
        close()
        ctx = null
        host = null
        onMessage = null
    }
}

/** file:// URLs for local files. */
internal object Uriish {
    fun file(f: File): String = android.net.Uri.fromFile(f).toString()
}
