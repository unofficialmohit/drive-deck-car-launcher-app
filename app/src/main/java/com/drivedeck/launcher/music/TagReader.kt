package com.drivedeck.launcher.music

import android.media.MediaMetadataRetriever
import java.io.File
import java.io.RandomAccessFile

/**
 * Title / artist / album / duration for files found on USB or SD outside
 * Android's media scanner. MP3s are read with a tiny ID3 parser (only the tag
 * bytes, fast even for thousands of songs); other formats ask Android.
 */
internal object TagReader {

    class Tags(val title: String?, val artist: String?, val album: String?, val durationMs: Long)

    fun read(f: File): Tags? = try {
        if (f.extension.equals("mp3", true)) readId3(f) ?: retriever(f) else retriever(f)
    } catch (_: Exception) {
        null
    } catch (_: OutOfMemoryError) {
        null
    }

    private fun retriever(f: File): Tags? {
        val r = MediaMetadataRetriever()
        return try {
            r.setDataSource(f.path)
            Tags(
                clean(r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_TITLE)),
                clean(r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ARTIST))
                    ?: clean(r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ALBUMARTIST)),
                clean(r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ALBUM)),
                r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L,
            )
        } catch (_: Exception) {
            null
        } finally {
            runCatching { r.release() }
        }
    }

    /** ID3v2.3/2.4 TIT2/TPE1/TPE2/TALB, else the 128-byte ID3v1 tag at the end. */
    private fun readId3(f: File): Tags? = RandomAccessFile(f, "r").use { raf ->
        val head = ByteArray(10)
        if (raf.read(head) == 10 && head[0] == 'I'.code.toByte() && head[1] == 'D'.code.toByte() && head[2] == '3'.code.toByte()) {
            val version = head[3].toInt()
            val size = syncsafe(head, 6)
            if (version in 3..4 && size in 1..MAX_TAG) {
                val data = ByteArray(size)
                val n = raf.read(data).coerceAtLeast(0)
                var pos = 0
                if (head[5].toInt() and 0x40 != 0 && n >= 4) pos = if (version == 4) syncsafe(data, 0) else 4 + be32(data, 0)
                var title: String? = null
                var artist: String? = null
                var albumArtist: String? = null
                var album: String? = null
                while (pos >= 0 && pos + 10 <= n && data[pos].toInt() != 0) {
                    val id = String(data, pos, 4, Charsets.ISO_8859_1)
                    val len = if (version == 4) syncsafe(data, pos + 4) else be32(data, pos + 4)
                    val start = pos + 10
                    if (len <= 0 || start + len > n) break
                    when (id) {
                        "TIT2" -> title = text(data, start, len)
                        "TPE1" -> artist = text(data, start, len)
                        "TPE2" -> albumArtist = text(data, start, len)
                        "TALB" -> album = text(data, start, len)
                    }
                    pos = start + len
                }
                if (title != null || artist != null) return@use Tags(title, artist ?: albumArtist, album, 0L)
            }
        }
        // ID3v1
        if (raf.length() < 128) return@use null
        val v1 = ByteArray(128)
        raf.seek(raf.length() - 128)
        if (raf.read(v1) != 128 || String(v1, 0, 3, Charsets.ISO_8859_1) != "TAG") return@use null
        fun field(o: Int, l: Int) = clean(String(v1, o, l, Charsets.ISO_8859_1).trimEnd('\u0000', ' '))
        Tags(field(3, 30), field(33, 30), field(63, 30), 0L).takeIf { it.title != null || it.artist != null }
    }

    private fun text(d: ByteArray, start: Int, len: Int): String? {
        if (len < 2) return null
        val cs = when (d[start].toInt()) {
            1 -> Charsets.UTF_16
            2 -> Charsets.UTF_16BE
            3 -> Charsets.UTF_8
            else -> Charsets.ISO_8859_1
        }
        // Several values are separated by NULs (v2.4): show them joined.
        val s = String(d, start + 1, len - 1, cs).split('\u0000').map { it.trim() }.filter { it.isNotEmpty() }.joinToString(", ")
        return clean(s)
    }

    private fun clean(s: String?) = s?.trim()?.takeIf { it.isNotEmpty() && it != "<unknown>" }

    private fun syncsafe(b: ByteArray, o: Int) =
        (b[o].toInt() and 0x7F shl 21) or (b[o + 1].toInt() and 0x7F shl 14) or (b[o + 2].toInt() and 0x7F shl 7) or (b[o + 3].toInt() and 0x7F)

    private fun be32(b: ByteArray, o: Int) =
        (b[o].toInt() and 0xFF shl 24) or (b[o + 1].toInt() and 0xFF shl 16) or (b[o + 2].toInt() and 0xFF shl 8) or (b[o + 3].toInt() and 0xFF)

    /** Text frames come first; a big embedded cover can push them past this, then ID3v1 is tried. */
    private const val MAX_TAG = 4 * 1024 * 1024
}
