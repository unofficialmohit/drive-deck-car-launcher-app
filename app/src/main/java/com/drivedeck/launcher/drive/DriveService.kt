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
import com.drivedeck.plugin.api.OnlineSource
import com.drivedeck.plugin.api.OnlineTrack
import com.drivedeck.launcher.music.MusicLibrary
import com.drivedeck.launcher.music.MusicSort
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
    private val tripRecorder = TripRecorder()

    private lateinit var locationManager: LocationManager
    private lateinit var music: MusicController
    private lateinit var btMusic: BluetoothMusicController
    private lateinit var speedVolume: SpeedVolume
    private lateinit var settings: SettingsRepository
    private lateinit var binder: DriveBinder

    private var audioSource = AudioSource.LOCAL
    private var localSelected = false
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
        TripStore.init(this)
        locationManager = getSystemService(Context.LOCATION_SERVICE) as LocationManager
        music = MusicController(this) { onMusicChanged() }
        btMusic = BluetoothMusicController(
            context = this,
            onChanged = { onBluetoothChanged() },
            onPlaybackStarted = { onBluetoothPlaybackStarted() },
        ).apply {
            onBeforeMediaKeyDispatch = { music.setRedirectActive(true) }
            onStreamingStarted = { onPhoneStreamingStarted() }
        }
        btMusic.isLocalPlaying = { music.isActivePlayback }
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
        currentSort = settings.current.musicSort
        // Turning the feature off must restore the base volume right away,
        // and turning it on must start the heartbeat. Bluetooth music follows its switch.
        scope.launch {
            settings.settings.collect {
                applyBluetoothSetting(it.bluetoothMusic)
                applySortSetting(it.musicSort)
                updateVolume()
                ensureTicker()
            }
        }
        binder = DriveBinder(mutableState.asStateFlow(), mutableLibrary.asStateFlow(), controls)
        createChannel()
        if (com.drivedeck.launcher.BuildConfig.DEBUG) {
            ContextCompat.registerReceiver(
                this, debugSpeedReceiver, IntentFilter("com.drivedeck.debug.SPEED"), ContextCompat.RECEIVER_EXPORTED,
            )
        }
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
                    tripRecorder.reset()
                    sinkHandler.removeCallbacksAndMessages(null)
        TripStore.flush(SystemClock.elapsedRealtime())
                    publish()
                }
                Intent.ACTION_SCREEN_ON -> {
                    screenOn = true
                    startGps()
                    music.onScreenOn()
                    ensureTicker()
                }
                // Clean power-off: keep the exact resume point.
                Intent.ACTION_SHUTDOWN -> {
                    music.saveProgress()
                    TripStore.flush(SystemClock.elapsedRealtime())
                }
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
        // Rescan if the library is empty or a USB stick / SD card appeared or went away.
        val roots = MusicLibrary.rootsSignature()
        if (mutableLibrary.value.tracks.isEmpty() || roots != scannedRoots) scanLibrary()
        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder = binder

    override fun onDestroy() {
        TripStore.flush(SystemClock.elapsedRealtime())
        try {
            unregisterReceiver(screenReceiver)
        } catch (e: IllegalArgumentException) {
            // not registered
        }
        if (storageReceiverRegistered) runCatching { unregisterReceiver(storageReceiver) }
        stopGps()
        ticker?.cancel()
        try {
            contentResolver.unregisterContentObserver(mediaObserver)
        } catch (e: Exception) {
            // not registered
        }
        music.release()
        speedVolume.release()
        btMusic.release()
        scope.cancel()
        super.onDestroy()
    }

    // ------------------------------------------------------------------ music

    private val controls = object : MusicControls {
        override fun playPause() {
            if (audioSource == AudioSource.BLUETOOTH) {
                btMusic.playPause()
            } else {
                localSelected = true
                music.playPause()
            }
        }

        override fun next() =
            if (audioSource == AudioSource.BLUETOOTH) btMusic.next() else {
                localSelected = true
                music.next()
            }

        override fun previous() =
            if (audioSource == AudioSource.BLUETOOTH) btMusic.previous() else {
                localSelected = true
                music.previous()
            }

        override fun seekTo(ms: Long) =
            if (audioSource == AudioSource.BLUETOOTH) btMusic.seekTo(ms) else music.seekTo(ms)

        override fun seekBy(deltaMs: Long) {
            if (audioSource == AudioSource.BLUETOOTH) return // no position over AVRCP on this unit
            val dur = music.durationMs()
            if (dur <= 0) return
            music.seekTo((music.positionMs() + deltaMs).coerceIn(0, dur - 1000))
        }

        override fun positionMs(): Long =
            if (audioSource == AudioSource.BLUETOOTH) btMusic.positionMs() else music.positionMs()

        override fun playTrack(id: Long) {
            localSelected = true
            switchAudioSource(AudioSource.LOCAL, resumeLocal = false)
            music.playTrack(id)
        }

        override fun toggleShuffle() = music.toggleShuffle()
        override fun cycleRepeat() = music.cycleRepeat()
        override fun rescan() = scanLibrary()

        override fun setAudioSource(source: AudioSource) {
            if (source == AudioSource.BLUETOOTH && !btEnabled) return
            localSelected = source == AudioSource.LOCAL
            if (source == AudioSource.LOCAL && music.isOnline) {
                // Local tab: back to the library; the online queue waits for the Online tab.
                val play = if (audioSource == AudioSource.LOCAL) music.isActivePlayback else resumeLocalOnReturn
                switchAudioSource(AudioSource.LOCAL, resumeLocal = false)
                music.selectLibrary(play)
                onMusicChanged()
                return
            }
            if (source == audioSource) {
                if (source == AudioSource.BLUETOOTH) btMusic.refresh()
                return
            }
            switchAudioSource(source)
            onMusicChanged()
        }

        override fun bluetoothArt() = btMusic.currentArt

        override fun playOnline(queue: List<OnlineTrack>, start: Int, source: OnlineSource) {
            localSelected = true
            switchAudioSource(AudioSource.LOCAL, resumeLocal = false)
            music.playOnline(queue, start, source)
        }

        override fun addToOnlineQueue(tracks: List<OnlineTrack>, playNext: Boolean) = music.addToOnlineQueue(tracks, playNext)
        override fun onlineQueue() = music.onlineQueue()
        override fun onlineIndex() = music.onlineIndex()
        override fun playOnlineAt(index: Int) {
            localSelected = true
            switchAudioSource(AudioSource.LOCAL, resumeLocal = false)
            music.playOnlineAt(index)
        }
        override fun removeFromOnlineQueue(index: Int) = music.removeFromOnlineQueue(index)
        override fun onlineTrack() = music.onlineTrack()
        override fun onlineSource() = music.onlineSource()
        override fun stopOnline() = music.stopOnline()
        override fun selectOnline(): Boolean {
            if (!music.hasOnlineQueue) return false
            // Keep the sound going if something was playing (Bluetooth: the phone isn't told).
            val play = if (audioSource == AudioSource.LOCAL) music.isActivePlayback else activeIsPlaying() || resumeLocalOnReturn
            localSelected = true
            switchAudioSource(AudioSource.LOCAL, resumeLocal = false)
            music.selectOnline(play)
            onMusicChanged()
            return true
        }

        override fun setPluginAudio(active: Boolean) {
            if (pluginAudio == active) return
            pluginAudio = active
            if (active) music.pause() else pluginMedia = null // its player closed
            music.setPluginTransport(if (active) pluginMedia else null)
            applySinkOutput()
        }

        override fun setPluginMedia(controls: com.drivedeck.plugin.api.PluginMediaControls?) {
            pluginMedia = controls
            // Media buttons go to the plugin only while its sound is on.
            music.setPluginTransport(if (pluginAudio) controls else null)
        }
    }

    /** Rescans when MediaStore changes (e.g. a USB stick with music is inserted). */
    private val mediaObserver = object : ContentObserver(Handler(Looper.getMainLooper())) {
        override fun onChange(selfChange: Boolean) {
            scanLibrary(delayMs = RESCAN_DEBOUNCE_MS)
        }
    }
    private var observerRegistered = false

    private var scannedRoots: String? = null

    /** USB / SD inserted or removed (also when it is mounted outside MediaStore). */
    private val storageReceiver = object : android.content.BroadcastReceiver() {
        override fun onReceive(c: Context?, intent: Intent?) {
            scanLibrary(delayMs = RESCAN_DEBOUNCE_MS)
        }
    }
    private var storageReceiverRegistered = false

    private fun scanLibrary(delayMs: Long = 0L) {
        if (!MusicLibrary.hasPermission(this)) {
            mutableLibrary.value = LibraryState(LibraryState.Status.NO_PERMISSION)
            return
        }
        if (!storageReceiverRegistered) {
            // Android 14+ requires an export flag; mount events are system broadcasts.
            ContextCompat.registerReceiver(
                this, storageReceiver,
                IntentFilter().apply {
                    addAction(Intent.ACTION_MEDIA_MOUNTED)
                    addAction(Intent.ACTION_MEDIA_UNMOUNTED)
                    addAction(Intent.ACTION_MEDIA_REMOVED)
                    addAction(Intent.ACTION_MEDIA_EJECT)
                    addAction(Intent.ACTION_MEDIA_SCANNER_FINISHED)
                    addDataScheme("file")
                },
                ContextCompat.RECEIVER_NOT_EXPORTED,
            )
            storageReceiverRegistered = true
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
            val tracks = withContext(Dispatchers.IO) {
                scannedRoots = MusicLibrary.rootsSignature()
                MusicLibrary.scan(applicationContext, currentSort)
            }
            mutableLibrary.value = LibraryState(LibraryState.Status.READY, tracks)
            music.setLibrary(tracks)
        }
    }

    private var currentSort: MusicSort = MusicSort.DATE_MODIFIED

    private fun applySortSetting(sort: MusicSort) {
        if (sort == currentSort) return
        currentSort = sort
        val cur = mutableLibrary.value
        if (cur.status == LibraryState.Status.READY && cur.tracks.isNotEmpty()) {
            val sorted = MusicLibrary.sort(cur.tracks, sort)
            mutableLibrary.value = cur.copy(tracks = sorted)
            music.setLibrary(sorted)
        }
    }

    private var btEnabled = false
    private var btWasConnected = false

    /** Local music was playing when you switched to Bluetooth: it carries on when you come back. */
    private var resumeLocalOnReturn = false

    /** Settings → Bluetooth music: start/stop listening to phones entirely. */
    private fun applyBluetoothSetting(enabled: Boolean) {
        if (enabled == btEnabled) return
        btEnabled = enabled
        if (enabled) {
            btMusic.start()
            applySinkOutput()
        } else {
            sinkHandler.removeCallbacksAndMessages(null)
            btMusic.release()
            btWasConnected = false
            btMusic.btSourceSelected = false
            if (audioSource == AudioSource.BLUETOOTH) {
                audioSource = AudioSource.LOCAL
                music.setRedirectActive(false)
            }
        }
        onMusicChanged()
    }

    /*
     * Audio source rules. The phone only ever gets a command from a button you
     * press (play/pause, next, previous, seek). Switching source, connecting,
     * or the phone starting/stopping by itself sends it nothing.
     *
     *  Bluetooth: local music stops and whatever the phone sends is heard; a
     *             silent phone stays silent until you press play.
     *  Local:     the phone is left as it is; local music carries on if it was
     *             playing when you switched to Bluetooth.
     */
    private fun switchAudioSource(source: AudioSource, resumeLocal: Boolean = true) {
        if (source == audioSource) return
        audioSource = source
        btMusic.btSourceSelected = source == AudioSource.BLUETOOTH
        if (source == AudioSource.BLUETOOTH) {
            resumeLocalOnReturn = music.isActivePlayback
            music.pause()
            music.setRedirectActive(true)
            btMusic.refresh()
            applySinkOutput() // the unit plays whatever the phone is sending
        } else {
            applySinkOutput() // the unit stops reading the phone's stream; the phone isn't told
            music.setRedirectActive(false)
            if (resumeLocal && resumeLocalOnReturn) music.play()
            resumeLocalOnReturn = false
        }
    }

    private val sinkHandler = Handler(Looper.getMainLooper())
    private val reapplySink = Runnable { applySinkOutput() }

    /** Phone audio is heard exactly while the Bluetooth source is selected. */
    private fun applySinkOutput() {
        if (!btEnabled) return
        // A plugin's video is playing: keep the phone's stream silent on the unit (the phone isn't told).
        btMusic.setSinkOutput(audioSource == AudioSource.BLUETOOTH && !pluginAudio)
    }

    /** A plugin plays its own sound (video). */
    private var pluginAudio = false
    /** That plugin's transport (API 7.4), if it gave one: car media buttons go there. */
    private var pluginMedia: com.drivedeck.plugin.api.PluginMediaControls? = null

    /**
     * A new stream from the phone: the unit's Bluetooth stack starts playing it
     * by itself. On Local, switch that straight off again (and once more a
     * moment later, after the stack has settled).
     */
    private fun onPhoneStreamingStarted() {
        if (!btEnabled || audioSource == AudioSource.BLUETOOTH && !pluginAudio) return
        applySinkOutput()
        sinkHandler.removeCallbacks(reapplySink)
        sinkHandler.postDelayed(reapplySink, 400L)
    }

    /** The phone started playing (its own play button, or ours). Only follows it on screen when local isn't in use. */
    private fun onBluetoothPlaybackStarted() {
        if (!btEnabled) return
        if (audioSource != AudioSource.BLUETOOTH && !music.isActivePlayback && !localSelected) {
            switchAudioSource(AudioSource.BLUETOOTH)
        }
        onMusicChanged()
    }

    private fun onBluetoothChanged() {
        if (!btEnabled) return
        val wasConnected = btWasConnected
        val connected = btMusic.isConnected
        btWasConnected = connected
        if (connected && !wasConnected) {
            // Topway's own service resets the unit's playback on every connect: set ours again after it.
            sinkHandler.removeCallbacks(reapplySink)
            sinkHandler.postDelayed(reapplySink, 1_500L)
        }
        if (!connected && wasConnected && audioSource == AudioSource.BLUETOOTH) {
            // Phone gone: back to local, without starting anything.
            switchAudioSource(AudioSource.LOCAL, resumeLocal = false)
        } else if (connected && !wasConnected && audioSource == AudioSource.LOCAL && !music.isActivePlayback && !localSelected) {
            // Phone just connected and nothing local is in use: show (and control) the phone.
            switchAudioSource(AudioSource.BLUETOOTH)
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
        // Trip statistics use the true GPS speed (no speedometer correction).
        val t = location.elapsedRealtimeNanos / 1_000_000L
        tripRecorder.onFix(t, estimator.speedKmh(t), if (location.hasAccuracy()) location.accuracy else null)
            ?.let { TripStore.record(it, SystemClock.elapsedRealtime()) }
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

    /** Debug builds only: fake speed injected over adb (see debugSpeedReceiver). */
    private var debugSpeedKmh: Float? = null

    private val debugSpeedReceiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context?, intent: Intent?) {
            intent ?: return
            if (intent.hasExtra("enable")) {
                val on = intent.getBooleanExtra("enable", false)
                settings.update { it.copy(speedVolume = on) }
            }
            debugSpeedKmh = if (intent.hasExtra("kmh")) intent.getFloatExtra("kmh", 0f).takeIf { it >= 0f } else debugSpeedKmh
            android.util.Log.d("DriveDeckVol", "debug speed=$debugSpeedKmh enabled=${settings.current.speedVolume}")
            ensureTicker()
        }
    }

    private fun updateVolume() {
        val speed = debugSpeedKmh?.let(::matchSpeedometer) ?: correctedSpeed(SystemClock.elapsedRealtime())
        // Software boost targets (used when the firmware pins STREAM_MUSIC):
        // our own player, and the head unit's Bluetooth-music session if it publishes one.
        speedVolume.sessions = buildSet {
            music.audioSessionId.takeIf { it > 0 }?.let(::add)
            vendorBtAudioSession()?.let(::add)
        }
        if (speedVolume.update(speed, settings.current)) publish()
    }

    /** GPS speed scaled to match the car's speedometer (Settings → Speedometer match). */
    private fun correctedSpeed(now: Long): Float? = estimator.speedKmh(now)?.let(::matchSpeedometer)

    private fun matchSpeedometer(kmh: Float): Float = kmh * (1f + settings.current.speedCorrection / 100f)

    /** Topway units publish the Bluetooth-music audio session (their EQ uses it). */
    private fun vendorBtAudioSession(): Int? = try {
        val get = Class.forName("android.os.SystemProperties").getMethod("get", String::class.java, String::class.java)
        (get.invoke(null, "sys.tw.audioSession.btmusicid", "") as String).toIntOrNull()?.takeIf { it > 0 }
    } catch (e: Throwable) {
        null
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
            speedKmh = debugSpeedKmh?.let(::matchSpeedometer) ?: correctedSpeed(now), // debug: mock = GPS speed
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
            onlineRevision = music.onlineRevision,
            onlineActive = !isBt && music.isOnline,
            hasOnlineQueue = music.hasOnlineQueue,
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
        /** Give the Bluetooth stack a moment to start the phone's audio on its own. */

        /** Starts (or refreshes) the service. Call while the UI is visible. */
        fun start(context: Context) {
            ContextCompat.startForegroundService(context, Intent(context, DriveService::class.java))
        }
    }
}
