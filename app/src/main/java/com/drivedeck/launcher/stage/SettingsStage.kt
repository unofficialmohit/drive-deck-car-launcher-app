package com.drivedeck.launcher.stage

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
import com.drivedeck.launcher.maps.MapFiles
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
) : Stage(StageId.SETTINGS) {
    private companion object {
        /** Sections expanded; all start closed. */
        val openSections = mutableSetOf<Int>()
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

        header(v, R.id.header_display, R.id.body_display, R.string.set_display)

        // --- Favourite apps on Home (opens the picker)
        valueRow(
            v, R.id.set_favourites, R.string.set_favourites,
            ctx.getString(R.string.set_favourites_value, s.favouriteApps.size, Settings.MAX_FAVOURITES),
        )
        v.findViewById<View>(R.id.set_favourites).apply {
            setBackgroundResource(R.drawable.bg_row)
            setOnClickListener { openFavourites() }
        }
        header(v, R.id.header_audio, R.id.body_audio, R.string.set_audio)
        header(v, R.id.header_maps, R.id.body_maps, R.string.set_maps)
        header(v, R.id.header_about, R.id.body_about, R.string.set_about)

        // --- Speed colours
        val colorsToggle = toggleRow(v, R.id.set_speed_colors, R.string.set_speed_colors, R.string.set_speed_colors_sub, s.speedColors) { on ->
            repo.update { it.copy(speedColors = on) }
            refreshThresholds()
        }

        // --- Thresholds
        thresholdBlock = v.findViewById(R.id.threshold_block)
        colorBar = v.findViewById(R.id.color_bar)
        val jade = ContextCompat.getColor(ctx, R.color.speed_jade)
        val glacier = ContextCompat.getColor(ctx, R.color.speed_glacier)
        val ember = ContextCompat.getColor(ctx, R.color.speed_ember)
        val signal = ContextCompat.getColor(ctx, R.color.speed_signal)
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
            setBackgroundResource(R.drawable.bg_row)
            setOnClickListener { openOfflineMaps() }
        }

        toggles = arrayOf(colorsToggle, roadToggle, btToggle, volumeToggle, wifiToggle)
        refreshAudio()

        // --- About
        valueRow(v, R.id.set_version, R.string.set_version, versionText(ctx))
        valueRow(v, R.id.set_memory, R.string.set_memory, "")

        refreshThresholds()
        onAccent(accent())
        return v
    }

    override fun onVisible() {
        // Free RAM and map storage are read once per visit; cheap and good enough.
        val v = root ?: return
        valueRow(v, R.id.set_memory, R.string.set_memory, memoryText(v.context))
        val app = v.context.applicationContext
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
    }

    /** Toggles and the boost slider follow the live accent, like everything else. */
    fun onAccent(color: Int) {
        for (t in toggles) t.accent = color
        boostSlider?.activeColor = color
    }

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
    }

    // ------------------------------------------------------------------ rows

    /** Accordion section: tapping the header shows/hides [bodyId]. State survives stage switches. */
    private fun header(root: View, id: Int, bodyId: Int, title: Int) {
        val h = root.findViewById<View>(id)
        val body = root.findViewById<View>(bodyId)
        val chevron = h.findViewById<View>(R.id.header_chevron)
        h.findViewById<TextView>(R.id.header_title).setText(title)
        fun show(open: Boolean, animate: Boolean) {
            body.visibility = if (open) View.VISIBLE else View.GONE
            val r = if (open) 180f else 0f
            if (animate) chevron.animate().rotation(r).setDuration(150).start() else chevron.rotation = r
        }
        show(id in openSections, animate = false)
        h.setOnClickListener {
            val open = id !in openSections
            if (open) openSections.add(id) else openSections.remove(id)
            show(open, animate = true)
        }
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
