package com.drivedeck.launcher.music

import android.content.ContentUris
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import android.util.Size

/**
 * Loads ONE album cover, max 256 px, RGB_565 (half the memory of ARGB).
 * Call off the main thread. Returns null when the track has no art.
 */
object AlbumArt {
    const val MAX_PX = 256
    private val ALBUM_ART_BASE = Uri.parse("content://media/external/audio/albumart")

    fun load(context: Context, track: Track): Bitmap? = try {
        val url = track.artUrl
        when {
            url != null -> loadUrl(context, url)
            track.isOnline -> null
            Build.VERSION.SDK_INT >= 29 -> loadQ(context, track)
            else -> loadLegacy(context, track)
        }
    } catch (e: Exception) {
        null
    } catch (e: OutOfMemoryError) {
        null
    }

    /** Online cover: http(s) (kept in a small disk cache) or a local file. */
    private fun loadUrl(context: Context, url: String): Bitmap? {
        val bytes: ByteArray = if (url.startsWith("http")) {
            val dir = java.io.File(context.cacheDir, "online_art").apply { mkdirs() }
            val file = java.io.File(dir, Integer.toHexString(url.hashCode()) + ".img")
            if (file.length() > 0) {
                file.readBytes()
            } else {
                val c = java.net.URL(url).openConnection() as java.net.HttpURLConnection
                c.connectTimeout = 10_000
                c.readTimeout = 15_000
                c.setRequestProperty("User-Agent", "Mozilla/5.0")
                try {
                    if (c.responseCode !in 200..299) return null
                    val data = c.inputStream.use { it.readBytes() }
                    if (data.size > MAX_ART_BYTES) return null
                    // Bounded cache: drop the oldest covers past 150 files.
                    dir.listFiles()?.takeIf { it.size > 150 }?.sortedBy { it.lastModified() }?.take(50)?.forEach { it.delete() }
                    runCatching { file.writeBytes(data) }
                    data
                } finally {
                    c.disconnect()
                }
            }
        } else {
            java.io.File(Uri.parse(url).path ?: return null).takeIf { it.length() in 1..MAX_ART_BYTES }?.readBytes() ?: return null
        }
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth <= 0) return null
        var sample = 1
        while (bounds.outWidth / (sample * 2) >= MAX_PX && bounds.outHeight / (sample * 2) >= MAX_PX) sample *= 2
        val opts = BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.RGB_565
        }
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
    }

    private const val MAX_ART_BYTES = 4L * 1024 * 1024

    private fun loadQ(context: Context, track: Track): Bitmap? {
        val src = context.contentResolver.loadThumbnail(track.uri, Size(MAX_PX, MAX_PX), null)
        if (src.config == Bitmap.Config.RGB_565) return src
        val small = src.copy(Bitmap.Config.RGB_565, false)
        src.recycle()
        return small
    }

    private fun loadLegacy(context: Context, track: Track): Bitmap? {
        val uri = ContentUris.withAppendedId(ALBUM_ART_BASE, track.albumId)
        val resolver = context.contentResolver
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) } ?: return null
        if (bounds.outWidth <= 0) return null
        var sample = 1
        while (bounds.outWidth / (sample * 2) >= MAX_PX && bounds.outHeight / (sample * 2) >= MAX_PX) sample *= 2
        val opts = BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.RGB_565
        }
        return resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, opts) }
    }
}
