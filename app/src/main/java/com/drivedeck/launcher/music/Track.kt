package com.drivedeck.launcher.music

import android.content.ContentUris
import android.graphics.Bitmap
import android.net.Uri
import android.provider.MediaStore
import com.drivedeck.launcher.drive.AudioSource
import com.drivedeck.launcher.drive.TrackInfo

enum class MusicSort(val key: String) {
    TITLE_ASC("a_z"),
    TITLE_DESC("z_a"),
    DATE_ADDED("date_added"),
    DATE_MODIFIED("date_modified");

    companion object {
        fun fromKey(key: String?): MusicSort =
            values().firstOrNull { it.key == key } ?: DATE_MODIFIED
    }
}

data class Track(
    val id: Long,
    val title: String,
    val artist: String,
    val album: String,
    val albumId: Long,
    val durationMs: Long,
    /** Set for songs found by scanning USB/SD folders directly (not in MediaStore). */
    val path: String? = null,
    val dateAdded: Long = 0L,
    val dateModified: Long = 0L,
    /** Online songs (a plugin's queue): playable URL once known, cover URL, provider name. */
    val remoteUrl: String? = null,
    val artUrl: String? = null,
    val provider: String? = null,
) {
    val isOnline: Boolean get() = provider != null

    val uri: Uri
        get() = remoteUrl?.let { Uri.parse(it) }
            ?: path?.let { Uri.fromFile(java.io.File(it)) }
            ?: ContentUris.withAppendedId(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, id)

    fun info() = TrackInfo(id, title, artist, album, albumId, artUrl, provider)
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
    fun positionMs(): Long
    fun playTrack(id: Long)
    fun toggleShuffle()
    fun cycleRepeat()
    fun rescan()
    fun setAudioSource(source: AudioSource)
    fun bluetoothArt(): Bitmap?

    // Online queue from a plugin (API 5); switches the source to local.
    fun playOnline(queue: List<com.drivedeck.plugin.api.OnlineTrack>, start: Int, source: com.drivedeck.plugin.api.OnlineSource)
    fun addToOnlineQueue(tracks: List<com.drivedeck.plugin.api.OnlineTrack>, playNext: Boolean)
    fun onlineQueue(): List<com.drivedeck.plugin.api.OnlineTrack>
    fun onlineIndex(): Int
    fun playOnlineAt(index: Int)
    fun removeFromOnlineQueue(index: Int)
    fun onlineTrack(): com.drivedeck.plugin.api.OnlineTrack?
    fun onlineSource(): com.drivedeck.plugin.api.OnlineSource?
    fun stopOnline()
    /** Music screen's Online tab: continue the parked online queue. False when there is none. */
    fun selectOnline(): Boolean

    /** A plugin plays its own sound (video): pause music, silence the Bluetooth stream on the unit. */
    fun setPluginAudio(active: Boolean)

    /** API 7.4: the playing plugin's transport (car media buttons go there while its audio is on). */
    fun setPluginMedia(controls: com.drivedeck.plugin.api.PluginMediaControls?)
}
