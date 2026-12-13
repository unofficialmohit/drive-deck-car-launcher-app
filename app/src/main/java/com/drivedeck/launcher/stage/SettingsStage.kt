package com.drivedeck.launcher.stage

import com.drivedeck.launcher.ui.ThemeInflater
import com.drivedeck.launcher.ui.Palette
import android.app.ActivityManager
import android.content.Context
import android.content.res.ColorStateList
import android.os.Build
import android.text.format.Formatter
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.core.content.pm.PackageInfoCompat
import com.drivedeck.launcher.R
import com.drivedeck.launcher.settings.Settings
import com.drivedeck.launcher.settings.SettingsRepository
import com.drivedeck.launcher.settings.Units
import com.drivedeck.launcher.ui.SegmentedView
import com.drivedeck.launcher.ui.SliderView
import com.drivedeck.launcher.ui.SpeedColorBarView
import com.drivedeck.launcher.ui.ToggleView
import com.drivedeck.launcher.ui.AppTheme
import com.drivedeck.launcher.ui.Themes
import com.drivedeck.launcher.ui.SwatchDrawable
import com.drivedeck.launcher.ui.Fonts
import com.drivedeck.launcher.maps.MapFiles
import com.drivedeck.launcher.update.Updater
import com.drivedeck.launcher.ui.ProgressLineView
import com.drivedeck.launcher.music.MusicSort
import com.drivedeck.launcher.volume.SpeedVolumeLogic
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Settings: Display, Audio, Maps, About.
 * Controls write to [SettingsRepository]; MainActivity observes it and
 * applies changes live, so everything here is just input.
 */
class SettingsStage(
    private val repo: SettingsRepository,
    private val scope: CoroutineScope,
    private val openOfflineMaps: () -> Unit,
    private val accent: () -> Int,
    private val openFavourites: () -> Unit,
    private val openTrips: () -> Unit = {},
    /** Installed plugins (for Display → Plugin order). */
    private val plugins: () -> List<com.drivedeck.launcher.plugin.PluginInfo> = { emptyList() },
) : Stage(StageId.SETTINGS) {
    companion object {
        /** Header id of the section page that's open, 0 = the tile overview. Survives stage switches. */
        internal var openSection = 0

        // Update check state; kept here so a download carries on across stage switches.
        private enum class Check { IDLE, CHECKING, DONE, FAILED }
        private var check = Check.IDLE
        private var checkError = ""
        private var updates: List<Updater.Update> = emptyList()
        private val downloading = HashMap<String, Float>() // fileName → 0..1 (-1 unknown)

        // About → Plugins: everything published on GitHub.
        private var catalogCheck = Check.IDLE
        private var catalogError = ""
        private var catalog: List<Updater.Update> = emptyList()
    }


    private var root: View? = null
    private var colorBar: SpeedColorBarView? = null
    private var sliders: Array<SliderView> = emptyArray()
    private var sliderValues: Array<TextView> = emptyArray()
    private var thresholdBlock: View? = null
    private var toggles: Array<ToggleView> = emptyArray()
    private var audioBlock: View? = null
    private var sensitivity: SegmentedView? = null
    private var boostSlider: SliderView? = null
    private var boostValue: TextView? = null

    override fun createView(inflater: LayoutInflater, parent: ViewGroup): View {
        val v = inflater.inflate(R.layout.stage_settings, parent, false)
        root = v
        val ctx = v.context
        val s = repo.current


        // --- Favourite apps on Home (opens the picker)
        valueRow(
            v, R.id.set_favourites, R.string.set_favourites,
            ctx.getString(R.string.set_favourites_value, s.favouriteApps.size, Settings.MAX_FAVOURITES),
        )
        v.findViewById<View>(R.id.set_favourites).apply {
            ThemeInflater.setBackground(this, R.drawable.bg_row)
            setOnClickListener { openFavourites() }
        }
        v.findViewById<View>(R.id.set_plugin_order).apply {
            ThemeInflater.setBackground(this, R.drawable.bg_row)
            setOnClickListener {
                pluginOrderOpen = !pluginOrderOpen
                renderPluginOrder()
            }
        }
        renderPluginOrder()
        sections.clear()
        section(v, R.id.tile_set_theme, R.drawable.ic_palette, R.id.header_theme, R.id.body_theme, R.string.set_theme, R.string.set_theme_sub)
        section(v, R.id.tile_set_display, R.drawable.ic_fullscreen, R.id.header_display, R.id.body_display, R.string.set_display, R.string.set_display_sub)
        section(v, R.id.tile_set_audio, R.drawable.ic_music, R.id.header_audio, R.id.body_audio, R.string.set_audio, R.string.set_audio_sub)
        section(v, R.id.tile_set_maps, R.drawable.ic_map, R.id.header_maps, R.id.body_maps, R.string.set_maps, R.string.set_maps_sub)
        section(v, R.id.tile_set_about, R.drawable.ic_info, R.id.header_about, R.id.body_about, R.string.set_about, R.string.set_about_sub)
        showSection(openSection)

        // Trips: opens the trip statistics screen; subtitle shows today's distance.
        v.findViewById<View>(R.id.tile_set_trips).apply {
            findViewById<android.widget.ImageView>(R.id.tile_icon).setImageResource(R.drawable.ic_trips)
            findViewById<TextView>(R.id.tile_title).setText(R.string.tile_trips)
            val today = com.drivedeck.launcher.drive.TripStore.today()
            findViewById<TextView>(R.id.tile_sub).text = if (today == null || today.meters < 50) {
                ctx.getString(R.string.tile_trips_none)
            } else {
                val mph = s.useMph
                val d = today.meters / 1000.0 * if (mph) 0.621371 else 1.0
                ctx.getString(R.string.tile_trips_today, String.format(java.util.Locale.getDefault(), "%.1f %s", d, if (mph) "mi" else "km"))
            }
            setOnClickListener { openTrips() }
        }
        bindThemes(v, inflater)

        // --- Speed colours
        val colorsToggle = toggleRow(v, R.id.set_speed_colors, R.string.set_speed_colors, R.string.set_speed_colors_sub, s.speedColors) { on ->
            repo.update { it.copy(speedColors = on) }
            refreshThresholds()
        }

        // --- Thresholds
        thresholdBlock = v.findViewById(R.id.threshold_block)
        colorBar = v.findViewById(R.id.color_bar)
        val jade = Palette.color(R.color.speed_jade)
        val glacier = Palette.color(R.color.speed_glacier)
        val ember = Palette.color(R.color.speed_ember)
        val signal = Palette.color(R.color.speed_signal)
        val rows = intArrayOf(R.id.set_t1, R.id.set_t2, R.id.set_t3)
        val titles = intArrayOf(R.string.set_t1, R.string.set_t2, R.string.set_t3)
        val swatches = arrayOf(jade to glacier, glacier to ember, ember to signal)
        sliders = Array(3) { i ->
            val row = v.findViewById<View>(rows[i])
            row.findViewById<TextView>(R.id.slider_title).setText(titles[i])
            row.findViewById<View>(R.id.slider_swatch_from).backgroundTintList = ColorStateList.valueOf(swatches[i].first)
            row.findViewById<View>(R.id.slider_swatch_to).backgroundTintList = ColorStateList.valueOf(swatches[i].second)
            row.findViewById<SliderView>(R.id.slider).apply {
                min = Settings.MIN_THRESHOLD
                max = Settings.MAX_THRESHOLD
                step = Settings.STEP
                activeColor = swatches[i].second
                onChange = { value -> onThresholdDragged(i, value) }
            }
        }
        sliderValues = Array(3) { v.findViewById<View>(rows[it]).findViewById(R.id.slider_value) }

        // --- Units
        segmentedRow(
            v, R.id.set_units, R.string.set_units,
            arrayOf(ctx.getString(R.string.unit_kmh), ctx.getString(R.string.unit_mph)),
            if (s.useMph) 1 else 0,
        ) { i ->
            repo.update { it.copy(useMph = i == 1) }
            refreshThresholds()
        }

        // --- Clock
        segmentedRow(
            v, R.id.set_clock, R.string.set_clock,
            arrayOf(ctx.getString(R.string.set_clock_12), ctx.getString(R.string.set_clock_24)),
            if (s.use24h) 1 else 0,
        ) { i -> repo.update { it.copy(use24h = i == 1) } }

        // --- Road animation
        val roadToggle = toggleRow(v, R.id.set_road, R.string.set_road, R.string.set_road_sub, s.roadAnimation) { on ->
            repo.update { it.copy(roadAnimation = on) }
        }
        // --- Speed-based volume
        // --- Bluetooth music on/off (off removes every Bluetooth control)
        val btToggle = toggleRow(v, R.id.set_bluetooth, R.string.set_bluetooth, R.string.set_bluetooth_sub, s.bluetoothMusic) { on ->
            repo.update { it.copy(bluetoothMusic = on) }
        }
        valueRow(v, R.id.set_music_sort, R.string.set_music_sort, ctx.getString(R.string.set_music_sort_value, sortLabel(ctx, s.musicSort)))
        v.findViewById<View>(R.id.set_music_sort).apply {
            ThemeInflater.setBackground(this, R.drawable.bg_row)
            setOnClickListener { pickMusicSort() }
        }

        val volumeToggle = toggleRow(v, R.id.set_speed_volume, R.string.set_speed_volume, R.string.set_speed_volume_sub, s.speedVolume) { on ->
            repo.update { it.copy(speedVolume = on) }
            refreshAudio()
        }
        audioBlock = v.findViewById(R.id.audio_block)
        segmentedRow(
            v, R.id.set_sensitivity, R.string.set_sensitivity,
            arrayOf(ctx.getString(R.string.sens_low), ctx.getString(R.string.sens_medium), ctx.getString(R.string.sens_high)),
            s.sensitivity.ordinal,
        ) { i -> repo.update { it.copy(sensitivity = SpeedVolumeLogic.Sensitivity.values()[i]) } }
        sensitivity = v.findViewById<View>(R.id.set_sensitivity).findViewById(R.id.row_segmented)
        // --- Speedometer match: GPS is true speed; car speedometers read 5–10% high.
        val corrRow = v.findViewById<View>(R.id.set_speed_corr)
        corrRow.findViewById<View>(R.id.slider_swatch_from).visibility = View.GONE
        corrRow.findViewById<View>(R.id.slider_swatch_to).visibility = View.GONE
        corrRow.findViewById<TextView>(R.id.slider_title).apply {
            setText(R.string.set_speed_corr)
            (layoutParams as ViewGroup.MarginLayoutParams).marginStart = 0
        }
        val corrValue = corrRow.findViewById<TextView>(R.id.slider_value)
        corrValue.text = ctx.getString(R.string.set_speed_corr_value, s.speedCorrection)
        corrRow.findViewById<SliderView>(R.id.slider).apply {
            min = 0
            max = Settings.MAX_SPEED_CORRECTION
            step = 1
            setValue(s.speedCorrection)
            onChange = { value ->
                repo.update { it.copy(speedCorrection = value) }
                corrValue.text = ctx.getString(R.string.set_speed_corr_value, value)
            }
        }

        // --- Speed limit warning
        val limitBlock = v.findViewById<View>(R.id.limit_block)
        limitBlock.visibility = if (s.speedLimitOn) View.VISIBLE else View.GONE
        toggleRow(v, R.id.set_limit, R.string.set_limit, R.string.set_limit_sub, s.speedLimitOn) { on ->
            repo.update { it.copy(speedLimitOn = on) }
            limitBlock.visibility = if (on) View.VISIBLE else View.GONE
        }
        toggleRow(v, R.id.set_limit_beep, R.string.set_limit_beep, R.string.set_limit_beep_sub, s.speedLimitBeep) { on ->
            repo.update { it.copy(speedLimitBeep = on) }
        }
        val limitRow = v.findViewById<View>(R.id.set_limit_kmh)
        limitRow.findViewById<View>(R.id.slider_swatch_from).visibility = View.GONE
        limitRow.findViewById<View>(R.id.slider_swatch_to).visibility = View.GONE
        limitRow.findViewById<TextView>(R.id.slider_title).apply {
            setText(R.string.set_limit_kmh)
            (layoutParams as ViewGroup.MarginLayoutParams).marginStart = 0
        }
        val limitValue = limitRow.findViewById<TextView>(R.id.slider_value)
        fun limitText(kmh: Int) = if (repo.current.useMph) "${Math.round(kmh * 0.621371f)} mph" else "$kmh km/h"
        limitValue.text = limitText(s.speedLimitKmh)
        limitRow.findViewById<SliderView>(R.id.slider).apply {
            min = 30
            max = 160
            step = 5
            setValue(s.speedLimitKmh)
            onChange = { value ->
                repo.update { it.copy(speedLimitKmh = value) }
                limitValue.text = limitText(value)
            }
        }

        val boostRow = v.findViewById<View>(R.id.set_max_boost)
        boostRow.findViewById<View>(R.id.slider_swatch_from).visibility = View.GONE
        boostRow.findViewById<View>(R.id.slider_swatch_to).visibility = View.GONE
        boostRow.findViewById<TextView>(R.id.slider_title).apply {
            setText(R.string.set_max_boost)
            (layoutParams as ViewGroup.MarginLayoutParams).marginStart = 0
        }
        boostValue = boostRow.findViewById(R.id.slider_value)
        boostSlider = boostRow.findViewById<SliderView>(R.id.slider).apply {
            min = 1
            max = SpeedVolumeLogic.MAX_BOOST
            step = 1
            onChange = { value ->
                repo.update { it.copy(maxBoost = value) }
                refreshAudio()
            }
        }
        // --- Maps
        valueRow(v, R.id.set_maps_storage, R.string.set_maps_storage, "")
        val wifiToggle = toggleRow(v, R.id.set_maps_wifi, R.string.set_maps_wifi, R.string.set_maps_wifi_sub, s.mapsWifiOnly) { on ->
            repo.update { it.copy(mapsWifiOnly = on) }
        }
        valueRow(v, R.id.set_maps_manage, R.string.set_maps_manage, "›")
        v.findViewById<View>(R.id.set_maps_manage).apply {
            ThemeInflater.setBackground(this, R.drawable.bg_row)
            setOnClickListener { openOfflineMaps() }
        }

        toggles = arrayOf(colorsToggle, roadToggle, btToggle, volumeToggle, wifiToggle) + toggles
        refreshAudio()

        // --- About
        valueRow(v, R.id.set_version, R.string.set_version, versionText(ctx))
        valueRow(v, R.id.set_memory, R.string.set_memory, "")
        v.findViewById<View>(R.id.set_plugins).apply {
            ThemeInflater.setBackground(this, R.drawable.bg_row)
            setOnClickListener { loadCatalog() }
        }
        renderCatalog()
        v.findViewById<View>(R.id.set_updates).apply {
            ThemeInflater.setBackground(this, R.drawable.bg_row)
            setOnClickListener { checkUpdates() }
        }
        renderUpdates()

        refreshThresholds()
        onAccent(accent())
        tileIcons = com.drivedeck.launcher.ui.TileAccent.collect(v)
        onAccent(accent())
        return v
    }

    override fun onVisible() {
        // Free RAM and map storage are read once per visit; cheap and good enough.
        val v = root ?: return
        valueRow(v, R.id.set_memory, R.string.set_memory, memoryText(v.context))
        val app = v.context.applicationContext
        onPackagesChanged()
        scope.launch {
            val (used, count, free) = withContext(Dispatchers.IO) {
                val maps = MapFiles.list(app)
                Triple(maps.sumOf { it.size }, maps.size, MapFiles.freeBytes(app))
            }
            val r = root ?: return@launch
            valueRow(
                r, R.id.set_maps_storage, R.string.set_maps_storage,
                app.getString(
                    R.string.set_maps_storage_value,
                    Formatter.formatShortFileSize(app, used), count, Formatter.formatShortFileSize(app, free),
                ),
            )
        }
    }

    override fun onDestroyView() {
        updateKeys = emptyList()
        catalogKeys = emptyList()
        orderIcons = emptyList()
        tileIcons = emptyList()
        audioBlock = null
        sensitivity = null
        boostSlider = null
        boostValue = null
        root = null
        colorBar = null
        thresholdBlock = null
        sliders = emptyArray()
        sliderValues = emptyArray()
        toggles = emptyArray()
        themeChecks.clear()
        pureBlackRow = null
        dayRows = emptyList()
    }

    /** Toggles and the boost slider follow the live accent, like everything else. */
    private var tileIcons: List<android.widget.ImageView> = emptyList()

    fun onAccent(color: Int) {
        com.drivedeck.launcher.ui.TileAccent.apply(tileIcons, color)
        for (t in toggles) t.accent = color
        themeChecks.forEach { it.imageTintList = ColorStateList.valueOf(color) }
        boostSlider?.activeColor = color
        orderIcons.forEach { it.imageTintList = ColorStateList.valueOf(color) }
    }

    // ------------------------------------------------------------------ theme

    private val themeChecks = ArrayList<android.widget.ImageView>()
    private var pureBlackRow: View? = null
    private var dayRows: List<View> = emptyList()

    private fun bindThemes(v: View, inflater: LayoutInflater) {
        val ctx = v.context
        val list = v.findViewById<ViewGroup>(R.id.theme_list)
        themeChecks.clear()
        val names = intArrayOf(
            R.string.theme_default, R.string.theme_day_night, R.string.theme_light, R.string.theme_time_based,
            R.string.theme_ocean, R.string.theme_rose, R.string.theme_crimson, R.string.theme_forest,
            R.string.theme_sunflower, R.string.theme_violet,
        )
        for (t in AppTheme.values()) {
            val row = inflater.inflate(R.layout.view_theme_row, list, false)
            Fonts.applyTo(row)
            val (a, b) = Themes.swatch(t)
            row.findViewById<View>(R.id.theme_swatch).background = SwatchDrawable(a, b, ctx.resources.displayMetrics.density)
            row.findViewById<TextView>(R.id.theme_name).setText(names[t.ordinal])
            row.findViewById<TextView>(R.id.theme_hint).apply {
                val hint = when (t) {
                    AppTheme.DAY_NIGHT -> R.string.theme_day_night_hint
                    AppTheme.TIME_BASED -> R.string.theme_time_based_hint
                    else -> 0
                }
                if (hint != 0) {
                    setText(hint)
                    visibility = View.VISIBLE
                }
            }
            val check = row.findViewById<android.widget.ImageView>(R.id.theme_check)
            check.imageTintList = ColorStateList.valueOf(accent())
            themeChecks += check
            row.setOnClickListener {
                repo.update { it.copy(theme = t.ordinal) }
                refreshTheme()
            }
            list.addView(row)
        }
        toggles += toggleRow(v, R.id.set_pure_black, R.string.set_pure_black, R.string.set_pure_black_sub, repo.current.pureBlack) { on ->
            repo.update { it.copy(pureBlack = on) }
        }
        pureBlackRow = v.findViewById(R.id.set_pure_black)
        val start = v.findViewById<View>(R.id.set_day_start)
        val end = v.findViewById<View>(R.id.set_day_end)
        dayRows = listOf(start, end)
        for ((row, isStart) in listOf(start to true, end to false)) {
            ThemeInflater.setBackground(row, R.drawable.bg_row)
            row.setOnClickListener { pickTime(isStart) }
        }
        refreshTheme()
    }

    private fun refreshTheme() {
        val v = root ?: return
        val s = repo.current
        val theme = AppTheme.values().getOrElse(s.theme) { AppTheme.DEFAULT }
        themeChecks.forEachIndexed { i, c -> c.visibility = if (i == theme.ordinal) View.VISIBLE else View.INVISIBLE }
        // Pure black only where a black theme can appear; day window only where it's used.
        pureBlackRow?.visibility = if (theme.supportsPureBlack) View.VISIBLE else View.GONE
        dayRows.forEach { it.visibility = if (theme.usesDayTime) View.VISIBLE else View.GONE }
        valueRow(v, R.id.set_day_start, R.string.set_day_start, timeText(v.context, s.dayStartMin))
        valueRow(v, R.id.set_day_end, R.string.set_day_end, timeText(v.context, s.dayEndMin))
    }

    private fun pickTime(isStart: Boolean) {
        val ctx = root?.context ?: return
        val s = repo.current
        val min = if (isStart) s.dayStartMin else s.dayEndMin
        android.app.TimePickerDialog(ctx, { _, h, m ->
            repo.update { if (isStart) it.copy(dayStartMin = h * 60 + m) else it.copy(dayEndMin = h * 60 + m) }
            refreshTheme()
        }, min / 60, min % 60, s.use24h).show()
    }

    private fun timeText(ctx: Context, min: Int): String {
        val cal = java.util.Calendar.getInstance().apply {
            set(java.util.Calendar.HOUR_OF_DAY, min / 60)
            set(java.util.Calendar.MINUTE, min % 60)
        }
        val pattern = if (repo.current.use24h) "HH:mm" else "h:mm a"
        return java.text.SimpleDateFormat(pattern, java.util.Locale.getDefault()).format(cal.time) + "  ›"
    }

    private fun pickMusicSort() {
        val v = root ?: return
        val ctx = v.context
        val options = MusicSort.values()
        val labels = Array(options.size) { sortLabel(ctx, options[it]) }
        android.app.AlertDialog.Builder(ctx)
            .setTitle(R.string.set_music_sort)
            .setSingleChoiceItems(labels, repo.current.musicSort.ordinal) { dlg, which ->
                val chosen = options[which]
                repo.update { it.copy(musicSort = chosen) }
                valueRow(
                    v, R.id.set_music_sort, R.string.set_music_sort,
                    ctx.getString(R.string.set_music_sort_value, sortLabel(ctx, chosen)),
                )
                dlg.dismiss()
            }
            .show()
    }

    private fun sortLabel(ctx: Context, sort: MusicSort): String = ctx.getString(
        when (sort) {
            MusicSort.TITLE_ASC -> R.string.sort_az
            MusicSort.TITLE_DESC -> R.string.sort_za
            MusicSort.DATE_ADDED -> R.string.sort_date_added
            MusicSort.DATE_MODIFIED -> R.string.sort_date_modified
        },
    )

    private fun refreshAudio() {
        val s = repo.current
        val ctx = root?.context ?: return
        boostSlider?.setValue(s.maxBoost)
        boostValue?.text = ctx.resources.getQuantityString(R.plurals.boost_steps, s.maxBoost, s.maxBoost)
        // Dim (but keep visible) the details while the feature is off.
        audioBlock?.alpha = if (s.speedVolume) 1f else 0.35f
        sensitivity?.isEnabled = s.speedVolume
        boostSlider?.isEnabled = s.speedVolume
        boostSlider?.alpha = 1f // the block's alpha already dims it
    }

    // ------------------------------------------------------------------ thresholds

    private fun onThresholdDragged(index: Int, value: Int) {
        val gap = Settings.MIN_GAP
        repo.update {
            // A thumb stops at its neighbour instead of pushing it.
            when (index) {
                0 -> it.copy(threshold1 = minOf(value, it.threshold2 - gap))
                1 -> it.copy(threshold2 = value.coerceIn(it.threshold1 + gap, it.threshold3 - gap))
                else -> it.copy(threshold3 = maxOf(value, it.threshold2 + gap))
            }
        }
        refreshThresholds()
    }

    /** Reflects the (normalised) stored values: dragging past a neighbour stops at it. */
    private fun refreshThresholds() {
        val s = repo.current
        val values = intArrayOf(s.threshold1, s.threshold2, s.threshold3)
        val unit = root?.context?.getString(if (s.useMph) R.string.unit_mph else R.string.unit_kmh) ?: return
        for (i in sliders.indices) {
            sliders[i].setValue(values[i])
            sliders[i].isEnabled = s.speedColors
            sliderValues[i].text = root!!.context.getString(
                R.string.threshold_value, Units.display(values[i], s.useMph), unit,
            )
            sliderValues[i].alpha = if (s.speedColors) 1f else 0.35f
        }
        colorBar?.set(s.threshold1, s.threshold2, s.threshold3, s.speedColors, s.useMph)
        // Colour bar + threshold sliders only matter when Speed colours is on.
        thresholdBlock?.visibility = if (s.speedColors) View.VISIBLE else View.GONE
    }

    // ------------------------------------------------------------------ updates

    private var updateKeys: List<String> = emptyList()
    private val main = android.os.Handler(android.os.Looper.getMainLooper())

    private fun checkUpdates() {
        if (check == Check.CHECKING) return
        val app = root?.context?.applicationContext ?: return
        check = Check.CHECKING
        renderUpdates()
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    Updater.cleanup(app)
                    Updater.check(app)
                }
            }
            result.onSuccess {
                updates = it
                check = Check.DONE
            }.onFailure {
                check = Check.FAILED
                checkError = if (it is java.io.IOException && it !is java.io.FileNotFoundException) "" else it.message ?: it.javaClass.simpleName
            }
            renderUpdates()
        }
    }

    /** A package was installed/updated (or we're back from the installer): drop what's done. */
    fun onPackagesChanged() {
        val app = root?.context?.applicationContext ?: return
        renderPluginOrder()
        renderCatalog()
        if (updates.isEmpty()) {
            scope.launch(Dispatchers.IO) { Updater.cleanup(app) }
            return
        }
        scope.launch {
            val left = withContext(Dispatchers.IO) {
                Updater.cleanup(app)
                updates.filter { Updater.stillNeeded(app, it) }
            }
            if (left.size != updates.size) {
                updates = left
                renderUpdates()
            }
        }
    }

    private fun download(u: Updater.Update, thenInstall: Boolean = false) {
        if (u.fileName in downloading) return
        val app = root?.context?.applicationContext ?: return
        downloading[u.fileName] = 0f
        renderDownloads()
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    Updater.download(app, u) { f ->
                        main.post {
                            if (u.fileName in downloading) {
                                downloading[u.fileName] = f
                                renderDownloads()
                            }
                        }
                    }
                }
            }
            downloading.remove(u.fileName)
            result.onFailure {
                android.widget.Toast.makeText(
                    app,
                    app.getString(
                        R.string.upd_failed_download,
                        // Lost connection: a plain reason, not "Unable to resolve host …".
                        if (it is java.io.IOException && it !is java.io.FileNotFoundException) app.getString(R.string.upd_lost_connection)
                        else it.message ?: it.javaClass.simpleName,
                    ),
                    android.widget.Toast.LENGTH_LONG,
                ).show()
            }
            renderDownloads()
            if (thenInstall && result.isSuccess && root != null) install(u)
        }
    }

    private fun renderDownloads() {
        renderUpdates()
        renderCatalog()
    }

    // ------------------------------------------------------------------ About → Plugins

    private var catalogKeys: List<String> = emptyList()

    private fun loadCatalog() {
        if (catalogCheck == Check.CHECKING) return
        val app = root?.context?.applicationContext ?: return
        catalogCheck = Check.CHECKING
        renderCatalog()
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    Updater.cleanup(app)
                    Updater.catalog(app)
                }
            }
            result.onSuccess {
                catalog = it
                catalogCheck = Check.DONE
            }.onFailure {
                catalogCheck = Check.FAILED
                catalogError = if (it is java.io.IOException && it !is java.io.FileNotFoundException) "" else it.message ?: it.javaClass.simpleName
            }
            renderCatalog()
        }
    }

    /** One row per published plugin: Download → Install, Update, or Installed (disabled). */
    private fun renderCatalog() {
        val v = root ?: return
        val ctx = v.context
        valueRow(
            v, R.id.set_plugins, R.string.set_plugins,
            when (catalogCheck) {
                Check.IDLE -> ctx.getString(R.string.plg_tap)
                Check.CHECKING -> ctx.getString(R.string.upd_checking)
                Check.FAILED -> if (catalogError.isEmpty()) ctx.getString(R.string.upd_offline) else ctx.getString(R.string.upd_failed, catalogError)
                Check.DONE -> if (catalog.isEmpty()) ctx.getString(R.string.plg_none) else ctx.getString(R.string.plg_count, catalog.size)
            },
        )
        val box = v.findViewById<ViewGroup>(R.id.plugin_list)
        val list = if (catalogCheck == Check.DONE) catalog else emptyList()
        box.visibility = if (list.isEmpty()) View.GONE else View.VISIBLE
        val keys = list.map { it.fileName }
        if (keys != catalogKeys) {
            box.removeAllViews()
            val inflater = LayoutInflater.from(ctx)
            for (u in list) {
                val row = inflater.inflate(R.layout.item_map_row, box, false)
                Fonts.applyTo(row)
                box.addView(row)
            }
            catalogKeys = keys
        }
        val accentColor = accent()
        list.forEachIndexed { i, u ->
            val row = box.getChildAt(i)
            row.findViewById<TextView>(R.id.row_title).text = u.name
            val size = if (u.size > 0) Formatter.formatShortFileSize(ctx, u.size) else "?"
            val progress = row.findViewById<ProgressLineView>(R.id.row_progress)
            val action = row.findViewById<TextView>(R.id.row_action)
            val sub = row.findViewById<TextView>(R.id.row_sub)
            val installed = Updater.installedVersion(ctx, u.packageName)
            val newer = Updater.isNewer(ctx, u)
            val fraction = downloading[u.fileName]
            val ready = fraction == null && newer && Updater.downloaded(ctx, u) != null
            progress.accent = accentColor
            progress.visibility = if (fraction != null) View.VISIBLE else View.GONE
            if (fraction != null) progress.fraction = fraction.coerceAtLeast(0f)
            sub.text = when {
                fraction != null -> ctx.getString(R.string.upd_sub_progress, installed ?: "–", u.latest)
                installed != null && !newer -> ctx.getString(R.string.plg_sub_installed, installed.ifBlank { u.latest })
                ready -> ctx.getString(R.string.upd_sub_ready, u.latest)
                installed == null -> ctx.getString(R.string.plg_sub_new, u.latest, size)
                else -> ctx.getString(R.string.plg_sub_update, installed, u.latest, size)
            }
            action.isEnabled = true
            action.alpha = 1f
            action.isClickable = true
            when {
                fraction != null -> {
                    action.text = if (fraction < 0) "…" else "${(fraction * 100).toInt()}%"
                    action.setTextColor(Palette.color(R.color.text_secondary))
                    action.background = null
                    action.setOnClickListener(null)
                    action.isClickable = false
                }
                installed != null && !newer -> {
                    action.setText(R.string.plg_installed)
                    action.setTextColor(Palette.color(R.color.text_secondary))
                    action.background = ContextCompat.getDrawable(ctx, R.drawable.bg_pill_ghost)
                    action.setOnClickListener(null)
                    action.isEnabled = false
                    action.isClickable = false
                    action.alpha = 0.5f
                }
                ready -> {
                    action.setText(R.string.upd_install)
                    action.setTextColor(accentColor)
                    action.background = ContextCompat.getDrawable(ctx, R.drawable.bg_pill_ghost)
                    action.setOnClickListener { install(u) }
                }
                installed == null -> {
                    action.setText(R.string.upd_download)
                    action.setTextColor(Palette.color(R.color.text_primary))
                    action.background = ContextCompat.getDrawable(ctx, R.drawable.bg_pill_ghost)
                    action.setOnClickListener { download(u) }
                }
                else -> {
                    action.setText(R.string.plg_update)
                    action.setTextColor(accentColor)
                    action.background = ContextCompat.getDrawable(ctx, R.drawable.bg_pill_ghost)
                    action.setOnClickListener { download(u, thenInstall = true) }
                }
            }
        }
    }

    // ------------------------------------------------------------------ Display → Plugin order

    private var orderIcons: List<android.widget.ImageView> = emptyList()
    /** The list opens from its row (closed by default: it's long with many plugins). */
    private var pluginOrderOpen = false

    private fun renderPluginOrder() {
        val v = root ?: return
        val ctx = v.context
        val list = com.drivedeck.launcher.plugin.Plugins.ordered(plugins(), repo.current.pluginOrder)
        v.findViewById<View>(R.id.set_plugin_order).visibility = if (list.size < 2) View.GONE else View.VISIBLE
        valueRow(
            v, R.id.set_plugin_order, R.string.set_plugin_order,
            if (pluginOrderOpen) ctx.getString(R.string.set_plugin_order_done) else ctx.getString(R.string.set_plugin_order_value, list.size),
        )
        val box = v.findViewById<ViewGroup>(R.id.plugin_order_list)
        box.removeAllViews()
        box.visibility = if (list.size < 2 || !pluginOrderOpen) View.GONE else View.VISIBLE
        if (list.size < 2 || !pluginOrderOpen) { orderIcons = emptyList(); return }
        val inflater = LayoutInflater.from(ctx)
        val icons = ArrayList<android.widget.ImageView>()
        val color = accent()
        list.forEachIndexed { i, p ->
            val row = inflater.inflate(R.layout.item_plugin_order, box, false)
            row.findViewById<TextView>(R.id.order_pos).text = "${i + 1}"
            row.findViewById<TextView>(R.id.order_name).text = p.name
            row.findViewById<android.widget.ImageView>(R.id.order_icon).apply {
                val d = p.tileIcon?.constantState?.newDrawable(ctx.resources)?.mutate()
                if (d != null) setImageDrawable(d) else setImageResource(R.drawable.ic_plugins)
                imageTintList = ColorStateList.valueOf(color)
                icons += this
            }
            fun arrow(id: Int, enabled: Boolean, to: Int) = row.findViewById<View>(id).apply {
                isEnabled = enabled
                alpha = if (enabled) 1f else 0.3f
                setOnClickListener { if (enabled) movePlugin(list, i, to) }
            }
            arrow(R.id.order_up, i > 0, i - 1)
            arrow(R.id.order_down, i < list.size - 1, i + 1)
            Fonts.applyTo(row)
            box.addView(row)
        }
        orderIcons = icons
    }

    private fun movePlugin(list: List<com.drivedeck.launcher.plugin.PluginInfo>, from: Int, to: Int) {
        val order = list.map { it.packageName }.toMutableList()
        if (from !in order.indices || to !in order.indices) return
        order.add(to, order.removeAt(from))
        repo.update { it.copy(pluginOrder = order) }
        renderPluginOrder()
    }

    private fun install(u: Updater.Update) {
        val ctx = root?.context ?: return
        val file = Updater.downloaded(ctx, u) ?: return download(u)
        val msg = when (Updater.install(ctx, file)) {
            Updater.InstallResult.STARTED -> return
            Updater.InstallResult.NEEDS_PERMISSION -> R.string.upd_allow
            Updater.InstallResult.FAILED -> R.string.upd_install_failed
        }
        android.widget.Toast.makeText(ctx, msg, android.widget.Toast.LENGTH_LONG).show()
    }

    private fun renderUpdates() {
        val v = root ?: return
        val ctx = v.context
        valueRow(
            v, R.id.set_updates, R.string.set_updates,
            when (check) {
                Check.IDLE -> ctx.getString(R.string.upd_tap)
                Check.CHECKING -> ctx.getString(R.string.upd_checking)
                Check.FAILED -> if (checkError.isEmpty()) ctx.getString(R.string.upd_offline) else ctx.getString(R.string.upd_failed, checkError)
                Check.DONE -> if (updates.isEmpty()) ctx.getString(R.string.upd_none) else ctx.getString(R.string.upd_found, updates.size)
            },
        )
        val box = v.findViewById<ViewGroup>(R.id.update_list)
        val list = if (check == Check.DONE) updates else emptyList()
        box.visibility = if (list.isEmpty()) View.GONE else View.VISIBLE
        val keys = list.map { it.fileName }
        if (keys != updateKeys) {
            box.removeAllViews()
            val inflater = LayoutInflater.from(ctx)
            for (u in list) {
                val row = inflater.inflate(R.layout.item_map_row, box, false)
                Fonts.applyTo(row)
                box.addView(row)
            }
            updateKeys = keys
        }
        val accentColor = accent()
        list.forEachIndexed { i, u ->
            val row = box.getChildAt(i)
            row.findViewById<TextView>(R.id.row_title).text = u.name
            val size = if (u.size > 0) Formatter.formatShortFileSize(ctx, u.size) else "?"
            val progress = row.findViewById<ProgressLineView>(R.id.row_progress)
            val action = row.findViewById<TextView>(R.id.row_action)
            val sub = row.findViewById<TextView>(R.id.row_sub)
            val fraction = downloading[u.fileName]
            val ready = fraction == null && Updater.downloaded(ctx, u) != null
            progress.accent = accentColor
            progress.visibility = if (fraction != null) View.VISIBLE else View.GONE
            if (fraction != null) progress.fraction = fraction.coerceAtLeast(0f)
            sub.text = when {
                fraction != null -> ctx.getString(R.string.upd_sub_progress, u.installed ?: "–", u.latest)
                ready -> ctx.getString(R.string.upd_sub_ready, u.latest)
                u.installed == null -> ctx.getString(R.string.upd_sub_new, u.latest, size)
                else -> ctx.getString(R.string.upd_sub_update, u.installed, u.latest, size)
            }
            when {
                fraction != null -> {
                    action.text = if (fraction < 0) "…" else "${(fraction * 100).toInt()}%"
                    action.setTextColor(Palette.color(R.color.text_secondary))
                    action.background = null
                    action.setOnClickListener(null)
                    action.isClickable = false
                }
                ready -> {
                    action.setText(R.string.upd_install)
                    action.setTextColor(accentColor)
                    action.background = ContextCompat.getDrawable(ctx, R.drawable.bg_pill_ghost)
                    action.setOnClickListener { install(u) }
                }
                else -> {
                    action.setText(R.string.upd_download)
                    action.setTextColor(Palette.color(R.color.text_primary))
                    action.background = ContextCompat.getDrawable(ctx, R.drawable.bg_pill_ghost)
                    action.setOnClickListener { download(u) }
                }
            }
        }
    }

    // ------------------------------------------------------------------ rows

    private val sections = mutableListOf<Pair<Int, Int>>() // header id → body id

    /**
     * One settings section: a tile on the overview that opens a page with only
     * that section, topped by a back row (the old header, chevron pointing left).
     */
    private fun section(root: View, tileId: Int, icon: Int, headerId: Int, bodyId: Int, title: Int, sub: Int) {
        sections += headerId to bodyId
        root.findViewById<View>(tileId).apply {
            findViewById<android.widget.ImageView>(R.id.tile_icon).setImageResource(icon)
            findViewById<TextView>(R.id.tile_title).setText(title)
            findViewById<TextView>(R.id.tile_sub).setText(sub)
            setOnClickListener { showSection(headerId) }
        }
        val h = root.findViewById<View>(headerId)
        h.findViewById<TextView>(R.id.header_title).setText(title)
        h.contentDescription = h.context.getString(R.string.set_back)
        val chevron = h.findViewById<View>(R.id.header_chevron)
        (chevron.parent as ViewGroup).apply { removeView(chevron); addView(chevron, 0) }
        chevron.rotation = 90f // points left: "back"
        h.setOnClickListener { showSection(0) }
    }

    private fun showSection(headerId: Int) {
        val v = root ?: return
        openSection = headerId
        v.findViewById<View>(R.id.settings_tiles).visibility = if (headerId == 0) View.VISIBLE else View.GONE
        val scroll = v.findViewById<android.widget.ScrollView>(R.id.settings_scroll)
        scroll.visibility = if (headerId == 0) View.GONE else View.VISIBLE
        for ((h, b) in sections) {
            val vis = if (h == headerId) View.VISIBLE else View.GONE
            v.findViewById<View>(h).visibility = vis
            v.findViewById<View>(b).visibility = vis
        }
        scroll.scrollTo(0, 0)
    }

    /** Back: from a section page to the overview. @return true if handled. */
    fun back(): Boolean {
        if (openSection == 0 || root == null) return false
        showSection(0)
        return true
    }

    private fun toggleRow(root: View, id: Int, title: Int, sub: Int, checked: Boolean, onChange: (Boolean) -> Unit): ToggleView {
        val row = root.findViewById<View>(id)
        row.findViewById<TextView>(R.id.row_title).setText(title)
        row.findViewById<TextView>(R.id.row_sub).setText(sub)
        val toggle = row.findViewById<ToggleView>(R.id.row_toggle)
        toggle.setChecked(checked, animate = false)
        toggle.onCheckedChange = onChange
        row.setOnClickListener { toggle.performClick() }
        return toggle
    }

    private fun segmentedRow(root: View, id: Int, title: Int, options: Array<String>, selected: Int, onSelect: (Int) -> Unit) {
        val row = root.findViewById<View>(id)
        row.findViewById<TextView>(R.id.row_title).setText(title)
        row.findViewById<SegmentedView>(R.id.row_segmented).apply {
            setOptions(options)
            select(selected, animate = false)
            onSelected = onSelect
        }
    }

    private fun valueRow(root: View, id: Int, title: Int, value: String) {
        val row = root.findViewById<View>(id)
        row.findViewById<TextView>(R.id.row_title).setText(title)
        row.findViewById<TextView>(R.id.row_value).text = value
    }

    private fun versionText(ctx: Context): String {
        val info = ctx.packageManager.getPackageInfo(ctx.packageName, 0)
        val code = PackageInfoCompat.getLongVersionCode(info)
        // versionCode = base * 10 + ABI code (see app/build.gradle.kts).
        val apk = when ((code % 10).toInt()) {
            1 -> "armeabi-v7a"
            2 -> "x86"
            3 -> "arm64-v8a"
            4 -> "x86_64"
            else -> "universal"
        }
        @Suppress("DEPRECATION")
        val cpu = if (Build.VERSION.SDK_INT >= 21) Build.SUPPORTED_ABIS.firstOrNull() ?: "?" else Build.CPU_ABI
        return ctx.getString(R.string.set_version_value, info.versionName ?: "", code.toInt(), "$apk APK on $cpu")
    }

    private fun memoryText(ctx: Context): String {
        val am = ctx.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val mi = ActivityManager.MemoryInfo()
        am.getMemoryInfo(mi)
        return ctx.getString(
            R.string.set_memory_value,
            Formatter.formatShortFileSize(ctx, mi.availMem),
            Formatter.formatShortFileSize(ctx, mi.totalMem),
        )
    }
}
