package com.drivedeck.plugin.youtube

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.view.Gravity
import android.view.MotionEvent
import android.view.SurfaceView
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.SeekBar
import android.widget.TextView
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.common.text.CueGroup
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.dash.DashMediaSource
import androidx.media3.exoplayer.dash.manifest.DashManifestParser
import androidx.media3.exoplayer.hls.HlsMediaSource
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.MergingMediaSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.exoplayer.source.SingleSampleMediaSource
import com.drivedeck.plugin.api.PluginHost
import com.drivedeck.plugin.api.PluginMediaControls
import com.drivedeck.plugin.api.VideoController
import com.drivedeck.plugin.api.VideoEvents
import com.drivedeck.plugin.api.VideoItem

/** One thing to play: streams of a YouTube video, or a downloaded file. */
internal class Playable(
    val key: String,
    val title: String,
    val subtitle: String,
    val videoUrl: String?,
    val videoManifest: String?,
    val audioUrl: String?,
    val audioManifest: String?,
    val hls: String?,
    val headers: Map<String, String>,
    val caption: Caption?,
    val startMs: Long,
    val hasPrevious: Boolean,
    val hasNext: Boolean,
    /** Heights to offer in the quality menu, and the one playing (0 = n/a). */
    val heights: List<Int>,
    val height: Int,
)

/** Why playback stopped: the connection, a link the server refused, or anything else. */
internal enum class ErrorKind { NETWORK, LINK, OTHER }

/** What a player tells the session. */
/** Car "previous" restarts the video after this long, like DriveDeck's music does for a song. */
private const val RESTART_MS = 3_000L

internal interface ScreenEvents {
    fun onEnded()
    fun onNext()
    fun onPrevious()
    fun onClosed()
    fun onError(message: String, kind: ErrorKind)
    fun onQuality(height: Int, positionMs: Long)
    fun onCaptions(on: Boolean, positionMs: Long)
}

internal abstract class Screen {
    abstract val view: View
    /** Shown while the next video's links are fetched. */
    abstract fun loading(title: String, subtitle: String)
    abstract fun play(p: Playable)
    abstract fun showError(message: String)
    abstract fun positionMs(): Long
    abstract fun back()
    abstract fun release()
}

// ---------------------------------------------------------------------- VLC (Video plugin)

/** Plays through the Video plugin's VLC player, with all its own controls. */
internal class VlcScreen(private val controller: VideoController, private val host: PluginHost) : Screen() {
    override val view get() = controller.view
    override fun loading(title: String, subtitle: String) = Unit
    override fun play(p: Playable) {
        val url = p.hls ?: p.videoUrl ?: p.audioUrl ?: return
        controller.play(
            VideoItem(
                key = p.key, title = p.title, subtitle = p.subtitle, url = url,
                audioUrl = if (p.hls == null && p.videoUrl != null) p.audioUrl else null,
                userAgent = p.headers["User-Agent"], startMs = p.startMs, subtitleUrl = p.caption?.url,
                hasPrevious = p.hasPrevious, hasNext = p.hasNext,
            ),
        )
    }
    // VideoController.showMessage is new in plugin API 7.1: an older DriveDeck lacks it.
    override fun showError(message: String) { runCatching { controller.showMessage(message) } }
    override fun positionMs() = controller.positionMs()
    override fun back() = controller.back()
    override fun release() = controller.release()

    companion object {
        fun create(host: PluginHost, events: ScreenEvents, hideAboveSpeedKmh: Int): VlcScreen? {
            val c = runCatching {
                host.videoPlayer(object : VideoEvents() {
                    override fun onEnded() = events.onEnded()
                    override fun onNext() = events.onNext()
                    override fun onPrevious() = events.onPrevious()
                    override fun onClosed() = events.onClosed()
                    // VLC doesn't say why; no network is the usual reason for a stream.
                    override fun onError(message: String) =
                        events.onError(message, if (Connectivity.connected()) ErrorKind.OTHER else ErrorKind.NETWORK)
                })
            }.getOrNull() ?: return null
            // VideoController.setHideAboveSpeed is new in plugin API 7.2: an older Video plugin lacks it,
            // and would otherwise keep hiding at its own "Hide the picture above" setting instead of ours.
            runCatching { c.setHideAboveSpeed(hideAboveSpeedKmh) }
            return VlcScreen(c, host)
        }
    }
}

// ---------------------------------------------------------------------- built-in ExoPlayer

internal class ExoScreen(
    private val ctx: Context,
    private val host: PluginHost,
    private val events: ScreenEvents,
) : Screen(), PluginHost.Listener {
    private val dp = ctx.resources.displayMetrics.density
    private fun px(v: Int) = (v * dp).toInt()

    private val root = object : FrameLayout(ctx) {
        override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
            if (ev.action == MotionEvent.ACTION_DOWN) { lastTouch = System.currentTimeMillis(); scheduleHide() }
            return false
        }
    }
    override val view: View get() = root

    private val player: ExoPlayer = ExoPlayer.Builder(ctx).build()
    private val frame = AspectFrame(ctx)
    private val surface = SurfaceView(ctx)
    private val captionView = TextView(ctx)
    private val spinner = ProgressBar(ctx)
    private val message = TextView(ctx)
    private val driveCover = TextView(ctx)
    private val controls = FrameLayout(ctx)
    private val titleView = TextView(ctx)
    private val subView = TextView(ctx)
    private val playBtn = ImageView(ctx)
    private val prevBtn = ImageView(ctx)
    private val nextBtn = ImageView(ctx)
    private val qualityBtn = TextView(ctx)
    private val captionBtn = ImageView(ctx)
    private val seek = SeekBar(ctx)
    private val posView = TextView(ctx)
    private val durView = TextView(ctx)
    private val qualityPanel = LinearLayout(ctx)

    private var current: Playable? = null
    private var released = false
    private var seeking = false
    private var lastTouch = 0L

    init {
        root.setBackgroundColor(Color.BLACK)
        frame.addView(surface, FrameLayout.LayoutParams(-1, -1))
        root.addView(frame, FrameLayout.LayoutParams(-1, -1, Gravity.CENTER))

        captionView.apply {
            textSize = 22f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            setShadowLayer(4f, 0f, 0f, Color.BLACK)
            setPadding(px(10), px(4), px(10), px(4))
            background = GradientDrawable().apply { cornerRadius = 6 * dp; setColor(0x99000000.toInt()) }
            visibility = View.GONE
        }
        root.addView(captionView, FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply { bottomMargin = px(36) })

        driveCover.apply {
            setBackgroundColor(Color.BLACK)
            setTextColor(0xFFBBBBBB.toInt())
            textSize = 20f
            gravity = Gravity.CENTER
            text = "Picture hidden while driving\nSound keeps playing"
            visibility = View.GONE
        }
        root.addView(driveCover, FrameLayout.LayoutParams(-1, -1))

        root.addView(spinner, FrameLayout.LayoutParams(px(64), px(64), Gravity.CENTER))
        message.apply {
            textSize = 18f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            setPadding(px(40), px(110), px(40), 0)
            visibility = View.GONE
        }
        root.addView(message, FrameLayout.LayoutParams(-1, -2, Gravity.CENTER))

        buildControls()
        root.addView(controls, FrameLayout.LayoutParams(-1, -1))
        qualityPanel.apply {
            orientation = LinearLayout.VERTICAL
            setPadding(px(10), px(10), px(10), px(10))
            background = GradientDrawable().apply { cornerRadius = 16 * dp; setColor(0xE0202020.toInt()) }
            visibility = View.GONE
        }
        root.addView(qualityPanel, FrameLayout.LayoutParams(px(200), -2, Gravity.END or Gravity.TOP).apply { setMargins(0, px(76), px(16), 0) })
        root.setOnClickListener { toggleControls() }

        player.setVideoSurfaceView(surface)
        player.setAudioAttributes(AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MOVIE).build(), true)
        player.addListener(object : Player.Listener {
            override fun onPlaybackStateChanged(state: Int) {
                spinner.visibility = if (state == Player.STATE_BUFFERING) View.VISIBLE else View.GONE
                if (state == Player.STATE_READY) message.visibility = View.GONE
                if (state == Player.STATE_ENDED) events.onEnded()
                updatePlay()
            }

            override fun onIsPlayingChanged(isPlaying: Boolean) { updatePlay(); scheduleHide(); publishMedia() }

            override fun onVideoSizeChanged(size: VideoSize) {
                if (size.width > 0 && size.height > 0) frame.ratio = size.width * size.pixelWidthHeightRatio / size.height
            }

            override fun onCues(cueGroup: CueGroup) {
                val text = cueGroup.cues.mapNotNull { it.text?.toString() }.joinToString("\n").trim()
                captionView.text = text
                captionView.visibility = if (text.isEmpty()) View.GONE else View.VISIBLE
            }

            override fun onPlayerError(error: PlaybackException) {
                spinner.visibility = View.GONE
                val kind = when (error.errorCode) {
                    PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
                    PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT,
                    -> ErrorKind.NETWORK
                    PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS,
                    PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW,
                    -> ErrorKind.LINK
                    else -> if (!Connectivity.connected() || Connectivity.isNetworkError(error)) ErrorKind.NETWORK else ErrorKind.OTHER
                }
                events.onError(error.errorCodeName.removePrefix("ERROR_CODE_").replace('_', ' ').lowercase(), kind)
            }
        })
        host.addListener(this)
        host.setPluginAudio(true)
        root.post { publishMedia() } // after construction: [media] is declared below
        onColorsChanged()
        onDriveUpdate(host.speedKmh(), null)
        root.post { if (!released) root.post(ticker) }
    }

    // ------------------------------------------------------------------ playing

    override fun loading(title: String, subtitle: String) {
        player.stop()
        player.clearMediaItems()
        titleView.text = title
        subView.text = subtitle
        publishMedia()
        message.visibility = View.GONE
        captionView.visibility = View.GONE
        spinner.visibility = View.VISIBLE
        showControls()
    }

    override fun play(p: Playable) {
        current = p
        titleView.text = p.title
        subView.text = p.subtitle
        publishMedia()
        prevBtn.alpha = if (p.hasPrevious) 1f else 0.35f
        nextBtn.alpha = if (p.hasNext) 1f else 0.35f
        qualityBtn.text = if (p.height > 0) "${p.height}p" else "Auto"
        qualityBtn.visibility = if (p.heights.size > 1) View.VISIBLE else View.GONE
        captionBtn.alpha = if (Settings.captions(ctx)) 1f else 0.45f
        message.visibility = View.GONE
        val source = runCatching { mediaSource(p) }.getOrElse { showError("Can't play this video"); return }
        player.setMediaSource(source, p.startMs.coerceAtLeast(0))
        player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
            .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, p.caption == null)
            .apply { p.caption?.let { setPreferredTextLanguage(it.lang) } }
            .build()
        player.prepare()
        player.playWhenReady = true
        scheduleHide()
    }

    private fun mediaSource(p: Playable): MediaSource {
        val ua = p.headers["User-Agent"] ?: Net.UA
        val http = DefaultHttpDataSource.Factory()
            .setUserAgent(ua)
            .setDefaultRequestProperties(p.headers - "User-Agent")
            .setAllowCrossProtocolRedirects(true)
            .setConnectTimeoutMs(15_000)
            .setReadTimeoutMs(20_000)
        val data = DefaultDataSource.Factory(ctx, http)
        fun one(url: String, manifest: String?): MediaSource = if (manifest != null) {
            val m = DashManifestParser().parse(Uri.parse(url), manifest.byteInputStream())
            DashMediaSource.Factory(data).createMediaSource(m, MediaItem.Builder().setUri(Uri.parse(url)).setMimeType(MimeTypes.APPLICATION_MPD).build())
        } else {
            ProgressiveMediaSource.Factory(data).createMediaSource(MediaItem.fromUri(url))
        }
        val parts = ArrayList<MediaSource>()
        when {
            p.hls != null -> parts += HlsMediaSource.Factory(data).createMediaSource(MediaItem.fromUri(p.hls))
            else -> {
                p.videoUrl?.let { parts += one(it, p.videoManifest) }
                p.audioUrl?.let { parts += one(it, p.audioManifest) }
            }
        }
        if (parts.isEmpty()) error("nothing to play")
        p.caption?.let { cap ->
            parts += SingleSampleMediaSource.Factory(data).createMediaSource(
                MediaItem.SubtitleConfiguration.Builder(Uri.parse(cap.url))
                    .setMimeType(MimeTypes.TEXT_VTT).setLanguage(cap.lang).setSelectionFlags(C.SELECTION_FLAG_DEFAULT).build(),
                C.TIME_UNSET,
            )
        }
        return if (parts.size == 1) parts[0] else MergingMediaSource(true, false, *parts.toTypedArray())
    }

    override fun showError(message: String) {
        spinner.visibility = View.GONE
        this.message.text = message
        this.message.visibility = View.VISIBLE
        showControls()
    }

    override fun positionMs() = if (released) 0L else player.currentPosition

    override fun back() {
        if (qualityPanel.visibility == View.VISIBLE) { qualityPanel.visibility = View.GONE; return }
        release()
        events.onClosed()
    }

    override fun release() {
        if (released) return
        released = true
        root.removeCallbacks(ticker)
        root.removeCallbacks(hide)
        host.removeListener(this)
        runCatching { player.release() }
        runCatching { host.setMediaControls(null) } // API 7.4; older DriveDeck lacks it
        host.setPluginAudio(false)
        host.closeFullScreen()
    }

    // ------------------------------------------------------------------ car media buttons (API 7.4)

    /**
     * Steering-wheel / Bluetooth media keys and the car's media display, like DriveDeck's
     * music: next / previous video in the queue; previous restarts the video once it has
     * played a few seconds, as it does for a song.
     */
    private val media = object : PluginMediaControls() {
        override fun play() {
            if (released) return
            if (player.playbackState == Player.STATE_ENDED) player.seekTo(0)
            player.playWhenReady = true
        }
        override fun pause() { if (!released) player.playWhenReady = false }
        override fun next() { if (!released) events.onNext() }
        override fun previous() {
            if (released) return
            if (player.currentPosition > RESTART_MS) player.seekTo(0) else events.onPrevious()
        }
        override fun seekTo(ms: Long) { if (!released) player.seekTo(ms.coerceAtLeast(0)) }
        override fun title(): String = titleView.text.toString()
        override fun subtitle(): String = subView.text.toString()
        override fun isPlaying() = !released && player.isPlaying
        override fun positionMs() = if (released) 0L else player.currentPosition.coerceAtLeast(0)
        override fun durationMs() = if (released) 0L else player.duration.takeIf { it > 0 } ?: 0L
    }

    /** Tell DriveDeck the title / play state changed. An older DriveDeck lacks this (API 7.4). */
    private fun publishMedia() {
        if (!released) runCatching { host.setMediaControls(media) }
    }

    // ------------------------------------------------------------------ host

    override fun onDriveUpdate(speedKmh: Float?, bearing: Float?) {
        val limit = Settings.driveSpeed(ctx)
        driveCover.visibility = if (limit > 0 && (speedKmh ?: 0f) >= limit) View.VISIBLE else View.GONE
    }

    override fun onColorsChanged() {
        val a = ColorStateList.valueOf(host.accentColor())
        spinner.indeterminateTintList = a
        seek.progressTintList = a
        seek.thumbTintList = a
        playBtn.background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(host.accentColor()) }
    }

    // ------------------------------------------------------------------ controls

    private fun icon(res: Int, label: String, size: Int = 52, onClick: () -> Unit) = ImageView(ctx).apply {
        setImageDrawable(ctx.getDrawable(res))
        imageTintList = ColorStateList.valueOf(Color.WHITE)
        scaleType = ImageView.ScaleType.CENTER
        contentDescription = label
        layoutParams = LinearLayout.LayoutParams(px(size), px(size))
        setOnClickListener { onClick(); scheduleHide() }
    }

    private fun buildControls() {
        val top = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(px(12), px(10), px(12), px(28))
            background = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(0xCC000000.toInt(), 0x00000000))
        }
        top.addView(icon(R.drawable.ic_back, "Close") { back() })
        val texts = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL; setPadding(px(8), 0, px(8), 0) }
        titleView.apply { textSize = 18f; typeface = Typeface.DEFAULT_BOLD; setTextColor(Color.WHITE); isSingleLine = true; ellipsize = android.text.TextUtils.TruncateAt.END }
        subView.apply { textSize = 13f; setTextColor(0xFFCCCCCC.toInt()); isSingleLine = true; ellipsize = android.text.TextUtils.TruncateAt.END }
        texts.addView(titleView); texts.addView(subView)
        top.addView(texts, LinearLayout.LayoutParams(0, -2, 1f))
        qualityBtn.apply {
            textSize = 14f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            setPadding(px(14), 0, px(14), 0)
            background = GradientDrawable().apply { cornerRadius = 18 * dp; setStroke(px(1), 0x99FFFFFF.toInt()) }
            setOnClickListener { toggleQuality(); scheduleHide() }
        }
        top.addView(qualityBtn, LinearLayout.LayoutParams(-2, px(38)).apply { marginEnd = px(8) })
        captionBtn.apply {
            setImageDrawable(ctx.getDrawable(R.drawable.ic_subtitles))
            imageTintList = ColorStateList.valueOf(Color.WHITE)
            scaleType = ImageView.ScaleType.CENTER
            contentDescription = "Captions"
            setOnClickListener {
                val on = !Settings.captions(ctx)
                Settings.setCaptions(ctx, on)
                events.onCaptions(on, player.currentPosition)
            }
        }
        top.addView(captionBtn, LinearLayout.LayoutParams(px(52), px(52)))
        controls.addView(top, FrameLayout.LayoutParams(-1, -2, Gravity.TOP))

        val center = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER }
        prevBtn.apply {
            setImageDrawable(ctx.getDrawable(R.drawable.ic_prev)); imageTintList = ColorStateList.valueOf(Color.WHITE)
            scaleType = ImageView.ScaleType.CENTER; contentDescription = "Previous"
            setOnClickListener { events.onPrevious(); scheduleHide() }
        }
        nextBtn.apply {
            setImageDrawable(ctx.getDrawable(R.drawable.ic_next)); imageTintList = ColorStateList.valueOf(Color.WHITE)
            scaleType = ImageView.ScaleType.CENTER; contentDescription = "Next"
            setOnClickListener { events.onNext(); scheduleHide() }
        }
        playBtn.apply {
            imageTintList = ColorStateList.valueOf(Color.WHITE)
            scaleType = ImageView.ScaleType.CENTER
            contentDescription = "Play or pause"
            setOnClickListener {
                if (player.playbackState == Player.STATE_ENDED) player.seekTo(0)
                player.playWhenReady = !player.playWhenReady
                updatePlay(); scheduleHide()
            }
        }
        center.addView(prevBtn, LinearLayout.LayoutParams(px(64), px(64)))
        center.addView(icon(R.drawable.ic_replay10, "Back 10 seconds", 64) { player.seekTo((player.currentPosition - 10_000).coerceAtLeast(0)) }.apply { (layoutParams as LinearLayout.LayoutParams).marginStart = px(24) })
        center.addView(playBtn, LinearLayout.LayoutParams(px(84), px(84)).apply { setMargins(px(28), 0, px(28), 0) })
        center.addView(icon(R.drawable.ic_forward10, "Forward 10 seconds", 64) { player.seekTo(player.currentPosition + 10_000) }.apply { (layoutParams as LinearLayout.LayoutParams).marginEnd = px(24) })
        center.addView(nextBtn, LinearLayout.LayoutParams(px(64), px(64)))
        controls.addView(center, FrameLayout.LayoutParams(-2, -2, Gravity.CENTER))

        val bottom = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(px(20), px(28), px(20), px(14))
            background = GradientDrawable(GradientDrawable.Orientation.BOTTOM_TOP, intArrayOf(0xCC000000.toInt(), 0x00000000))
        }
        for (t in listOf(posView, durView)) t.apply { textSize = 14f; setTextColor(Color.WHITE); typeface = Typeface.MONOSPACE }
        bottom.addView(posView)
        seek.max = 1000
        seek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar, progress: Int, fromUser: Boolean) {
                if (fromUser) posView.text = formatDuration(progress * player.duration.coerceAtLeast(0) / 1000 / 1000).ifEmpty { "0:00" }
            }
            override fun onStartTrackingTouch(sb: SeekBar) { seeking = true; root.removeCallbacks(hide) }
            override fun onStopTrackingTouch(sb: SeekBar) {
                seeking = false
                val d = player.duration
                if (d > 0) player.seekTo(sb.progress * d / 1000)
                scheduleHide()
            }
        })
        bottom.addView(seek, LinearLayout.LayoutParams(0, px(44), 1f))
        bottom.addView(durView)
        controls.addView(bottom, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM))
        updatePlay()
    }

    private fun toggleQuality() {
        if (qualityPanel.visibility == View.VISIBLE) { qualityPanel.visibility = View.GONE; return }
        val p = current ?: return
        qualityPanel.removeAllViews()
        qualityPanel.addView(TextView(ctx).apply {
            text = "Quality"; textSize = 13f; setTextColor(0xFFAAAAAA.toInt()); setPadding(px(8), 0, 0, px(6))
        })
        val scroll = android.widget.ScrollView(ctx)
        val list = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        for (h in p.heights) {
            list.addView(TextView(ctx).apply {
                text = "${h}p"
                textSize = 17f
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(if (h == p.height) host.accentColor() else Color.WHITE)
                setPadding(px(12), px(10), px(12), px(10))
                setOnClickListener {
                    qualityPanel.visibility = View.GONE
                    if (h != p.height) events.onQuality(h, player.currentPosition)
                }
            })
        }
        scroll.addView(list)
        qualityPanel.addView(scroll, LinearLayout.LayoutParams(-1, minOf(px(52) * p.heights.size, px(340))))
        qualityPanel.visibility = View.VISIBLE
    }

    private fun updatePlay() {
        val playing = player.playWhenReady && player.playbackState != Player.STATE_ENDED
        playBtn.setImageDrawable(ctx.getDrawable(if (playing) R.drawable.ic_pause else R.drawable.ic_play))
    }

    private fun toggleControls() {
        if (controls.visibility == View.VISIBLE) hideNow() else showControls()
    }

    private fun showControls() {
        controls.visibility = View.VISIBLE
        scheduleHide()
    }

    private fun hideNow() {
        if (seeking || qualityPanel.visibility == View.VISIBLE) return
        controls.visibility = View.GONE
    }

    private val hide = Runnable {
        if (player.isPlaying && !seeking && qualityPanel.visibility != View.VISIBLE) controls.visibility = View.GONE
    }

    private fun scheduleHide() {
        root.removeCallbacks(hide)
        root.postDelayed(hide, 4000)
    }

    private val ticker = object : Runnable {
        override fun run() {
            if (released) return
            val d = player.duration
            val pos = player.currentPosition
            if (!seeking) {
                posView.text = formatDuration(pos / 1000).ifEmpty { "0:00" }
                durView.text = if (d > 0) formatDuration(d / 1000) else "--:--"
                seek.progress = if (d > 0) (pos * 1000 / d).toInt() else 0
                seek.secondaryProgress = if (d > 0) (player.bufferedPosition * 1000 / d).toInt() else 0
            }
            root.postDelayed(this, 500)
        }
    }

    /** Keeps the picture's shape, as large as fits. */
    private class AspectFrame(c: Context) : FrameLayout(c) {
        var ratio = 16f / 9f
            set(v) { if (field != v) { field = v; requestLayout() } }

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val parent = parent as? ViewGroup
            val w = (parent?.width?.takeIf { it > 0 } ?: MeasureSpec.getSize(widthMeasureSpec))
            val h = (parent?.height?.takeIf { it > 0 } ?: MeasureSpec.getSize(heightMeasureSpec))
            var fw = w
            var fh = (w / ratio).toInt()
            if (fh > h) { fh = h; fw = (h * ratio).toInt() }
            super.onMeasure(MeasureSpec.makeMeasureSpec(fw, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(fh, MeasureSpec.EXACTLY))
        }
    }
}
