package com.drivedeck.launcher.stage

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextClock
import android.widget.TextView
import com.drivedeck.launcher.R
import com.drivedeck.launcher.apps.AppEntry
import com.drivedeck.launcher.apps.AppList
import com.drivedeck.launcher.apps.IconCache
import com.drivedeck.launcher.ui.Fonts
import android.widget.LinearLayout
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.drivedeck.launcher.drive.AudioSource
import com.drivedeck.launcher.drive.DriveState

/** Home: large time + date and big tiles (Map, Music, Bluetooth). Nothing else. */
class HomeStage(
    private val use24h: Boolean,
    private val navigate: (StageId) -> Unit,
    private val openMusic: () -> Unit,
    private val openBluetooth: () -> Unit,
    private val openClock: () -> Unit,
    parentScope: CoroutineScope,
    /** Saved favourite keys (Settings → Favourite apps), in order. */
    private val favourites: List<String>,
    private val openApp: (AppEntry) -> Unit,
    private var lastState: DriveState,
    private val useMph: Boolean = false,
) : Stage(StageId.HOME) {

    private val stageJob = SupervisorJob(parentScope.coroutineContext[Job])
    private val scope = CoroutineScope(parentScope.coroutineContext + stageJob)
    private var favRow: LinearLayout? = null

    private var btSub: TextView? = null
    private var btTile: View? = null
    private var btGap: View? = null
    private var shownBtSub: String? = null

    override fun createView(inflater: LayoutInflater, parent: ViewGroup): View {
        val root = inflater.inflate(R.layout.stage_home, parent, false)
        // Force the user's 12/24 h choice regardless of the system setting.
        root.findViewById<TextClock>(R.id.home_time).apply {
            val pattern = if (use24h) "HH:mm" else "h:mm"
            format12Hour = pattern
            format24Hour = pattern
            // Tap the time (or the date) for a full-screen clock.
            contentDescription = root.resources.getString(R.string.full_clock_open)
            setOnClickListener { openClock() }
        }
        root.findViewById<View>(R.id.home_date).setOnClickListener { openClock() }
        bindTile(root, R.id.tile_map, R.drawable.ic_map, R.string.tile_map, R.string.tile_map_sub, StageId.MAP)
        bindTile(root, R.id.tile_music, R.drawable.ic_music, R.string.tile_music, R.string.tile_music_sub, null)
        root.findViewById<View>(R.id.tile_music).setOnClickListener { openMusic() }
        bindTile(root, R.id.tile_bluetooth, R.drawable.ic_bluetooth, R.string.tile_bluetooth, R.string.tile_bt_off, null)
        btTile = root.findViewById<View>(R.id.tile_bluetooth).apply {
            setOnClickListener { openBluetooth() }
            btSub = findViewById(R.id.tile_sub)
        }
        btGap = root.findViewById(R.id.tile_bluetooth_gap)
        favRow = root.findViewById(R.id.home_favs)
        loadFavourites(inflater)
        fitClock(root)
        render(lastState)
        tileIcons = com.drivedeck.launcher.ui.TileAccent.collect(root)
        return root
    }

    /**
     * Short screens + favourites row: shrink the big time until time + date fit
     * the space left above the row (never grows past the designed size).
     */
    private fun fitClock(root: View) {
        val box = root.findViewById<View>(R.id.home_clock_box)
        val time = root.findViewById<TextView>(R.id.home_time)
        val date = root.findViewById<View>(R.id.home_date)
        val designPx = time.textSize
        box.addOnLayoutChangeListener { _, _, top, _, bottom, _, oldTop, _, oldBottom ->
            if (bottom - top == oldBottom - oldTop) return@addOnLayoutChangeListener
            val available = (bottom - top) - date.height - (date.layoutParams as ViewGroup.MarginLayoutParams).topMargin
            // Text height ≈ 1.2 × text size with includeFontPadding off.
            val fitPx = (available / 1.2f).coerceAtLeast(designPx * 0.4f)
            val target = minOf(designPx, fitPx)
            if (kotlin.math.abs(time.textSize - target) > 1f) {
                time.post { time.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, target) }
            }
        }
    }

    /** Favourite apps row: resolved and iconised off the main thread, then shown centred. */
    private fun loadFavourites(inflater: LayoutInflater) {
        if (favourites.isEmpty()) return
        val row = favRow ?: return
        val app = row.context.applicationContext
        scope.launch {
            val apps = withContext(Dispatchers.IO) {
                AppList.resolve(app, favourites).map { it to IconCache.load(app, it) }
            }
            val target = favRow ?: return@launch
            target.removeAllViews()
            for ((entry, icon) in apps) {
                val cell = inflater.inflate(R.layout.item_fav_home, target, false)
                Fonts.applyTo(cell)
                cell.findViewById<android.widget.ImageView>(R.id.fav_icon).setImageBitmap(icon)
                cell.findViewById<TextView>(R.id.fav_label).text = entry.label
                cell.contentDescription = entry.label
                cell.setOnClickListener { openApp(entry) }
                target.addView(cell)
            }
            target.visibility = if (apps.isEmpty()) View.GONE else View.VISIBLE
        }
    }

    override fun onDestroyView() {
        tileIcons = emptyList()
        stageJob.cancel()
        favRow = null
        btSub = null
        btTile = null
        btGap = null
        shownBtSub = null
    }

    /** Live subtitle for the Bluetooth tile: not connected / device name / what's playing. */
    fun render(state: DriveState) {
        lastState = state
        // Settings → Bluetooth music off: no Bluetooth tile at all.
        val vis = if (state.btEnabled) View.VISIBLE else View.GONE
        btTile?.visibility = vis
        btGap?.visibility = vis
        val sub = btSub ?: return
        val ctx = sub.context
        val btPlaying = state.audioSource == AudioSource.BLUETOOTH && state.isPlaying
        val text = when {
            !state.btConnected -> ctx.getString(R.string.tile_bt_off)
            // The phone's current song (title read over AVRCP), e.g. "Kesariya · Arijit Singh".
            btPlaying && state.track != null -> if (state.track.artist.isNotBlank()) {
                ctx.getString(R.string.mini_title_format, state.track.title, state.track.artist)
            } else {
                state.track.title
            }
            btPlaying && !state.btDeviceName.isNullOrBlank() -> ctx.getString(R.string.tile_bt_playing, state.btDeviceName)
            btPlaying -> ctx.getString(R.string.tile_bt_playing_plain)
            !state.btDeviceName.isNullOrBlank() -> state.btDeviceName
            else -> ctx.getString(R.string.tile_bt_connected)
        }
        if (text == shownBtSub) return
        shownBtSub = text
        sub.text = text
    }

    private var tileIcons: List<ImageView> = emptyList()

    /** Live accent (speed colour when enabled) for the tile icons. */
    fun onAccent(color: Int) = com.drivedeck.launcher.ui.TileAccent.apply(tileIcons, color)

    private fun bindTile(root: View, id: Int, icon: Int, title: Int, sub: Int, target: StageId?) {
        val tile = root.findViewById<View>(id)
        tile.findViewById<ImageView>(R.id.tile_icon).setImageResource(icon)
        tile.findViewById<TextView>(R.id.tile_title).setText(title)
        tile.findViewById<TextView>(R.id.tile_sub).setText(sub)
        tile.contentDescription = root.resources.getString(title)
        if (target != null) tile.setOnClickListener { navigate(target) }
    }
}
