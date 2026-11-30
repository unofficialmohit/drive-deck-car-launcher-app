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
        if (Build.VERSION.SDK_INT >= 29) loadQ(context, track) else loadLegacy(context, track)
    } catch (e: Exception) {
        null
    } catch (e: OutOfMemoryError) {
        null
    }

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
