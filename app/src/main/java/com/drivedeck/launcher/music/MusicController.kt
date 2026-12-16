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
import com.drivedeck.launcher.R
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
import com.drivedeck.plugin.api.OnlineSource
import com.drivedeck.plugin.api.OnlineTrack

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
    /** start() was called on the prepared source (pause() is only legal after that). */
    private var started = false
    private var playWhenReady = false
    private var pendingSeekMs = 0L
    private var consecutiveErrors = 0

    private var hasFocus = false
    private var ducked = false
    private var resumeOnFocusGain = false
    private var noisyRegistered = false

    // Online queue: a plugin's songs (see playOnline). It stays (parked) while the
    // library plays, so the music screen's Online tab can pick it up again.
    private var onlineItems = ArrayList<OnlineTrack>()
    private var onlinePos = -1
    private var onlineActive = false
    private var parkedPositionMs = 0L
    private var onlineSource: OnlineSource? = null
    private val resolvedUrls = HashMap<String, String>()
    private var loadGen = 0
    private var queueGen = 0
    private var fetchingMore = false
    private var advanceWhenMore = false
    private var retriedKey: String? = null
    private val main = Handler(Looper.getMainLooper())
    private val worker = java.util.concurrent.Executors.newCachedThreadPool { r ->
        Thread(r, "online-music").apply { isDaemon = true }
    }

    // The internet went away during an online song: hold the song and its place and
    // play on once the connection is back, instead of skipping through the queue.
    private var waitingForNetwork = false
    private var waitPositionMs = 0L
    private var unvalidatedWaits = 0
    /** Last position seen on the online song (a player in error may report 0). */
    private var lastPositionMs = 0L
    private val netWatch: NetWatch = NetWatch(context) {
        main.post { if (waitingForNetwork && netWatch.online()) retryAfterNetwork() }
    }
    private val netRetry = Runnable { if (waitingForNetwork) retryAfterNetwork() }

    /** True while a plugin's online queue is the player's source (playing or paused). */
    val isOnline: Boolean get() = onlineActive

    /** An online queue exists (playing now, or parked while the library plays). */
    val hasOnlineQueue: Boolean get() = onlineItems.isNotEmpty() && onlinePos >= 0

    /** Changes whenever the online queue or its position changes. */
    var onlineRevision = 0
        private set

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
        // A plugin's video playing (API 7.4) takes them first, like a song would.
        session.setCallback(object : MediaSessionCompat.Callback() {
            override fun onPlay() { plugin { it.play() } ?: redirect()?.play() ?: play() }
            override fun onPause() { plugin { it.pause() } ?: redirect()?.pause() ?: pause() }
            override fun onStop() { plugin { it.pause() } ?: redirect()?.pause() ?: pause() }
            override fun onSkipToNext() { plugin { it.next() } ?: redirect()?.next() ?: next() }
            override fun onSkipToPrevious() { plugin { it.previous() } ?: redirect()?.previous() ?: previous() }
            override fun onSeekTo(pos: Long) { plugin { it.seekTo(pos) } ?: redirect()?.seekTo(pos) ?: seekTo(pos) }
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

    // ------------------------------------------------------------------ plugin transport (API 7.4)

    /** The playing plugin's transport, while its sound is on (set by DriveService). */
    private var pluginTransport: com.drivedeck.plugin.api.PluginMediaControls? = null

    /** Runs [action] on the plugin's transport if one is active; null (nothing done) otherwise. */
    private inline fun plugin(action: (com.drivedeck.plugin.api.PluginMediaControls) -> Unit): Unit? {
        val p = pluginTransport ?: return null
        runCatching { action(p) } // plugin code: never crash the media session over it
        return Unit
    }

    /**
     * A plugin's video takes (or, with null, gives back) the media buttons and the car's media
     * display. Called again with the same object when its title or play state changes.
     */
    fun setPluginTransport(controls: com.drivedeck.plugin.api.PluginMediaControls?) {
        val had = pluginTransport != null
        pluginTransport = controls
        if (controls != null) {
            // Also while Bluetooth is the source: the keys must reach the video, not the phone.
            if (!session.isActive) session.isActive = true
            publishPlugin(controls)
        } else if (had) {
            if (current != null) updateMetadata() else session.setMetadata(null)
            updateSession()
            if (redirect() != null && session.isActive) session.isActive = false
        }
    }

    private fun publishPlugin(p: com.drivedeck.plugin.api.PluginMediaControls) {
        val title = runCatching { p.title() }.getOrNull().orEmpty()
        val sub = runCatching { p.subtitle() }.getOrNull().orEmpty()
        val playing = runCatching { p.isPlaying() }.getOrDefault(false)
        val pos = runCatching { p.positionMs() }.getOrDefault(0L).coerceAtLeast(0L)
        val dur = runCatching { p.durationMs() }.getOrDefault(0L).coerceAtLeast(0L)
        session.setMetadata(
            MediaMetadataCompat.Builder()
                .putString(MediaMetadataCompat.METADATA_KEY_TITLE, title)
                .putString(MediaMetadataCompat.METADATA_KEY_ARTIST, sub)
                .apply { if (dur > 0) putLong(MediaMetadataCompat.METADATA_KEY_DURATION, dur) }
                .build(),
        )
        session.setPlaybackState(
            PlaybackStateCompat.Builder()
                .setActions(TRANSPORT_ACTIONS)
                .setState(if (playing) PlaybackStateCompat.STATE_PLAYING else PlaybackStateCompat.STATE_PAUSED, pos, if (playing) 1f else 0f)
                .build(),
        )
    }

    /** Yields system media-button focus while an external source (Bluetooth) is active. */
    fun setRedirectActive(active: Boolean) {
        if (active && pluginTransport != null) return // a plugin's video has the buttons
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
        if (keep != null && !keep.isOnline && list.none { it.id == keep.id }) {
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
        if (waitingForNetwork) {
            // Try now; with no connection it keeps waiting and plays when it's back.
            playWhenReady = true
            retryAfterNetwork()
            notifyChanged()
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
        if (isOnline) {
            if (positionMs() > RESTART_THRESHOLD_MS || onlinePos <= 0) {
                seekTo(0)
                return
            }
            moveOnline(onlinePos - 1, play = isActivePlayback)
            return
        }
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
        parkOnline()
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
        if (shuffle && isOnline) shuffleOnlineAfterCurrent()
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
        if (!prepared) return pendingSeekMs
        val pos = p.currentPosition.toLong()
        if (onlineActive && pos > 0) lastPositionMs = pos
        return pos
    }

    fun durationMs(): Long {
        val p = player
        return if (p != null && prepared) p.duration.toLong().coerceAtLeast(0) else current?.durationMs ?: 0L
    }

    /** Persist track + position (called on pause, track change and periodically). */
    fun saveProgress() {
        val c = current ?: return
        if (c.isOnline) return // online songs aren't restored after a restart
        prefs.edit().putLong(K_TRACK, c.id).putLong(K_POSITION, positionMs()).apply()
    }

    fun release() {
        stopWaiting()
        worker.shutdownNow()
        if (Build.VERSION.SDK_INT >= 23) deviceCallback?.let { audioManager.unregisterAudioDeviceCallback(it) }
        saveProgress()
        pauseInternal(abandonFocus = true)
        releasePlayer()
        session.isActive = false
        session.release()
    }

    // ------------------------------------------------------------------ internals

    private fun advance(auto: Boolean) {
        if (isOnline) {
            advanceOnline(auto)
            return
        }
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
        if (!prepareSource(track)) return
        saveProgress()
        updateMetadata()
        updateSession()
        notifyChanged()
    }

    /** Points the player at [track] and starts preparing it. False (error handled) on failure. */
    private fun prepareSource(track: Track): Boolean {
        val p = player ?: createPlayer().also { player = it }
        started = false
        try {
            p.reset()
            p.setAudioAttributes(MEDIA_AUDIO_ATTRIBUTES)
            ensurePcmRoutingEffect(p.audioSessionId)
            if (track.remoteUrl?.startsWith("http") == true) {
                p.setDataSource(context, track.uri, HTTP_HEADERS)
            } else {
                p.setDataSource(context, track.uri)
            }
            p.prepareAsync()
        } catch (e: Exception) {
            releasePlayer()
            onPlaybackError()
            return false
        }
        return true
    }

    // ------------------------------------------------------------------ online queue

    /** Plays a plugin's online [queue] from [start]; [source] resolves URLs and extends the queue. */
    fun playOnline(queue: List<OnlineTrack>, start: Int, source: OnlineSource) {
        if (queue.isEmpty()) return
        val startKey = queue[start.coerceIn(0, queue.size - 1)].key
        val seen = HashSet<String>()
        val items = ArrayList<OnlineTrack>(queue.size)
        for (t in queue) if (seen.add(t.key)) items += t
        onlineItems = items
        onlineSource = source
        resolvedUrls.clear()
        queueGen++
        fetchingMore = false
        advanceWhenMore = false
        consecutiveErrors = 0
        onlinePos = items.indexOfFirst { it.key == startKey }.coerceAtLeast(0)
        if (!onlineActive) saveProgress() // the library song to come back to
        onlineActive = true
        if (shuffle) shuffleOnlineAfterCurrent()
        setWasPlaying(false) // never resume a local song after a restart because of online play
        moveOnline(onlinePos, play = true)
    }

    fun onlineQueue(): List<OnlineTrack> = if (hasOnlineQueue) ArrayList(onlineItems) else emptyList()

    fun onlineIndex(): Int = if (hasOnlineQueue) onlinePos else -1

    fun onlineTrack(): OnlineTrack? = if (isOnline) onlineItems.getOrNull(onlinePos) else null

    fun onlineSource(): OnlineSource? = if (hasOnlineQueue) onlineSource else null

    /** Online tab: continue the online queue where it was left. False if there is none. */
    fun selectOnline(play: Boolean): Boolean {
        if (!hasOnlineQueue) return false
        if (onlineActive) {
            if (play && !isActivePlayback) play()
            return true
        }
        saveProgress() // the library song, for the way back
        pauseInternal(abandonFocus = !play)
        onlineActive = true
        consecutiveErrors = 0
        moveOnline(onlinePos.coerceIn(0, onlineItems.size - 1), play, parkedPositionMs)
        return true
    }

    /** Local tab: park the online queue and go back to the last library song. */
    fun selectLibrary(play: Boolean) {
        if (!onlineActive) return
        if (!play) pauseInternal(abandonFocus = true)
        parkOnline()
        current = null
        rebuildOrder()
        val index = tracks.indexOfFirst { it.id == prefs.getLong(K_TRACK, -1L) }
        if (index >= 0) {
            orderPos = order.indexOf(index).coerceAtLeast(0)
            load(index, play = play, seekMs = prefs.getLong(K_POSITION, 0L))
        } else {
            pauseInternal(abandonFocus = true)
            releasePlayer()
            if (play) play() else notifyChanged()
        }
    }

    fun addToOnlineQueue(list: List<OnlineTrack>, playNext: Boolean) {
        if (!hasOnlineQueue || list.isEmpty()) return
        val currentKey = onlineItems.getOrNull(onlinePos)?.key
        val add = list.filter { it.key != currentKey }.distinctBy { it.key }
        val keys = add.mapTo(HashSet()) { it.key }
        onlineItems.removeAll { it.key in keys }
        onlinePos = onlineItems.indexOfFirst { it.key == currentKey }.coerceAtLeast(0)
        if (playNext) onlineItems.addAll(onlinePos + 1, add) else onlineItems.addAll(add)
        trimOnline()
        onlineRevision++
        notifyChanged()
    }

    fun playOnlineAt(index: Int) {
        if (!hasOnlineQueue || index !in onlineItems.indices) return
        if (!onlineActive) {
            saveProgress()
            pauseInternal(abandonFocus = false)
            onlineActive = true
        }
        consecutiveErrors = 0
        moveOnline(index, play = true)
    }

    fun removeFromOnlineQueue(index: Int) {
        if (!hasOnlineQueue || index !in onlineItems.indices || index == onlinePos) return
        onlineItems.removeAt(index)
        if (index < onlinePos) onlinePos--
        onlineRevision++
        notifyChanged()
    }

    /** Back to the library: keep the online queue and its position for the Online tab. */
    private fun parkOnline() {
        if (!onlineActive) return
        parkedPositionMs = positionMs()
        stopWaiting()
        onlineActive = false
        loadGen++ // drop a link still being resolved
        advanceWhenMore = false
        onlineRevision++
    }

    /** The plugin that owns the queue was removed or updated: stop using its code. */
    fun stopOnline() {
        if (!hasOnlineQueue) return
        val wasActive = onlineActive
        stopWaiting()
        if (wasActive) pause()
        onlineItems = ArrayList()
        onlinePos = -1
        onlineActive = false
        onlineSource = null
        resolvedUrls.clear()
        queueGen++
        loadGen++
        fetchingMore = false
        advanceWhenMore = false
        onlineRevision++
        if (wasActive) {
            current = null
            releasePlayer()
        }
        notifyChanged()
    }

    private fun moveOnline(pos: Int, play: Boolean, seekMs: Long = 0L) {
        val item = onlineItems.getOrNull(pos) ?: return
        stopWaiting()
        lastPositionMs = seekMs
        onlinePos = pos
        onlineRevision++
        val gen = ++loadGen
        val known = item.url ?: resolvedUrls[item.key]
        // Silence the previous song now; the next one may need a moment to resolve.
        player?.let { p -> if (prepared && started) runCatching { p.pause() } }
        started = false
        current = onlineTrackOf(item, known)
        prepared = false
        playWhenReady = play
        pendingSeekMs = seekMs
        updateMetadata()
        updateSession()
        notifyChanged()
        maybeFetchMore()
        if (known != null) {
            prepareSource(current!!)
            return
        }
        val source = onlineSource
        worker.execute {
            val url = runCatching { source?.resolve(item) }.getOrNull()
            main.post {
                if (gen != loadGen) return@post
                if (url.isNullOrBlank()) {
                    onPlaybackError()
                    return@post
                }
                resolvedUrls[item.key] = url
                current = onlineTrackOf(item, url)
                prepareSource(current!!)
            }
        }
    }

    private fun advanceOnline(auto: Boolean) {
        if (auto && repeat == RepeatMode.ONE && prepared) {
            seekTo(0)
            startPlayback()
            return
        }
        val play = auto || isActivePlayback
        when {
            onlinePos + 1 < onlineItems.size -> moveOnline(onlinePos + 1, play)
            fetchingMore -> advanceWhenMore = true // radio songs are on the way
            repeat == RepeatMode.ALL || !auto -> moveOnline(0, play)
            else -> {
                pauseInternal(abandonFocus = true)
                seekTo(0)
            }
        }
    }

    /** Near the end of the queue: ask the plugin for more ("radio"). */
    private fun maybeFetchMore() {
        val source = onlineSource ?: return
        if (fetchingMore || onlinePos < onlineItems.size - 3) return
        val last = onlineItems.lastOrNull() ?: return
        val gen = queueGen
        fetchingMore = true
        worker.execute {
            val more = runCatching { source.more(last) }.getOrNull().orEmpty()
            main.post {
                if (gen != queueGen) return@post
                fetchingMore = false
                val have = onlineItems.mapTo(HashSet()) { it.key }
                val add = more.filter { have.add(it.key) }
                if (add.isNotEmpty()) {
                    onlineItems.addAll(add)
                    trimOnline()
                    onlineRevision++
                    notifyChanged()
                }
                if (advanceWhenMore) {
                    advanceWhenMore = false
                    if (add.isNotEmpty()) moveOnline(onlinePos + 1, play = true) else {
                        pauseInternal(abandonFocus = true)
                        seekTo(0)
                    }
                }
            }
        }
    }

    private fun shuffleOnlineAfterCurrent() {
        if (onlinePos + 2 >= onlineItems.size) return
        val rest = onlineItems.subList(onlinePos + 1, onlineItems.size)
        rest.shuffle()
        onlineRevision++
    }

    /** Keeps the queue bounded: drops the oldest played songs. */
    private fun trimOnline() {
        val extra = onlineItems.size - MAX_ONLINE_QUEUE
        if (extra <= 0) return
        val drop = extra.coerceAtMost(onlinePos.coerceAtLeast(0))
        for (i in 0 until drop) onlineItems.removeAt(0)
        onlinePos -= drop
    }

    private fun onlineTrackOf(t: OnlineTrack, url: String?) = Track(
        id = onlineId(t.key), title = t.title, artist = t.artist, album = t.album, albumId = -1L,
        durationMs = t.durationMs, remoteUrl = url, artUrl = t.artUrl, provider = t.provider,
    )

    /**
     * Online song failed (no URL, network, expired link). No internet: wait on this
     * song and play on when it's back. Otherwise load it again once, then skip it.
     */
    private fun onOnlineError(serverDied: Boolean) {
        val item = onlineItems.getOrNull(onlinePos)
        val resumePos = positionMs().takeIf { it > 0 } ?: lastPositionMs
        val shouldPlay = isActivePlayback || isPlaying
        prepared = false
        if (serverDied) releasePlayer()
        if (item != null && !netWatch.connected()) {
            waitForNetwork(resumePos, shouldPlay)
            return
        }
        // Connected, but Android hasn't confirmed the internet works (a hotspot with no data…).
        if (item != null && !netWatch.online() && unvalidatedWaits < MAX_UNVALIDATED_WAITS) {
            unvalidatedWaits++
            waitForNetwork(resumePos, shouldPlay)
            return
        }
        // The link may have expired or the stream broke off: load the song again once.
        if (item != null && retriedKey != item.key) {
            retriedKey = item.key
            resolvedUrls.remove(item.key)
            moveOnline(onlinePos, play = shouldPlay, seekMs = resumePos)
            return
        }
        consecutiveErrors++
        when {
            consecutiveErrors >= MAX_ERRORS || onlinePos + 1 >= onlineItems.size && !fetchingMore -> {
                isPlaying = false
                playWhenReady = false
                setPcmRoutingEnabled(false)
                notifyChanged()
            }
            onlinePos + 1 >= onlineItems.size -> advanceWhenMore = true
            else -> moveOnline(onlinePos + 1, play = shouldPlay)
        }
    }

    private fun waitForNetwork(positionMs: Long, play: Boolean) {
        val track = current
        waitingForNetwork = true
        waitPositionMs = positionMs
        pendingSeekMs = positionMs
        loadGen++ // drop a link still being resolved
        releasePlayer()
        isPlaying = false
        playWhenReady = play
        setPcmRoutingEnabled(false)
        // Shown where the provider name goes: "Artist · Waiting for internet…".
        if (track != null) current = track.copy(provider = context.getString(R.string.online_waiting))
        netWatch.start()
        main.removeCallbacks(netRetry)
        main.postDelayed(netRetry, NET_RETRY_MS)
        updateSession()
        notifyChanged()
    }

    private fun retryAfterNetwork() {
        main.removeCallbacks(netRetry)
        if (!onlineActive) {
            stopWaiting()
            return
        }
        if (!netWatch.connected()) {
            main.postDelayed(netRetry, NET_RETRY_MS)
            return
        }
        moveOnline(onlinePos, play = playWhenReady, seekMs = waitPositionMs) // stops waiting
    }

    private fun stopWaiting() {
        if (!waitingForNetwork) return
        waitingForNetwork = false
        netWatch.stop()
        main.removeCallbacks(netRetry)
    }

    private fun endedEarly(mp: MediaPlayer): Boolean {
        val pos = runCatching { mp.currentPosition.toLong() }.getOrDefault(0L).takeIf { it > 0 } ?: lastPositionMs
        val total = maxOf(current?.durationMs ?: 0L, runCatching { mp.duration.toLong() }.getOrDefault(0L))
        return total > 3 * EARLY_END_MS && pos in 1 until total - EARLY_END_MS
    }

    private fun createPlayer() = MediaPlayer().apply {
        setAudioAttributes(MEDIA_AUDIO_ATTRIBUTES)
        setWakeMode(context, PowerManager.PARTIAL_WAKE_LOCK)
        setOnPreparedListener { mp ->
            prepared = true
            consecutiveErrors = 0
            retriedKey = null
            unvalidatedWaits = 0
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
        // A stream that lost its connection "completes" early: treat that as an error.
        setOnCompletionListener { mp -> if (onlineActive && endedEarly(mp)) onPlaybackError() else advance(auto = true) }
        setOnErrorListener { _, what, _ ->
            onPlaybackError(serverDied = what == MediaPlayer.MEDIA_ERROR_SERVER_DIED)
            true
        }
    }

    private fun onPlaybackError(serverDied: Boolean = false) {
        if (isOnline) {
            onOnlineError(serverDied)
            return
        }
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
            started = true
        } catch (_: Exception) {
            onPlaybackError(serverDied = true)
            return
        }
        isPlaying = true
        playWhenReady = false
        if (!isOnline) setWasPlaying(true)
        registerNoisy()
        session.isActive = true
        updateSession()
        notifyChanged()
    }

    private fun pauseInternal(abandonFocus: Boolean) {
        playWhenReady = false
        // Not `isPlaying`: a stream refilling its buffer reports false and would keep
        // playing once the buffer is full, ignoring this pause.
        player?.let { if (prepared && started) runCatching { it.pause() } }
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
        started = false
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
        pluginTransport?.let { publishPlugin(it); return } // the plugin's video owns the display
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
        pluginTransport?.let { publishPlugin(it); return } // the plugin's video owns the session
        val state = when {
            current == null -> PlaybackStateCompat.STATE_NONE
            isPlaying -> PlaybackStateCompat.STATE_PLAYING
            else -> PlaybackStateCompat.STATE_PAUSED
        }
        session.setPlaybackState(
            PlaybackStateCompat.Builder()
                .setActions(TRANSPORT_ACTIONS)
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

        private const val TRANSPORT_ACTIONS =
            PlaybackStateCompat.ACTION_PLAY or
                PlaybackStateCompat.ACTION_PAUSE or
                PlaybackStateCompat.ACTION_PLAY_PAUSE or
                PlaybackStateCompat.ACTION_STOP or
                PlaybackStateCompat.ACTION_SKIP_TO_NEXT or
                PlaybackStateCompat.ACTION_SKIP_TO_PREVIOUS or
                PlaybackStateCompat.ACTION_SEEK_TO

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
        private const val MAX_ONLINE_QUEUE = 500
        /** While waiting for the internet: try the song again this often. */
        private const val NET_RETRY_MS = 15_000L
        /** An online song that "completes" this long before its end lost its stream. */
        private const val EARLY_END_MS = 10_000L
        /** Tries on a network Android hasn't confirmed has internet, before treating the song as broken. */
        private const val MAX_UNVALIDATED_WAITS = 3
        private val HTTP_HEADERS = mapOf("User-Agent" to "Mozilla/5.0 (Linux; Android 8.1) DriveDeck")

        /** Ids for online songs: well above any MediaStore id, stable for the same key. */
        fun onlineId(key: String): Long = (key.hashCode().toLong() and 0xFFFFFFFFL) or (1L shl 52)
    }
}
