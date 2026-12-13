package com.drivedeck.plugin.youtube

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import android.widget.ImageView
import java.io.File
import java.util.concurrent.Executors

/** Video thumbnails: memory + disk cache, loaded off the main thread. */
internal object Thumbs {
    private const val PX = 320
    private val memory = object : LruCache<String, Bitmap>(10 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap) = value.byteCount
    }
    private val pool = Executors.newFixedThreadPool(3) { r -> Thread(r, "youtube-thumbs").apply { isDaemon = true } }
    private val pending = HashSet<String>()

    fun load(context: Context, view: ImageView, url: String) {
        view.tag = url
        memory.get(url)?.let { view.setImageBitmap(it); return }
        view.setImageDrawable(null)
        if (!pending.add(url)) {
            Bg.main.postDelayed({ if (view.tag == url) memory.get(url)?.let { view.setImageBitmap(it) } }, 1500)
            return
        }
        val cache = File(context.cacheDir, "thumbs").apply { mkdirs() }
        pool.execute {
            val bmp = runCatching { fetch(cache, url) }.getOrNull()
            Bg.main.post {
                pending -= url
                if (bmp == null) return@post
                memory.put(url, bmp)
                if (view.tag == url) view.setImageBitmap(bmp)
            }
        }
    }

    private fun fetch(cache: File, url: String): Bitmap? {
        val f = File(cache, Integer.toHexString(url.hashCode()) + ".img")
        if (f.length() <= 0) {
            if (!Net.fetch(url, f)) return null
            cache.listFiles()?.takeIf { it.size > 600 }?.sortedBy { it.lastModified() }?.take(150)?.forEach { it.delete() }
        }
        val bytes = f.readBytes()
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth <= 0) return null
        var sample = 1
        while (bounds.outWidth / (sample * 2) >= PX) sample *= 2
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.RGB_565
        })
    }
}
