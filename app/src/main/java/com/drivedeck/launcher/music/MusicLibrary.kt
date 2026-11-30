package com.drivedeck.launcher.music

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.provider.MediaStore
import androidx.core.content.ContextCompat

/** Reads local music from MediaStore (IS_MUSIC = 1). Call off the main thread. */
object MusicLibrary {

    private const val MIN_DURATION_MS = 10_000L // skip ringtones / voice notes

    fun permission(): String =
        if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_AUDIO
        else Manifest.permission.READ_EXTERNAL_STORAGE

    fun hasPermission(context: Context): Boolean =
        ContextCompat.checkSelfPermission(context, permission()) == PackageManager.PERMISSION_GRANTED

    fun scan(context: Context): List<Track> {
        val projection = arrayOf(
            MediaStore.Audio.Media._ID,
            MediaStore.Audio.Media.TITLE,
            MediaStore.Audio.Media.ARTIST,
            MediaStore.Audio.Media.ALBUM,
            MediaStore.Audio.Media.ALBUM_ID,
            MediaStore.Audio.Media.DURATION,
        )
        val result = ArrayList<Track>()
        val cursor = try {
            context.contentResolver.query(
                MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
                projection,
                "${MediaStore.Audio.Media.IS_MUSIC} != 0",
                null,
                null,
            )
        } catch (e: SecurityException) {
            null
        } ?: return result

        cursor.use { c ->
            val iId = c.getColumnIndexOrThrow(MediaStore.Audio.Media._ID)
            val iTitle = c.getColumnIndexOrThrow(MediaStore.Audio.Media.TITLE)
            val iArtist = c.getColumnIndexOrThrow(MediaStore.Audio.Media.ARTIST)
            val iAlbum = c.getColumnIndexOrThrow(MediaStore.Audio.Media.ALBUM)
            val iAlbumId = c.getColumnIndexOrThrow(MediaStore.Audio.Media.ALBUM_ID)
            val iDuration = c.getColumnIndexOrThrow(MediaStore.Audio.Media.DURATION)
            while (c.moveToNext()) {
                val duration = c.getLong(iDuration)
                if (duration in 1 until MIN_DURATION_MS) continue
                result += Track(
                    id = c.getLong(iId),
                    title = c.getString(iTitle)?.takeIf { it.isNotBlank() } ?: "Untitled",
                    artist = clean(c.getString(iArtist)) ?: "Unknown artist",
                    album = clean(c.getString(iAlbum)) ?: "",
                    albumId = c.getLong(iAlbumId),
                    durationMs = duration,
                )
            }
        }
        result.sortWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.title })
        return result
    }

    private fun clean(s: String?): String? =
        s?.takeIf { it.isNotBlank() && it != "<unknown>" }
}
