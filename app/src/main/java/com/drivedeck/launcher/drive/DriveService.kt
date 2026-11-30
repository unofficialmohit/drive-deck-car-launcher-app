package com.drivedeck.launcher.drive

import android.Manifest
import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.database.ContentObserver
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Binder
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.provider.MediaStore
import android.support.v4.media.session.PlaybackStateCompat
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.media.session.MediaButtonReceiver
import com.drivedeck.launcher.MainActivity
import com.drivedeck.launcher.R
import com.drivedeck.launcher.music.BluetoothMusicController
import com.drivedeck.launcher.music.LibraryState
import com.drivedeck.launcher.music.MusicController
import com.drivedeck.launcher.music.MusicControls
import com.drivedeck.launcher.music.MusicLibrary
import com.drivedeck.launcher.settings.SettingsRepository
import com.drivedeck.launcher.volume.SpeedVolume
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * The ONE foreground service: GPS speed, music and speed-based volume.
 *
 * Holds no Activity or View references. The UI binds and receives a
 * [DriveBinder] exposing read-only flows plus [MusicControls].
 */
class DriveService : Service() {

    class DriveBinder(
        val state: StateFlow<DriveState>,
        val library: StateFlow<LibraryState>,
        val controls: MusicControls,
    ) : Binder()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val mutableState = MutableStateFlow(DriveState())
    private val mutableLibrary = MutableStateFlow(LibraryState())
    private val estimator = SpeedEstimator()

    private lateinit var locationManager: LocationManager
    private lateinit var music: MusicController
    private lateinit var btMusic: BluetoothMusicController
    private lateinit var speedVolume: SpeedVolume
    private lateinit var settings: SettingsRepository
    private lateinit var binder: DriveBinder

    private var audioSource = AudioSource.LOCAL
    private var listening = false
    private var screenOn = true
    private var ticker: Job? = null
    private var scanJob: Job? = null
    private var tickCount = 0

    // Last values shown in the notification, so it is rebuilt only on real changes.
    private var notifiedTrackId = Long.MIN_VALUE
    private var notifiedPlaying = false

    // ------------------------------------------------------------------ lifecycle

    override fun onCreate() {
        super.onCreate()
        locationManager = getSystemService(Context.LOCATION_SERVICE) as LocationManager
        music = MusicController(this) { onMusicChanged() }
        btMusic = BluetoothMusicController(
            context = this,
            onChanged = { onBluetoothChanged() },
            onPlaybackStarted = { onBluetoothPlaybackStarted() },
        ).apply {
            onBeforeMediaKeyDispatch = { music.setRedirectActive(true) }
        }
        music.transportRedirect = object : MusicController.TransportRedirect {
            override val active get() = audioSource == AudioSource.BLUETOOTH
            override fun play() = btMusic.play()
            override fun pause() = btMusic.pause()
            override fun next() = btMusic.next()
            override fun previous() = btMusic.previous()
            override fun seekTo(ms: Long) = btMusic.seekTo(ms)
        }
        speedVolume = SpeedVolume(this)
        settings = SettingsRepository.get(this)
        // Turning the feature off must restore the base volume right away,
        // and turning it on must start the heartbeat. Bluetooth music follows its switch.
        scope.launch {
            settings.settings.collect {
                applyBluetoothSetting(it.bluetoothMusic)
                updateVolume()
                ensureTicker()
            }
        }
        binder = DriveBinder(mutableState.asStateFlow(), mutableLibrary.asStateFlow(), controls)
        createChannel()
        ContextCompat.registerReceiver(
            this, screenReceiver,
            IntentFilter().apply {
                addAction(Intent.ACTION_SCREEN_OFF)
                addAction(Intent.ACTION_SCREEN_ON)
                addAction(Intent.ACTION_SHUTDOWN)
            },
            ContextCompat.RECEIVER_NOT_EXPORTED, // system broadcasts still arrive
        )
    }

    /**
     * Screen off (on most head units = ignition off / sleep): stop GPS and
     * slow the heartbeat to one tick per 10 s (only to save the music
     * position). Screen on: everything resumes.
     */
    private val screenReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                Intent.ACTION_SCREEN_OFF -> {
                    screenOn = false
                    music.onScreenOff()
                    stopGps()
                    publish()
                }
                Intent.ACTION_SCREEN_ON -> {
                    screenOn = true
                    startGps()
                    music.onScreenOn()
                    ensureTicker()
                }
                // Clean power-off: keep the exact resume point.
                Intent.ACTION_SHUTDOWN -> music.saveProgress()
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (!goForeground()) {
            stopSelf()
            return START_NOT_STICKY
        }
        // Steering-wheel / Bluetooth media keys arrive here via MediaButtonReceiver.
        MediaButtonReceiver.handleIntent(music.session, intent)
        if (btEnabled) btMusic.refresh()
        startGps()
        if (mutableLibrary.value.tracks.isEmpty()) scanLibrary()
        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder = binder

    override fun onDestroy() {
        try {
            unregisterReceiver(screenReceiver)
        } catch (e: IllegalArgumentException) {
            // not registered
        }
        stopGps()
        ticker?.cancel()
        try {
            contentResolver.unregisterContentObserver(mediaObserver)
        } catch (e: Exception) {
            // not registered
        }
        music.release()
        btMusic.release()
        scope.cancel()
        super.onDestroy()
    }

    // ------------------------------------------------------------------ music

    private val controls = object : MusicControls {
        override fun playPause() {
            resumeBtOnReady = false
            if (audioSource == AudioSource.BLUETOOTH) {
                btPausedBySwitch = false
                btMusic.playPause()
            } else {
                music.playPause()
            }
        }

        override fun next() =
            if (audioSource == AudioSource.BLUETOOTH) btMusic.next() else music.next()

        override fun previous() =
            if (audioSource == AudioSource.BLUETOOTH) btMusic.previous() else music.previous()

        override fun seekTo(ms: Long) =
            if (audioSource == AudioSource.BLUETOOTH) btMusic.seekTo(ms) else music.seekTo(ms)

        override fun playTrack(id: Long) {
            if (audioSource != AudioSource.LOCAL) {
                switchAudioSource(AudioSource.LOCAL, autoResumeBt = false)
            }
            music.playTrack(id)
        }

        override fun toggleShuffle() = music.toggleShuffle()
        override fun cycleRepeat() = music.cycleRepeat()
        override fun rescan() = scanLibrary()

        override fun setAudioSource(source: AudioSource) {
            if (source == AudioSource.BLUETOOTH && !btEnabled) return
            if (source == audioSource) {
                if (source == AudioSource.BLUETOOTH) {
                    btMusic.refresh()
                    tryStartBluetoothStreaming()
                }
                return
            }
            switchAudioSource(source, autoResumeBt = source == AudioSource.BLUETOOTH)
            onMusicChanged()
        }

        override fun bluetoothArt() = btMusic.currentArt
    }

    /** Rescans when MediaStore changes (e.g. a USB stick with music is inserted). */
    private val mediaObserver = object : ContentObserver(Handler(Looper.getMainLooper())) {
        override fun onChange(selfChange: Boolean) {
            scanLibrary(delayMs = RESCAN_DEBOUNCE_MS)
        }
    }
    private var observerRegistered = false

    private fun scanLibrary(delayMs: Long = 0L) {
        if (!MusicLibrary.hasPermission(this)) {
            mutableLibrary.value = LibraryState(LibraryState.Status.NO_PERMISSION)
            return
        }
        if (!observerRegistered) {
            contentResolver.registerContentObserver(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, true, mediaObserver)
            observerRegistered = true
        }
        scanJob?.cancel()
        scanJob = scope.launch {
            if (delayMs > 0) delay(delayMs)
            if (mutableLibrary.value.tracks.isEmpty()) {
                mutableLibrary.value = LibraryState(LibraryState.Status.SCANNING)
            }
            val tracks = withContext(Dispatchers.IO) { MusicLibrary.scan(applicationContext) }
            mutableLibrary.value = LibraryState(LibraryState.Status.READY, tracks)
            music.setLibrary(tracks)
        }
    }

    private var btEnabled = false
    private var btWasConnected = false
    private var btPausedBySwitch = false
    private var resumeBtOnReady = false

    /** Settings → Bluetooth music: start/stop listening to phones entirely. */
    private fun applyBluetoothSetting(enabled: Boolean) {
        if (enabled == btEnabled) return
        btEnabled = enabled
        if (enabled) {
            btMusic.start()
        } else {
            btMusic.release()
            btWasConnected = false
            btPausedBySwitch = false
            resumeBtOnReady = false
            btMusic.btSourceSelected = false
            if (audioSource == AudioSource.BLUETOOTH) {
                audioSource = AudioSource.LOCAL
                music.setRedirectActive(false)
            }
        }
        onMusicChanged()
    }

    private fun switchAudioSource(source: AudioSource, autoResumeBt: Boolean, refreshBt: Boolean = true) {
        audioSource = source
        btMusic.btSourceSelected = source == AudioSource.BLUETOOTH
        if (source == AudioSource.BLUETOOTH) {
            music.pause()
            music.setRedirectActive(true)
            if (refreshBt) btMusic.refresh()
            if (autoResumeBt) {
                tryStartBluetoothStreaming()
            } else {
                resumeBtOnReady = false
            }
        } else {
            resumeBtOnReady = false
            btPausedBySwitch = btMusic.isPlaying
            btMusic.pause()
            music.setRedirectActive(false)
        }
    }

    private fun tryStartBluetoothStreaming() {
        if (btMusic.isPlaying) {
            btPausedBySwitch = false
            resumeBtOnReady = false
            return
        }
        when {
            btMusic.startStreamingIfReady() -> {
                btPausedBySwitch = false
                resumeBtOnReady = false
            }
            btPausedBySwitch -> {
                btMusic.play()
                btPausedBySwitch = false
                resumeBtOnReady = false
            }
            else -> resumeBtOnReady = true
        }
    }

    private fun onBluetoothPlaybackStarted() {
        if (!btEnabled) return
        btPausedBySwitch = false
        resumeBtOnReady = false
        if (audioSource != AudioSource.BLUETOOTH) {
            audioSource = AudioSource.BLUETOOTH
            btMusic.btSourceSelected = true
            music.pause()
            music.setRedirectActive(true)
        }
        onMusicChanged()
    }

    private fun onBluetoothChanged() {
        if (!btEnabled) return
        val wasConnected = btWasConnected
        val connected = btMusic.isConnected || btMusic.hasActiveSession()
        btWasConnected = connected
        if (!connected && wasConnected && audioSource == AudioSource.BLUETOOTH) {
            audioSource = AudioSource.LOCAL
            btMusic.btSourceSelected = false
            btPausedBySwitch = false
            resumeBtOnReady = false
            music.setRedirectActive(false)
        } else if (connected && !wasConnected && audioSource == AudioSource.LOCAL && !music.isPlaying) {
            // Phone just connected and nothing local is playing: show (and control) the phone's music.
            switchAudioSource(AudioSource.BLUETOOTH, autoResumeBt = false, refreshBt = false)
        } else if (audioSource == AudioSource.BLUETOOTH && resumeBtOnReady) {
            if (btMusic.isPlaying) {
                resumeBtOnReady = false
                btPausedBySwitch = false
            } else if (btMusic.startStreamingIfReady()) {
                resumeBtOnReady = false
                btPausedBySwitch = false
            }
        }
        onMusicChanged()
    }

    private fun activeTrack(): TrackInfo? =
        if (audioSource == AudioSource.BLUETOOTH) btMusic.currentTrack else music.current?.info()

    private fun activeIsPlaying(): Boolean =
        if (audioSource == AudioSource.BLUETOOTH) btMusic.isPlaying else music.isPlaying

    private fun onMusicChanged() {
        publish()
        ensureTicker()
        val id = activeTrack()?.id ?: Long.MIN_VALUE
        val playing = activeIsPlaying()
        if (id != notifiedTrackId || playing != notifiedPlaying) {
            notifiedTrackId = id
            notifiedPlaying = playing
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) ==
                PackageManager.PERMISSION_GRANTED || Build.VERSION.SDK_INT < 33
            ) {
                NotificationManagerCompat.from(this).notify(NOTIFICATION_ID, buildNotification())
            }
        }
    }

    // ------------------------------------------------------------------ GPS

    private fun hasLocationPermission(): Boolean =
        ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED

    // On API ≤ 28 every LocationListener method is abstract, so all four
    // must be implemented or the app crashes on Android 8 head units.
    private val gpsListener = object : LocationListener {
        override fun onLocationChanged(location: Location) = handleFix(location)

        override fun onProviderEnabled(provider: String) = publish()

        override fun onProviderDisabled(provider: String) {
            estimator.reset()
            publish()
        }

        @Deprecated("Deprecated in Java")
        override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) = Unit
    }

    @SuppressLint("MissingPermission") // checked in hasLocationPermission()
    private fun startGps() {
        if (listening || !screenOn) return
        if (!hasLocationPermission()) {
            publish()
            return
        }
        try {
            locationManager.requestLocationUpdates(
                LocationManager.GPS_PROVIDER, GPS_INTERVAL_MS, 0f, gpsListener, Looper.getMainLooper(),
            )
            listening = true
        } catch (e: IllegalArgumentException) {
            // Device has no GPS provider at all.
        } catch (e: SecurityException) {
            // Permission revoked between check and request.
        }
        ensureTicker()
        publish()
    }

    private fun stopGps() {
        if (listening) locationManager.removeUpdates(gpsListener)
        listening = false
    }

    private fun handleFix(location: Location) {
        estimator.onFix(
            timeMs = location.elapsedRealtimeNanos / 1_000_000L,
            lat = location.latitude,
            lon = location.longitude,
            speedMps = if (location.hasSpeed()) location.speed else null,
            bearingDeg = if (location.hasBearing()) location.bearing else null,
            accuracyM = if (location.hasAccuracy()) location.accuracy else null,
        )
        publish()
    }

    private fun gpsEnabled(): Boolean =
        try {
            locationManager.isProviderEnabled(LocationManager.GPS_PROVIDER)
        } catch (e: Exception) {
            false
        }

    // ------------------------------------------------------------------ state

    /**
     * 1 s heartbeat while GPS listens, music plays or speed volume is on:
     * makes "--"/LOST appear when fixes stop, moves the seek bar, steps the
     * volume, and saves the music position every 10 s. Stops when idle.
     */
    private fun ensureTicker() {
        if (ticker?.isActive == true) return
        if (!tickerNeeded()) return
        ticker = scope.launch {
            while (isActive && tickerNeeded()) {
                if (screenOn) {
                    delay(1_000L)
                    updateVolume()
                    publish()
                    if (music.isPlaying && ++tickCount % 10 == 0) music.saveProgress()
                } else {
                    // Nobody is looking: only keep the resume position fresh.
                    delay(10_000L)
                    music.saveProgress()
                }
            }
        }
    }

    private fun tickerNeeded() =
        activeIsPlaying() || (screenOn && (listening || settings.current.speedVolume))

    private fun updateVolume() {
        val speed = estimator.speedKmh(SystemClock.elapsedRealtime())
        if (speedVolume.update(speed, settings.current)) publish()
    }

    private fun publish() {
        val now = SystemClock.elapsedRealtime()
        val status = when {
            !hasLocationPermission() -> GpsStatus.NO_PERMISSION
            !gpsEnabled() -> GpsStatus.DISABLED
            else -> estimator.status(now)
        }
        val isBt = audioSource == AudioSource.BLUETOOTH
        // StateFlow drops equal values, so an unchanged state costs nothing.
        mutableState.value = DriveState(
            speedKmh = estimator.speedKmh(now),
            speedHeld = estimator.isHeld(now),
            bearing = estimator.bearing(now),
            gpsStatus = status,
            accuracy = estimator.accuracy(now),
            latitude = estimator.latitude,
            longitude = estimator.longitude,
            track = activeTrack(),
            isPlaying = activeIsPlaying(),
            positionMs = if (isBt) btMusic.positionMs() else music.positionMs(),
            durationMs = if (isBt) btMusic.durationMs else music.durationMs(),
            shuffle = music.shuffle,
            repeat = music.repeat,
            volumeBoost = if (settings.current.speedVolume) speedVolume.boost else 0,
            audioSource = audioSource,
            btEnabled = btEnabled,
            btConnected = btMusic.isConnected,
            btDeviceName = btMusic.deviceName,
            btHasPermission = btMusic.hasBluetoothPermission(),
            btNeedsNotificationAccess = btMusic.isConnected &&
                !btMusic.hasLiveMediaData() &&
                !btMusic.hasNotificationAccess(),
        )
    }

    // ------------------------------------------------------------------ foreground

    private fun goForeground(): Boolean {
        var type = 0
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            type = ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK
            // Android 14+ refuses the location type without the permission.
            if (hasLocationPermission()) type = type or ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION
        }
        // Always call startForeground: every startForegroundService() (ours or
        // MediaButtonReceiver's) must be answered, even when already foreground.
        return try {
            ServiceCompat.startForeground(this, NOTIFICATION_ID, buildNotification(), type)
            true
        } catch (e: Exception) {
            false
        }
    }

    private fun createChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val channel = NotificationChannel(
            CHANNEL_ID, getString(R.string.notif_channel), NotificationManager.IMPORTANCE_LOW,
        ).apply {
            setShowBadge(false)
            enableVibration(false)
            setSound(null, null)
        }
        (getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager)
            .createNotificationChannel(channel)
    }

    private fun buildNotification(): Notification {
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val builder = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_drive)
            .setOngoing(true)
            .setShowWhen(false)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setContentIntent(open)

        val track = activeTrack()
        if (track == null) {
            return builder
                .setContentTitle(getString(R.string.app_name))
                .setContentText(getString(R.string.notif_text))
                .setCategory(NotificationCompat.CATEGORY_SERVICE)
                .build()
        }

        val playing = activeIsPlaying()
        return builder
            .setContentTitle(track.title)
            .setContentText(track.artist)
            .setCategory(NotificationCompat.CATEGORY_TRANSPORT)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .addAction(R.drawable.ic_prev, getString(R.string.player_prev), mediaAction(PlaybackStateCompat.ACTION_SKIP_TO_PREVIOUS))
            .addAction(
                if (playing) R.drawable.ic_pause else R.drawable.ic_play,
                getString(R.string.player_play),
                mediaAction(PlaybackStateCompat.ACTION_PLAY_PAUSE),
            )
            .addAction(R.drawable.ic_next, getString(R.string.player_next), mediaAction(PlaybackStateCompat.ACTION_SKIP_TO_NEXT))
            .setStyle(
                androidx.media.app.NotificationCompat.MediaStyle()
                    .setMediaSession(music.session.sessionToken)
                    .setShowActionsInCompactView(0, 1, 2),
            )
            .build()
    }

    private fun mediaAction(action: Long): PendingIntent =
        MediaButtonReceiver.buildMediaButtonPendingIntent(this, action)

    companion object {
        private const val CHANNEL_ID = "drive"
        private const val NOTIFICATION_ID = 1
        private const val GPS_INTERVAL_MS = 1_000L
        private const val RESCAN_DEBOUNCE_MS = 3_000L

        /** Starts (or refreshes) the service. Call while the UI is visible. */
        fun start(context: Context) {
            ContextCompat.startForegroundService(context, Intent(context, DriveService::class.java))
        }
    }
}
