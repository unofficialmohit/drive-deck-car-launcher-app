package com.drivedeck.launcher.music

import android.Manifest
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.media.AudioManager
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSession
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.Build
import android.os.SystemClock
import android.support.v4.media.MediaBrowserCompat
import android.support.v4.media.MediaMetadataCompat
import android.support.v4.media.session.MediaControllerCompat
import android.support.v4.media.session.MediaSessionCompat
import android.support.v4.media.session.PlaybackStateCompat
import android.view.KeyEvent
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.drivedeck.launcher.drive.TrackInfo

/**
 * Bridges Bluetooth A2DP Sink / AVRCP Controller playback into DriveDeck.
 *
 * Uses two complementary mechanisms:
 *  1. [MediaBrowserCompat] to `com.android.bluetooth`'s AVRCP/A2DP MediaBrowserService
 *     (works without Notification Access on head units that expose it).
 *  2. [MediaSessionManager] via [BluetoothNotificationListener] (works universally
 *     across AOSP and vendor Bluetooth stacks once Notification Access is granted).
 *
 * All methods run on the main thread.
 */
class BluetoothMusicController(
    private val context: Context,
    private val onChanged: () -> Unit,
    private val onPlaybackStarted: () -> Unit,
) {
    private val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val bluetoothManager = context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
    private val bluetoothAdapter: BluetoothAdapter? = bluetoothManager?.adapter
    private val sessionManager = context.getSystemService(Context.MEDIA_SESSION_SERVICE) as? MediaSessionManager

    var isConnected: Boolean = false
        private set
    var deviceName: String? = null
        private set
    var currentTrack: TrackInfo? = null
        private set
    var currentArt: Bitmap? = null
        private set
    var isPlaying: Boolean = false
        private set
    var durationMs: Long = 0L
        private set

    private var basePositionMs: Long = 0L
    private var positionUpdateTimeMs: Long = 0L
    private var playbackSpeed: Float = 1f

    // MediaSessionManager path
    private var sessionsListenerRegistered = false
    private var activeSysController: MediaController? = null
    private val watchedSysCallbacks = mutableMapOf<MediaController, MediaController.Callback>()

    // MediaBrowserCompat path
    private var browserComponents: List<ComponentName> = BT_BROWSER_COMPONENTS
    private var browserIndex = 0
    private var mediaBrowser: MediaBrowserCompat? = null
    private var browserController: MediaControllerCompat? = null

    private var receiverRegistered = false
    private var dispatchingMediaKey = false
    private var a2dpSinkProxy: BluetoothProfile? = null
    private var avrcpProxy: BluetoothProfile? = null

    /** Last A2DP sink playing state: the phone is sending audio (heard or not). */
    private var a2dpStreaming = false


    /** True while Bluetooth is the selected audio source in DriveService. */
    var btSourceSelected: Boolean = false

    /** Invoked before falling back to system AudioManager media key dispatch. */
    var onBeforeMediaKeyDispatch: (() -> Unit)? = null

    fun hasBluetoothPermission(): Boolean =
        Build.VERSION.SDK_INT < 31 ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_CONNECT) ==
            PackageManager.PERMISSION_GRANTED

    fun hasNotificationAccess(): Boolean =
        NotificationManagerCompat.getEnabledListenerPackages(context).contains(context.packageName)

    fun hasActiveSession(): Boolean =
        activeSysController != null || browserController != null

    /** True when the attached session has reported either metadata or playback state. */
    fun hasLiveMediaData(): Boolean {
        if (activeSysController != null || currentTrack != null || isPlaying) return true
        val state = browserController?.playbackState?.state
        return state != null && state != PlaybackStateCompat.STATE_NONE
    }

    fun positionMs(): Long {
        if (currentTrack == null) return 0L
        val pos = if (isPlaying && positionUpdateTimeMs > 0L) {
            val delta = SystemClock.elapsedRealtime() - positionUpdateTimeMs
            basePositionMs + (delta * playbackSpeed).toLong()
        } else {
            basePositionMs
        }
        return if (durationMs > 0L) pos.coerceIn(0L, durationMs) else pos.coerceAtLeast(0L)
    }

    // ------------------------------------------------------------------ lifecycle

    fun start() {
        if (!receiverRegistered) {
            val filter = IntentFilter().apply {
                addAction(BluetoothAdapter.ACTION_STATE_CHANGED)
                addAction(BluetoothAdapter.ACTION_CONNECTION_STATE_CHANGED)
                addAction(BluetoothDevice.ACTION_ACL_CONNECTED)
                addAction(BluetoothDevice.ACTION_ACL_DISCONNECTED)
                addAction(ACTION_A2DP_SINK_STATE_CHANGED)
                addAction(ACTION_AVRCP_CONTROLLER_STATE_CHANGED)
                addAction(ACTION_TRACK_EVENT)
                addAction(ACTION_TW_ELEMENT_ATTR)
                addAction(ACTION_A2DP_SINK_PLAYING_STATE)
            }
            ContextCompat.registerReceiver(context, btReceiver, filter, ContextCompat.RECEIVER_EXPORTED)
            receiverRegistered = true
        }
        BluetoothNotificationListener.onStateChanged = {
            if (browserController == null) {
                disconnectBrowser()
                resetBrowserDiscovery()
            }
            refreshSessionSources()
        }
        requestProfileProxies()
        refreshConnectionState()
        resetBrowserDiscovery()
        refreshSessionSources()
    }

    fun release() {
        activityHandler.removeCallbacksAndMessages(null)
        connectionHandler.removeCallbacksAndMessages(null)
        BluetoothNotificationListener.onStateChanged = null
        if (receiverRegistered) {
            try {
                context.unregisterReceiver(btReceiver)
            } catch (_: IllegalArgumentException) {
            }
            receiverRegistered = false
        }
        unregisterSessionsListener()
        unwatchSysCandidates()
        detachSysController()
        disconnectBrowser()
        closeProfileProxies()
    }

    /** Re-evaluates permissions, connection state, and media sessions (e.g. on resume). */
    fun refresh() {
        if (browserController == null) {
            disconnectBrowser()
            resetBrowserDiscovery()
        }
        requestProfileProxies()
        refreshConnectionState()
        refreshSessionSources()
    }

    // ------------------------------------------------------------------ transport

    /**
     * The phone is playing something (a song, Instagram, a video): the A2DP
     * sink reports a stream, or the phone's session says playing.
     */
    fun isPhonePlaying(): Boolean {
        if (!isConnected) return false
        if (a2dpStreaming || sinkReportsPlaying()) return true
        if (trackEventMode) return false // the session's state is stale on these units
        return isPlaying
    }

    /** The phone started sending audio (a new A2DP stream). */
    var onStreamingStarted: (() -> Unit)? = null

    /**
     * Turns the unit's playback of the phone's audio on or off, without sending
     * the phone anything: the phone keeps playing, the unit just stops (or
     * starts) reading its stream. Topway's Bluetooth stack listens for this
     * broadcast (A2dpSinkStateMachine: playCmd 1 = render the stream if one is
     * running, 0 = stop rendering). Other units have no receiver: a no-op.
     */
    fun setSinkOutput(on: Boolean) {
        runCatching { context.sendBroadcast(Intent(ACTION_TW_SINK_CMD).putExtra("playCmd", if (on) 1 else 0)) }
    }

    /** The phone is sending audio (the A2DP sink reports a stream), whether or not it's audible. */
    fun isPhoneStreaming(): Boolean = isConnected && (a2dpStreaming || sinkReportsPlaying())

    /** BluetoothA2dpSink.isA2dpPlaying(device): hidden API, read by reflection. */
    private fun sinkReportsPlaying(): Boolean = try {
        val proxy = a2dpSinkProxy
        val device = proxy?.connectedDevices?.firstOrNull()
        if (proxy == null || device == null) {
            false
        } else {
            proxy.javaClass.getMethod("isA2dpPlaying", BluetoothDevice::class.java).invoke(proxy, device) as? Boolean ?: false
        }
    } catch (_: Throwable) {
        false
    }

    fun playPause() {
        // Topway-style units: the AVRCP session's state is stuck at "paused", so it
        // can't decide. Use the audio actually coming out instead; otherwise every
        // press sends "play" to a playing iPhone (and two quick ones skip a song).
        if (trackEventMode) {
            if (phoneAudioActive()) pause() else play()
            return
        }
        val compat = browserController
        val sys = activeSysController
        when {
            compat != null -> when (compat.playbackState?.state) {
                PlaybackStateCompat.STATE_PLAYING,
                PlaybackStateCompat.STATE_BUFFERING -> compat.transportControls.pause()
                PlaybackStateCompat.STATE_PAUSED,
                PlaybackStateCompat.STATE_STOPPED -> compat.transportControls.play()
                else -> dispatchCompatKey(compat, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE)
            }
            sys != null -> when (sys.playbackState?.state) {
                PlaybackState.STATE_PLAYING,
                PlaybackState.STATE_BUFFERING -> sys.transportControls.pause()
                PlaybackState.STATE_PAUSED,
                PlaybackState.STATE_STOPPED -> sys.transportControls.play()
                else -> dispatchSysKey(sys, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE)
            }
            else -> dispatchMediaKey(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE)
        }
    }

    fun play() {
        val compat = browserController
        val sys = activeSysController
        when {
            compat != null -> compat.transportControls.play()
            sys != null -> sys.transportControls.play()
            else -> dispatchMediaKey(KeyEvent.KEYCODE_MEDIA_PLAY)
        }
    }

    fun pause() {
        val compat = browserController
        val sys = activeSysController
        when {
            compat != null -> compat.transportControls.pause()
            sys != null -> sys.transportControls.pause()
            else -> dispatchMediaKey(KeyEvent.KEYCODE_MEDIA_PAUSE)
        }
    }

    fun next() {
        val compat = browserController
        val sys = activeSysController
        when {
            compat != null -> compat.transportControls.skipToNext()
            sys != null -> sys.transportControls.skipToNext()
            else -> dispatchMediaKey(KeyEvent.KEYCODE_MEDIA_NEXT)
        }
    }

    fun previous() {
        val compat = browserController
        val sys = activeSysController
        when {
            compat != null -> compat.transportControls.skipToPrevious()
            sys != null -> sys.transportControls.skipToPrevious()
            else -> dispatchMediaKey(KeyEvent.KEYCODE_MEDIA_PREVIOUS)
        }
    }

    fun seekTo(ms: Long) {
        val compat = browserController
        val sys = activeSysController
        when {
            compat != null -> compat.transportControls.seekTo(ms)
            sys != null -> sys.transportControls.seekTo(ms)
        }
    }

    private fun dispatchCompatKey(compat: MediaControllerCompat, keyCode: Int) {
        val now = SystemClock.uptimeMillis()
        val downHandled = compat.dispatchMediaButtonEvent(KeyEvent(now, now, KeyEvent.ACTION_DOWN, keyCode, 0))
        val upHandled = compat.dispatchMediaButtonEvent(KeyEvent(now, now, KeyEvent.ACTION_UP, keyCode, 0))
        if (!downHandled && !upHandled) dispatchMediaKey(keyCode)
    }

    private fun dispatchSysKey(sys: MediaController, keyCode: Int) {
        val now = SystemClock.uptimeMillis()
        val downHandled = sys.dispatchMediaButtonEvent(KeyEvent(now, now, KeyEvent.ACTION_DOWN, keyCode, 0))
        val upHandled = sys.dispatchMediaButtonEvent(KeyEvent(now, now, KeyEvent.ACTION_UP, keyCode, 0))
        if (!downHandled && !upHandled) dispatchMediaKey(keyCode)
    }

    private fun dispatchMediaKey(keyCode: Int) {
        if (dispatchingMediaKey) return
        dispatchingMediaKey = true
        try {
            onBeforeMediaKeyDispatch?.invoke()
            val now = SystemClock.uptimeMillis()
            audioManager.dispatchMediaKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_DOWN, keyCode, 0))
            audioManager.dispatchMediaKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_UP, keyCode, 0))
        } finally {
            dispatchingMediaKey = false
        }
    }

    // ------------------------------------------------------------------ last song memory

    /**
     * Topway's stack only announces the song when it changes, so after DriveDeck
     * (re)starts mid-song there is nothing to show. Remember the last song per
     * phone and show it as soon as that phone is connected; the next change
     * from the phone replaces it.
     */
    private val songPrefs = context.getSharedPreferences("bt_last_song", Context.MODE_PRIVATE)
    private var connectedAddress: String? = null

    private fun saveLastSong(title: String, artist: String, album: String) {
        val addr = connectedAddress ?: return
        songPrefs.edit()
            .putString("$addr.title", title)
            .putString("$addr.artist", artist)
            .putString("$addr.album", album)
            .apply()
    }

    private fun restoreLastSong() {
        if (currentTrack != null) return
        val addr = connectedAddress ?: return
        val title = songPrefs.getString("$addr.title", null) ?: return
        val artist = songPrefs.getString("$addr.artist", "").orEmpty()
        val album = songPrefs.getString("$addr.album", "").orEmpty()
        trackEventMode = true
        positionEstimated = true // no length known: progress row stays hidden
        durationMs = 0L
        updateTrackAndArt(title, artist, album, null)
        isPlaying = phoneAudioActive()
        startActivityPoll()
        onChanged()
    }

    // ------------------------------------------------------------------ Topway AVRCP attributes

    /**
     * Topway's modified Bluetooth stack sends "com.android.getelementattrrsp" with
     * the phone's title/artist/album on every song change (that's how the factory
     * BT music app shows the name). Extras are plain strings; keys are matched
     * loosely because they are not documented.
     */
    private fun onVendorElementAttr(intent: Intent) {
        val extras = intent.extras ?: return
        if (com.drivedeck.launcher.BuildConfig.DEBUG) {
            android.util.Log.d("DriveDeckBT", "TW attr: " + extras.keySet().joinToString { k -> "$k=" + (try { extras.get(k) } catch (e: Exception) { e }) })
        }
        var title = ""
        var artist = ""
        var album = ""
        var duration = -1L
        for (k in extras.keySet()) {
            val key = k.lowercase()
            val v = try { extras.get(k) } catch (e: Exception) { null } ?: continue
            when {
                "title" in key || key == "name" || "song" in key -> title = v.toString()
                "artist" in key -> artist = v.toString()
                "album" in key -> album = v.toString()
                ("duration" in key || "playing_time" in key || "playtime" in key) && v is Number -> duration = v.toLong()
                ("duration" in key || "playing_time" in key) -> v.toString().toLongOrNull()?.let { duration = it }
            }
        }
        if (title.isBlank() && artist.isBlank()) return // first, empty answer from the phone
        if (!isConnected) refreshConnectionState()
        if (!isConnected) return // stale broadcast after the phone left
        trackEventMode = true
        startActivityPoll()
        saveLastSong(title.trim(), artist.trim(), album.trim())
        val oldId = currentTrack?.id
        updateTrackAndArt(title.trim(), artist.trim(), album.trim(), null)
        if (duration > 0) {
            durationMs = duration
            positionEstimated = false
        } else if (currentTrack?.id != oldId) {
            // New song, no length known: start our own elapsed clock at 0:00.
            positionEstimated = true
            durationMs = 0L
            basePositionMs = 0L
            val wasPlaying = isPlaying
            setPlayingEstimated(phoneAudioActive())
            notifyIfStarted(wasPlaying)
        }
        onChanged()
    }

    // ------------------------------------------------------------------ AVRCP track events

    /**
     * True once the Bluetooth stack has sent us a TRACK_EVENT. On Android 8.1
     * head units (e.g. Topway) the AVRCP media session stays empty and only
     * these broadcasts carry the phone's song, so from then on they are the
     * source of truth and the (empty) session must not overwrite them.
     */
    private var trackEventMode = false

    /**
     * The unit's stack gives the song but no length/position (Topway, Android 8.1).
     * Then DriveDeck counts elapsed time itself: 0:00 at each new song, frozen
     * while paused. [durationMs] stays 0 so the UI hides the progress bar.
     */
    var positionEstimated = false
        private set

    /** True while DriveDeck's own player is playing: its audio is not the phone's. */
    var isLocalPlaying: () -> Boolean = { false }

    private fun phoneAudioActive(): Boolean =
        !isLocalPlaying() && try { audioManager.isMusicActive } catch (e: Exception) { isPlaying }

    private val activityHandler = android.os.Handler(android.os.Looper.getMainLooper())
    private val activityPoll = object : Runnable {
        override fun run() {
            if (!trackEventMode || !isConnected) return
            val playing = phoneAudioActive()
            if (playing != isPlaying) {
                val was = isPlaying
                setPlayingEstimated(playing)
                notifyIfStarted(was)
                onChanged()
            }
            activityHandler.postDelayed(this, 1_000L)
        }
    }

    /** In vendor-broadcast mode, follow real audio output (1 s) for the play/pause state. */
    private fun startActivityPoll() {
        activityHandler.removeCallbacks(activityPoll)
        activityHandler.post(activityPoll)
    }

    private fun setPlayingEstimated(playing: Boolean) {
        if (playing == isPlaying) return
        val now = android.os.SystemClock.elapsedRealtime()
        if (playing) {
            positionUpdateTimeMs = now
        } else {
            basePositionMs = positionMs()
            positionUpdateTimeMs = 0L
        }
        isPlaying = playing
    }

    /**
     * android.bluetooth.avrcp-controller.profile.action.TRACK_EVENT: extras hold a
     * MediaMetadata (title, artist, album, duration) and/or a PlaybackState.
     * Keys differ between Android versions, so the extras are matched by type.
     */
    private fun onTrackEvent(intent: Intent) {
        val extras = intent.extras ?: return
        if (com.drivedeck.launcher.BuildConfig.DEBUG) {
            for (k in extras.keySet()) {
                val v = try { extras.get(k) } catch (e: Exception) { e }
                android.util.Log.d("DriveDeckBT", "TRACK_EVENT $k = ${v?.javaClass?.name}: " +
                    when (v) {
                        is MediaMetadata -> v.keySet().joinToString { key -> "$key=" + (v.getString(key) ?: v.getLong(key)) }
                        else -> v.toString()
                    })
            }
        }
        var meta: MediaMetadata? = null
        var state: PlaybackState? = null
        for (key in extras.keySet()) {
            when (val v = try { extras.get(key) } catch (e: Exception) { null }) {
                is MediaMetadata -> meta = v
                is PlaybackState -> state = v
            }
        }
        if (meta == null && state == null) return
        if (!isConnected) refreshConnectionState()
        if (!isConnected) return
        trackEventMode = true
        meta?.let { applySysMetadata(it, fromTrackEvent = true) }
        val wasPlaying = isPlaying
        state?.let { applySysPlaybackState(it, fromTrackEvent = true) }
        notifyIfStarted(wasPlaying)
        onChanged()
    }

    private fun notifyIfStarted(wasPlaying: Boolean) {
        if (!wasPlaying && isPlaying && !isLocalPlaying()) onPlaybackStarted()
    }

    // ------------------------------------------------------------------ BT connection state

    private val btReceiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context?, intent: Intent?) {
            if (intent?.action == ACTION_TRACK_EVENT) {
                onTrackEvent(intent)
                return
            }
            if (intent?.action == ACTION_A2DP_SINK_PLAYING_STATE) {
                // BluetoothA2dpSink.STATE_PLAYING = 10: the phone is sending audio.
                val streaming = intent.getIntExtra(BluetoothProfile.EXTRA_STATE, -1) == 10
                if (streaming != a2dpStreaming) {
                    a2dpStreaming = streaming
                    if (streaming) onStreamingStarted?.invoke()
                }
                if (positionEstimated) {
                    val wasPlaying = isPlaying
                    // BluetoothA2dpSink.STATE_PLAYING = 10, STATE_NOT_PLAYING = 11
                    setPlayingEstimated(intent.getIntExtra(BluetoothProfile.EXTRA_STATE, -1) == 10)
                    notifyIfStarted(wasPlaying)
                    onChanged()
                }
                return
            }
            if (intent?.action == ACTION_TW_ELEMENT_ATTR) {
                onVendorElementAttr(intent)
                return
            }
            when (intent?.action) {
                BluetoothAdapter.ACTION_STATE_CHANGED,
                BluetoothAdapter.ACTION_CONNECTION_STATE_CHANGED,
                BluetoothDevice.ACTION_ACL_CONNECTED,
                BluetoothDevice.ACTION_ACL_DISCONNECTED,
                ACTION_A2DP_SINK_STATE_CHANGED,
                ACTION_AVRCP_CONTROLLER_STATE_CHANGED -> {
                    // The Bluetooth stack enables its media service only when Bluetooth
                    // is on / a phone connects, so earlier failed attempts must be retried.
                    if (browserController == null) {
                        disconnectBrowser()
                        resetBrowserDiscovery()
                    }
                    requestProfileProxies()
                    // The phone's own "disconnected" news wins: profiles report it a
                    // moment later, so polling them right now still says "connected".
                    val dev: BluetoothDevice? = intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE)
                    val gone = intent.action == BluetoothDevice.ACTION_ACL_DISCONNECTED ||
                        intent.getIntExtra(BluetoothProfile.EXTRA_STATE, -1) == BluetoothProfile.STATE_DISCONNECTED &&
                        intent.action != BluetoothAdapter.ACTION_STATE_CHANGED
                    if (gone && isConnected && (dev == null || connectedAddress == null || dev.address == connectedAddress)) {
                        updateConnection(connected = false, name = null)
                    } else {
                        refreshConnectionState()
                    }
                    refreshSessionSources()
                    // Profiles settle within a second or two: look again then.
                    connectionHandler.removeCallbacks(recheck)
                    connectionHandler.postDelayed(recheck, 1_000L)
                    connectionHandler.postDelayed(recheck, 3_000L)
                }
            }
        }
    }

    private val connectionHandler = android.os.Handler(android.os.Looper.getMainLooper())
    private val recheck = Runnable { refreshConnectionState() }

    private val profileListener = object : BluetoothProfile.ServiceListener {
        override fun onServiceConnected(profile: Int, proxy: BluetoothProfile) {
            if (com.drivedeck.launcher.BuildConfig.DEBUG) android.util.Log.d("DriveDeckBT", "profile $profile connected: ${proxy.javaClass.name}")
            if (profile == PROFILE_A2DP_SINK) a2dpSinkProxy = proxy
            if (profile == PROFILE_AVRCP_CONTROLLER) avrcpProxy = proxy
            refreshConnectionState()
        }

        override fun onServiceDisconnected(profile: Int) {
            if (profile == PROFILE_A2DP_SINK) a2dpSinkProxy = null
            if (profile == PROFILE_AVRCP_CONTROLLER) avrcpProxy = null
        }
    }

    private fun requestProfileProxies() {
        if (com.drivedeck.launcher.BuildConfig.DEBUG) android.util.Log.d("DriveDeckBT", "requestProfileProxies adapter=$bluetoothAdapter enabled=${bluetoothAdapter?.isEnabled} perm=${hasBluetoothPermission()}")
        val adapter = bluetoothAdapter ?: return
        if (!hasBluetoothPermission() || !adapter.isEnabled) return
        try {
            if (a2dpSinkProxy == null) adapter.getProfileProxy(context, profileListener, PROFILE_A2DP_SINK)
            if (avrcpProxy == null) adapter.getProfileProxy(context, profileListener, PROFILE_AVRCP_CONTROLLER)
        } catch (_: SecurityException) {
        } catch (_: Exception) {
        }
    }

    private fun closeProfileProxies() {
        val adapter = bluetoothAdapter ?: return
        a2dpSinkProxy?.let {
            try { adapter.closeProfileProxy(PROFILE_A2DP_SINK, it) } catch (_: Exception) {}
        }
        avrcpProxy?.let {
            try { adapter.closeProfileProxy(PROFILE_AVRCP_CONTROLLER, it) } catch (_: Exception) {}
        }
        a2dpSinkProxy = null
        avrcpProxy = null
    }

    private fun refreshConnectionState() {
        val adapter = bluetoothAdapter
        if (adapter == null || !adapter.isEnabled || !hasBluetoothPermission()) {
            updateConnection(connected = false, name = null)
            return
        }
        var connected = false
        var name: String? = null
        try {
            val proxyDevice = a2dpSinkProxy?.connectedDevices?.firstOrNull()
                ?: avrcpProxy?.connectedDevices?.firstOrNull()
            if (proxyDevice != null) {
                connected = true
                name = proxyDevice.name
                connectedAddress = proxyDevice.address
            } else if (a2dpSinkProxy != null || avrcpProxy != null) {
                // The profile proxies list live devices: empty means disconnected. (The
                // adapter-wide state below can lag behind a disconnect.)
                connected = false
            } else {
                val sinkState = try {
                    adapter.getProfileConnectionState(PROFILE_A2DP_SINK)
                } catch (_: Exception) {
                    BluetoothProfile.STATE_DISCONNECTED
                }
                val avrcpState = try {
                    adapter.getProfileConnectionState(PROFILE_AVRCP_CONTROLLER)
                } catch (_: Exception) {
                    BluetoothProfile.STATE_DISCONNECTED
                }
                // Not BluetoothProfile.A2DP: that is the *source* role (this unit sending
                // audio to a speaker/headset), which must not count as "phone connected".
                connected = sinkState == BluetoothProfile.STATE_CONNECTED ||
                    avrcpState == BluetoothProfile.STATE_CONNECTED
                // Never the media sessions: the Bluetooth stack's media service stays
                // up (with the last song) after the phone disconnects.
            }
        } catch (_: SecurityException) {
        }
        updateConnection(connected, name)
        if (connected) restoreLastSong()
    }

    private fun updateConnection(connected: Boolean, name: String?) {
        val changed = connected != isConnected || name != deviceName
        val justConnected = connected && !isConnected
        isConnected = connected
        deviceName = name
        if (!connected) {
            // Phone gone: forget its song, even if a media session still holds it.
            activityHandler.removeCallbacks(activityPoll)
            clearTrackState()
            trackEventMode = false
            positionEstimated = false
            a2dpStreaming = false
        }
        if (justConnected) {
            // Sessions were ignored while no phone was connected: read them now.
            activityHandler.post {
                if (!isConnected) return@post
                browserController?.let {
                    applyCompatMetadata(it.metadata, it.queue, it.playbackState)
                    applyCompatPlaybackState(it.playbackState)
                }
                refreshSessionSources()
            }
        }
        if (changed) onChanged()
    }

    // ------------------------------------------------------------------ MediaSessionManager + MediaBrowser

    private fun refreshSessionSources() {
        // 1. Try MediaSessionManager if Notification Access is granted.
        if (hasNotificationAccess() && sessionManager != null) {
            registerSessionsListener()
            try {
                val sessions = sessionManager.getActiveSessions(
                    BluetoothNotificationListener.componentName(context),
                )
                pickSystemSession(sessions)
            } catch (_: SecurityException) {
            }
        } else {
            unregisterSessionsListener()
            unwatchSysCandidates()
            detachSysController()
        }

        // 2. If no useful system session is attached, try MediaBrowserCompat.
        val sysUseful = activeSysController?.let {
            isBluetoothPackage(it.packageName) || hasSysMediaData(it) || isSessionPlaying(it)
        } == true
        if (activeSysController == null && browserController == null && bluetoothAdapter?.isEnabled == true) {
            connectNextBrowser()
        } else if (sysUseful) {
            disconnectBrowser()
        }
        onChanged()
    }

    private val sessionsListener = MediaSessionManager.OnActiveSessionsChangedListener { controllers ->
        pickSystemSession(controllers.orEmpty())
    }

    private fun registerSessionsListener() {
        if (sessionsListenerRegistered) return
        val mgr = sessionManager ?: return
        try {
            mgr.addOnActiveSessionsChangedListener(
                sessionsListener,
                BluetoothNotificationListener.componentName(context),
            )
            sessionsListenerRegistered = true
        } catch (_: SecurityException) {
        }
    }

    private fun unregisterSessionsListener() {
        if (!sessionsListenerRegistered) return
        try {
            sessionManager?.removeOnActiveSessionsChangedListener(sessionsListener)
        } catch (_: Exception) {
        }
        sessionsListenerRegistered = false
    }

    private fun pickSystemSession(controllers: List<MediaController>) {
        unwatchSysCandidates()
        val candidates = controllers.filter {
            it.packageName != context.packageName && (isConnected || !isBluetoothPackage(it.packageName))
        }
        val attachedToken = activeSysController?.sessionToken
        val allowExternal = isConnected || btSourceSelected
        val chosen = candidates.firstOrNull { isBluetoothPackage(it.packageName) && isSessionPlaying(it) }
            ?: candidates.firstOrNull { isBluetoothPackage(it.packageName) && hasSysMediaData(it) }
            ?: candidates.firstOrNull { allowExternal && isSessionPlaying(it) }
            ?: candidates.firstOrNull {
                attachedToken != null &&
                    it.sessionToken == attachedToken &&
                    (isBluetoothPackage(it.packageName) || (allowExternal && hasSysMediaData(it)))
            }
            ?: candidates.firstOrNull { isBluetoothPackage(it.packageName) }
            ?: if (browserController == null && allowExternal) {
                candidates.firstOrNull { hasSysMediaData(it) }
            } else {
                null
            }

        watchSysCandidates(candidates, chosen)

        if (chosen?.sessionToken == activeSysController?.sessionToken) {
            if (chosen != null && !trackEventMode) {
                val wasPlaying = isPlaying
                applySysMetadata(chosen.metadata, chosen.queue, chosen.playbackState)
                applySysPlaybackState(chosen.playbackState)
                notifyIfStarted(wasPlaying)
                onChanged()
            }
            return
        }

        detachSysController()
        if (chosen != null) {
            val wasPlaying = isPlaying
            activeSysController = chosen
            chosen.registerCallback(sysCallback)
            applySysMetadata(chosen.metadata, chosen.queue, chosen.playbackState)
            applySysPlaybackState(chosen.playbackState)
            notifyIfStarted(wasPlaying)
            onChanged()
        } else if (browserController == null) {
            clearTrackState()
            onChanged()
        }
    }

    private fun watchSysCandidates(candidates: List<MediaController>, chosen: MediaController?) {
        for (c in candidates) {
            if (c.sessionToken == chosen?.sessionToken) continue
            val cb = object : MediaController.Callback() {
                override fun onPlaybackStateChanged(state: PlaybackState?) {
                    val playing = state?.state == PlaybackState.STATE_PLAYING ||
                        state?.state == PlaybackState.STATE_BUFFERING
                    if (playing && (!isPlaying || activeSysController == null)) {
                        refreshSessionSources()
                    }
                }

                override fun onMetadataChanged(metadata: MediaMetadata?) {
                    if (currentTrack == null && metadata != null) {
                        refreshSessionSources()
                    }
                }
            }
            try {
                c.registerCallback(cb)
                watchedSysCallbacks[c] = cb
            } catch (_: Exception) {
            }
        }
    }

    private fun unwatchSysCandidates() {
        for ((controller, cb) in watchedSysCallbacks) {
            try { controller.unregisterCallback(cb) } catch (_: Exception) {}
        }
        watchedSysCallbacks.clear()
    }

    private fun detachSysController() {
        activeSysController?.let {
            try { it.unregisterCallback(sysCallback) } catch (_: Exception) {}
        }
        activeSysController = null
    }

    private val sysCallback = object : MediaController.Callback() {
        override fun onMetadataChanged(metadata: MediaMetadata?) {
            val sys = activeSysController
            applySysMetadata(metadata, sys?.queue, sys?.playbackState)
            onChanged()
        }

        override fun onQueueChanged(queue: MutableList<MediaSession.QueueItem>?) {
            val sys = activeSysController ?: return
            applySysMetadata(sys.metadata, queue, sys.playbackState)
            onChanged()
        }

        override fun onPlaybackStateChanged(state: PlaybackState?) {
            val wasPlaying = isPlaying
            applySysPlaybackState(state)
            if (currentTrack == null) {
                val sys = activeSysController
                applySysMetadata(sys?.metadata, sys?.queue, state)
            }
            notifyIfStarted(wasPlaying)
            onChanged()
        }

        override fun onSessionDestroyed() {
            detachSysController()
            refreshSessionSources()
        }
    }

    private fun resetBrowserDiscovery() {
        browserComponents = discoverBrowserComponents()
        browserIndex = 0
    }

    private fun discoverBrowserComponents(): List<ComponentName> {
        val found = LinkedHashSet<ComponentName>()
        val intent = Intent("android.media.browse.MediaBrowserService")
        val resolved = try {
            if (Build.VERSION.SDK_INT >= 33) {
                context.packageManager.queryIntentServices(intent, PackageManager.ResolveInfoFlags.of(0L))
            } else {
                @Suppress("DEPRECATION")
                context.packageManager.queryIntentServices(intent, 0)
            }
        } catch (_: Exception) {
            emptyList()
        }
        for (ri in resolved) {
            val si = ri.serviceInfo ?: continue
            if (isBluetoothPackage(si.packageName) ||
                si.name.contains("bluetooth", ignoreCase = true) ||
                si.name.contains("avrcp", ignoreCase = true) ||
                si.name.contains("a2dp", ignoreCase = true)
            ) {
                found += ComponentName(si.packageName, si.name)
            }
        }
        found.addAll(BT_BROWSER_COMPONENTS)
        return found.toList()
    }

    private fun connectNextBrowser() {
        if (mediaBrowser != null || browserIndex >= browserComponents.size) return
        val component = browserComponents[browserIndex]
        val browser = MediaBrowserCompat(
            context,
            component,
            object : MediaBrowserCompat.ConnectionCallback() {
                override fun onConnected() {
                    val token = mediaBrowser?.sessionToken ?: return
                    attachBrowserController(MediaControllerCompat(context, token))
                }

                override fun onConnectionFailed() {
                    disconnectBrowser()
                    browserIndex++
                    if (browserIndex < browserComponents.size) connectNextBrowser()
                }

                override fun onConnectionSuspended() {
                    browserController?.unregisterCallback(compatCallback)
                    browserController = null
                    onChanged()
                }
            },
            null,
        )
        mediaBrowser = browser
        try {
            browser.connect()
        } catch (_: Exception) {
            disconnectBrowser()
        }
    }

    /**
     * Follows the phone's AVRCP media session: title, artist, album, duration,
     * cover and play state now, and every change after (next song, pause…).
     * Internal so the on-device test can drive it with a fake "phone" session.
     */
    /** On-device tests: act as if a phone were connected over Bluetooth. */
    internal fun assumeConnectedForTest() {
        isConnected = true
    }

    internal fun attachBrowserController(controller: MediaControllerCompat) {
        browserController?.let { try { it.unregisterCallback(compatCallback) } catch (_: Exception) {} }
        browserController = controller
        controller.registerCallback(compatCallback)
        applyCompatMetadata(controller.metadata, controller.queue, controller.playbackState)
        val wasPlaying = isPlaying
        applyCompatPlaybackState(controller.playbackState)
        notifyIfStarted(wasPlaying)
        onChanged()
    }

    private fun disconnectBrowser() {
        browserController?.let {
            try { it.unregisterCallback(compatCallback) } catch (_: Exception) {}
        }
        browserController = null
        mediaBrowser?.let {
            try { it.disconnect() } catch (_: Exception) {}
        }
        mediaBrowser = null
    }

    private val compatCallback = object : MediaControllerCompat.Callback() {
        override fun onMetadataChanged(metadata: MediaMetadataCompat?) {
            val compat = browserController
            applyCompatMetadata(metadata, compat?.queue, compat?.playbackState)
            onChanged()
        }

        override fun onQueueChanged(queue: MutableList<MediaSessionCompat.QueueItem>?) {
            val compat = browserController ?: return
            applyCompatMetadata(compat.metadata, queue, compat.playbackState)
            onChanged()
        }

        override fun onPlaybackStateChanged(state: PlaybackStateCompat?) {
            val wasPlaying = isPlaying
            applyCompatPlaybackState(state)
            if (currentTrack == null) {
                val compat = browserController
                applyCompatMetadata(compat?.metadata, compat?.queue, state)
            }
            notifyIfStarted(wasPlaying)
            onChanged()
        }

        override fun onSessionDestroyed() {
            disconnectBrowser()
            clearTrackState()
            onChanged()
        }
    }

    // ------------------------------------------------------------------ metadata / state mapping

    private fun applySysMetadata(
        metadata: MediaMetadata?,
        queue: List<MediaSession.QueueItem>? = null,
        state: PlaybackState? = null,
        fromTrackEvent: Boolean = false,
    ) {
        if (trackEventMode && !fromTrackEvent) return // AVRCP track events own the song info
        val activeId = state?.activeQueueItemId ?: MediaSession.QueueItem.UNKNOWN_ID.toLong()
        val queueItem = queue?.firstOrNull { it.queueId == activeId } ?: queue?.firstOrNull()
        val queueDesc = queueItem?.description
        if (metadata == null && queueDesc == null) {
            currentTrack = null
            currentArt = null
            durationMs = 0L
            return
        }
        val desc = metadata?.description
        val title = firstNonBlank(
            metadata?.getString(MediaMetadata.METADATA_KEY_TITLE),
            metadata?.getString(MediaMetadata.METADATA_KEY_DISPLAY_TITLE),
            desc?.title,
            queueDesc?.title,
        )
        val artist = firstNonBlank(
            metadata?.getString(MediaMetadata.METADATA_KEY_ARTIST),
            metadata?.getString(MediaMetadata.METADATA_KEY_ALBUM_ARTIST),
            metadata?.getString(MediaMetadata.METADATA_KEY_DISPLAY_SUBTITLE),
            metadata?.getString(MediaMetadata.METADATA_KEY_AUTHOR),
            metadata?.getString(MediaMetadata.METADATA_KEY_COMPOSER),
            metadata?.getString(MediaMetadata.METADATA_KEY_WRITER),
            desc?.subtitle,
            queueDesc?.subtitle,
        )
        val album = firstNonBlank(
            metadata?.getString(MediaMetadata.METADATA_KEY_ALBUM),
            metadata?.getString(MediaMetadata.METADATA_KEY_DISPLAY_DESCRIPTION),
            desc?.description,
        )
        durationMs = metadata?.getLong(MediaMetadata.METADATA_KEY_DURATION)?.coerceAtLeast(0L) ?: 0L
        val bmp = metadata?.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART)
            ?: metadata?.getBitmap(MediaMetadata.METADATA_KEY_ART)
            ?: metadata?.getBitmap(MediaMetadata.METADATA_KEY_DISPLAY_ICON)
            ?: desc?.iconBitmap
            ?: queueDesc?.iconBitmap
        updateTrackAndArt(title, artist, album, bmp)
    }

    private fun applyCompatMetadata(
        metadata: MediaMetadataCompat?,
        queue: List<MediaSessionCompat.QueueItem>? = null,
        state: PlaybackStateCompat? = null,
    ) {
        if (trackEventMode) return // AVRCP track events own the song info
        if (!isConnected) return // the Bluetooth media service keeps the last phone's song
        val activeId = state?.activeQueueItemId ?: MediaSessionCompat.QueueItem.UNKNOWN_ID.toLong()
        val queueItem = queue?.firstOrNull { it.queueId == activeId } ?: queue?.firstOrNull()
        val queueDesc = queueItem?.description
        if (metadata == null && queueDesc == null) {
            currentTrack = null
            currentArt = null
            durationMs = 0L
            return
        }
        val desc = metadata?.description
        val title = firstNonBlank(
            metadata?.getString(MediaMetadataCompat.METADATA_KEY_TITLE),
            metadata?.getString(MediaMetadataCompat.METADATA_KEY_DISPLAY_TITLE),
            desc?.title,
            queueDesc?.title,
        )
        val artist = firstNonBlank(
            metadata?.getString(MediaMetadataCompat.METADATA_KEY_ARTIST),
            metadata?.getString(MediaMetadataCompat.METADATA_KEY_ALBUM_ARTIST),
            metadata?.getString(MediaMetadataCompat.METADATA_KEY_DISPLAY_SUBTITLE),
            metadata?.getString(MediaMetadataCompat.METADATA_KEY_AUTHOR),
            metadata?.getString(MediaMetadataCompat.METADATA_KEY_COMPOSER),
            metadata?.getString(MediaMetadataCompat.METADATA_KEY_WRITER),
            desc?.subtitle,
            queueDesc?.subtitle,
        )
        val album = firstNonBlank(
            metadata?.getString(MediaMetadataCompat.METADATA_KEY_ALBUM),
            metadata?.getString(MediaMetadataCompat.METADATA_KEY_DISPLAY_DESCRIPTION),
            desc?.description,
        )
        durationMs = metadata?.getLong(MediaMetadataCompat.METADATA_KEY_DURATION)?.coerceAtLeast(0L) ?: 0L
        val bmp = metadata?.getBitmap(MediaMetadataCompat.METADATA_KEY_ALBUM_ART)
            ?: metadata?.getBitmap(MediaMetadataCompat.METADATA_KEY_ART)
            ?: metadata?.getBitmap(MediaMetadataCompat.METADATA_KEY_DISPLAY_ICON)
            ?: desc?.iconBitmap
            ?: queueDesc?.iconBitmap
        updateTrackAndArt(title, artist, album, bmp)
    }

    private fun updateTrackAndArt(title: String, artist: String, album: String, rawArt: Bitmap?) {
        // Empty metadata (common from AVRCP sessions) must not wipe a known song.
        if (title.isBlank() && artist.isBlank()) return
        val id = stableTrackId(title, artist, album)
        currentTrack = TrackInfo(
            id = id,
            title = title.ifBlank { artist },
            artist = artist,
            album = album,
            albumId = 0L,
        )
        currentArt = rawArt?.let(::scaleArt)
    }

    private fun applySysPlaybackState(state: PlaybackState?, fromTrackEvent: Boolean = false) {
        if (trackEventMode && !fromTrackEvent) return // the empty AVRCP session reports a stale state
        if (positionEstimated && state != null && state.position < 0) {
            // No real position and a stale play flag: the audio-activity poll decides.
            return
        }
        if (state == null) {
            isPlaying = false
            return
        }
        isPlaying = state.state == PlaybackState.STATE_PLAYING || state.state == PlaybackState.STATE_BUFFERING
        basePositionMs = state.position.coerceAtLeast(0L)
        positionUpdateTimeMs = state.lastPositionUpdateTime
        playbackSpeed = state.playbackSpeed.takeIf { it > 0f } ?: 1f
    }

    private fun applyCompatPlaybackState(state: PlaybackStateCompat?) {
        if (trackEventMode) return // the empty AVRCP session reports a stale state
        if (!isConnected) return
        if (state == null) {
            isPlaying = false
            return
        }
        isPlaying = state.state == PlaybackStateCompat.STATE_PLAYING ||
            state.state == PlaybackStateCompat.STATE_BUFFERING
        basePositionMs = state.position.coerceAtLeast(0L)
        positionUpdateTimeMs = state.lastPositionUpdateTime
        playbackSpeed = state.playbackSpeed.takeIf { it > 0f } ?: 1f
    }

    private fun clearTrackState() {
        currentTrack = null
        currentArt = null
        isPlaying = false
        durationMs = 0L
        basePositionMs = 0L
        positionUpdateTimeMs = 0L
    }

    private fun isSessionPlaying(controller: MediaController): Boolean {
        val state = controller.playbackState?.state ?: return false
        return state == PlaybackState.STATE_PLAYING || state == PlaybackState.STATE_BUFFERING
    }

    private fun hasSysMediaData(controller: MediaController): Boolean {
        val m = controller.metadata
        if (m != null) {
            val desc = m.description
            val hasText = firstNonBlank(
                m.getString(MediaMetadata.METADATA_KEY_TITLE),
                m.getString(MediaMetadata.METADATA_KEY_DISPLAY_TITLE),
                m.getString(MediaMetadata.METADATA_KEY_ARTIST),
                desc.title,
                desc.subtitle,
            ).isNotEmpty()
            if (hasText) return true
        }
        val queueDesc = controller.queue?.firstOrNull()?.description
        return queueDesc != null && firstNonBlank(queueDesc.title, queueDesc.subtitle).isNotEmpty()
    }

    private fun isBluetoothPackage(pkg: String): Boolean =
        pkg == "com.android.bluetooth" ||
            pkg == "com.google.android.bluetooth" ||
            pkg == "com.android.car.bluetooth" ||
            pkg.contains("bluetooth", ignoreCase = true) ||
            pkg.contains("avrcp", ignoreCase = true) ||
            pkg.endsWith(".bt") ||
            pkg.contains(".bt.") ||
            pkg.contains(".btmusic", ignoreCase = true)

    companion object {
        private const val PROFILE_A2DP_SINK = 11
        private const val PROFILE_AVRCP_CONTROLLER = 12
        private const val ACTION_A2DP_SINK_STATE_CHANGED =
            "android.bluetooth.a2dp-sink.profile.action.CONNECTION_STATE_CHANGED"
        private const val ACTION_AVRCP_CONTROLLER_STATE_CHANGED =
            "android.bluetooth.avrcp-controller.profile.action.CONNECTION_STATE_CHANGED"
        private const val MAX_ART_PX = 256
        /** Topway (TW) units: custom broadcast with the phone's song attributes. */
        private const val ACTION_TW_ELEMENT_ATTR = "com.android.getelementattrrsp"
        /** Topway A2DP sink control: extra "playCmd" 1 = play the phone's stream on the unit, 0 = stop. */
        private const val ACTION_TW_SINK_CMD = "com.tw.bt.playa2dpsinkcmd"
        private const val ACTION_A2DP_SINK_PLAYING_STATE =
            "android.bluetooth.a2dp-sink.profile.action.PLAYING_STATE_CHANGED"
        /** Hidden AOSP action (AvrcpControllerService.ACTION_TRACK_EVENT), sent with BLUETOOTH permission. */
        private const val ACTION_TRACK_EVENT =
            "android.bluetooth.avrcp-controller.profile.action.TRACK_EVENT"

        private val BT_BROWSER_COMPONENTS = listOf(
            ComponentName(
                "com.android.bluetooth",
                "com.android.bluetooth.avrcpcontroller.BluetoothMediaBrowserService",
            ),
            ComponentName(
                "com.android.bluetooth",
                "com.android.bluetooth.a2dpsink.mbs.A2dpMediaBrowserService",
            ),
            ComponentName(
                "com.google.android.bluetooth",
                "com.android.bluetooth.avrcpcontroller.BluetoothMediaBrowserService",
            ),
            ComponentName(
                "com.google.android.bluetooth",
                "com.google.android.bluetooth.avrcpcontroller.BluetoothMediaBrowserService",
            ),
            ComponentName(
                "com.google.android.bluetooth",
                "com.android.bluetooth.a2dpsink.mbs.A2dpMediaBrowserService",
            ),
        )

        private fun firstNonBlank(vararg values: CharSequence?): String {
            for (v in values) {
                val s = v?.toString()?.trim()
                if (!s.isNullOrEmpty()) return s
            }
            return ""
        }

        private fun stableTrackId(title: String, artist: String, album: String): Long {
            val hash = (title.hashCode().toLong() shl 32) xor
                (artist.hashCode().toLong() shl 16) xor
                album.hashCode().toLong()
            // Keep negative so it never collides with positive MediaStore IDs.
            return if (hash < 0L) hash else -hash - 1L
        }

        private fun scaleArt(src: Bitmap): Bitmap {
            val w = src.width
            val h = src.height
            if (w <= MAX_ART_PX && h <= MAX_ART_PX && src.config == Bitmap.Config.RGB_565) {
                return src
            }
            val scale = minOf(MAX_ART_PX.toFloat() / w, MAX_ART_PX.toFloat() / h, 1f)
            val tw = (w * scale).toInt().coerceAtLeast(1)
            val th = (h * scale).toInt().coerceAtLeast(1)
            val scaled = Bitmap.createScaledBitmap(src, tw, th, true)
            return if (scaled.config == Bitmap.Config.RGB_565) scaled
            else scaled.copy(Bitmap.Config.RGB_565, false) ?: scaled
        }
    }
}
