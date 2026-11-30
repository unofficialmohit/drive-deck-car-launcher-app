package com.drivedeck.launcher.apps

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.util.LruCache

/**
 * App icons rendered once at 48dp into an LruCache capped at ~4 MB.
 * [load] is blocking (call on a background thread); [get] is instant.
 */
object IconCache {
    private const val MAX_BYTES = 4 * 1024 * 1024

    private val cache = object : LruCache<String, Bitmap>(MAX_BYTES) {
        override fun sizeOf(key: String, value: Bitmap) = value.byteCount
    }

    fun get(key: String): Bitmap? = cache.get(key)

    fun load(context: Context, app: AppEntry): Bitmap? {
        cache.get(app.key)?.let { return it }
        return try {
            val pm = context.packageManager
            val drawable = pm.getActivityIcon(app.component)
            val size = (48 * context.resources.displayMetrics.density).toInt()
            // ARGB because icons have transparent corners; 48dp keeps it small.
            val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bmp)
            drawable.setBounds(0, 0, size, size)
            drawable.draw(canvas)
            cache.put(app.key, bmp)
            bmp
        } catch (e: Exception) {
            null
        } catch (e: OutOfMemoryError) {
            cache.evictAll()
            null
        }
    }

    /** onTrimMemory / leaving the drawer under pressure. */
    fun clear() = cache.evictAll()
}
