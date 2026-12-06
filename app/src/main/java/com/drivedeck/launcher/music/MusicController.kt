package com.drivedeck.launcher.music

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioAttributes
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.media.MediaPlayer
import android.media.audiofx.LoudnessEnhancer
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.support.v4.media.MediaMetadataCompat
import android.support.v4.media.session.MediaSessionCompat
import android.support.v4.media.session.PlaybackStateCompat
import androidx.core.content.ContextCompat
import androidx.media.AudioAttributesCompat
import androidx.media.AudioFocusRequestCompat
import androidx.media.AudioManagerCompat
import com.drivedeck.launcher.drive.RepeatMode

/**
 * Local music playback, owned by DriveService.
 *
 *  - One MediaPlayer, reused for every track.
 *  - Queue = library order, or a shuffled permutation (current track first).
 *  - Audio focus: duck under navigation prompts, pause (and later resume)
 *    on transient loss such as calls, pause on permanent loss.
 *  - MediaSessionCompat so steering-wheel / Bluetooth media keys work.
 *  - Remembers last track, position, shuffle and repeat across restarts.
 *  - Car-radio behaviour: if music was playing when the unit slept or lost
 *    power (ignition off), it resumes on wake / next start. Never after the
 *    driver paused it, and never after headphones/Bluetooth dropped.
 *  - Bluetooth/headphones drop → pause; the same kind of device returning
 *    within 10 minutes → resume.
 *
 * All methods run on the main thread. [onChanged] fires after any change.
 */
class MusicController(
    private val context: Context,
    private val onChanged: () -> Unit,
) {
    private val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    val session = MediaSessionCompat(context, "DriveDeck")

    private var player: MediaPlayer? = null
    // Keeps local MP3s on the primary PCM mixer instead of Spreadtrum's buggy COMPRESS_OFFLOAD output.
    private var pcmRoutingEffect: LoudnessEnhancer? = null
    private var tracks: List<Track> = emptyList()
    private var order = IntArray(0)
    private var orderPos = -1

    var current: Track? = null
        private set
    var isPlaying = false
        private set
    val isActivePlayback: Boolean get() = isPlaying || playWhenReady
    var shuffle = prefs.getBoolean(K_SHUFFLE, false)
        private set
    var repeat = RepeatMode.values().getOrElse(prefs.getInt(K_REPEAT, 0)) { RepeatMode.OFF }
        private set

    private var prepared = false
    private var playWhenReady = false
    private var pendingSeekMs = 0L
    private var consecutiveErrors = 0

    private var hasFocus = false
    private var ducked = false
    private var resumeOnFocusGain = false
    private var noisyRegistered = false

    // Edge-case state (sleep/wake, Bluetooth).
    private var playingWhenScreenOff = false
    private var pausedByNoisyAt = 0L

    private val focusListener = AudioManager.OnAudioFocusChangeListener { change ->
        when (change) {
            AudioManager.AUDIOFOCUS_GAIN -> {
                hasFocus = true
                if (ducked) {
                    ducked = false
                    applyPlayerVolume(player)
                }
                if (resumeOnFocusGain) {
                    resumeOnFocusGain = false
                    startPlayback()
                }
            }
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> {
                // Navigation voice: keep playing, quieter.
                ducked = true
                applyPlayerVolume(player)
            }
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> {
                // Phone call etc.: pause and come back afterwards.
                if (isActivePlayback) {
                    resumeOnFocusGain = true
                    pauseInternal(abandonFocus = false)
                }
            }
            AudioManager.AUDIOFOCUS_LOSS -> {
                resumeOnFocusGain = false
                hasFocus = false
                ducked = false
                applyPlayerVolume(player)
                pauseInternal(abandonFocus = true)
            }
        }
    }

    private val focusRequest = AudioFocusRequestCompat.Builder(AudioManagerCompat.AUDIOFOCUS_GAIN)
        .setAudioAttributes(
            AudioAttributesCompat.Builder()
                .setUsage(AudioAttributesCompat.USAGE_MEDIA)
                .setContentType(AudioAttributesCompat.CONTENT_TYPE_MUSIC)
                .build(),
        )
        .setWillPauseWhenDucked(false)
        .setOnAudioFocusChangeListener(focusListener)
        .build()

    /** Headphones unplugged / Bluetooth audio dropped → pause instead of blasting the speaker. */
    private val noisyReceiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context?, intent: Intent?) {
            if (intent?.action == AudioManager.ACTION_AUDIO_BECOMING_NOISY && isPlaying) {
                pause()
                pausedByNoisyAt = SystemClock.elapsedRealtime()
            }
        }
    }

    init {
        // Media buttons, steering-wheel keys and notification actions arrive here.
        // While Bluetooth is the source they must control the phone, not the local player.
        session.setCallback(object : MediaSessionCompat.Callback() {
            override fun onPlay() = redirect()?.play() ?: play()
            override fun onPause() = redirect()?.pause() ?: pause()
            override fun onStop() = redirect()?.pause() ?: pause()
            override fun onSkipToNext() = redirect()?.next() ?: next()
            override fun onSkipToPrevious() = redirect()?.previous() ?: previous()
            override fun onSeekTo(pos: Long) = redirect()?.seekTo(pos) ?: seekTo(pos)
        })
        updateSession()
    }

    /** A headset / Bluetooth audio device came back shortly after it dropped → carry on. */
    private val deviceCallback: AudioDeviceCallback? = if (Build.VERSION.SDK_INT >= 23) {
        object : AudioDeviceCallback() {
            override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>) {
                if (pausedByNoisyAt == 0L || isPlaying) return
                if (SystemClock.elapsedRealtime() - pausedByNoisyAt > RESUME_WINDOW_MS) {
                    pausedByNoisyAt = 0L
                    return
                }
                if (addedDevices.any { it.isSink && it.type in RESUMABLE_OUTPUTS }) {
                    pausedByNoisyAt = 0L
                    play()
                }
            }
        }
    } else {
        null
    }

    init {
        if (Build.VERSION.SDK_INT >= 23) {
            deviceCallback?.let { audioManager.registerAudioDeviceCallback(it, Handler(Looper.getMainLooper())) }
        }
    }

    // ------------------------------------------------------------------ sleep / wake

    fun onScreenOff() {
        playingWhenScreenOff = isPlaying
        saveProgress()
    }

    /** Ignition back on: if the unit's sleep stopped our playback, pick it up again. */
    fun onScreenOn() {
        if (playingWhenScreenOff && !isPlaying) play()
        playingWhenScreenOff = false
    }

    /** Another player (Bluetooth) that should receive transport commands while [active]. */
    interface TransportRedirect {
        val active: Boolean
        fun play()
        fun pause()
        fun next()
        fun previous()
        fun seekTo(ms: Long)
    }

    var transportRedirect: TransportRedirect? = null

    /** Yields system media-button focus while an external source (Bluetooth) is active. */
    fun setRedirectActive(active: Boolean) {
        if (active) {
            if (session.isActive) session.isActive = false
        } else if (current != null && !session.isActive) {
            session.isActive = true
        }
    }

    private fun redirect(): TransportRedirect? = transportRedirect?.takeIf { it.active }

    // ------------------------------------------------------------------ library

    /** New library scan result. Keeps playing if the current track still exists. */
    fun setLibrary(list: List<Track>) {
        tracks = list
        val keep = current
        if (keep != null && list.none { it.id == keep.id }) {
            // Current file disappeared (USB stick removed).
            releasePlayer()
            current = null
            isPlaying = false
        }
        rebuildOrder()
        if (current == null) restoreLast()
        notifyChanged()
    }

    private fun restoreLast() {
        val id = prefs.getLong(K_TRACK, -1L)
        val index = tracks.indexOfFirst { it.id == id }
        if (index < 0) return
        orderPos = order.indexOf(index).coerceAtLeast(0)
        // Was it playing when power went away (ignition off)? Then resume like a car radio.
        val resume = prefs.getBoolean(K_WAS_PLAYING, false)
        load(index, play = resume, seekMs = prefs.getLong(K_POSITION, 0L))
    }

    private fun rebuildOrder() {
        val n = tracks.size
        val currentIndex = current?.let { c -> tracks.indexOfFirst { it.id == c.id } } ?: -1
        order = IntArray(n) { it }
        if (shuffle && n > 1) {
            val rnd = java.util.Random()
            for (i in n - 1 downTo 1) {
                val j = rnd.nextInt(i + 1)
                val t = order[i]; order[i] = order[j]; order[j] = t
            }
            if (currentIndex >= 0) {
                // Current track first, so "next" continues through a fresh shuffle.
                val at = order.indexOf(currentIndex)
                order[at] = order[0]
                order[0] = currentIndex
            }
        }
        orderPos = if (currentIndex >= 0) order.indexOf(currentIndex) else -1
    }

    // ------------------------------------------------------------------ transport

    fun play() {
        if (current == null) {
            if (tracks.isEmpty()) return
            orderPos = 0
            load(order[0], play = true)
            return
        }
        if (prepared) startPlayback() else playWhenReady = true
        notifyChanged()
    }

    /** A deliberate pause (button, steering wheel, headphones out): never auto-resume after it. */
    fun pause() {
        resumeOnFocusGain = false
        playingWhenScreenOff = false
        pausedByNoisyAt = 0L
        setWasPlaying(false)
        pauseInternal(abandonFocus = true)
    }

    private fun setWasPlaying(playing: Boolean) {
        if (prefs.getBoolean(K_WAS_PLAYING, false) != playing) {
            prefs.edit().putBoolean(K_WAS_PLAYING, playing).apply()
        }
    }

    fun playPause() = if (isPlaying || playWhenReady) pause() else play()

    fun next() = advance(auto = false)

    fun previous() {
        if (positionMs() > RESTART_THRESHOLD_MS || orderPos <= 0) {
            seekTo(0)
            return
        }
        orderPos -= 1
        load(order[orderPos], play = isPlaying || playWhenReady)
    }

    fun seekTo(ms: Long) {
        val p = player
        if (p != null && prepared) {
            p.seekTo(ms.toInt())
        } else {
            pendingSeekMs = ms
        }
        updateSession()
        notifyChanged()
    }

    fun playTrack(id: Long) {
        val index = tracks.indexOfFirst { it.id == id }
        if (index < 0) return
        if (shuffle) {
            // Start a fresh shuffle from the chosen track.
            current = tracks[index]
            rebuildOrder()
        }
        orderPos = order.indexOf(index)
        load(index, play = true)
    }

    fun toggleShuffle() {
        shuffle = !shuffle
        prefs.edit().putBoolean(K_SHUFFLE, shuffle).apply()
        rebuildOrder()
        notifyChanged()
    }

    fun cycleRepeat() {
        repeat = when (repeat) {
            RepeatMode.OFF -> RepeatMode.ALL
            RepeatMode.ALL -> RepeatMode.ONE
            RepeatMode.ONE -> RepeatMode.OFF
        }
        prefs.edit().putInt(K_REPEAT, repeat.ordinal).apply()
        notifyChanged()
    }

    /** Audio session of the local player (0 = none yet); used for the speed boost. */
    val audioSessionId: Int get() = try { player?.audioSessionId ?: 0 } catch (e: Exception) { 0 }

    fun positionMs(): Long {
        val p = player ?: return pendingSeekMs
        return if (prepared) p.currentPosition.toLong() else pendingSeekMs
    }

    fun durationMs(): Long {
        val p = player
        return if (p != null && prepared) p.duration.toLong().coerceAtLeast(0) else current?.durationMs ?: 0L
    }

    /** Persist track + position (called on pause, track change and periodically). */
    fun saveProgress() {
        val c = current ?: return
        prefs.edit().putLong(K_TRACK, c.id).putLong(K_POSITION, positionMs()).apply()
    }

    fun release() {
        if (Build.VERSION.SDK_INT >= 23) deviceCallback?.let { audioManager.unregisterAudioDeviceCallback(it) }
        saveProgress()
        pauseInternal(abandonFocus = true)
        releasePlayer()
        session.isActive = false
        session.release()
    }

    // ------------------------------------------------------------------ internals

    private fun advance(auto: Boolean) {
        if (order.isEmpty()) return
        if (auto && repeat == RepeatMode.ONE && prepared) {
            seekTo(0)
            startPlayback()
            return
        }
        val nextPos = orderPos + 1
        when {
            nextPos < order.size -> {
                orderPos = nextPos
                load(order[orderPos], play = auto || isPlaying || playWhenReady)
            }
            repeat == RepeatMode.ALL || !auto -> {
                // Wrap around (always on a manual "next").
                if (shuffle) {
                    current = null
                    rebuildOrder()
                }
                orderPos = 0
                load(order[0], play = auto || isPlaying || playWhenReady)
            }
            else -> {
                // End of the queue: stop at the start of the last track.
                pauseInternal(abandonFocus = true)
                seekTo(0)
            }
        }
    }

    private fun load(index: Int, play: Boolean, seekMs: Long = 0L) {
        val track = tracks.getOrNull(index) ?: return
        current = track
        prepared = false
        playWhenReady = play
        pendingSeekMs = seekMs
        val p = player ?: createPlayer().also { player = it }
        try {
            p.reset()
            p.setAudioAttributes(MEDIA_AUDIO_ATTRIBUTES)
            ensurePcmRoutingEffect(p.audioSessionId)
            p.setDataSource(context, track.uri)
            p.prepareAsync()
        } catch (e: Exception) {
            releasePlayer()
            onPlaybackError()
            return
        }
        saveProgress()
        updateMetadata()
        updateSession()
        notifyChanged()
    }

    private fun createPlayer() = MediaPlayer().apply {
        setAudioAttributes(MEDIA_AUDIO_ATTRIBUTES)
        setWakeMode(context, PowerManager.PARTIAL_WAKE_LOCK)
        setOnPreparedListener { mp ->
            prepared = true
            consecutiveErrors = 0
            if (pendingSeekMs > 0) mp.seekTo(pendingSeekMs.toInt())
            pendingSeekMs = 0
            applyPlayerVolume(mp)
            if (playWhenReady) {
                startPlayback()
            } else {
                setPcmRoutingEnabled(false)
                notifyChanged()
            }
            updateMetadata()
        }
        setOnCompletionListener { advance(auto = true) }
        setOnErrorListener { _, what, _ ->
            onPlaybackError(serverDied = what == MediaPlayer.MEDIA_ERROR_SERVER_DIED)
            true
        }
    }

    private fun onPlaybackError(serverDied: Boolean = false) {
        val resumeIndex = order.getOrNull(orderPos)
        val resumePos = positionMs()
        val shouldPlay = isActivePlayback
        prepared = false
        consecutiveErrors++
        if (serverDied) releasePlayer()
        when {
            consecutiveErrors >= MAX_ERRORS -> {
                isPlaying = false
                playWhenReady = false
                setPcmRoutingEnabled(false)
                notifyChanged()
            }
            serverDied && resumeIndex != null -> {
                load(resumeIndex, play = shouldPlay, seekMs = resumePos)
            }
            tracks.size > 1 -> advance(auto = true) // skip unreadable files
            else -> {
                isPlaying = false
                playWhenReady = false
                setPcmRoutingEnabled(false)
                notifyChanged()
            }
        }
    }

    private fun startPlayback() {
        val p = player ?: return
        if (!prepared) {
            playWhenReady = true
            return
        }
        if (!hasFocus) {
            hasFocus = AudioManagerCompat.requestAudioFocus(audioManager, focusRequest) ==
                AudioManager.AUDIOFOCUS_REQUEST_GRANTED
            if (!hasFocus) {
                playWhenReady = false
                notifyChanged()
                return
            }
            ducked = false
        }
        ensurePcmRoutingEffect(p.audioSessionId)
        applyPlayerVolume(p)
        try {
            p.start()
        } catch (_: Exception) {
            onPlaybackError(serverDied = true)
            return
        }
        isPlaying = true
        playWhenReady = false
        setWasPlaying(true)
        registerNoisy()
        session.isActive = true
        updateSession()
        notifyChanged()
    }

    private fun pauseInternal(abandonFocus: Boolean) {
        playWhenReady = false
        player?.let { if (prepared && it.isPlaying) it.pause() }
        setPcmRoutingEnabled(false)
        val was = isPlaying
        isPlaying = false
        unregisterNoisy()
        if (abandonFocus) {
            ducked = false
            applyPlayerVolume(player)
            if (hasFocus) {
                AudioManagerCompat.abandonAudioFocusRequest(audioManager, focusRequest)
                hasFocus = false
            }
        }
        if (was) saveProgress()
        updateSession()
        notifyChanged()
    }

    private fun releasePlayer() {
        releasePcmRoutingEffect()
        player?.release()
        player = null
        prepared = false
    }

    private fun applyPlayerVolume(mp: MediaPlayer?) {
        if (mp == null || !prepared) return
        val v = if (ducked) DUCK_VOLUME else 1f
        try {
            mp.setVolume(v, v)
        } catch (_: Exception) {
            // Player may already be reset or released.
        }
    }

    private fun ensurePcmRoutingEffect(sessionId: Int) {
        if (sessionId <= 0) return
        pcmRoutingEffect?.let { fx ->
            val ok = try {
                if (!fx.enabled) fx.enabled = true
                true
            } catch (_: Throwable) {
                false
            }
            if (ok) return
            releasePcmRoutingEffect()
        }
        pcmRoutingEffect = try {
            LoudnessEnhancer(sessionId).apply {
                setTargetGain(0)
                enabled = true
            }
        } catch (_: Throwable) {
            null
        }
    }

    private fun setPcmRoutingEnabled(enabled: Boolean) {
        val fx = pcmRoutingEffect ?: return
        try {
            if (fx.enabled != enabled) fx.enabled = enabled
        } catch (_: Throwable) {
            releasePcmRoutingEffect()
        }
    }

    private fun releasePcmRoutingEffect() {
        pcmRoutingEffect?.let { runCatching { it.release() } }
        pcmRoutingEffect = null
    }

    private fun registerNoisy() {
        if (noisyRegistered) return
        ContextCompat.registerReceiver(
            context, noisyReceiver,
            IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY),
            ContextCompat.RECEIVER_NOT_EXPORTED,
        )
        noisyRegistered = true
    }

    private fun unregisterNoisy() {
        if (!noisyRegistered) return
        try {
            context.unregisterReceiver(noisyReceiver)
        } catch (e: IllegalArgumentException) {
            // already gone
        }
        noisyRegistered = false
    }

    private fun updateMetadata() {
        val c = current ?: return
        session.setMetadata(
            MediaMetadataCompat.Builder()
                .putString(MediaMetadataCompat.METADATA_KEY_TITLE, c.title)
                .putString(MediaMetadataCompat.METADATA_KEY_ARTIST, c.artist)
                .putString(MediaMetadataCompat.METADATA_KEY_ALBUM, c.album)
                .putLong(MediaMetadataCompat.METADATA_KEY_DURATION, durationMs())
                .build(),
        )
    }

    private fun updateSession() {
        val state = when {
            current == null -> PlaybackStateCompat.STATE_NONE
            isPlaying -> PlaybackStateCompat.STATE_PLAYING
            else -> PlaybackStateCompat.STATE_PAUSED
        }
        session.setPlaybackState(
            PlaybackStateCompat.Builder()
                .setActions(
                    PlaybackStateCompat.ACTION_PLAY or
                        PlaybackStateCompat.ACTION_PAUSE or
                        PlaybackStateCompat.ACTION_PLAY_PAUSE or
                        PlaybackStateCompat.ACTION_STOP or
                        PlaybackStateCompat.ACTION_SKIP_TO_NEXT or
                        PlaybackStateCompat.ACTION_SKIP_TO_PREVIOUS or
                        PlaybackStateCompat.ACTION_SEEK_TO,
                )
                .setState(state, positionMs(), if (isPlaying) 1f else 0f)
                .build(),
        )
        // Keep the session active while local audio is the active source, so hardware
        // media keys reach us even while paused without intercepting Bluetooth keys.
        if (current != null && redirect() == null && !session.isActive) session.isActive = true
    }

    private fun notifyChanged() = onChanged()

    companion object {
        private const val PREFS = "music"
        private const val K_TRACK = "last_track"
        private const val K_POSITION = "last_position"
        private const val K_SHUFFLE = "shuffle"
        private const val K_REPEAT = "repeat"
        private const val K_WAS_PLAYING = "was_playing"
        private const val RESUME_WINDOW_MS = 10 * 60 * 1000L

        private val RESUMABLE_OUTPUTS: Set<Int> = buildSet {
            add(AudioDeviceInfo.TYPE_BLUETOOTH_A2DP)
            add(AudioDeviceInfo.TYPE_WIRED_HEADPHONES)
            add(AudioDeviceInfo.TYPE_WIRED_HEADSET)
            if (Build.VERSION.SDK_INT >= 26) add(AudioDeviceInfo.TYPE_USB_HEADSET)
            if (Build.VERSION.SDK_INT >= 31) add(AudioDeviceInfo.TYPE_BLE_HEADSET)
        }

        private val MEDIA_AUDIO_ATTRIBUTES: AudioAttributes = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_MEDIA)
            .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
            .build()

        private const val DUCK_VOLUME = 0.25f
        private const val RESTART_THRESHOLD_MS = 3_000L
        private const val MAX_ERRORS = 5
    }
}
