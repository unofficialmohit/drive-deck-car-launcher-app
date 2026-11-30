package com.drivedeck.launcher.map

import android.app.Application
import android.graphics.Bitmap
import org.mapsforge.core.util.Parameters
import org.mapsforge.map.android.graphics.AndroidGraphicFactory
import org.mapsforge.map.android.graphics.AndroidTileBitmap
import java.lang.ref.SoftReference

/** One-time Mapsforge setup, tuned for 1–1.5 GB head units. */
object MapEngine {
    @Volatile private var ready = false

    fun init(app: Application) {
        if (ready) return
        synchronized(this) {
            if (ready) return
            Parameters.ANDROID_32BIT_COLOR = false // RGB_565 tiles: half the memory
            Parameters.NUMBER_OF_THREADS = 2       // default is cores + 1; too many for weak CPUs
            Parameters.SQUARE_FRAME_BUFFER = false // wide screens: don't render a square buffer
            AndroidGraphicFactory.createInstance(app)
            ready = true
        }
    }

    /**
     * Mapsforge parks every released tile bitmap in a static pool of
     * SoftReferences (AndroidTileBitmap.reusableTileBitmaps) and never empties
     * it. Tile pixels live in native memory, so the GC sees no pressure and
     * the pool grows with every map visit. When the map is gone nothing can
     * be using those bitmaps, so recycle them all. Reflection is limited to
     * this one field and fails safe (does nothing) if the library changes.
     *
     * @return number of bitmaps freed
     */
    fun releaseTileBitmaps(): Int = try {
        val field = AndroidTileBitmap::class.java.getDeclaredField("reusableTileBitmaps")
        field.isAccessible = true
        @Suppress("UNCHECKED_CAST")
        val pool = field.get(null) as MutableMap<Int, MutableSet<SoftReference<Bitmap>>>
        var freed = 0
        synchronized(pool) {
            for (set in pool.values) {
                for (ref in set) {
                    ref.get()?.let {
                        if (!it.isRecycled) {
                            it.recycle()
                            freed++
                        }
                    }
                }
                set.clear()
            }
        }
        freed
    } catch (e: Throwable) {
        0
    }

    /** Last camera, so returning to the Map tab looks where you left it. */
    @Volatile var lastLat: Double? = null
    @Volatile var lastLon: Double? = null
    @Volatile var lastZoom: Byte = 16
}
