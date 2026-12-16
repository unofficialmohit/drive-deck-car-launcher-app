package com.drivedeck.plugin.castscreen.play

import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.view.Gravity
import android.view.MotionEvent
import android.view.SurfaceView
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.SeekBar
import android.widget.TextView
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import com.drivedeck.plugin.castscreen.R
import com.drivedeck.plugin.castscreen.core.CastEnv
import java.util.Locale

/** Links in the built-in ExoPlayer, full screen, with simple controls. */
@OptIn(UnstableApi::class)
internal class ExoLinkPlayer(private val env: CastEnv, private val listener: Listener) : LinkPlayer(), CastEnv.Session {
    private val ctx = env.ctx
    private val dp = ctx.resources.displayMetrics.density
    private fun px(v: Int) = (v * dp).toInt()

    private var open = true
    override val isOpen get() = open
    private var volumePct = 100
    private var seeking = false

    private val root = object : FrameLayout(ctx) {
        override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
            if (ev.action == MotionEvent.ACTION_DOWN) scheduleHide()
            return false
        }
    }
    private val frame = AspectFrame(ctx)
    private val surface = SurfaceView(ctx)
    private val spinner = ProgressBar(ctx)
    private val message = TextView(ctx)
    private val controls = FrameLayout(ctx)
    private val titleView = TextView(ctx)
    private val playBtn = ImageView(ctx)
    private val seek = SeekBar(ctx)
    private val posView = TextView(ctx)
    private val durView = TextView(ctx)

    private val player: ExoPlayer = ExoPlayer.Builder(ctx).build()

    private val hideControls = Runnable { if (player.isPlaying) controls.visibility = View.GONE }
    private val ticker = object : Runnable {
        override fun run() {
            if (!open) return
            updateTime()
            root.postDelayed(this, 500)
        }
    }

    init {
        root.setBackgroundColor(Color.BLACK)
        frame.addView(surface, FrameLayout.LayoutParams(-1, -1))
        root.addView(frame, FrameLayout.LayoutParams(-1, -1, Gravity.CENTER))
        spinner.indeterminateTintList = ColorStateList.valueOf(env.host.accentColor())
        root.addView(spinner, FrameLayout.LayoutParams(px(60), px(60), Gravity.CENTER))
        message.apply {
            textSize = 18f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            setPadding(px(40), px(100), px(40), 0)
            visibility = View.GONE
        }
        root.addView(message, FrameLayout.LayoutParams(-1, -2, Gravity.CENTER))
        buildControls()
        root.addView(controls, FrameLayout.LayoutParams(-1, -1))
        root.setOnClickListener {
            controls.visibility = if (controls.visibility == View.VISIBLE) View.GONE else View.VISIBLE
            scheduleHide()
        }

        player.setVideoSurfaceView(surface)
        player.setAudioAttributes(
            AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MOVIE).build(),
            true,
        )
        player.addListener(object : Player.Listener {
            override fun onPlaybackStateChanged(state: Int) {
                spinner.visibility = if (state == Player.STATE_BUFFERING) View.VISIBLE else View.GONE
                if (state == Player.STATE_READY) message.visibility = View.GONE
                if (state == Player.STATE_ENDED) { controls.visibility = View.VISIBLE; listener.onEnded() }
                updateTime()
            }

            override fun onIsPlayingChanged(isPlaying: Boolean) {
                playBtn.setImageResource(if (isPlaying) R.drawable.ic_pause else R.drawable.ic_play)
                listener.onPlayingChanged(isPlaying)
                scheduleHide()
                publishMedia()
            }

            override fun onVideoSizeChanged(size: VideoSize) {
                if (size.width > 0 && size.height > 0) frame.ratio = size.width * size.pixelWidthHeightRatio / size.height
            }

            override fun onPlayerError(error: PlaybackException) {
                spinner.visibility = View.GONE
                message.text = "Can't play this video"
                message.visibility = View.VISIBLE
                controls.visibility = View.VISIBLE
                listener.onError(error.errorCodeName.removePrefix("ERROR_CODE_").replace('_', ' ').lowercase(Locale.ROOT))
            }
        })

        env.claim(this)
        env.host.showFullScreen(root, Runnable { userClose() })
        root.post(ticker)
        root.post { publishMedia() } // after construction: [media] is declared below
    }

    /** Car media buttons (DriveDeck plugin API 7.4): play / pause / seek; nothing to skip to. */
    private val media = object : com.drivedeck.plugin.api.PluginMediaControls() {
        override fun play() = resume()
        override fun pause() = this@ExoLinkPlayer.pause()
        override fun seekTo(ms: Long) = this@ExoLinkPlayer.seekTo(ms)
        override fun title(): String = titleView.text.toString()
        override fun subtitle() = "Cast Screen"
        override fun isPlaying() = this@ExoLinkPlayer.isPlaying()
        override fun positionMs() = this@ExoLinkPlayer.positionMs()
        override fun durationMs() = this@ExoLinkPlayer.durationMs()
    }

    private fun publishMedia() {
        if (open) runCatching { env.host.setMediaControls(media) } // older DriveDeck lacks it
    }

    private fun buildControls() {
        controls.setBackgroundColor(0x55000000)
        val top = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(px(16), px(12), px(16), 0) }
        top.addView(icon(R.drawable.ic_back, "Close") { userClose() }, LinearLayout.LayoutParams(px(56), px(56)))
        titleView.apply {
            textSize = 18f
            setTextColor(Color.WHITE)
            isSingleLine = true
            ellipsize = android.text.TextUtils.TruncateAt.END
            setPadding(px(12), 0, 0, 0)
        }
        top.addView(titleView, LinearLayout.LayoutParams(0, -2, 1f))
        controls.addView(top, FrameLayout.LayoutParams(-1, -2, Gravity.TOP))

        playBtn.apply {
            setImageResource(R.drawable.ic_pause)
            imageTintList = ColorStateList.valueOf(Color.WHITE)
            scaleType = ImageView.ScaleType.FIT_CENTER
            setPadding(px(18), px(18), px(18), px(18))
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(0x66000000) }
            contentDescription = "Play or pause"
            setOnClickListener { if (player.isPlaying) pause() else resume(); scheduleHide() }
        }
        controls.addView(playBtn, FrameLayout.LayoutParams(px(84), px(84), Gravity.CENTER))

        val bottom = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(px(24), 0, px(24), px(18)) }
        for (t in listOf(posView, durView)) { t.textSize = 15f; t.setTextColor(Color.WHITE); t.text = "0:00" }
        seek.max = 1000
        val accent = env.host.accentColor()
        seek.progressTintList = ColorStateList.valueOf(accent)
        seek.thumbTintList = ColorStateList.valueOf(accent)
        seek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(s: SeekBar, p: Int, fromUser: Boolean) {
                if (fromUser) posView.text = time(durationMs() * p / 1000)
            }
            override fun onStartTrackingTouch(s: SeekBar) { seeking = true }
            override fun onStopTrackingTouch(s: SeekBar) {
                seeking = false
                val d = durationMs()
                if (d > 0) seekTo(d * s.progress / 1000)
                scheduleHide()
            }
        })
        bottom.addView(posView)
        bottom.addView(seek, LinearLayout.LayoutParams(0, px(48), 1f).apply { setMargins(px(10), 0, px(10), 0) })
        bottom.addView(durView)
        controls.addView(bottom, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM))
    }

    private fun icon(res: Int, label: String, onClick: () -> Unit) = ImageView(ctx).apply {
        setImageResource(res)
        imageTintList = ColorStateList.valueOf(Color.WHITE)
        scaleType = ImageView.ScaleType.CENTER
        contentDescription = label
        setOnClickListener { onClick() }
    }

    private fun scheduleHide() {
        root.removeCallbacks(hideControls)
        root.postDelayed(hideControls, 4000)
    }

    private fun updateTime() {
        val d = durationMs()
        val p = positionMs()
        durView.text = if (d > 0) time(d) else "Live"
        if (!seeking) {
            posView.text = time(p)
            seek.progress = if (d > 0) (p * 1000 / d).toInt().coerceIn(0, 1000) else 0
        }
        seek.isEnabled = d > 0
    }

    private fun time(ms: Long): String {
        val s = (ms / 1000).coerceAtLeast(0)
        return if (s >= 3600) String.format(Locale.ROOT, "%d:%02d:%02d", s / 3600, s / 60 % 60, s % 60)
        else String.format(Locale.ROOT, "%d:%02d", s / 60, s % 60)
    }

    // ------------------------------------------------------------------ LinkPlayer

    override fun play(url: String, title: String, startMs: Long, headers: Map<String, String>) {
        if (!open) return
        titleView.text = title
        publishMedia()
        message.visibility = View.GONE
        spinner.visibility = View.VISIBLE
        controls.visibility = View.VISIBLE
        val http = DefaultHttpDataSource.Factory()
            .setUserAgent(headers["User-Agent"] ?: "DriveDeck Cast Screen")
            .setDefaultRequestProperties(headers - "User-Agent")
            .setAllowCrossProtocolRedirects(true)
            .setConnectTimeoutMs(15_000)
            .setReadTimeoutMs(20_000)
        val factory = DefaultMediaSourceFactory(DefaultDataSource.Factory(ctx, http))
        val item = MediaItem.Builder().setUri(Uri.parse(url)).apply {
            val path = Uri.parse(url).path.orEmpty().lowercase(Locale.ROOT)
            if (path.endsWith(".m3u8") || url.contains("m3u8", ignoreCase = true)) setMimeType(MimeTypes.APPLICATION_M3U8)
        }.build()
        player.setMediaSource(factory.createMediaSource(item), startMs.coerceAtLeast(0))
        player.volume = volumePct / 100f
        player.prepare()
        player.playWhenReady = true
        scheduleHide()
    }

    override fun pause() { if (open) player.pause() }
    override fun resume() {
        if (!open) return
        if (player.playbackState == Player.STATE_ENDED) player.seekTo(0)
        player.play()
    }
    override fun seekTo(ms: Long) { if (open) player.seekTo(ms.coerceAtLeast(0)) }
    override fun setVolume(percent: Int) {
        volumePct = percent.coerceIn(0, 100)
        if (open) player.volume = volumePct / 100f
    }
    override fun positionMs(): Long = if (open) player.currentPosition.coerceAtLeast(0) else 0L
    override fun durationMs(): Long = if (open) player.duration.takeIf { it != C.TIME_UNSET && it > 0 } ?: 0L else 0L
    override fun isPlaying(): Boolean = open && player.isPlaying

    private fun release() {
        open = false
        runCatching { env.host.setMediaControls(null) }
        root.removeCallbacks(ticker)
        root.removeCallbacks(hideControls)
        runCatching { player.release() }
    }

    private fun userClose() {
        if (!open) return
        release()
        env.release(this)
        listener.onClosed()
    }

    override fun stop() {
        if (!open) return
        release()
        env.release(this)
    }

    override fun takenOver() {
        if (!open) return
        release()
        listener.onClosed()
    }
}
