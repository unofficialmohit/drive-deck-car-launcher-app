package com.drivedeck.launcher.music

import android.content.ContentUris
import android.graphics.Bitmap
import android.net.Uri
import android.provider.MediaStore
import com.drivedeck.launcher.drive.AudioSource
import com.drivedeck.launcher.drive.TrackInfo

data class Track(
    val id: Long,
    val title: String,
    val artist: String,
    val album: String,
    val albumId: Long,
    val durationMs: Long,
    /** Set for songs found by scanning USB/SD folders directly (not in MediaStore). */
    val path: String? = null,
) {
    val uri: Uri
        get() = path?.let { Uri.fromFile(java.io.File(it)) }
            ?: ContentUris.withAppendedId(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, id)

    fun info() = TrackInfo(id, title, artist, album, albumId)
}

data class LibraryState(
    val status: Status = Status.SCANNING,
    val tracks: List<Track> = emptyList(),
) {
    enum class Status { SCANNING, READY, NO_PERMISSION }
}

/** Everything the UI may ask the player to do. Implemented inside DriveService. */
interface MusicControls {
    fun playPause()
    fun next()
    fun previous()
    fun seekTo(ms: Long)
    /** Seek the current song by [deltaMs]; no-op where seeking isn't possible (Bluetooth). */
    fun seekBy(deltaMs: Long)
    fun playTrack(id: Long)
    fun toggleShuffle()
    fun cycleRepeat()
    fun rescan()
    fun setAudioSource(source: AudioSource)
    fun bluetoothArt(): Bitmap?
}
