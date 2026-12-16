package com.drivedeck.plugin.video

import android.annotation.SuppressLint
import android.content.Context
import android.content.ContextWrapper
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.media.AudioManager
import android.net.Uri
import android.text.TextUtils
import android.view.GestureDetector
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import com.drivedeck.plugin.api.PluginHost
import org.videolan.libvlc.LibVLC
import org.videolan.libvlc.Media
import org.videolan.libvlc.MediaPlayer
import org.videolan.libvlc.util.VLCVideoLayout
import java.io.File
import kotlin.math.abs

/** One libVLC instance, rebuilt when VLC's settings change. */
internal object Vlc {
    private var lib: LibVLC? = null
    private var key: String? = null

    /**
     * VLC's blocking calls (open, stop, release) run here, never on the UI thread:
     * stop() waits for VLC's own threads, and a stuck decoder froze DriveDeck.
     */
    val worker: java.util.concurrent.ExecutorService = java.util.concurrent.Executors.newSingleThreadExecutor { r ->
        Thread(r, "vlc-control").apply { isDaemon = true }
    }

    fun get(c: Context): LibVLC {
        val opts = Prefs.vlcOptions(c)
        val k = opts.joinToString(" ")
        lib?.let { old ->
            if (k == key) return old
            worker.execute { runCatching { old.release() } } // after the old players' release (same queue)
        }
        // libVLC keeps a little state in getDir("vlc"): in DriveDeck's folder for this plugin.
        val ctx = object : ContextWrapper(c) {
            override fun getApplicationContext(): Context = this
            override fun getDir(name: String?, mode: Int) = File(c.filesDir, "app_$name").apply { mkdirs() }
        }
        return LibVLC(ctx, opts).also { lib = it; key = k }
    }
}

/**
 * Full-screen VLC player over all of DriveDeck. Tap shows/hides the controls,
 * double-tap the sides skips 10 s, drag sideways to seek, drag up/down on the
 * right half for volume.
 */
@SuppressLint("ViewConstructor")
internal class Player(
    private val ctx: Context,
    private val host: PluginHost,
    private var list: List<Video>,
    startIndex: Int,
    /** Set when another plugin drives this player (API 7): it owns the queue. */
    private val events: com.drivedeck.plugin.api.VideoEvents? = null,
    private val onClosed: () -> Unit,
) : FrameLayout(ctx), PluginHost.Listener {

    private val dp = ctx.resources.displayMetrics.density
    private val lib = Vlc.get(ctx)
    private val player = MediaPlayer(lib)
    /** Created once the player is on screen (see [onAttachedToWindow]). */
    private var videoLayout: VLCVideoLayout? = null
    private val audio = ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager

    private var index = startIndex
    private val video get() = list[index]
    private var closed = false
    private var lengthMs = 0L
    private var rate = 1f
    private var volume = Prefs.volume(ctx)
    private var muted = false
    private var ducked = false
    private var repeat = 0 // 0 off, 1 all, 2 one
    private var locked = false
    private var scale = Prefs.get(ctx, Prefs.SCALE)
    private var spuDelayUs = 0L
    private var resumeOnFocus = false
    private var started = false // the current video has shown its first picture
    /** Set by another plugin's controller (API 7.2) to use its own setting instead of [Prefs.DRIVE_SPEED]. */
    private var hideAboveSpeedOverride: Int? = null

    /** Still loading long after opening: tell the user instead of spinning forever. */
    private val slowStart = Runnable {
        if (closed || started) return@Runnable
        buffering.visibility = View.GONE
        flash("This video is slow to start. If it stays black, try Settings → Hardware decoding.", 6000)
        showControls()
    }

    // Views
    private val controls = FrameLayout(ctx)
    private val title = TextView(ctx)
    private val subtitle = TextView(ctx)
    private val playBtn = ImageView(ctx)
    private val volumeBtn = ImageView(ctx)
    private val repeatBtn = ImageView(ctx)
    private val seek = SeekBar(ctx)
    private val elapsed = TextView(ctx)
    private val total = TextView(ctx)
    private val buffering = ProgressBar(ctx)
    private val flash = TextView(ctx)
    private val panel = LinearLayout(ctx)
    private val panelScroll = ScrollView(ctx)
    private val unlockBtn = ImageView(ctx)
    private val driveCover = TextView(ctx)
    private var dragging = false

    private val focusListener = AudioManager.OnAudioFocusChangeListener { change ->
        when (change) {
            AudioManager.AUDIOFOCUS_LOSS -> { resumeOnFocus = false; pause() }
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> { if (player.isPlaying) { resumeOnFocus = true; pause() } }
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> { ducked = true; applyVolume() }
            AudioManager.AUDIOFOCUS_GAIN -> {
                ducked = false
                applyVolume()
                if (resumeOnFocus) { resumeOnFocus = false; play() }
            }
        }
    }

    init {
        setBackgroundColor(Color.BLACK)
        keepScreenOn = true
        isClickable = true
        isFocusable = true

        driveCover.apply {
            setBackgroundColor(Color.BLACK)
            setTextColor(0xCCFFFFFF.toInt())
            textSize = 22f
            gravity = Gravity.CENTER
            text = "Picture hidden while driving\nThe sound keeps playing"
            visibility = View.GONE
        }
        addView(driveCover, LayoutParams(-1, -1))

        buffering.isIndeterminate = true
        buffering.indeterminateTintList = ColorStateList.valueOf(host.accentColor())
        addView(buffering, LayoutParams(px(64), px(64), Gravity.CENTER))

        buildControls()
        addView(controls, LayoutParams(-1, -1))

        flash.apply {
            textSize = 20f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.WHITE)
            setPadding(px(20), px(10), px(20), px(10))
            background = round(0xAA000000.toInt(), 22f)
            visibility = View.GONE
        }
        addView(flash, LayoutParams(-2, -2, Gravity.CENTER_HORIZONTAL or Gravity.TOP).apply { topMargin = px(90) })

        panelScroll.apply {
            background = round(0xE6101114.toInt(), 18f)
            visibility = View.GONE
            isVerticalScrollBarEnabled = false
            addView(panel)
        }
        panel.orientation = LinearLayout.VERTICAL
        panel.setPadding(px(8), px(8), px(8), px(8))
        addView(panelScroll, LayoutParams(px(360), -1, Gravity.END).apply { setMargins(0, px(16), px(16), px(16)) })

        unlockBtn.apply {
            setImageDrawable(ctx.getDrawable(R.drawable.ic_lock))
            imageTintList = ColorStateList.valueOf(Color.WHITE)
            scaleType = ImageView.ScaleType.CENTER
            background = round(0x88000000.toInt(), 28f)
            contentDescription = "Unlock"
            visibility = View.GONE
            setOnClickListener { setLocked(false) }
        }
        addView(unlockBtn, LayoutParams(px(56), px(56), Gravity.START or Gravity.CENTER_VERTICAL).apply { leftMargin = px(24) })

        player.setEventListener(MediaPlayer.EventListener { onEvent(it) })
        host.addListener(this)
        host.setPluginAudio(true)
        post { publishMedia() } // after construction: [media] is declared below
        showControls()
    }

    // ------------------------------------------------------------------ car media buttons (API 7.4)

    /**
     * Steering-wheel / Bluetooth media keys and the car's media display, just like DriveDeck's
     * music: next / previous move through this player's list (or, driven by another plugin
     * such as YouTube, ask it for its next / previous video).
     */
    private val media = object : com.drivedeck.plugin.api.PluginMediaControls() {
        override fun play() = this@Player.play()
        override fun pause() = this@Player.pause()
        override fun next() = this@Player.next(auto = false)
        override fun previous() = this@Player.previous()
        override fun seekTo(ms: Long) { if (!closed && player.isSeekable) player.setTime(ms.coerceAtLeast(0)) }
        override fun title(): String = title.text.toString()
        override fun subtitle(): String = subtitle.text.toString()
        override fun isPlaying() = !closed && player.isPlaying
        override fun positionMs() = this@Player.positionMs()
        override fun durationMs() = if (closed) 0L else lengthMs
    }

    /** Tell DriveDeck the title / play state changed. An older DriveDeck lacks this (API 7.4). */
    private fun publishMedia() {
        if (!closed) runCatching { host.setMediaControls(media) }
    }

    /**
     * VLC sizes its video surface only when the view's context leads to an Activity
     * (VideoHelper.updateVideoSurfaces). A plugin's context doesn't, and the picture
     * stayed at its own size in a corner. So VLC's view gets a context that leads to
     * DriveDeck's activity but keeps this plugin's resources and class loader.
     */
    private fun startVideo() {
        if (videoLayout != null || closed) return
        val activity = findActivity() ?: ctx
        val vctx = object : ContextWrapper(activity) {
            private var inflater: android.view.LayoutInflater? = null
            override fun getResources() = ctx.resources
            override fun getAssets() = ctx.assets
            override fun getTheme() = ctx.theme
            override fun getClassLoader() = ctx.classLoader
            override fun getSystemService(name: String): Any? =
                if (name == Context.LAYOUT_INFLATER_SERVICE) {
                    inflater ?: android.view.LayoutInflater.from(ctx).cloneInContext(this).also { inflater = it }
                } else {
                    super.getSystemService(name)
                }
        }
        val layout = VLCVideoLayout(vctx)
        videoLayout = layout
        addView(layout, 0, LayoutParams(-1, -1))
        player.attachViews(layout, null, true, Prefs.get(ctx, Prefs.VOUT) == 1)
        if (index in list.indices) open(index)
    }

    private fun findActivity(): android.app.Activity? {
        var v: android.view.ViewParent? = parent
        while (v != null) {
            var c: Context? = (v as? View)?.context
            while (c != null) {
                if (c is android.app.Activity) return c
                c = (c as? ContextWrapper)?.baseContext
            }
            v = v.parent
        }
        return null
    }

    // ------------------------------------------------------------------ playback

    private fun open(i: Int) {
        savePosition()
        index = i
        val v = video
        title.text = v.name
        subtitle.text = v.ext?.subtitle
            ?: listOf("${index + 1} / ${list.size}", v.folder, v.source.label).filter { it.isNotBlank() }.joinToString(" · ")
        lengthMs = v.durationMs
        publishMedia() // new title on the car's display
        spuDelayUs = 0L
        seek.progress = 0
        total.text = time(lengthMs)
        elapsed.text = time(0)
        buffering.visibility = View.VISIBLE
        started = false
        removeCallbacks(slowStart)
        postDelayed(slowStart, 15_000)
        val ext = v.ext
        val media = if (ext != null) Media(lib, Uri.parse(ext.url)) else Media(lib, Uri.fromFile(File(v.path)))
        if (ext != null) {
            ext.userAgent?.let { media.addOption(":http-user-agent=$it") }
            ext.audioUrl?.let { media.addOption(":input-slave=$it") }
            if (ext.startMs > 0) media.addOption(":start-time=${ext.startMs / 1000.0}")
        }
        when (Prefs.get(ctx, Prefs.HW)) {
            0 -> media.setHWDecoderEnabled(true, false)
            1 -> { media.setHWDecoderEnabled(true, true); media.addOption(":no-mediacodec-dr"); media.addOption(":no-omxil-dr") }
            else -> media.setHWDecoderEnabled(false, false)
        }
        val start = if (ext == null && Prefs.flag(ctx, Prefs.RESUME, true)) Prefs.position(ctx, v) else 0L
        if (start > 5_000 && (v.durationMs <= 0 || start < v.durationMs - 15_000)) {
            media.addOption(":start-time=${start / 1000.0}")
            flash("Resuming at ${time(start)}")
        }
        requestAudioFocus()
        applyScale()
        // Switching media stops the previous one, which can block: off the UI thread.
        val subUrl = ext?.subtitleUrl
        Vlc.worker.execute {
            if (!closed) runCatching {
                player.media = media
                player.play()
                if (subUrl != null) player.addSlave(0, Uri.parse(subUrl), false)
            }
            media.release()
        }
    }

    /** API 7.2: the plugin driving this player wants its own "hide above speed" setting used. */
    fun setHideAboveSpeedOverride(kmh: Int) {
        hideAboveSpeedOverride = kmh
        onDriveUpdate(host.speedKmh(), null)
    }

    /** API 7: play a stream for another plugin (it handles next/previous/the queue). */
    fun playExternal(item: com.drivedeck.plugin.api.VideoItem) {
        if (closed) return
        hideFlash.run() // a notice from the last try (showNotice)
        removeCallbacks(hideFlash)
        list = listOf(Video(item.url, item.title, item.subtitle, Source.INTERNAL, 0L, 0L, 0L, ext = item))
        index = 0
        if (videoLayout != null) open(0) // else startVideo() opens it once on screen
    }

    fun positionMs(): Long = if (closed) 0L else runCatching { player.time }.getOrDefault(0L)

    // API 7.3: remote control by the plugin driving this player (DLNA, AirPlay).
    fun durationMs(): Long = if (closed) 0L else lengthMs
    fun isPlayingNow(): Boolean = !closed && runCatching { player.isPlaying }.getOrDefault(false)
    fun pauseExternal() { if (!closed) pause() }
    fun resumeExternal() { if (!closed && !player.isPlaying) play() }
    fun seekToExternal(ms: Long) {
        if (closed || !player.isSeekable) return
        player.setTime(ms.coerceAtLeast(0))
    }
    fun setVolumeExternal(percent: Int) {
        if (closed) return
        volume = percent.coerceIn(0, 100)
        muted = false
        applyVolume()
        updateVolumeIcon()
    }

    private fun play() {
        if (closed) return
        requestAudioFocus()
        if (player.playerState == ENDED) open(index) else player.play()
    }

    private fun pause() {
        if (player.isPlaying) player.pause()
        savePosition()
    }

    fun togglePlay() = if (player.isPlaying) pause() else play()

    private fun next(auto: Boolean) {
        val ev = events
        if (ev != null) {
            if (auto && repeat == 2) open(index) else if (auto) ev.onEnded() else ev.onNext()
            return
        }
        when {
            auto && repeat == 2 -> open(index)
            index + 1 < list.size -> open(index + 1)
            repeat == 1 || !auto -> open(0)
            else -> { updatePlayIcon(); showControls() }
        }
    }

    private fun previous() {
        val ev = events
        if (ev != null) {
            if (player.time > 3_000) player.setTime(0) else ev.onPrevious()
            return
        }
        if (player.time > 3_000 || index == 0) player.setTime(0) else open(index - 1)
    }

    private fun seekBy(ms: Long) {
        if (!player.isSeekable) return
        val target = (player.time + ms).coerceIn(0, if (lengthMs > 0) lengthMs - 1000 else Long.MAX_VALUE)
        player.setTime(target)
        flash((if (ms > 0) "+" else "−") + "${abs(ms) / 1000} s  ·  ${time(target)}")
    }

    private fun requestAudioFocus() {
        @Suppress("DEPRECATION")
        audio.requestAudioFocus(focusListener, AudioManager.STREAM_MUSIC, AudioManager.AUDIOFOCUS_GAIN)
    }

    private fun applyVolume() {
        val v = if (muted) 0 else volume
        player.setVolume(if (ducked) v * 3 / 10 else v)
    }

    private fun applyScale() {
        player.videoScale = when (scale) {
            1 -> MediaPlayer.ScaleType.SURFACE_FIT_SCREEN
            2 -> MediaPlayer.ScaleType.SURFACE_FILL
            3 -> MediaPlayer.ScaleType.SURFACE_16_9
            4 -> MediaPlayer.ScaleType.SURFACE_4_3
            5 -> MediaPlayer.ScaleType.SURFACE_ORIGINAL
            else -> MediaPlayer.ScaleType.SURFACE_BEST_FIT
        }
    }

    private fun savePosition() {
        if (index !in list.indices || video.ext != null) return
        val t = runCatching { player.time }.getOrDefault(0L)
        if (t <= 0) return
        val near = lengthMs > 0 && t > lengthMs - 15_000
        Prefs.setPosition(ctx, video, if (near) 0L else t)
    }

    private fun onEvent(e: MediaPlayer.Event) {
        if (closed) return
        when (e.type) {
            MediaPlayer.Event.Playing -> {
                if (!started) events?.onStarted()
                started = true
                removeCallbacks(slowStart)
                buffering.visibility = View.GONE
                applyVolume()
                if (rate != 1f) player.rate = rate
                updatePlayIcon()
                scheduleHide()
                publishMedia()
            }
            MediaPlayer.Event.Paused, MediaPlayer.Event.Stopped -> { updatePlayIcon(); showControls(); publishMedia() }
            MediaPlayer.Event.Buffering -> buffering.visibility = if (e.buffering < 100f) View.VISIBLE else View.GONE
            MediaPlayer.Event.LengthChanged -> { lengthMs = e.lengthChanged; total.text = time(lengthMs); publishMedia() }
            MediaPlayer.Event.EndReached -> {
                if (video.ext == null) Prefs.setPosition(ctx, video, 0L)
                if (Prefs.flag(ctx, Prefs.AUTO_NEXT, true) || repeat == 2) next(auto = true) else { updatePlayIcon(); showControls() }
            }
            MediaPlayer.Event.EncounteredError -> {
                removeCallbacks(slowStart)
                buffering.visibility = View.GONE
                flash("Can't play ${video.name}")
                val ev = events
                if (ev != null) ev.onError("VLC can't play this stream")
                else if (index + 1 < list.size) postDelayed({ if (!closed) open(index + 1) }, 2000)
            }
        }
    }

    private val ticker = object : Runnable {
        override fun run() {
            if (closed) return
            if (!dragging) {
                val t = player.time
                if (lengthMs > 0) seek.progress = (t * 1000 / lengthMs).toInt().coerceIn(0, 1000)
                elapsed.text = time(t)
            }
            postDelayed(this, 500)
        }
    }

    /** DriveDeck's plugin screen was paused (unit asleep, another app): pause the video. */
    fun onHostPause() {
        removeCallbacks(ticker)
        pause()
    }

    fun onHostResume() {
        removeCallbacks(ticker)
        post(ticker)
    }

    /** [notify]: tell the plugin that drives this player (false when it closed us itself). */
    fun close(notify: Boolean = true) {
        if (closed) return
        savePosition()
        closed = true
        removeCallbacks(ticker)
        removeCallbacks(hideControls)
        removeCallbacks(slowStart)
        host.removeListener(this)
        runCatching { player.setEventListener(null) }
        runCatching { player.detachViews() }
        // stop() waits for VLC's threads (seconds if a decoder is stuck): never on the UI thread.
        val p = player
        Vlc.worker.execute {
            runCatching { p.stop() }
            runCatching { p.release() }
        }
        @Suppress("DEPRECATION")
        audio.abandonAudioFocus(focusListener)
        runCatching { host.setMediaControls(null) } // API 7.4; older DriveDeck lacks it
        host.setPluginAudio(false)
        host.closeFullScreen()
        onClosed()
        if (notify) events?.onClosed()
    }

    /** Back: close a panel first, then the player (not while locked). */
    fun back() {
        when {
            panelScroll.visibility == View.VISIBLE -> hidePanel()
            locked -> flash("Unlock first (lock button on the left)")
            else -> close()
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        startVideo()
        post(ticker)
    }

    // ------------------------------------------------------------------ driving

    override fun onDriveUpdate(speedKmh: Float?, bearing: Float?) {
        val limit = hideAboveSpeedOverride ?: intArrayOf(0, 5, 10, 20)[Prefs.get(ctx, Prefs.DRIVE_SPEED)]
        val hide = limit > 0 && (speedKmh ?: 0f) >= limit
        driveCover.visibility = if (hide) View.VISIBLE else View.GONE
    }

    override fun onColorsChanged() {
        buffering.indeterminateTintList = ColorStateList.valueOf(host.accentColor())
        seek.progressTintList = ColorStateList.valueOf(host.accentColor())
        seek.thumbTintList = ColorStateList.valueOf(host.accentColor())
    }

    // ------------------------------------------------------------------ controls UI

    private fun buildControls() {
        // Top: back, title, track/subtitle/speed/size/lock buttons.
        val top = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(px(12), px(10), px(12), px(28))
            background = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(0xCC000000.toInt(), 0x00000000))
        }
        top.addView(icon(R.drawable.ic_back, "Close") { close() }, LinearLayout.LayoutParams(px(52), px(52)))
        val texts = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        title.apply { textSize = 20f; typeface = Typeface.DEFAULT_BOLD; setTextColor(Color.WHITE); maxLines = 1; ellipsize = TextUtils.TruncateAt.END }
        subtitle.apply { textSize = 13f; setTextColor(0xB3FFFFFF.toInt()); maxLines = 1; ellipsize = TextUtils.TruncateAt.END }
        texts.addView(title)
        texts.addView(subtitle)
        top.addView(texts, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = px(8) })
        top.addView(icon(R.drawable.ic_subtitles, "Subtitles") { showSubtitles() }, LinearLayout.LayoutParams(px(52), px(52)))
        top.addView(icon(R.drawable.ic_audiotrack, "Audio track") { showAudioTracks() }, LinearLayout.LayoutParams(px(52), px(52)))
        top.addView(icon(R.drawable.ic_speed, "Speed") { showSpeeds() }, LinearLayout.LayoutParams(px(52), px(52)))
        top.addView(icon(R.drawable.ic_aspect, "Picture size") { showScales() }, LinearLayout.LayoutParams(px(52), px(52)))
        top.addView(icon(R.drawable.ic_lock, "Lock") { setLocked(true) }, LinearLayout.LayoutParams(px(52), px(52)))
        controls.addView(top, LayoutParams(-1, -2, Gravity.TOP))

        // Centre: previous, -10 s, play/pause, +10 s, next.
        val centre = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER }
        centre.addView(icon(R.drawable.ic_prev, "Previous") { previous() }, LinearLayout.LayoutParams(px(64), px(64)))
        centre.addView(icon(R.drawable.ic_replay10, "Back 10 seconds") { seekBy(-10_000) }, LinearLayout.LayoutParams(px(64), px(64)).apply { marginStart = px(24) })
        playBtn.apply {
            scaleType = ImageView.ScaleType.CENTER
            contentDescription = "Play or pause"
            imageTintList = ColorStateList.valueOf(Color.WHITE)
            background = round(0x66000000, 44f)
            setOnClickListener { togglePlay(); scheduleHide() }
        }
        centre.addView(playBtn, LinearLayout.LayoutParams(px(88), px(88)).apply { marginStart = px(32); marginEnd = px(32) })
        centre.addView(icon(R.drawable.ic_forward10, "Forward 10 seconds") { seekBy(10_000) }, LinearLayout.LayoutParams(px(64), px(64)).apply { marginEnd = px(24) })
        centre.addView(icon(R.drawable.ic_next, "Next") { next(auto = false) }, LinearLayout.LayoutParams(px(64), px(64)))
        controls.addView(centre, LayoutParams(-2, -2, Gravity.CENTER))

        // Bottom: time, seek bar, length, volume, repeat.
        val bottom = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(px(20), px(28), px(12), px(12))
            background = GradientDrawable(GradientDrawable.Orientation.BOTTOM_TOP, intArrayOf(0xCC000000.toInt(), 0x00000000))
        }
        for (t in listOf(elapsed, total)) { t.textSize = 15f; t.setTextColor(Color.WHITE); t.typeface = Typeface.MONOSPACE }
        bottom.addView(elapsed)
        seek.max = 1000
        seek.progressTintList = ColorStateList.valueOf(host.accentColor())
        seek.thumbTintList = ColorStateList.valueOf(host.accentColor())
        seek.progressBackgroundTintList = ColorStateList.valueOf(0x66FFFFFF)
        seek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(s: SeekBar, p: Int, fromUser: Boolean) {
                if (fromUser && lengthMs > 0) elapsed.text = time(lengthMs * p / 1000)
            }
            override fun onStartTrackingTouch(s: SeekBar) { dragging = true; removeCallbacks(hideControls) }
            override fun onStopTrackingTouch(s: SeekBar) {
                dragging = false
                if (lengthMs > 0) player.setTime(lengthMs * s.progress / 1000) else player.position = s.progress / 1000f
                scheduleHide()
            }
        })
        bottom.addView(seek, LinearLayout.LayoutParams(0, px(40), 1f).apply { marginStart = px(8); marginEnd = px(8) })
        bottom.addView(total)
        volumeBtn.apply { setupIcon(this, R.drawable.ic_volume, "Volume") { showVolume() } }
        bottom.addView(volumeBtn, LinearLayout.LayoutParams(px(52), px(52)).apply { marginStart = px(12) })
        repeatBtn.apply { setupIcon(this, R.drawable.ic_repeat, "Repeat") { cycleRepeat() } }
        bottom.addView(repeatBtn, LinearLayout.LayoutParams(px(52), px(52)))
        controls.addView(bottom, LayoutParams(-1, -2, Gravity.BOTTOM))
        updatePlayIcon()
        updateRepeatIcon()
        updateVolumeIcon()
    }

    private fun updatePlayIcon() {
        playBtn.setImageDrawable(ctx.getDrawable(if (player.isPlaying) R.drawable.ic_pause else R.drawable.ic_play))
    }

    private fun updateRepeatIcon() {
        repeatBtn.setImageDrawable(ctx.getDrawable(if (repeat == 2) R.drawable.ic_repeat_one else R.drawable.ic_repeat))
        repeatBtn.imageTintList = ColorStateList.valueOf(if (repeat == 0) 0x99FFFFFF.toInt() else host.accentColor())
    }

    private fun updateVolumeIcon() {
        volumeBtn.setImageDrawable(ctx.getDrawable(if (muted || volume == 0) R.drawable.ic_volume_off else R.drawable.ic_volume))
    }

    private fun cycleRepeat() {
        repeat = (repeat + 1) % 3
        updateRepeatIcon()
        flash(listOf("Repeat off", "Repeat all", "Repeat this video")[repeat])
        scheduleHide()
    }

    private fun setLocked(on: Boolean) {
        locked = on
        hidePanel()
        if (on) { hideControls.run(); flash("Locked: touches are ignored") } else showControls()
        unlockBtn.visibility = if (on) View.VISIBLE else View.GONE
        if (on) postDelayed({ if (locked) unlockBtn.visibility = View.GONE }, 3000)
    }

    private val hideControls = Runnable {
        if (dragging || panelScroll.visibility == View.VISIBLE) return@Runnable
        controls.animate().alpha(0f).setDuration(200).withEndAction { controls.visibility = View.GONE }.start()
    }

    private fun showControls() {
        if (locked) return
        controls.animate().cancel()
        controls.visibility = View.VISIBLE
        controls.alpha = 1f
        scheduleHide()
    }

    private fun scheduleHide() {
        removeCallbacks(hideControls)
        if (player.isPlaying) postDelayed(hideControls, 4000)
    }

    private val hideFlash = Runnable { flash.visibility = View.GONE }

    /** For the video's owner (YouTube): stays until the next video starts. */
    fun showNotice(text: String) {
        if (closed) return
        buffering.visibility = View.GONE
        flash(text, 30 * 60_000L)
    }

    private fun flash(text: String, ms: Long = 1600) {
        flash.text = text
        flash.visibility = View.VISIBLE
        removeCallbacks(hideFlash)
        postDelayed(hideFlash, ms)
    }

    // ------------------------------------------------------------------ panels

    private fun openPanel(heading: String) {
        panel.removeAllViews()
        panel.addView(TextView(ctx).apply {
            text = heading
            textSize = 15f
            typeface = Typeface.DEFAULT_BOLD
            isAllCaps = true
            setTextColor(0x99FFFFFF.toInt())
            setPadding(px(12), px(8), px(12), px(8))
        })
        panelScroll.visibility = View.VISIBLE
        removeCallbacks(hideControls)
    }

    private fun hidePanel() {
        panelScroll.visibility = View.GONE
        scheduleHide()
    }

    private fun option(label: String, selected: Boolean, onClick: () -> Unit) {
        panel.addView(TextView(ctx).apply {
            text = label
            textSize = 17f
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
            setTextColor(if (selected) host.accentColor() else Color.WHITE)
            if (selected) typeface = Typeface.DEFAULT_BOLD
            setPadding(px(12), px(12), px(12), px(12))
            background = round(if (selected) 0x22FFFFFF else 0x00000000, 10f)
            setOnClickListener { onClick() }
        }, LinearLayout.LayoutParams(-1, -2))
    }

    private fun showSubtitles() {
        openPanel("Subtitles")
        val tracks = player.spuTracks.orEmpty().filter { it.id >= 0 }
        val current = player.spuTrack
        option("Off", current < 0) { player.setSpuTrack(-1); showSubtitles() }
        for (t in tracks) option(t.name ?: "Track ${t.id}", t.id == current) { player.setSpuTrack(t.id); showSubtitles() }
        val files = Library.subtitlesFor(video)
        if (files.isNotEmpty()) {
            panel.addView(TextView(ctx).apply {
                text = "Files in this folder"
                textSize = 13f
                setTextColor(0x99FFFFFF.toInt())
                setPadding(px(12), px(14), px(12), px(4))
            })
            for (f in files) option(f.name, false) {
                if (player.addSlave(0, Uri.fromFile(f), true)) flash("Loading ${f.name}") else flash("Can't load ${f.name}")
                postDelayed({ if (panelScroll.visibility == View.VISIBLE) showSubtitles() }, 700)
            }
        }
        // Delay: when subtitles come too early or too late.
        val row = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(px(4), px(14), px(4), px(4)) }
        val label = TextView(ctx).apply {
            textSize = 15f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            text = "Delay ${"%.1f".format(spuDelayUs / 1_000_000.0)} s"
        }
        fun change(d: Long) { spuDelayUs += d; player.setSpuDelay(spuDelayUs); label.text = "Delay ${"%.1f".format(spuDelayUs / 1_000_000.0)} s" }
        row.addView(pill("−0.5 s") { change(-500_000) })
        row.addView(label, LinearLayout.LayoutParams(0, -2, 1f))
        row.addView(pill("+0.5 s") { change(500_000) })
        panel.addView(row)
    }

    private fun showAudioTracks() {
        openPanel("Audio track")
        val tracks = player.audioTracks.orEmpty().filter { it.id >= 0 }
        if (tracks.isEmpty()) option("No audio tracks", false) {}
        val current = player.audioTrack
        for (t in tracks) option(t.name ?: "Track ${t.id}", t.id == current) { player.setAudioTrack(t.id); showAudioTracks() }
    }

    private fun showSpeeds() {
        openPanel("Speed")
        for (s in floatArrayOf(0.5f, 0.75f, 1f, 1.25f, 1.5f, 1.75f, 2f)) {
            option(if (s == 1f) "Normal" else "${s}×", s == rate) {
                rate = s
                player.rate = s
                flash(if (s == 1f) "Normal speed" else "Speed ${s}×")
                showSpeeds()
            }
        }
    }

    private fun showScales() {
        openPanel("Picture size")
        Prefs.SCALE.labels.forEachIndexed { i, label ->
            option(label, i == scale) { scale = i; applyScale(); flash(label); showScales() }
        }
    }

    private fun showVolume() {
        openPanel("Volume")
        val max = if (Prefs.flag(ctx, Prefs.BOOST, false)) 200 else 100
        val value = TextView(ctx).apply { textSize = 28f; typeface = Typeface.DEFAULT_BOLD; setTextColor(Color.WHITE); gravity = Gravity.CENTER }
        fun show() { value.text = if (muted) "Muted" else "${volume}%" }
        show()
        panel.addView(value, LinearLayout.LayoutParams(-1, -2).apply { topMargin = px(8) })
        val bar = SeekBar(ctx).apply {
            this.max = max
            progress = volume.coerceAtMost(max)
            progressTintList = ColorStateList.valueOf(host.accentColor())
            thumbTintList = ColorStateList.valueOf(host.accentColor())
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(s: SeekBar, p: Int, fromUser: Boolean) {
                    if (!fromUser) return
                    volume = p
                    muted = false
                    applyVolume(); updateVolumeIcon(); show()
                }
                override fun onStartTrackingTouch(s: SeekBar) = Unit
                override fun onStopTrackingTouch(s: SeekBar) = Prefs.setVolume(ctx, volume)
            })
        }
        panel.addView(bar, LinearLayout.LayoutParams(-1, px(56)))
        option(if (muted) "Unmute" else "Mute", muted) { muted = !muted; applyVolume(); updateVolumeIcon(); showVolume() }
        panel.addView(TextView(ctx).apply {
            text = if (max == 200) "Above 100% boosts quiet videos (may distort)." else "Turn on Volume boost in the plugin's settings to go up to 200%."
            textSize = 13f
            setTextColor(0x99FFFFFF.toInt())
            setPadding(px(12), px(10), px(12), px(4))
        })
    }

    // ------------------------------------------------------------------ gestures

    private enum class Drag { NONE, SEEK, VOLUME }
    private var drag = Drag.NONE
    private var dragStartTime = 0L
    private var dragTarget = 0L
    private var dragStartVolume = 0

    private val gestures = GestureDetector(ctx, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDown(e: MotionEvent) = true

        override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
            if (locked) { unlockBtn.visibility = View.VISIBLE; postDelayed({ if (locked) unlockBtn.visibility = View.GONE }, 3000); return true }
            if (panelScroll.visibility == View.VISIBLE) { hidePanel(); return true }
            if (controls.visibility == View.VISIBLE && controls.alpha > 0.5f) hideControls.run() else showControls()
            return true
        }

        override fun onDoubleTap(e: MotionEvent): Boolean {
            if (locked) return true
            when {
                e.x < width / 3f -> seekBy(-10_000)
                e.x > width * 2 / 3f -> seekBy(10_000)
                else -> togglePlay()
            }
            return true
        }

        override fun onScroll(e1: MotionEvent?, e2: MotionEvent, dx: Float, dy: Float): Boolean {
            if (locked || e1 == null) return false
            val totalX = e2.x - e1.x
            val totalY = e2.y - e1.y
            if (drag == Drag.NONE) {
                drag = when {
                    abs(totalX) > abs(totalY) * 1.5f && abs(totalX) > 24 * dp && player.isSeekable -> Drag.SEEK
                    abs(totalY) > abs(totalX) * 1.5f && abs(totalY) > 24 * dp && e1.x > width / 2f -> Drag.VOLUME
                    else -> Drag.NONE
                }
                dragStartTime = player.time
                dragStartVolume = if (muted) 0 else volume
            }
            when (drag) {
                Drag.SEEK -> {
                    // A full sweep of the screen = 2 minutes.
                    val delta = (totalX / width * 120_000).toLong()
                    dragTarget = (dragStartTime + delta).coerceIn(0, if (lengthMs > 0) lengthMs - 1000 else Long.MAX_VALUE)
                    flash("${time(dragTarget)}  (${if (delta >= 0) "+" else "−"}${abs(delta) / 1000} s)")
                }
                Drag.VOLUME -> {
                    val max = if (Prefs.flag(ctx, Prefs.BOOST, false)) 200 else 100
                    volume = (dragStartVolume - (totalY / (height * 0.7f) * max).toInt()).coerceIn(0, max)
                    muted = false
                    applyVolume()
                    updateVolumeIcon()
                    flash("Volume ${volume}%")
                }
                Drag.NONE -> Unit
            }
            return drag != Drag.NONE
        }
    })

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        gestures.onTouchEvent(event)
        if (event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL) {
            when (drag) {
                Drag.SEEK -> player.setTime(dragTarget)
                Drag.VOLUME -> Prefs.setVolume(ctx, volume)
                Drag.NONE -> Unit
            }
            drag = Drag.NONE
        }
        return true
    }

    // ------------------------------------------------------------------ helpers

    private fun icon(res: Int, label: String, onClick: () -> Unit) = ImageView(ctx).apply { setupIcon(this, res, label, onClick) }

    private fun setupIcon(v: ImageView, res: Int, label: String, onClick: () -> Unit) {
        v.setImageDrawable(ctx.getDrawable(res))
        v.imageTintList = ColorStateList.valueOf(Color.WHITE)
        v.scaleType = ImageView.ScaleType.CENTER
        v.contentDescription = label
        v.setOnClickListener { onClick(); if (panelScroll.visibility != View.VISIBLE) scheduleHide() }
    }

    private fun pill(label: String, onClick: () -> Unit) = TextView(ctx).apply {
        text = label
        textSize = 15f
        typeface = Typeface.DEFAULT_BOLD
        setTextColor(Color.WHITE)
        setPadding(px(14), px(8), px(14), px(8))
        background = round(0x33FFFFFF, 18f)
        setOnClickListener { onClick() }
    }

    private fun round(color: Int, radiusDp: Float) = GradientDrawable().apply { cornerRadius = radiusDp * dp; setColor(color) }

    private fun px(v: Int) = (v * dp).toInt()

    private fun time(ms: Long): String {
        val s = (ms / 1000).coerceAtLeast(0)
        return if (s >= 3600) "%d:%02d:%02d".format(s / 3600, s / 60 % 60, s % 60) else "%d:%02d".format(s / 60, s % 60)
    }

    private companion object {
        const val ENDED = 6 // libvlc_Ended
    }
}
