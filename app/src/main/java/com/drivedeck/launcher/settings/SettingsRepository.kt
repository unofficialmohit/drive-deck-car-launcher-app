package com.drivedeck.launcher.settings

import android.content.Context
import android.content.SharedPreferences
import android.text.format.DateFormat
import com.drivedeck.launcher.music.MusicSort
import com.drivedeck.launcher.volume.SpeedVolumeLogic
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** All user settings. Thresholds are always stored in km/h. */
data class Settings(
    // Display
    val speedColors: Boolean = true,
    val threshold1: Int = 30, // Jade → Glacier
    val threshold2: Int = 60, // Glacier → Ember
    val threshold3: Int = 90, // Ember → Signal
    val useMph: Boolean = false,
    val use24h: Boolean = true,
    val roadAnimation: Boolean = true,
    // Audio
    val speedVolume: Boolean = false,
    val sensitivity: SpeedVolumeLogic.Sensitivity = SpeedVolumeLogic.Sensitivity.MEDIUM,
    val maxBoost: Int = 3,
    // Percent added to GPS speed so it matches the car's speedometer (they read high).
    val speedCorrection: Int = 0,
    val speedLimitOn: Boolean = false,
    val bgPattern: Boolean = true,
    /** 0 = light, 1 = medium, 2 = busy. */
    val bgDensity: Int = 1,
    val bgAnimate: Boolean = true,
    val bgAnimateSpeed: Boolean = false,
    val speedLimitKmh: Int = 80,
    val speedLimitBeep: Boolean = true,
    // Maps
    val mapsWifiOnly: Boolean = false,
    // Bluetooth: false hides every Bluetooth control and stops listening to phones.
    val bluetoothMusic: Boolean = true,
    val lyricsEnabled: Boolean = false,
    val musicSort: MusicSort = MusicSort.DATE_MODIFIED,
    // Home: up to 6 favourite apps ("package/activity"), in display order.
    val favouriteApps: List<String> = emptyList(),
    // Appearance: AppTheme ordinal, AMOLED black, and the day window (minutes since midnight)
    // used by the Day/Night and Time-based themes.
    val theme: Int = 0,
    val pureBlack: Boolean = false,
    val dayStartMin: Int = 6 * 60,
    val dayEndMin: Int = 18 * 60 + 30,
) {
    /** Keeps thresholds ordered, on a 5 km/h grid and at least 10 km/h apart. */
    fun normalized(): Settings {
        val t1 = snap(threshold1).coerceIn(MIN_THRESHOLD, MAX_THRESHOLD - 2 * MIN_GAP)
        val t2 = snap(threshold2).coerceIn(t1 + MIN_GAP, MAX_THRESHOLD - MIN_GAP)
        val t3 = snap(threshold3).coerceIn(t2 + MIN_GAP, MAX_THRESHOLD)
        val boost = maxBoost.coerceIn(1, SpeedVolumeLogic.MAX_BOOST)
        val corr = speedCorrection.coerceIn(0, MAX_SPEED_CORRECTION)
        val favs = favouriteApps.filter { it.isNotBlank() }.distinct().take(MAX_FAVOURITES)
        return if (t1 == threshold1 && t2 == threshold2 && t3 == threshold3 && boost == maxBoost && favs == favouriteApps && corr == speedCorrection) this
        else copy(threshold1 = t1, threshold2 = t2, threshold3 = t3, maxBoost = boost, favouriteApps = favs, speedCorrection = corr)
    }

    companion object {
        const val MIN_THRESHOLD = 10
        const val MAX_SPEED_CORRECTION = 15
        const val MAX_THRESHOLD = 200
        const val MIN_GAP = 10
        const val STEP = 5
        const val MAX_FAVOURITES = 6

        private fun snap(v: Int) = ((v + STEP / 2) / STEP) * STEP
    }
}

/**
 * SharedPreferences exposed as a StateFlow. One instance per process,
 * holding only the application context (no Activity leaks).
 * Writes use apply(): memory first, disk asynchronously.
 */
class SettingsRepository private constructor(context: Context) {

    private val prefs: SharedPreferences =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private val systemIs24h = DateFormat.is24HourFormat(context)

    private val state = MutableStateFlow(read())
    val settings: StateFlow<Settings> = state.asStateFlow()

    val current: Settings get() = state.value

    fun update(transform: (Settings) -> Settings) {
        val next = transform(state.value).normalized()
        if (next == state.value) return
        state.value = next
        write(next)
    }

    private fun read(): Settings {
        val d = Settings()
        return Settings(
            speedColors = prefs.getBoolean(K_SPEED_COLORS, d.speedColors),
            threshold1 = prefs.getInt(K_T1, d.threshold1),
            threshold2 = prefs.getInt(K_T2, d.threshold2),
            threshold3 = prefs.getInt(K_T3, d.threshold3),
            useMph = prefs.getBoolean(K_MPH, d.useMph),
            use24h = prefs.getBoolean(K_24H, systemIs24h),
            roadAnimation = prefs.getBoolean(K_ROAD, d.roadAnimation),
            speedVolume = prefs.getBoolean(K_SPEED_VOLUME, d.speedVolume),
            sensitivity = SpeedVolumeLogic.Sensitivity.values()
                .getOrElse(prefs.getInt(K_SENSITIVITY, d.sensitivity.ordinal)) { d.sensitivity },
            maxBoost = prefs.getInt(K_MAX_BOOST, d.maxBoost),
            speedCorrection = prefs.getInt(K_SPEED_CORR, d.speedCorrection),
            speedLimitOn = prefs.getBoolean(K_LIMIT_ON, d.speedLimitOn),
            bgPattern = prefs.getBoolean(K_BG_PATTERN, d.bgPattern),
            bgDensity = prefs.getInt(K_BG_DENSITY, d.bgDensity).coerceIn(0, 2),
            bgAnimate = prefs.getBoolean(K_BG_ANIMATE, d.bgAnimate),
            bgAnimateSpeed = prefs.getBoolean(K_BG_ANIMATE_SPEED, d.bgAnimateSpeed),
            speedLimitKmh = prefs.getInt(K_LIMIT_KMH, d.speedLimitKmh),
            speedLimitBeep = prefs.getBoolean(K_LIMIT_BEEP, d.speedLimitBeep),
            mapsWifiOnly = prefs.getBoolean(K_MAPS_WIFI, d.mapsWifiOnly),
            bluetoothMusic = prefs.getBoolean(K_BT_MUSIC, d.bluetoothMusic),
            lyricsEnabled = prefs.getBoolean(K_LYRICS, d.lyricsEnabled),
            musicSort = MusicSort.fromKey(prefs.getString(K_MUSIC_SORT, d.musicSort.key)),
            favouriteApps = prefs.getString(K_FAVS, "").orEmpty().split('\n').filter { it.isNotBlank() },
            theme = prefs.getInt(K_THEME, d.theme),
            pureBlack = prefs.getBoolean(K_PURE_BLACK, d.pureBlack),
            dayStartMin = prefs.getInt(K_DAY_START, d.dayStartMin),
            dayEndMin = prefs.getInt(K_DAY_END, d.dayEndMin),
        ).normalized()
    }

    private fun write(s: Settings) {
        prefs.edit()
            .putBoolean(K_SPEED_COLORS, s.speedColors)
            .putInt(K_T1, s.threshold1)
            .putInt(K_T2, s.threshold2)
            .putInt(K_T3, s.threshold3)
            .putBoolean(K_MPH, s.useMph)
            .putBoolean(K_24H, s.use24h)
            .putBoolean(K_ROAD, s.roadAnimation)
            .putBoolean(K_SPEED_VOLUME, s.speedVolume)
            .putInt(K_SENSITIVITY, s.sensitivity.ordinal)
            .putInt(K_MAX_BOOST, s.maxBoost)
            .putInt(K_SPEED_CORR, s.speedCorrection)
            .putBoolean(K_LIMIT_ON, s.speedLimitOn)
            .putBoolean(K_BG_PATTERN, s.bgPattern)
            .putInt(K_BG_DENSITY, s.bgDensity)
            .putBoolean(K_BG_ANIMATE, s.bgAnimate)
            .putBoolean(K_BG_ANIMATE_SPEED, s.bgAnimateSpeed)
            .putInt(K_LIMIT_KMH, s.speedLimitKmh)
            .putBoolean(K_LIMIT_BEEP, s.speedLimitBeep)
            .putBoolean(K_MAPS_WIFI, s.mapsWifiOnly)
            .putBoolean(K_BT_MUSIC, s.bluetoothMusic)
            .putBoolean(K_LYRICS, s.lyricsEnabled)
            .putString(K_MUSIC_SORT, s.musicSort.key)
            .putString(K_FAVS, s.favouriteApps.joinToString("\n"))
            .putInt(K_THEME, s.theme)
            .putBoolean(K_PURE_BLACK, s.pureBlack)
            .putInt(K_DAY_START, s.dayStartMin)
            .putInt(K_DAY_END, s.dayEndMin)
            .apply()
    }

    companion object {
        private const val PREFS = "settings"
        private const val K_SPEED_COLORS = "speed_colors"
        private const val K_T1 = "threshold_1"
        private const val K_T2 = "threshold_2"
        private const val K_T3 = "threshold_3"
        private const val K_MPH = "use_mph"
        private const val K_24H = "use_24h"
        private const val K_ROAD = "road_animation"
        private const val K_SPEED_VOLUME = "speed_volume"
        private const val K_SENSITIVITY = "volume_sensitivity"
        private const val K_MAX_BOOST = "volume_max_boost"
        private const val K_SPEED_CORR = "speed_correction"
        private const val K_LIMIT_ON = "speed_limit_on"
        private const val K_BG_PATTERN = "bg_pattern"
        private const val K_BG_DENSITY = "bg_density"
        private const val K_BG_ANIMATE = "bg_animate"
        private const val K_BG_ANIMATE_SPEED = "bg_animate_speed"
        private const val K_LIMIT_KMH = "speed_limit_kmh"
        private const val K_LIMIT_BEEP = "speed_limit_beep"
        private const val K_MAPS_WIFI = "maps_wifi_only"
        private const val K_BT_MUSIC = "bluetooth_music"
        private const val K_LYRICS = "enable_lyrics"
        private const val K_MUSIC_SORT = "music_sort"
        private const val K_FAVS = "favourite_apps"
        private const val K_THEME = "theme"
        private const val K_PURE_BLACK = "pure_black"
        private const val K_DAY_START = "day_start_min"
        private const val K_DAY_END = "day_end_min"

        @Volatile private var instance: SettingsRepository? = null

        fun get(context: Context): SettingsRepository =
            instance ?: synchronized(this) {
                instance ?: SettingsRepository(context.applicationContext).also { instance = it }
            }
    }
}

object Units {
    const val KMH_TO_MPH = 0.621371f

    fun display(kmh: Float, mph: Boolean): Float = if (mph) kmh * KMH_TO_MPH else kmh

    fun display(kmh: Int, mph: Boolean): Int = if (mph) Math.round(kmh * KMH_TO_MPH) else kmh
}
