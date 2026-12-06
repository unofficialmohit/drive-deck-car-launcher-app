package com.drivedeck.launcher.stage

import com.drivedeck.launcher.ui.Palette
import android.app.Application
import android.content.res.ColorStateList
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.TextView
import androidx.core.content.ContextCompat
import com.drivedeck.launcher.R
import com.drivedeck.launcher.drive.DriveState
import com.drivedeck.launcher.drive.GpsStatus
import com.drivedeck.launcher.map.MapEngine
import com.drivedeck.launcher.map.PositionLayer
import com.drivedeck.launcher.maps.MapFiles
import org.mapsforge.core.model.LatLong
import org.mapsforge.core.model.MapPosition
import org.mapsforge.map.android.graphics.AndroidGraphicFactory
import org.mapsforge.map.android.rendertheme.AssetsRenderTheme
import org.mapsforge.map.android.util.AndroidUtil
import org.mapsforge.map.android.view.MapView
import org.mapsforge.map.datastore.MultiMapDataStore
import org.mapsforge.map.layer.cache.FileSystemTileCache
import org.mapsforge.map.layer.cache.InMemoryTileCache
import org.mapsforge.map.layer.cache.TileCache
import org.mapsforge.map.layer.cache.TwoLevelTileCache
import org.mapsforge.map.layer.renderer.TileRendererLayer
import org.mapsforge.map.reader.MapFile
import org.mapsforge.map.view.InputListener
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Live offline map (Mapsforge) over every downloaded .map file.
 *
 *  - Follow mode keeps the car centred; a pan pauses it for 10 s, then it
 *    re-centres by itself (or immediately with the locate button).
 *  - Small in-memory tile cache (just what the screen needs) + ~50 MB disk cache.
 *  - Everything (MapView, layers, caches, open map files) is destroyed
 *    when leaving the tab, so the rest of the app runs lean.
 */
class MapStage(
    private val app: Application,
    parentScope: CoroutineScope,
    private val openOfflineMaps: () -> Unit,
    private var accent: Int,
    private var lastState: DriveState,
    /** Asks the activity to enter (true) or leave (false) full-screen map. */
    private val onFullscreen: (Boolean) -> Unit,
) : Stage(StageId.MAP) {

    private var fullscreenButton: ImageButton? = null
    private var isFullscreen = false
    private var stageRoot: View? = null

    /** Cancelled with the screen, so a slow map-file open can't outlive it. */
    private val stageJob = SupervisorJob(parentScope.coroutineContext[Job])
    private val scope = CoroutineScope(parentScope.coroutineContext + stageJob)
    private var loadJob: Job? = null
    private var builtLight = Palette.current.isLight

    private var mapView: MapView? = null
    private var positionLayer: PositionLayer? = null
    private var followLabel: TextView? = null
    private var recenter: ImageButton? = null
    private var emptyAction: View? = null
    private var accentIcons: List<ImageButton> = emptyList()
    private var controls: View? = null

    private val handler = Handler(Looper.getMainLooper())
    private var following = true
    private var freeUntil = 0L
    private var shownFollowText: String? = null
    private val colorSecondary: Int get() = Palette.color(R.color.text_secondary)

    private val ticker = object : Runnable {
        override fun run() {
            if (!following && SystemClock.uptimeMillis() >= freeUntil) resumeFollow()
            renderFollow()
            if (!following) handler.postDelayed(this, 1_000L)
        }
    }

    override fun createView(inflater: LayoutInflater, parent: ViewGroup): View {
        val v = inflater.inflate(R.layout.stage_map, parent, false)
        val ctx = v.context
        followLabel = v.findViewById(R.id.map_follow)
        controls = v.findViewById(R.id.map_controls)
        stageRoot = v
        recenter = v.findViewById<ImageButton>(R.id.map_recenter).apply { setOnClickListener { zoomToMe() } }
        fullscreenButton = v.findViewById<ImageButton>(R.id.map_fullscreen).apply {
            setOnClickListener { onFullscreen(!isFullscreen) }
        }
        v.findViewById<View>(R.id.map_zoom_in).setOnClickListener { mapView?.model?.mapViewPosition?.zoomIn() }
        v.findViewById<View>(R.id.map_zoom_out).setOnClickListener { mapView?.model?.mapViewPosition?.zoomOut() }
        v.findViewById<View>(R.id.map_empty_action).setOnClickListener { openOfflineMaps() }
        // Follow the live (speed) accent: the "Get offline maps" pill and the map buttons.
        emptyAction = v.findViewById(R.id.map_empty_action)
        accentIcons = listOf(R.id.map_fullscreen, R.id.map_zoom_in, R.id.map_zoom_out).map { v.findViewById(it) }

        controls?.visibility = View.INVISIBLE
        onAccent(accent)
        loadMap(v)
        return v
    }

    private fun loadMap(root: View) {
        loadJob?.cancel()
        val light = Palette.current.isLight
        builtLight = light
        // Listing and opening map files touches storage: never on the main thread.
        loadJob = scope.launch {
            val (store, anyFiles) = withContext(Dispatchers.IO) { openStore(app) }
            if (store == null) {
                showEmpty(root, damaged = anyFiles)
            } else {
                buildMap(root, store, light)
                controls?.visibility = View.VISIBLE
            }
            render(lastState)
        }
    }

    /** Background thread. @return the data store (null if nothing opened) and whether any .map files exist. */
    private fun openStore(ctx: android.content.Context): Pair<MultiMapDataStore?, Boolean> {
        val maps = MapFiles.list(ctx)
        val store = MultiMapDataStore(MultiMapDataStore.DataPolicy.DEDUPLICATE)
        var opened = 0
        for (m in maps) {
            if (!m.valid) continue
            try {
                store.addMapDataStore(MapFile(m.file), false, false)
                opened++
            } catch (e: Exception) {
                // Damaged file: skip it, the others still render.
            }
        }
        if (opened == 0) {
            store.close()
            return null to maps.isNotEmpty()
        }
        return store to true
    }

    private fun buildMap(root: View, store: MultiMapDataStore, light: Boolean) {
        MapEngine.init(app)
        val ctx = root.context
        val bg = if (light) MAP_BACKGROUND_LIGHT else MAP_BACKGROUND_DARK
        val theme = if (light) THEME_LIGHT else THEME_DARK

        val mv = MapView(ctx)
        mv.isClickable = true
        mv.setBuiltInZoomControls(false)
        mv.mapScaleBar.isVisible = false
        mv.model.displayModel.setBackgroundColor(bg)
        mv.setBackgroundColor(bg)
        mv.setZoomLevelMin(ZOOM_MIN)
        mv.setZoomLevelMax(ZOOM_MAX)

        val layer = TileRendererLayer(createTileCache(mv, light), store, mv.model.mapViewPosition, AndroidGraphicFactory.INSTANCE)
        layer.setXmlRenderTheme(AssetsRenderTheme(ctx.assets, "", theme))
        mv.layerManager.layers.add(layer)

        val position = PositionLayer(ctx.resources.displayMetrics.density)
        position.setAccent(accent) // built after onAccent() ran (map opens asynchronously)
        position.setLight(light)
        mv.layerManager.layers.add(position)
        positionLayer = position

        // Start where the car is, else where we last looked, else the map's own start.
        val lat = lastState.latitude ?: MapEngine.lastLat
        val lon = lastState.longitude ?: MapEngine.lastLon
        val start = if (lat != null && lon != null) LatLong(lat, lon)
        else store.startPosition() ?: store.boundingBox()?.centerPoint
        // Not animated: an animated zoom would be cut short by the first follow pan.
        if (start != null) {
            mv.model.mapViewPosition.setMapPosition(MapPosition(start, MapEngine.lastZoom), false)
        } else {
            mv.model.mapViewPosition.setZoomLevel(MapEngine.lastZoom, false)
        }

        mv.addInputListener(object : InputListener {
            override fun onMoveEvent() = onUserPanned()
            override fun onZoomEvent() = Unit
        })

        root.findViewById<FrameLayout>(R.id.map_container).apply {
            addView(mv, 0, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
            background = null // the map paints every pixel: avoid one layer of overdraw
        }
        mapView = mv
    }

    /** Tiny RAM cache (one screen + overdraw) in front of a ~50 MB persistent disk cache. */
    private fun createTileCache(mv: MapView, light: Boolean): TileCache {
        val ctx = mv.context
        val tileSize = mv.model.displayModel.tileSize
        val memoryTiles = AndroidUtil.getMinimumCacheSize(ctx, tileSize, mv.model.frameBufferModel.overdrawFactor, 1f)
        // PNG tiles average roughly 0.3 bytes per pixel.
        val bytesPerTile = (tileSize.toLong() * tileSize * 3 / 10).coerceAtLeast(8_000L)
        val diskTiles = (DISK_CACHE_BYTES / bytesPerTile).toInt().coerceIn(200, 4_000)
        // Separate light and dark tile caches so cached PNG tiles never bleed across themes.
        val dir = File(ctx.cacheDir, if (light) TILE_CACHE_LIGHT else TILE_CACHE_DARK)
        return TwoLevelTileCache(
            InMemoryTileCache(memoryTiles),
            FileSystemTileCache(diskTiles, dir, AndroidGraphicFactory.INSTANCE, true),
        )
    }

    private fun showEmpty(root: View, damaged: Boolean) {
        root.findViewById<View>(R.id.map_empty).visibility = View.VISIBLE
        root.findViewById<View>(R.id.map_attribution).visibility = View.GONE
        controls?.visibility = View.GONE
        if (damaged) root.findViewById<TextView>(R.id.map_empty_body).setText(R.string.map_empty_damaged)
    }

    override fun onVisible() {
        onThemeChanged()
        renderFollow()
        if (!following) handler.post(ticker)
    }

    override fun onHidden() {
        handler.removeCallbacks(ticker)
        saveCamera()
    }

    override fun onDestroyView() {
        emptyAction = null
        accentIcons = emptyList()
        stageJob.cancel()
        loadJob = null
        handler.removeCallbacks(ticker)
        saveCamera()
        destroyMapView(stageRoot)
        followLabel = null
        fullscreenButton = null
        stageRoot = null
        recenter = null
        controls = null
        shownFollowText = null
    }

    private fun destroyMapView(root: View?) {
        mapView?.let { mv ->
            root?.findViewById<FrameLayout>(R.id.map_container)?.removeView(mv)
            mv.destroyAll() // layers, tile caches, label store, open map files
            com.drivedeck.launcher.LeakWatch.watch(mv, "MapView destroyed")
            AndroidGraphicFactory.clearResourceMemoryCache()
            // Render threads may still hand a last tile back to the pool; drain shortly after.
            handler.postDelayed({ MapEngine.releaseTileBitmaps() }, POOL_DRAIN_DELAY_MS)
        }
        mapView = null
        positionLayer = null
    }

    /** Rebuilds the map when light/dark polarity changes while the stage is active. */
    fun onThemeChanged() {
        val root = stageRoot ?: return
        val light = Palette.current.isLight
        if (light == builtLight) return
        if (mapView == null && loadJob?.isActive != true) {
            builtLight = light
            return
        }
        saveCamera()
        destroyMapView(root)
        shownFollowText = null
        controls?.visibility = View.INVISIBLE
        loadMap(root)
    }

    // ------------------------------------------------------------------ input from activity

    fun render(state: DriveState) {
        lastState = state
        val lat = state.latitude
        val lon = state.longitude
        positionLayer?.update(lat, lon, state.bearing, isStale = state.gpsStatus != GpsStatus.FIXED)
        if (following && lat != null && lon != null && state.gpsStatus == GpsStatus.FIXED) {
            mapView?.model?.mapViewPosition?.animateTo(LatLong(lat, lon))
        }
        renderFollow()
    }

    fun onAccent(color: Int) {
        accent = color
        positionLayer?.setAccent(color)
        emptyAction?.backgroundTintList = ColorStateList.valueOf(color)
        accentIcons.forEach { it.imageTintList = ColorStateList.valueOf(color) }
        recenter?.imageTintList = ColorStateList.valueOf(if (following) color else colorSecondary)
    }

    /** Called from onTrimMemory (phase 9 builds on this). */
    fun trimMemory() {
        AndroidGraphicFactory.clearResourceMemoryCache()
        MapEngine.releaseTileBitmaps() // pooled bitmaps are unused by definition
    }

    // ------------------------------------------------------------------ follow mode

    private fun onUserPanned() {
        following = false
        freeUntil = SystemClock.uptimeMillis() + FOLLOW_PAUSE_MS
        onAccent(accent)
        handler.removeCallbacks(ticker)
        handler.post(ticker)
    }

    /** Activity entered/left full screen: drop the stage margins and swap the icon. */
    fun setFullscreen(on: Boolean) {
        isFullscreen = on
        // The speed panel (with its clock) is hidden in full screen: show our own.
        stageRoot?.findViewById<android.widget.TextClock>(R.id.map_clock)?.apply {
            visibility = if (on) View.VISIBLE else View.GONE
            val pattern = if (com.drivedeck.launcher.settings.SettingsRepository.get(context).current.use24h) "HH:mm" else "h:mm a"
            format12Hour = pattern
            format24Hour = pattern
        }
        fullscreenButton?.apply {
            setImageResource(if (on) R.drawable.ic_fullscreen_exit else R.drawable.ic_fullscreen)
            contentDescription = context.getString(if (on) R.string.map_fullscreen_exit else R.string.map_fullscreen)
        }
        (stageRoot?.layoutParams as? ViewGroup.MarginLayoutParams)?.let { lp ->
            val m = if (on) 0 else stageRoot!!.resources.getDimensionPixelSize(R.dimen.gutter)
            lp.topMargin = m
            lp.bottomMargin = m
            stageRoot!!.layoutParams = lp
        }
    }

    /** Locate button: follow again and zoom to street level on the car (closer zoom is kept). */
    private fun zoomToMe() {
        val lat = lastState.latitude
        val lon = lastState.longitude
        val pos = mapView?.model?.mapViewPosition
        if (lat == null || lon == null || pos == null) {
            resumeFollow() // no fix yet: shows "Waiting for GPS"
            return
        }
        following = true
        handler.removeCallbacks(ticker)
        onAccent(accent)
        val zoom = maxOf(pos.zoomLevel.toInt(), LOCATE_ZOOM.toInt()).toByte()
        pos.setMapPosition(MapPosition(LatLong(lat, lon), zoom), true)
        renderFollow()
    }

    private fun resumeFollow() {
        following = true
        handler.removeCallbacks(ticker)
        onAccent(accent)
        val lat = lastState.latitude
        val lon = lastState.longitude
        if (lat != null && lon != null) mapView?.model?.mapViewPosition?.animateTo(LatLong(lat, lon))
        renderFollow()
    }

    private fun renderFollow() {
        val label = followLabel ?: return
        if (mapView == null) {
            label.visibility = View.GONE
            return
        }
        val ctx = label.context
        val text = when {
            !following -> ctx.getString(
                R.string.map_free,
                ((freeUntil - SystemClock.uptimeMillis() + 999) / 1000).coerceAtLeast(0).toInt(),
            )
            lastState.gpsStatus != GpsStatus.FIXED -> ctx.getString(R.string.map_no_fix)
            else -> ctx.getString(R.string.map_following)
        }
        if (text == shownFollowText) return
        shownFollowText = text
        label.text = text
        label.visibility = View.VISIBLE
    }

    private fun saveCamera() {
        val pos = mapView?.model?.mapViewPosition ?: return
        val c = pos.center ?: return
        MapEngine.lastLat = c.latitude
        MapEngine.lastLon = c.longitude
        MapEngine.lastZoom = pos.zoomLevel
    }

    companion object {
        private const val THEME_DARK = "render/drivedeck_dark.xml"
        private const val THEME_LIGHT = "render/drivedeck_light.xml"
        private const val TILE_CACHE_DARK = "maptiles"
        private const val TILE_CACHE_LIGHT = "maptiles_light"
        private const val MAP_BACKGROUND_DARK = 0xFF12161B.toInt()
        private const val MAP_BACKGROUND_LIGHT = 0xFFF2F1EE.toInt()
        private const val ZOOM_MIN: Byte = 5
        private const val ZOOM_MAX: Byte = 20
        private const val LOCATE_ZOOM: Byte = 17 // street level
        private const val FOLLOW_PAUSE_MS = 10_000L
        private const val DISK_CACHE_BYTES = 50L * 1024 * 1024
        private const val POOL_DRAIN_DELAY_MS = 1_500L
    }
}
