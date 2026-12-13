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

    fun scan(context: Context, sortMode: MusicSort = MusicSort.DATE_MODIFIED): List<Track> {
        val projection = arrayOf(
            MediaStore.Audio.Media._ID,
            MediaStore.Audio.Media.TITLE,
            MediaStore.Audio.Media.ARTIST,
            MediaStore.Audio.Media.ALBUM,
            MediaStore.Audio.Media.ALBUM_ID,
            MediaStore.Audio.Media.DURATION,
            MediaStore.Audio.Media.DATA,
            MediaStore.Audio.Media.DATE_ADDED,
            MediaStore.Audio.Media.DATE_MODIFIED,
        )
        val knownPaths = HashSet<String>()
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
            val iData = c.getColumnIndex(MediaStore.Audio.Media.DATA)
            val iAdded = c.getColumnIndex(MediaStore.Audio.Media.DATE_ADDED)
            val iModified = c.getColumnIndex(MediaStore.Audio.Media.DATE_MODIFIED)
            while (c.moveToNext()) {
                if (iData >= 0) c.getString(iData)?.let { knownPaths += it }
                val duration = c.getLong(iDuration)
                if (duration in 1 until MIN_DURATION_MS) continue
                result += Track(
                    id = c.getLong(iId),
                    title = c.getString(iTitle)?.takeIf { it.isNotBlank() } ?: "Untitled",
                    artist = clean(c.getString(iArtist)) ?: "Unknown artist",
                    album = clean(c.getString(iAlbum)) ?: "",
                    albumId = c.getLong(iAlbumId),
                    durationMs = duration,
                    dateAdded = if (iAdded >= 0) c.getLong(iAdded) else 0L,
                    dateModified = if (iModified >= 0) c.getLong(iModified) else 0L,
                )
            }
        }
        // Head units often mount USB sticks / SD cards outside Android's media
        // scanner (e.g. Topway: /storage/usbdisk, /storage/extsd0), so MediaStore
        // never lists them. Walk those folders directly as well.
        for (root in removableRoots()) scanFolder(root, root, knownPaths, result)
        return sort(result, sortMode)
    }

    fun sort(tracks: List<Track>, mode: MusicSort): List<Track> = when (mode) {
        MusicSort.TITLE_ASC -> tracks.sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.title })
        MusicSort.TITLE_DESC -> tracks.sortedWith(compareByDescending(String.CASE_INSENSITIVE_ORDER) { it.title })
        MusicSort.DATE_ADDED -> tracks.sortedWith(
            compareByDescending<Track> { it.dateAdded }.thenBy(String.CASE_INSENSITIVE_ORDER) { it.title },
        )
        MusicSort.DATE_MODIFIED -> tracks.sortedWith(
            compareByDescending<Track> { it.dateModified }.thenBy(String.CASE_INSENSITIVE_ORDER) { it.title },
        )
    }

    private val AUDIO_EXT = setOf("mp3", "m4a", "aac", "flac", "wav", "ogg", "oga", "opus", "amr", "3gp", "mka")
    private const val MAX_DEPTH = 8
    private const val MAX_FILES = 8_000

    /** Mounted removable storage roots (USB/SD), excluding internal storage. */
    fun removableRoots(): List<java.io.File> {
        val candidates = LinkedHashSet<java.io.File>()
        for (p in FIXED_ROOTS) candidates += java.io.File(p)
        java.io.File("/storage").listFiles()?.forEach {
            if (it.name != "emulated" && it.name != "self") candidates += it
        }
        val seen = HashSet<String>()
        return candidates.filter { f ->
            val canon = try { f.canonicalPath } catch (e: Exception) { f.path }
            f.isDirectory && f.canRead() && (f.list()?.isNotEmpty() == true) && seen.add(canon)
        }
    }

    /** Cheap fingerprint of what's mounted, to decide when a rescan is needed. */
    fun rootsSignature(): String = removableRoots().joinToString("|") { it.path }

    private val FIXED_ROOTS = listOf(
        "/storage/usbdisk", "/storage/usbdisk1", "/storage/usbdisk2", "/storage/extsd0", "/storage/extsd1",
        "/mnt/usbdisk", "/extsd", "/storage/udisk", "/mnt/udisk", "/storage/sdcard1", "/mnt/extsd",
    )

    private fun scanFolder(root: java.io.File, dir: java.io.File, known: MutableSet<String>, out: MutableList<Track>, depth: Int = 0) {
        if (depth > MAX_DEPTH || out.size >= MAX_FILES) return
        val children = dir.listFiles() ?: return
        for (f in children) {
            if (out.size >= MAX_FILES) return
            if (f.name.startsWith(".") || f.name == "Android" || f.name == "LOST.DIR") continue
            if (f.isDirectory) {
                scanFolder(root, f, known, out, depth + 1)
                continue
            }
            val ext = f.name.substringAfterLast('.', "").lowercase()
            if (ext !in AUDIO_EXT || f.length() < 64 * 1024) continue // skip tiny clips
            val path = try { f.canonicalPath } catch (e: Exception) { f.path }
            if (path in known || f.path in known) continue // already listed by MediaStore
            known += path
            val modSec = f.lastModified() / 1000L
            // The song's own tags; without them, "Artist - Title" from the file name.
            // Never the folder name: it's a playlist/genre folder as often as an artist.
            val tags = TagReader.read(f)
            val name = f.nameWithoutExtension.replace('_', ' ').trim().ifEmpty { f.name }
            val dash = name.indexOf(" - ")
            val nameArtist = if (dash > 0) name.substring(0, dash).trim() else null
            val nameTitle = if (dash > 0) name.substring(dash + 3).trim().ifEmpty { name } else name
            out += Track(
                // Stable negative id from the path (MediaStore ids are positive).
                id = -(path.hashCode().toLong() and 0x7fffffffL) - 1L,
                title = tags?.title ?: nameTitle,
                artist = tags?.artist ?: nameArtist ?: "Unknown artist",
                album = tags?.album ?: sourceLabel(root),
                albumId = 0L,
                durationMs = tags?.durationMs ?: 0L,
                path = path,
                dateAdded = modSec,
                dateModified = modSec,
            )
        }
    }

    private fun sourceLabel(root: java.io.File): String {
        val n = root.name.lowercase()
        return when {
            "usb" in n || "udisk" in n -> "USB"
            "sd" in n -> "SD card"
            else -> root.name
        }
    }

    private fun clean(s: String?): String? =
        s?.takeIf { it.isNotBlank() && it != "<unknown>" }
}
