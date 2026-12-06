package com.drivedeck.launcher

import com.drivedeck.launcher.ui.Palette
import com.drivedeck.launcher.ui.AppTheme
import com.drivedeck.launcher.ui.Themes
import com.drivedeck.launcher.ui.ThemeInflater
import com.drivedeck.launcher.ui.HoldSeek
import android.animation.ArgbEvaluator
import android.animation.ValueAnimator
import android.app.Activity
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.res.ColorStateList
import android.os.Bundle
import android.os.IBinder
import android.os.SystemClock
import android.provider.Settings as SystemSettings
import android.view.View
import android.view.ViewStub
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.TextClock
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.drivedeck.launcher.accent.AccentEngine
import com.drivedeck.launcher.drive.AudioSource
import com.drivedeck.launcher.drive.DriveService
import com.drivedeck.launcher.drive.DriveState
import com.drivedeck.launcher.drive.GpsStatus
import com.drivedeck.launcher.drive.SpeedEstimator
import com.drivedeck.launcher.drive.TrackInfo
import com.drivedeck.launcher.music.LibraryState
import com.drivedeck.launcher.music.Lyrics
import com.drivedeck.launcher.music.LyricsReader
import com.drivedeck.launcher.music.MusicControls
import com.drivedeck.launcher.music.Track
import com.drivedeck.launcher.maps.MapImport
import com.drivedeck.launcher.apps.IconCache
import com.drivedeck.launcher.map.MapEngine
import com.drivedeck.launcher.stage.AppsStage
import com.drivedeck.launcher.stage.FavouritesStage
import com.drivedeck.launcher.stage.TripsStage
import com.drivedeck.launcher.stage.HomeStage
import com.drivedeck.launcher.stage.MapStage
import com.drivedeck.launcher.stage.MusicStage
import com.drivedeck.launcher.stage.OfflineMapsStage
import com.drivedeck.launcher.settings.Settings
import com.drivedeck.launcher.settings.SettingsRepository
import com.drivedeck.launcher.settings.Units
import com.drivedeck.launcher.stage.SettingsStage
import com.drivedeck.launcher.stage.Stage
import com.drivedeck.launcher.stage.StageHost
import com.drivedeck.launcher.stage.StageId
import com.drivedeck.launcher.ui.DockTabView
import com.drivedeck.launcher.ui.Fonts
import com.drivedeck.launcher.ui.FullScreenOverlay
import com.drivedeck.launcher.ui.LyricsOverlay
import com.drivedeck.launcher.ui.Motion
import com.drivedeck.launcher.ui.PanelDrawable
import com.drivedeck.launcher.ui.RoadStripView
import com.drivedeck.launcher.ui.SpeedGaugeView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.withContext
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/**
 * The only Activity. Plain android.app.Activity (no AppCompat / Fragment
 * libraries) to keep the home screen's memory footprint small.
 */
class MainActivity : Activity() {

    private val scope = MainScope()

    private lateinit var stageHost: StageHost
    private lateinit var panelBackground: PanelDrawable
    private lateinit var tabs: Array<DockTabView>
    private lateinit var onboarding: Onboarding

    private lateinit var speedGauge: SpeedGaugeView
    private lateinit var fullScreen: FullScreenOverlay
    private lateinit var roadStrip: RoadStripView
    private lateinit var gpsDot: View
    private lateinit var gpsLabel: TextView
    private lateinit var headingLabel: TextView
    private lateinit var panelClock: TextClock

    private lateinit var settingsRepo: SettingsRepository
    private var settings = Settings()
    private var lastSpeedKmh: Float? = null

    // Accent engine state
    private val argb = ArgbEvaluator()
    private lateinit var palette: IntArray
    private var copper = 0
    private var accentNow = 0
    private var accentTarget = 0
    private var accentAnimator: ValueAnimator? = null
    private var lastAccentFrame = 0L

    // Last rendered values, so views are touched only when something changed.
    private var shownStatus: GpsStatus? = null
    private var shownAccuracy = -1
    private var shownHeading = Int.MIN_VALUE

    private lateinit var miniTitle: TextView
    private lateinit var miniPlay: ImageButton
    private lateinit var miniBoost: TextView
    private var shownBoost = 0
    private var shownMiniTrack: TrackInfo? = UNSET_TRACK
    private var shownMiniPlaying: Boolean? = null
    private var shownMiniPlayIcon = 0
    private var shownMiniHasTrack: Boolean? = null

    private var lastState = DriveState()
    private var lastLibrary = LibraryState()

    private var lyricsOverlay: LyricsOverlay? = null
    private var cachedLyricsTrackId: Long = Long.MIN_VALUE
    private var cachedLyrics: Lyrics? = null
    private var cachedLyricsWithPath = false
    private var lyricsJob: Job? = null

    private var bound = false
    private var collectJob: Job? = null
    private var serviceBinder: DriveService.DriveBinder? = null
    private var controls: MusicControls? = null

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            val binder = service as? DriveService.DriveBinder ?: return
            serviceBinder = binder
            controls = binder.controls
            collectJob?.cancel()
            collectJob = scope.launch {
                launch { binder.library.collect { onLibrary(it) } }
                binder.state.collect { render(it) }
            }
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            serviceBinder = null
            controls = null
            collectJob?.cancel()
            collectJob = null
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        // Theme first, so every view is inflated straight into the right colours.
        ThemeInflater.install(layoutInflater)
        computePalette(SettingsRepository.get(this).current)
        window.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(Palette.current.background))
        setContentView(R.layout.activity_main)
        Fonts.applyTo(findViewById(R.id.content))

        panelBackground = PanelDrawable(this)
        findViewById<View>(R.id.drive_panel).background = panelBackground

        speedGauge = findViewById(R.id.speed_gauge)
        fullScreen = FullScreenOverlay(findViewById(R.id.fullscreen_host))
        fullScreen.onChange = { updatePatternMotion() }
        speedGauge.contentDescription = getString(R.string.full_speed_open)
        speedGauge.setOnClickListener { openFullSpeed() }
        roadStrip = findViewById(R.id.road_strip)
        gpsDot = findViewById(R.id.gps_dot)
        gpsLabel = findViewById(R.id.gps_label)
        headingLabel = findViewById(R.id.heading)
        tripDistance = findViewById(R.id.trip_distance)
        tripTime = findViewById(R.id.trip_time)
        panelClock = findViewById(R.id.panel_clock)
        findViewById<View>(R.id.gps_row).setOnClickListener { onGpsRowTapped() }

        miniTitle = findViewById(R.id.mini_title)
        miniPlay = findViewById(R.id.mini_play)
        miniBoost = findViewById(R.id.mini_boost)
        miniPlay.setOnClickListener {
            // Nothing to play yet (empty local library / no permission): show the Music screen, which explains why.
            if (lastState.audioSource == AudioSource.LOCAL && lastState.track == null && lastLibrary.tracks.isEmpty()) {
                navigate(StageId.MUSIC, animate = true)
            } else {
                controls?.playPause()
            }
        }
        HoldSeek.attach(findViewById(R.id.mini_prev), -HoldSeek.STEP_MS, { controls?.previous() }) { controls?.seekBy(it) }
        HoldSeek.attach(findViewById(R.id.mini_next), HoldSeek.STEP_MS, { controls?.next() }) { controls?.seekBy(it) }

        // Order must match StageId.dockIndex.
        tabs = arrayOf(
            findViewById(R.id.tab_home),
            findViewById(R.id.tab_map),
            findViewById(R.id.tab_music),
            findViewById(R.id.tab_apps),
            findViewById(R.id.tab_settings),
        )
        val tabTargets = arrayOf(StageId.HOME, StageId.MAP, StageId.MUSIC, StageId.APPS, StageId.SETTINGS)
        tabs.forEachIndexed { i, tab ->
            tab.setOnClickListener {
                // The Settings tab always lands on the tile overview, even from inside a section.
                if (tabTargets[i] == StageId.SETTINGS) {
                    (stageHost.currentStage as? SettingsStage)?.back()
                    SettingsStage.openSection = 0
                }
                navigate(tabTargets[i], animate = true)
            }
        }

        stageHost = StageHost(findViewById<FrameLayout>(R.id.stage_host), ::createStage)

        copper = Palette.color(R.color.accent_copper)
        palette = intArrayOf(
            Palette.color(R.color.speed_jade),
            Palette.color(R.color.speed_glacier),
            Palette.color(R.color.speed_ember),
            Palette.color(R.color.speed_signal),
        )
        accentNow = copper
        accentTarget = copper
        applyAccent(copper)

        settingsRepo = SettingsRepository.get(this)
        applySettings(settingsRepo.current)
        scope.launch { settingsRepo.settings.collect { applySettings(it) } }
        com.drivedeck.launcher.drive.TripStore.init(this)
        scope.launch { com.drivedeck.launcher.drive.TripStore.revision.collect { renderTrip() } }

        val restored = savedInstanceState?.getString(KEY_STAGE)
            ?.let { name -> StageId.values().firstOrNull { it.name == name } }
        navigate(restored ?: StageId.HOME, animate = false)

        onboarding = Onboarding(this, findViewById<ViewStub>(R.id.onboarding_stub)) { connectService() }
        if (Onboarding.shouldShow(this)) onboarding.show()

        render(DriveState())
        enterImmersive()
    }

    private fun createStage(id: StageId): Stage = when (id) {
        StageId.HOME -> HomeStage(
            use24h = settings.use24h,
            navigate = { navigate(it, animate = true) },
            openMusic = { openMusic(AudioSource.LOCAL) },
            openBluetooth = { openMusic(AudioSource.BLUETOOTH) },
            openClock = { fullScreen.showClock(settings.use24h) },
            parentScope = scope,
            favourites = settings.favouriteApps,
            openApp = { com.drivedeck.launcher.apps.AppLauncher.open(this, it) },
            lastState = lastState,
            useMph = settings.useMph,
        )
        StageId.MAP -> MapStage(
            application, scope, { navigate(StageId.OFFLINE_MAPS, animate = true) }, accentNow, lastState,
            onFullscreen = ::setMapFullscreen,
        )
        StageId.MUSIC -> MusicStage(
            scope,
            { controls },
            { onboarding.show() },
            accentNow,
            lastState,
            lastLibrary,
            lyricsEnabled = settings.lyricsEnabled,
            hasLyrics = settings.lyricsEnabled && lastState.audioSource == AudioSource.LOCAL &&
                lastState.track?.id == cachedLyricsTrackId && cachedLyrics != null,
            onOpenLyrics = ::openLyrics,
        )
        StageId.APPS -> AppsStage(scope, accentNow)
        StageId.SETTINGS -> SettingsStage(
            settingsRepo, scope, { navigate(StageId.OFFLINE_MAPS, animate = true) }, { accentNow },
            openFavourites = { navigate(StageId.FAVOURITES, animate = true) },
            openTrips = { navigate(StageId.TRIPS, animate = true) },
        )
        StageId.TRIPS -> TripsStage(scope, settings.useMph, accentNow) { navigate(StageId.SETTINGS, animate = true) }
        StageId.FAVOURITES -> FavouritesStage(scope, settingsRepo, accentNow)
        StageId.OFFLINE_MAPS -> OfflineMapsStage(scope, settingsRepo, ::pickMapFile, accentNow)
    }

    // ------------------------------------------------------------------ full screen

    private fun openFullSpeed() {
        fullScreen.showSpeed()
        fullScreen.gauge?.apply {
            accent = accentNow
            unitLabel = getString(if (settings.useMph) R.string.unit_mph else R.string.unit_kmh)
            maxValue = if (settings.useMph) 120f else 180f
        }
        renderFullSpeed(lastState)
        renderTrip()
        if (overLimit) showLimitText(true)
    }

    private var tripDistance: TextView? = null
    private var tripTime: TextView? = null
    private var shownTripKey: String? = null

    /** Today's trip under the gauge (icon + value) and, labelled, on the full-screen speedometer. */
    private fun renderTrip(force: Boolean = false) {
        val today = com.drivedeck.launcher.drive.TripStore.today()
        val mph = settings.useMph
        val meters = today?.meters ?: 0.0
        val dist = com.drivedeck.launcher.drive.TripFormat.distance(meters, mph)
        val time = com.drivedeck.launcher.drive.TripFormat.duration(today?.drivingMs ?: 0L)
        val avg = com.drivedeck.launcher.drive.TripFormat.speed(
            com.drivedeck.launcher.drive.TripSummary.of(listOfNotNull(today)).avgKmh, mph,
        )
        val top = com.drivedeck.launcher.drive.TripFormat.speed(today?.maxKmh ?: 0f, mph)
        val full = fullScreen.speedView
        val key = "$dist|$time|$avg|$top|${full != null}"
        if (!force && key == shownTripKey) return
        shownTripKey = key
        tripDistance?.text = dist
        tripDistance?.contentDescription = getString(R.string.trip_distance_desc, dist)
        tripTime?.text = time
        tripTime?.contentDescription = getString(R.string.trip_time_desc, time)
        if (full != null) {
            fun stat(id: Int, icon: Int, label: Int, value: String) = full.findViewById<View>(id).apply {
                findViewById<android.widget.ImageView>(R.id.stat_icon).setImageResource(icon)
                findViewById<TextView>(R.id.stat_label).setText(label)
                findViewById<TextView>(R.id.stat_value).text = value
            }
            stat(R.id.full_stat_distance, R.drawable.ic_trips, R.string.trip_total_distance, dist)
            stat(R.id.full_stat_time, R.drawable.ic_timer, R.string.trip_driving_time, time)
            stat(R.id.full_stat_avg, R.drawable.ic_gauge, R.string.trip_avg_speed, avg)
            stat(R.id.full_stat_top, R.drawable.ic_peak, R.string.trip_top_speed, top)
        }
    }

    /** Mirrors the drive panel onto the full-screen gauge (same values, bigger). */
    private fun renderFullSpeed(state: DriveState) {
        if (fullScreen.kind != FullScreenOverlay.Kind.SPEED) return
        fullScreen.gauge?.apply {
            setSpeed(state.speedKmh?.let { Units.display(it, settings.useMph) })
            held = state.speedHeld
        }
        fullScreen.heading?.text = headingLabel.text
        fullScreen.gps?.text = gpsLabel.text
    }

    /** Home's Music / Bluetooth tiles: open the Music screen on that sub-tab. */
    private fun openMusic(source: AudioSource) {
        controls?.setAudioSource(source)
        serviceBinder?.state?.value?.let { lastState = it }
        navigate(StageId.MUSIC, animate = true)
    }

    // ------------------------------------------------------------------ full-screen map

    private var mapFullscreen = false

    /**
     * Full-screen map: hide the speed panel, the dock and the outer margins so
     * the live map fills the display. The MapStage itself stays (no reload).
     */
    private fun setMapFullscreen(on: Boolean) {
        if (on == mapFullscreen) return
        mapFullscreen = on
        val vis = if (on) View.GONE else View.VISIBLE
        for (id in intArrayOf(R.id.drive_panel, R.id.panel_gap, R.id.dock, R.id.dock_hairline)) {
            findViewById<View>(id).visibility = vis
        }
        val content = findViewById<View>(R.id.content)
        val g = if (on) 0 else resources.getDimensionPixelSize(R.dimen.gutter)
        content.setPadding(g, g, g, g)
        (stageHost.currentStage as? MapStage)?.setFullscreen(on)
    }

    private fun navigate(id: StageId, animate: Boolean) {
        if (lyricsOverlay?.isOpen == true) lyricsOverlay?.close()
        if (mapFullscreen && id != StageId.MAP) setMapFullscreen(false)
        stageHost.show(id, animate)
        applyAccent(accentNow) // new screen picks up the live accent right away
        tabs.forEachIndexed { i, tab -> tab.setActive(i == id.dockIndex, animate) }
    }

    // ------------------------------------------------------------------ settings

    private fun applySettings(s: Settings) {
        val old = settings
        settings = s
        speedGauge.unitLabel = getString(if (s.useMph) R.string.unit_mph else R.string.unit_kmh)
        if (old.useMph != s.useMph) renderTrip()
        if (old.bgPattern != s.bgPattern || old.bgDensity != s.bgDensity || !bgApplied) applyBackground(force = true)
        updatePatternMotion()
        checkSpeedLimit(lastState.speedKmh)
        speedGauge.maxValue = if (s.useMph) 120f else 180f
        if (old.useMph != s.useMph) speedGauge.setSpeed(lastSpeedKmh?.let { Units.display(it, s.useMph) })
        roadStrip.roadEnabled = s.roadAnimation
        fullScreen.gauge?.let {
            it.unitLabel = speedGauge.unitLabel
            it.maxValue = speedGauge.maxValue
        }
        applyTheme()
        val clockPattern = if (s.use24h) "HH:mm" else "h:mm a"
        panelClock.format12Hour = clockPattern
        panelClock.format24Hour = clockPattern
        if (old.lyricsEnabled != s.lyricsEnabled) {
            (stageHost.currentStage as? MusicStage)?.setLyricsEnabled(s.lyricsEnabled)
            if (s.lyricsEnabled) {
                refreshLyrics(lastState)
            } else {
                clearLyricsCache()
                (stageHost.currentStage as? MusicStage)?.setHasLyrics(false)
                lyricsOverlay?.close()
            }
        }
        updateAccentTarget()
    }

    // ------------------------------------------------------------------ theme

    private var themeTicker: kotlinx.coroutines.Job? = null

    /** @return true if the palette changed. */
    private fun computePalette(s: Settings): Boolean {
        val theme = AppTheme.values().getOrElse(s.theme) { AppTheme.DEFAULT }
        val cal = java.util.Calendar.getInstance()
        val now = cal.get(java.util.Calendar.HOUR_OF_DAY) * 60 + cal.get(java.util.Calendar.MINUTE)
        return Palette.set(Themes.palette(theme, s.pureBlack, s.dayStartMin, s.dayEndMin, now))
    }

    /** Recolours everything in place (no activity restart) when the palette changed. */
    private fun applyTheme() {
        ensureThemeTicker()
        if (!computePalette(settings)) return
        window.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(Palette.current.background))
        ThemeInflater.recolor(window.decorView)
        applyBackground(force = true)
        copper = Palette.current.accent
        palette = Palette.speedColors()
        accentTarget = 0
        updateAccentTarget()
        (stageHost.currentStage as? MapStage)?.onThemeChanged()
    }

    /** Day/Night and Time-based themes re-check the clock once a minute while visible. */
    private fun ensureThemeTicker() {
        val timed = AppTheme.values().getOrElse(settings.theme) { AppTheme.DEFAULT }.usesDayTime
        if (!timed || !isResumedNow) {
            themeTicker?.cancel()
            themeTicker = null
            return
        }
        if (themeTicker?.isActive == true) return
        themeTicker = scope.launch {
            while (true) {
                // Wake at the start of the next minute, then re-check.
                kotlinx.coroutines.delay(60_000L - System.currentTimeMillis() % 60_000L + 50L)
                applyTheme()
            }
        }
    }

    // ------------------------------------------------------------------ accent

    /** Recomputes the speed colour and animates towards it (600 ms, ≤ 30 fps). */
    private fun updateAccentTarget() {
        val target = AccentEngine.target(
            lastSpeedKmh, settings.speedColors,
            settings.threshold1, settings.threshold2, settings.threshold3,
            palette, copper, ::blend,
        )
        if (target == accentTarget) return
        accentTarget = target
        val from = accentNow
        accentAnimator?.cancel()
        accentAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = Motion.ACCENT
            interpolator = Motion.easeOut
            addUpdateListener {
                val f = it.animatedFraction
                val now = SystemClock.uptimeMillis()
                if (f < 1f && now - lastAccentFrame < ACCENT_FRAME_MS) return@addUpdateListener
                lastAccentFrame = now
                applyAccent(blend(f, from, target))
            }
            start()
        }
    }

    private fun blend(fraction: Float, from: Int, to: Int): Int =
        argb.evaluate(fraction, from, to) as Int

    /** Single entry point for accent tinting: edge, glow, gauge, road, dock, toggles. */
    private fun applyAccent(color: Int) {
        accentNow = color
        panelBackground.accent = color
        speedGauge.accent = color
        roadStrip.accent = color
        tabs.forEach { it.accent = color }
        fullScreen.gauge?.accent = color
        miniBoost.setTextColor(color)
        miniBoost.backgroundTintList = ColorStateList.valueOf(color)
        // Bottom-bar player buttons follow the live (speed) accent too.
        ColorStateList.valueOf(color).let { c -> miniButtons.forEach { it.imageTintList = c } }
        lyricsOverlay?.updateAccent(color)
        when (val stage = stageHost.currentStage) {
            is SettingsStage -> stage.onAccent(color)
            is MusicStage -> stage.onAccent(color)
            is OfflineMapsStage -> stage.onAccent(color)
            is MapStage -> stage.onAccent(color)
            is FavouritesStage -> stage.onAccent(color)
            is AppsStage -> stage.onAccent(color)
            is TripsStage -> stage.onAccent(color)
            is com.drivedeck.launcher.stage.HomeStage -> stage.onAccent(color)
            else -> Unit
        }
    }

    // ------------------------------------------------------------------ service

    /**
     * Starts (or refreshes) the service and binds to it. Calling start again
     * after permissions change lets the service pick up GPS / music access.
     */
    private fun connectService() {
        DriveService.start(this)
        if (!bound) {
            bound = bindService(Intent(this, DriveService::class.java), connection, Context.BIND_AUTO_CREATE)
        }
    }

    private fun disconnectService() {
        collectJob?.cancel()
        collectJob = null
        serviceBinder = null
        controls = null
        if (bound) unbindService(connection)
        bound = false
    }

    private fun onLibrary(lib: LibraryState) {
        lastLibrary = lib
        (stageHost.currentStage as? MusicStage)?.setLibrary(lib)
        if (settings.lyricsEnabled && lastState.audioSource == AudioSource.LOCAL && lastState.track != null) {
            refreshLyrics(lastState)
        }
    }

    private fun trackFor(info: TrackInfo): Track =
        lastLibrary.tracks.firstOrNull { it.id == info.id }
            ?: Track(info.id, info.title, info.artist, info.album, info.albumId, 0L)

    private fun clearLyricsCache() {
        lyricsJob?.cancel()
        lyricsJob = null
        cachedLyricsTrackId = Long.MIN_VALUE
        cachedLyrics = null
        cachedLyricsWithPath = false
    }

    private fun refreshLyrics(state: DriveState) {
        val info = state.track
        if (!settings.lyricsEnabled || state.audioSource != AudioSource.LOCAL || info == null) {
            clearLyricsCache()
            (stageHost.currentStage as? MusicStage)?.setHasLyrics(false)
            if (lyricsOverlay?.isOpen == true && (!settings.lyricsEnabled || state.audioSource != AudioSource.LOCAL)) {
                lyricsOverlay?.close()
            } else if (lyricsOverlay?.isOpen == true && info == null) {
                lyricsOverlay?.show("", "", Long.MIN_VALUE, null)
            }
            return
        }
        val track = trackFor(info)
        val hasPath = track.path != null
        val needsLoad = info.id != cachedLyricsTrackId || (cachedLyrics == null && !cachedLyricsWithPath && hasPath)
        if (!needsLoad) {
            (stageHost.currentStage as? MusicStage)?.setHasLyrics(cachedLyrics != null)
            if (lyricsOverlay?.isOpen == true && lyricsOverlay?.trackId != info.id) {
                lyricsOverlay?.show(info.title, info.artist, info.id, cachedLyrics)
            }
            return
        }
        loadLyricsFor(info, track, updateOverlayNow = false)
    }

    private fun loadLyricsFor(info: TrackInfo, track: Track, updateOverlayNow: Boolean) {
        lyricsJob?.cancel()
        cachedLyricsTrackId = info.id
        cachedLyrics = null
        cachedLyricsWithPath = track.path != null
        (stageHost.currentStage as? MusicStage)?.setHasLyrics(false)
        if (updateOverlayNow) {
            lyricsOverlay?.show(info.title, info.artist, info.id, null)
        }
        val app = applicationContext
        lyricsJob = scope.launch {
            val found = withContext(Dispatchers.IO) { LyricsReader.load(app, track) }
            if (cachedLyricsTrackId != info.id) return@launch
            cachedLyrics = found
            (stageHost.currentStage as? MusicStage)?.setHasLyrics(found != null)
            if (lyricsOverlay?.isOpen == true && lastState.track?.id == info.id && lastState.audioSource == AudioSource.LOCAL) {
                lyricsOverlay?.show(info.title, info.artist, info.id, found)
            }
        }
    }

    private fun openLyrics() {
        fullScreen.close()
        if (mapFullscreen) setMapFullscreen(false)
        findViewById<View>(R.id.stage_and_dock).visibility = View.GONE
        val overlay = lyricsOverlay ?: LyricsOverlay(
            host = findViewById(R.id.right_pane),
            scope = scope,
            position = { controls?.positionMs() ?: lastState.positionMs },
            seekTo = { controls?.seekTo(it) },
            onClose = {
                if (!isDestroyed) findViewById<View>(R.id.stage_and_dock).visibility = View.VISIBLE
                lyricsOverlay = null
                updatePatternMotion()
            },
        ).also { lyricsOverlay = it }
        overlay.updateAccent(accentNow)
        val info = lastState.track
        if (info == null || lastState.audioSource != AudioSource.LOCAL) {
            overlay.show("", "", Long.MIN_VALUE, null)
            updatePatternMotion()
            return
        }
        val track = trackFor(info)
        if (cachedLyricsTrackId == info.id && (lyricsJob?.isActive != true || cachedLyricsWithPath || track.path == null)) {
            overlay.show(info.title, info.artist, info.id, cachedLyrics)
            updatePatternMotion()
        } else {
            loadLyricsFor(info, track, updateOverlayNow = true)
            updatePatternMotion()
        }
    }

    // ------------------------------------------------------------------ render

    // ------------------------------------------------------------------ speed limit

    private var overLimit = false
    private var limitFlash: android.animation.ValueAnimator? = null
    private var lastBeepMs = 0L
    private var beeper: com.drivedeck.launcher.sound.Chime? = null

    /**
     * Over the user's limit: the gauge turns red and pulses quickly (and beeps on
     * crossing, then every 5 s if enabled). 2 km/h hysteresis so it doesn't
     * flicker right at the limit.
     */
    private fun checkSpeedLimit(kmh: Float?) {
        val s = settings
        val over = s.speedLimitOn && kmh != null &&
            (kmh > s.speedLimitKmh || (overLimit && kmh > s.speedLimitKmh - 2))
        if (over && !overLimit) chime(force = true)
        if (over == overLimit) return
        overLimit = over
        limitFlash?.cancel()
        limitFlash = null
        if (over) {
            showLimitText(true)
            limitFlash = android.animation.ValueAnimator.ofFloat(0f, 1f).apply {
                duration = 260
                repeatCount = android.animation.ValueAnimator.INFINITE
                repeatMode = android.animation.ValueAnimator.REVERSE
                // Repeats every 260 ms: also drives the 5 s chime while still over
                // the limit (the speed may not change, so render() won't run).
                addListener(object : android.animation.AnimatorListenerAdapter() {
                    override fun onAnimationRepeat(animation: android.animation.Animator) = chime(force = false)
                })
                addUpdateListener {
                    val a = it.animatedValue as Float
                    limitGlow.alpha = a
                    fullScreen.speedView?.findViewById<View>(R.id.full_limit_glow)?.alpha = a
                }
                start()
            }
        } else {
            limitGlow.alpha = 0f
            fullScreen.speedView?.findViewById<View>(R.id.full_limit_glow)?.alpha = 0f
            showLimitText(false)
        }
    }

    private val limitGlow: View by lazy { findViewById(R.id.limit_glow) }

    /** "Speed limit reached" over the gauge (and the full-screen one when open). */
    private var bgApplied = false

    /** App background: plain theme colour, or the faint icon pattern (Settings → Display). */
    private fun applyBackground(force: Boolean) {
        if (bgApplied && !force) return
        bgApplied = true
        pattern?.animating = false
        pattern = if (settings.bgPattern) com.drivedeck.launcher.ui.PatternDrawable(this, settings.bgDensity) else null
        findViewById<View>(R.id.root).background = pattern
        updatePatternMotion()
    }

    private var pattern: com.drivedeck.launcher.ui.PatternDrawable? = null

    /**
     * Drift whenever the setting is on and the pattern can be seen (app on
     * screen, no full-screen view on top), driving or parked.
     */
    private fun updatePatternMotion() {
        val p = pattern ?: return
        p.animating = settings.bgAnimate && isResumedNow && !fullScreen.isOpen
    }

    private val miniButtons: List<android.widget.ImageView> by lazy {
        listOf(R.id.mini_prev, R.id.mini_play, R.id.mini_next).map { findViewById(it) }
    }

    private fun showLimitText(show: Boolean) {
        val vis = if (show) View.VISIBLE else View.GONE
        findViewById<View>(R.id.limit_text).visibility = vis
        fullScreen.speedView?.findViewById<View>(R.id.full_limit_text)?.visibility = vis
    }

    private fun chime(force: Boolean) {
        if (!settings.speedLimitBeep) return
        val now = android.os.SystemClock.elapsedRealtime()
        if (!force && now - lastBeepMs < 5_000L) return
        lastBeepMs = now
        runCatching { (beeper ?: com.drivedeck.launcher.sound.Chime(this).also { beeper = it }).play() }
    }

    private fun render(state: DriveState) {
        lastState = state
        lastSpeedKmh = state.speedKmh
        speedGauge.setSpeed(state.speedKmh?.let { Units.display(it, settings.useMph) })
        speedGauge.held = state.speedHeld
        roadStrip.setSpeed(state.speedKmh)
        updateAccentTarget()
        checkSpeedLimit(state.speedKmh)
        pattern?.carKmh = if (settings.bgAnimateSpeed) state.speedKmh ?: 0f else 0f
        renderGps(state)
        renderHeading(state.bearing)
        renderMiniPlayer(state)
        renderFullSpeed(state)
        refreshLyrics(state)
        when (val stage = stageHost.currentStage) {
            is MusicStage -> stage.render(state)
            is MapStage -> stage.render(state)
            is HomeStage -> stage.render(state)
            else -> Unit
        }
    }

    private fun renderMiniPlayer(state: DriveState) {
        renderBoost(state.volumeBoost)
        val isBt = state.audioSource == AudioSource.BLUETOOTH
        val track = state.track
        val hasTrack = track != null
        if (track != shownMiniTrack) {
            shownMiniTrack = track
            miniTitle.text = when {
                track == null -> getString(R.string.player_idle)
                track.artist.isNotBlank() -> getString(R.string.mini_title_format, track.title, track.artist)
                else -> track.title
            }
            restartMarquee()
        }
        val playIcon = when {
            isBt -> R.drawable.ic_play_pause
            state.isPlaying -> R.drawable.ic_pause
            else -> R.drawable.ic_play
        }
        if (playIcon != shownMiniPlayIcon || state.isPlaying != shownMiniPlaying || hasTrack != shownMiniHasTrack) {
            shownMiniPlayIcon = playIcon
            shownMiniPlaying = state.isPlaying
            shownMiniHasTrack = hasTrack
            miniPlay.setImageResource(playIcon)
            restartMarquee()
            miniTitle.setTextColor(
                Palette.color(if (hasTrack) R.color.text_secondary else R.color.text_muted),
            )
        }
    }

    private fun renderGps(state: DriveState) {
        val accuracy = state.accuracy?.roundToInt() ?: -1
        if (state.gpsStatus == shownStatus && accuracy == shownAccuracy) return
        val statusChanged = state.gpsStatus != shownStatus
        shownStatus = state.gpsStatus
        shownAccuracy = accuracy

        gpsLabel.text = when (state.gpsStatus) {
            GpsStatus.FIXED ->
                if (accuracy >= 0) getString(R.string.gps_fixed, accuracy) else getString(R.string.gps_fixed_plain)
            GpsStatus.SEARCHING -> getString(R.string.gps_searching)
            GpsStatus.LOST -> getString(R.string.gps_lost)
            GpsStatus.DISABLED -> getString(R.string.gps_off)
            GpsStatus.NO_PERMISSION -> getString(R.string.gps_no_permission)
        }
        if (statusChanged) {
            val color = ContextCompat.getColor(
                this,
                when (state.gpsStatus) {
                    GpsStatus.FIXED -> R.color.speed_jade
                    GpsStatus.SEARCHING -> R.color.accent_copper
                    GpsStatus.LOST -> R.color.speed_signal
                    GpsStatus.DISABLED, GpsStatus.NO_PERMISSION -> R.color.text_muted
                },
            )
            gpsDot.backgroundTintList = ColorStateList.valueOf(color)
        }
    }

    private fun renderHeading(bearing: Float?) {
        val deg = bearing?.roundToInt()?.rem(360) ?: Int.MIN_VALUE
        if (deg == shownHeading) return
        shownHeading = deg
        headingLabel.text = if (bearing == null) {
            getString(R.string.heading_placeholder)
        } else {
            getString(R.string.heading_format, SpeedEstimator.compass(bearing), deg)
        }
    }

    /**
     * The title scrolls a few times (marqueeRepeatLimit) when a track starts
     * or resumes, then rests: no endless per-frame animation while driving.
     */
    private fun restartMarquee() {
        miniTitle.isSelected = false
        miniTitle.isSelected = lastState.isPlaying && isResumedNow
    }

    private var isResumedNow = false

    /** "+2" badge beside the mini player; fades in/out, never jumps. */
    private fun renderBoost(boost: Int) {
        if (boost == shownBoost) return
        val wasVisible = shownBoost > 0
        shownBoost = boost
        if (boost > 0) {
            miniBoost.text = getString(R.string.mini_boost, boost)
            miniBoost.contentDescription = getString(R.string.mini_boost_desc, boost)
            if (!wasVisible) {
                miniBoost.animate().cancel()
                miniBoost.alpha = 0f
                miniBoost.visibility = View.VISIBLE
                miniBoost.animate().alpha(1f).setDuration(Motion.SHORT).setInterpolator(Motion.easeOut).start()
            }
        } else {
            miniBoost.animate().alpha(0f).setDuration(Motion.SHORT).setInterpolator(Motion.easeOut)
                .withEndAction { if (shownBoost == 0) miniBoost.visibility = View.GONE }
                .start()
        }
    }

    private fun onGpsRowTapped() {
        when (shownStatus) {
            GpsStatus.NO_PERMISSION -> onboarding.show()
            GpsStatus.DISABLED -> runCatching {
                startActivity(Intent(SystemSettings.ACTION_LOCATION_SOURCE_SETTINGS))
            }
            else -> Unit
        }
    }

    // ------------------------------------------------------------------ map import (SAF)

    private fun pickMapFile() {
        val open = Intent(Intent.ACTION_OPEN_DOCUMENT)
            .addCategory(Intent.CATEGORY_OPENABLE)
            .setType("*/*")
        val fallback = Intent(Intent.ACTION_GET_CONTENT)
            .addCategory(Intent.CATEGORY_OPENABLE)
            .setType("*/*")
        // Some head-unit firmwares ship without the system file picker.
        for (intent in arrayOf(open, fallback)) {
            try {
                @Suppress("DEPRECATION")
                startActivityForResult(intent, REQUEST_IMPORT_MAP)
                return
            } catch (e: android.content.ActivityNotFoundException) {
                // try the next one
            }
        }
        (stageHost.currentStage as? OfflineMapsStage)?.showNoPicker()
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        @Suppress("DEPRECATION")
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != REQUEST_IMPORT_MAP || resultCode != RESULT_OK) return
        val uri = data?.data ?: return
        val app = applicationContext
        scope.launch {
            val result = withContext(Dispatchers.IO) { MapImport.import(app, uri) }
            (stageHost.currentStage as? OfflineMapsStage)?.showImportResult(result)
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == Onboarding.REQUEST_CODE) onboarding.onPermissionResult()
    }

    // ------------------------------------------------------------------ launcher behaviour

    /** The head unit's Home button: always land on the Home stage. */
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (intent.action == Intent.ACTION_MAIN && intent.hasCategory(Intent.CATEGORY_HOME)) {
            hideKeyboard()
            lyricsOverlay?.close()
            fullScreen.close()
            navigate(StageId.HOME, animate = stageHost.currentId != StageId.HOME)
        }
    }

    /** Back never leaves the launcher: it steps back to Home (Offline maps → Settings first). */
    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (onboarding.isShowing) return
        if (fullScreen.close()) return
        if (lyricsOverlay?.isOpen == true) {
            lyricsOverlay?.close()
            return
        }
        if (mapFullscreen) { // Back leaves the full-screen map first
            setMapFullscreen(false)
            return
        }
        when (stageHost.currentId) {
            StageId.HOME, null -> Unit // already home: stay
            StageId.SETTINGS -> if ((stageHost.currentStage as? SettingsStage)?.back() != true) navigate(StageId.HOME, animate = true)
            StageId.OFFLINE_MAPS, StageId.FAVOURITES, StageId.TRIPS -> navigate(StageId.SETTINGS, animate = true)
            else -> navigate(StageId.HOME, animate = true)
        }
    }

    private fun hideKeyboard() {
        val focus = currentFocus ?: return
        (getSystemService(Context.INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager)
            .hideSoftInputFromWindow(focus.windowToken, 0)
        focus.clearFocus()
    }

    // ------------------------------------------------------------------ immersive

    private fun enterImmersive() {
        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowInsetsControllerCompat(window, window.decorView).apply {
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            hide(WindowInsetsCompat.Type.systemBars())
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) enterImmersive()
    }

    // ------------------------------------------------------------------ lifecycle

    override fun onStart() {
        super.onStart()
        if (!onboarding.isShowing) connectService()
    }

    override fun onResume() {
        super.onResume()
        isResumedNow = true
        updatePatternMotion()
        if (::settingsRepo.isInitialized) applyTheme()
        restartMarquee()
        stageHost.onResume()
        enterImmersive()
    }

    override fun onPause() {
        isResumedNow = false
        updatePatternMotion()
        themeTicker?.cancel()
        themeTicker = null
        miniTitle.isSelected = false
        stageHost.onPause()
        super.onPause()
    }

    override fun onStop() {
        disconnectService()
        super.onStop()
    }

    /**
     * Give memory back when Android asks. UI_HIDDEN (we went to background)
     * and RUNNING_LOW/CRITICAL (system is tight while we're visible) both
     * drop everything that can be rebuilt: app icons, album art, map bitmaps.
     */
    @Suppress("DEPRECATION") // RUNNING_* levels are what Android 8 head units still send
    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        val severe = level >= TRIM_MEMORY_UI_HIDDEN ||
            level == TRIM_MEMORY_RUNNING_LOW || level == TRIM_MEMORY_RUNNING_CRITICAL
        if (!severe) return
        IconCache.clear()
        when (val stage = stageHost.currentStage) {
            is MusicStage -> stage.dropArt()
            is MapStage -> stage.trimMemory()
            else -> Unit
        }
        MapEngine.releaseTileBitmaps()
        if (lyricsOverlay?.isOpen != true) {
            cachedLyricsTrackId = Long.MIN_VALUE
            cachedLyrics = null
            cachedLyricsWithPath = false
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        stageHost.currentId?.let { outState.putString(KEY_STAGE, it.name) }
    }

    override fun onDestroy() {
        lyricsJob?.cancel()
        lyricsOverlay?.close()
        accentAnimator?.cancel()
        limitFlash?.cancel()
        beeper?.release()
        beeper = null
        stageHost.destroy()
        scope.cancel()
        super.onDestroy()
    }

    private companion object {
        val UNSET_TRACK = TrackInfo(Long.MIN_VALUE, "", "", "", Long.MIN_VALUE)
        const val KEY_STAGE = "stage"
        const val REQUEST_IMPORT_MAP = 42
        const val ACCENT_FRAME_MS = 33L // 30 fps cap for accent tinting
    }
}
