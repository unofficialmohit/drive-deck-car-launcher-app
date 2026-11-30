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

    /** Starts playback if the attached session already has a track or paused stream ready. */
    fun startStreamingIfReady(): Boolean {
        if (isPlaying) return true
        val compat = browserController
        if (compat != null) {
            val state = compat.playbackState?.state
            if (currentTrack != null ||
                state == PlaybackStateCompat.STATE_PAUSED ||
                state == PlaybackStateCompat.STATE_STOPPED
            ) {
                play()
                return true
            }
        }
        val sys = activeSysController
        if (sys != null) {
            val state = sys.playbackState?.state
            if (currentTrack != null ||
                state == PlaybackState.STATE_PAUSED ||
                state == PlaybackState.STATE_STOPPED
            ) {
                play()
                return true
            }
        }
        return false
    }

    fun playPause() {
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

    // ------------------------------------------------------------------ BT connection state

    private val btReceiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context?, intent: Intent?) {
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
                    refreshConnectionState()
                    refreshSessionSources()
                }
            }
        }
    }

    private val profileListener = object : BluetoothProfile.ServiceListener {
        override fun onServiceConnected(profile: Int, proxy: BluetoothProfile) {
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
                    avrcpState == BluetoothProfile.STATE_CONNECTED ||
                    activeSysController != null ||
                    browserController != null
            }
        } catch (_: SecurityException) {
        }
        updateConnection(connected, name)
    }

    private fun updateConnection(connected: Boolean, name: String?) {
        val changed = connected != isConnected || name != deviceName
        isConnected = connected
        deviceName = name
        if (!connected && activeSysController == null && browserController == null) {
            clearTrackState()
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
        val candidates = controllers.filter { it.packageName != context.packageName }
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
            if (chosen != null) {
                val wasPlaying = isPlaying
                applySysMetadata(chosen.metadata, chosen.queue, chosen.playbackState)
                applySysPlaybackState(chosen.playbackState)
                if (!wasPlaying && isPlaying) onPlaybackStarted()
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
            if (!isConnected && isBluetoothPackage(chosen.packageName)) isConnected = true
            if (!wasPlaying && isPlaying) onPlaybackStarted()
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
            if (!wasPlaying && isPlaying) onPlaybackStarted()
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
    internal fun attachBrowserController(controller: MediaControllerCompat) {
        browserController?.let { try { it.unregisterCallback(compatCallback) } catch (_: Exception) {} }
        browserController = controller
        controller.registerCallback(compatCallback)
        applyCompatMetadata(controller.metadata, controller.queue, controller.playbackState)
        val wasPlaying = isPlaying
        applyCompatPlaybackState(controller.playbackState)
        if (!isConnected) isConnected = true
        if (!wasPlaying && isPlaying) onPlaybackStarted()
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
            if (!wasPlaying && isPlaying) onPlaybackStarted()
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
    ) {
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
        if (title.isBlank() && artist.isBlank()) {
            currentTrack = null
            currentArt = null
            return
        }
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

    private fun applySysPlaybackState(state: PlaybackState?) {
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
