package com.drivedeck.plugin.online

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import android.widget.ImageView
import java.io.File
import java.util.concurrent.Executors

/** Cover thumbnails for the lists: memory + disk cache, loaded off the main thread. */
internal object Thumbs {
    private const val PX = 128
    private val memory = object : LruCache<String, Bitmap>(6 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap) = value.byteCount
    }
    private val pool = Executors.newFixedThreadPool(3) { r -> Thread(r, "online-thumbs").apply { isDaemon = true } }
    private val pending = HashSet<String>()

    /** Shows [url] in [view] (placeholder until loaded). The view's tag tracks what it should show. */
    fun load(context: Context, view: ImageView, url: String?, placeholder: () -> Unit) {
        view.tag = url
        if (url.isNullOrBlank()) {
            placeholder()
            return
        }
        memory.get(url)?.let {
            show(view, it)
            return
        }
        placeholder()
        if (!pending.add(url)) {
            // Already loading: check again when it's done.
            Bg.main.postDelayed({ if (view.tag == url) memory.get(url)?.let { show(view, it) } }, 1500)
            return
        }
        val cache = File(context.cacheDir, "thumbs").apply { mkdirs() }
        pool.execute {
            val bmp = runCatching { fetch(cache, url) }.getOrNull()
            Bg.main.post {
                pending -= url
                if (bmp == null) return@post
                memory.put(url, bmp)
                if (view.tag == url) show(view, bmp)
            }
        }
    }

    private fun show(view: ImageView, bmp: Bitmap) {
        view.imageTintList = null
        view.scaleType = ImageView.ScaleType.CENTER_CROP
        view.setImageBitmap(bmp)
    }

    private fun fetch(cache: File, url: String): Bitmap? {
        val bytes = if (url.startsWith("file://")) {
            File(url.removePrefix("file://")).readBytes()
        } else {
            val f = File(cache, Integer.toHexString(url.hashCode()) + ".img")
            if (f.length() > 0) f.readBytes() else {
                val tmp = File(cache, f.name + ".tmp")
                if (!Net.download(url, tmp, { false }) {}) return null
                tmp.renameTo(f)
                cache.listFiles()?.takeIf { it.size > 400 }?.sortedBy { it.lastModified() }?.take(100)?.forEach { it.delete() }
                f.readBytes()
            }
        }
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth <= 0) return null
        var sample = 1
        while (bounds.outWidth / (sample * 2) >= PX && bounds.outHeight / (sample * 2) >= PX) sample *= 2
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.RGB_565
        })
    }
}
