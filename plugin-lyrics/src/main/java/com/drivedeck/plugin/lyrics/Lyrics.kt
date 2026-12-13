package com.drivedeck.plugin.lyrics

import android.content.Context
import android.net.Uri
import com.drivedeck.plugin.api.PluginTrack
import java.io.BufferedInputStream
import java.io.File
import java.io.InputStream

/** One lyric line. [timeMs] is null for unsynced lyrics; [words] only for word-timed ("enhanced") LRC. */
internal class LyricLine(val timeMs: Long?, val text: String, val words: List<Pair<Long, String>>? = null)

internal class Lyrics(val lines: List<LyricLine>) {
    val synced: Boolean get() = lines.isNotEmpty() && lines.all { it.timeMs != null }

    /** Index of the line playing at [posMs], or -1 before the first line. */
    fun indexAt(posMs: Long): Int {
        var lo = 0
        var hi = lines.size - 1
        var found = -1
        while (lo <= hi) {
            val mid = (lo + hi) / 2
            if ((lines[mid].timeMs ?: 0L) <= posMs) { found = mid; lo = mid + 1 } else hi = mid - 1
        }
        return found
    }
}

/**
 * Finds lyrics for a local song, best first:
 *  1. Embedded synced lyrics (ID3v2 SYLT, or USLT / FLAC / M4A containing LRC timestamps),
 *  2. a sidecar "song.lrc" next to the file,
 *  3. Embedded plain unsynced lyrics (ID3v2 USLT, FLAC VORBIS_COMMENT, M4A ©lyr).
 * No external library: lightweight bounded readers keep APK size and memory low.
 */
internal object LyricsReader {

    /** Where local lyrics came from. */
    enum class Source { EMBEDDED, SIDECAR }

    class Found(val lyrics: Lyrics, val source: Source)

    /** Embedded synced, then song.lrc, then embedded plain. Slow (file I/O): call off the main thread. */
    fun load(context: Context, track: PluginTrack): Found? = try {
        val uri = track.uri?.let { Uri.parse(it) }
        val embedded = uri?.let { u -> context.contentResolver.openInputStream(u)?.use { readEmbedded(it) } }
        embedded?.takeIf { it.synced }?.let { Found(it, Source.EMBEDDED) }
            ?: sidecar(context, track)?.takeIf { it.lines.isNotEmpty() }?.let { Found(it, Source.SIDECAR) }
            ?: embedded?.takeIf { it.lines.isNotEmpty() }?.let { Found(it, Source.EMBEDDED) }
    } catch (_: Exception) {
        null
    } catch (_: OutOfMemoryError) {
        null
    }

    private fun readEmbedded(rawInput: InputStream): Lyrics? {
        val input = if (rawInput.markSupported()) rawInput else BufferedInputStream(rawInput, 8192)
        val head = ByteArray(12)
        input.mark(head.size)
        val n = input.readFully(head)
        input.reset()
        if (n < 4) return null
        return when {
            head[0] == 'I'.code.toByte() && head[1] == 'D'.code.toByte() && head[2] == '3'.code.toByte() -> {
                val tag = readId3(input)
                tag?.synced?.takeIf { it.lines.isNotEmpty() }
                    ?: tag?.unsynced?.let { parseLrc(it) }?.takeIf { it.lines.isNotEmpty() }
            }
            head[0] == 'f'.code.toByte() && head[1] == 'L'.code.toByte() && head[2] == 'a'.code.toByte() && head[3] == 'C'.code.toByte() ->
                readFlac(input)?.let { parseLrc(it) }?.takeIf { it.lines.isNotEmpty() }
            n >= 8 && head[4] == 'f'.code.toByte() && head[5] == 't'.code.toByte() && head[6] == 'y'.code.toByte() && head[7] == 'p'.code.toByte() ->
                readMp4(input)?.let { parseLrc(it) }?.takeIf { it.lines.isNotEmpty() }
            else -> null
        }
    }

    // ------------------------------------------------------------------ LRC

    private val TIME = Regex("""\[(\d{1,3}):(\d{1,2})(?:[.:](\d{1,3}))?]""")
    private val WORD = Regex("""<(\d{1,3}):(\d{1,2})(?:[.:](\d{1,3}))?>""")

    private fun ms(m: MatchResult): Long {
        val (mm, ss, frac) = m.destructured
        val f = when (frac.length) {
            0 -> 0L
            1 -> frac.toLong() * 100
            2 -> frac.toLong() * 10
            else -> frac.take(3).toLong()
        }
        return mm.toLong() * 60_000 + ss.toLong() * 1000 + f
    }

    /** LRC (incl. several time tags per line and <mm:ss.xx> word timing) or plain text. */
    fun parseLrc(text: String): Lyrics {
        val timed = ArrayList<LyricLine>()
        val plain = ArrayList<LyricLine>()
        for (raw in text.replace("\r\n", "\n").replace('\r', '\n').split('\n')) {
            val tags = TIME.findAll(raw).toList()
            if (tags.isEmpty()) {
                // Skip LRC metadata such as [ar:Artist]; keep real text for unsynced lyrics.
                if (!raw.trim().matches(Regex("""\[[a-zA-Z]+:.*]"""))) plain += LyricLine(null, raw.trim())
                continue
            }
            val body = raw.substring(tags.last().range.last + 1).trim()
            val marks = WORD.findAll(body).toList()
            val clean = body.replace(WORD, "").trim()
            for (t in tags) {
                val lineStart = ms(t)
                val words = if (marks.isEmpty()) null else buildList {
                    val leading = body.substring(0, marks[0].range.first)
                    if (leading.isNotEmpty()) add(lineStart to leading)
                    for (i in marks.indices) {
                        val end = if (i + 1 < marks.size) marks[i + 1].range.first else body.length
                        val w = body.substring(marks[i].range.last + 1, end)
                        if (w.isNotEmpty()) add(ms(marks[i]) to w)
                    }
                }.takeIf { it.isNotEmpty() }
                timed += LyricLine(lineStart, clean, words)
            }
        }
        if (timed.isNotEmpty()) return Lyrics(timed.sortedBy { it.timeMs })
        // Unsynced: trim blank lines at both ends.
        val lines = plain.dropWhile { it.text.isEmpty() }.dropLastWhile { it.text.isEmpty() }
        return Lyrics(lines)
    }

    private fun sidecar(context: Context, track: PluginTrack): Lyrics? {
        val path = track.path ?: mediaPath(context, track) ?: return null
        val lrc = File(path.substringBeforeLast('.') + ".lrc")
        if (!lrc.isFile || lrc.length() > 512 * 1024) return null
        return parseLrc(lrc.readText())
    }

    @Suppress("DEPRECATION")
    private fun mediaPath(context: Context, track: PluginTrack): String? = runCatching {
        val uri = Uri.parse(track.uri ?: return null)
        if (uri.scheme == "file") return uri.path
        context.contentResolver.query(uri, arrayOf(android.provider.MediaStore.Audio.Media.DATA), null, null, null)
            ?.use { c -> if (c.moveToFirst()) c.getString(0) else null }
    }.getOrNull()

    // ------------------------------------------------------------------ ID3v2

    private class Tag(val synced: Lyrics?, val unsynced: String?)

    private fun readId3(input: InputStream): Tag? {
        val head = ByteArray(10)
        if (input.readFully(head) < 10 || head[0] != 'I'.code.toByte() || head[1] != 'D'.code.toByte() || head[2] != '3'.code.toByte()) return null
        val version = head[3].toInt()
        if (version < 3) return null // ID3v2.2 (3-letter frames) is rare; skipped
        val size = syncsafe(head, 6)
        if (size <= 0 || size > MAX_TAG_BYTES) return null
        val data = ByteArray(size)
        val n = input.readFully(data)
        var pos = 0
        if (head[5].toInt() and 0x40 != 0 && n >= 4) { // extended header
            pos = if (version == 4) syncsafe(data, 0) else 4 + be32(data, 0)
        }
        var synced: Lyrics? = null
        var unsynced: String? = null
        while (pos >= 0 && pos + 10 <= n) {
            if (data[pos].toInt() == 0) break // padding
            val id = String(data, pos, 4, Charsets.ISO_8859_1)
            val len = if (version == 4) syncsafe(data, pos + 4) else be32(data, pos + 4)
            val start = pos + 10
            if (len <= 0 || start + len > n) break
            when (id) {
                "USLT" -> if (unsynced == null) unsynced = parseUslt(data, start, len)
                "SYLT" -> if (synced == null) synced = parseSylt(data, start, len)
            }
            pos = start + len
        }
        return Tag(synced, unsynced)
    }

    private fun parseUslt(d: ByteArray, start: Int, len: Int): String? {
        if (len < 4) return null
        val enc = d[start].toInt()
        val end = start + len
        val p = skipString(d, start + 4, end, enc)
        return decode(d, p, end, enc).trim().takeIf { it.isNotEmpty() }
    }

    private fun parseSylt(d: ByteArray, start: Int, len: Int): Lyrics? {
        if (len < 6) return null
        val enc = d[start].toInt()
        val format = d[start + 4].toInt() // 2 = milliseconds (1 = MPEG frames, not supported)
        if (format != 2) return null
        val end = start + len
        var p = skipString(d, start + 6, end, enc)
        val lines = ArrayList<LyricLine>()
        while (p < end) {
            val textEnd = stringEnd(d, p, end, enc)
            val text = decode(d, p, textEnd, enc)
            p = textEnd + if (enc == 1 || enc == 2) 2 else 1
            if (p + 4 > end) break
            val t = be32(d, p).toLong() and 0xFFFF_FFFFL
            p += 4
            lines += LyricLine(t, text.trim('\n', '\r', ' '))
        }
        return Lyrics(lines.filter { it.text.isNotEmpty() }.sortedBy { it.timeMs })
    }

    private fun stringEnd(d: ByteArray, from: Int, end: Int, enc: Int): Int {
        var p = from
        if (enc == 1 || enc == 2) {
            while (p + 1 < end && !(d[p].toInt() == 0 && d[p + 1].toInt() == 0)) p += 2
        } else {
            while (p < end && d[p].toInt() != 0) p++
        }
        return p.coerceAtMost(end)
    }

    private fun skipString(d: ByteArray, from: Int, end: Int, enc: Int): Int =
        (stringEnd(d, from, end, enc) + if (enc == 1 || enc == 2) 2 else 1).coerceAtMost(end)

    private fun decode(d: ByteArray, from: Int, to: Int, enc: Int): String {
        if (to <= from) return ""
        val cs = when (enc) {
            1 -> Charsets.UTF_16 // with BOM
            2 -> Charsets.UTF_16BE
            3 -> Charsets.UTF_8
            else -> Charsets.ISO_8859_1
        }
        return String(d, from, to - from, cs).trimEnd('\u0000')
    }

    // ------------------------------------------------------------------ FLAC / M4A

    private fun readFlac(input: InputStream): String? {
        val magic = ByteArray(4)
        if (input.readFully(magic) < 4) return null
        val header = ByteArray(4)
        while (input.readFully(header) == 4) {
            val isLast = header[0].toInt() and 0x80 != 0
            val type = header[0].toInt() and 0x7F
            val len = ((header[1].toInt() and 0xFF) shl 16) or ((header[2].toInt() and 0xFF) shl 8) or (header[3].toInt() and 0xFF)
            if (type == 4 && len in 8..MAX_TAG_BYTES) {
                val block = ByteArray(len)
                val n = input.readFully(block)
                return parseVorbisCommentLyrics(block, n)
            }
            if (!input.skipFully(len.toLong()) || isLast) break
        }
        return null
    }

    private fun parseVorbisCommentLyrics(d: ByteArray, n: Int): String? {
        var p = 0
        if (p + 4 > n) return null
        val vendorLen = le32(d, p); p += 4
        if (vendorLen < 0 || p + vendorLen + 4 > n) return null
        p += vendorLen
        val count = le32(d, p); p += 4
        var plain: String? = null
        repeat(count.coerceIn(0, 1024)) {
            if (p + 4 > n) return plain
            val len = le32(d, p); p += 4
            if (len < 0 || p + len > n) return plain
            val entry = String(d, p, len, Charsets.UTF_8)
            p += len
            val eq = entry.indexOf('=')
            if (eq > 0) {
                val key = entry.substring(0, eq).uppercase()
                if (key == "LYRICS" || key == "UNSYNCEDLYRICS" || key == "UNSYNCED LYRICS") {
                    val value = entry.substring(eq + 1).trim()
                    if (value.isNotEmpty()) {
                        if (TIME.containsMatchIn(value)) return value
                        if (plain == null) plain = value
                    }
                }
            }
        }
        return plain
    }

    private fun readMp4(input: InputStream): String? = findMp4Lyrics(input, Long.MAX_VALUE, depth = 0)

    private fun findMp4Lyrics(input: InputStream, limit: Long, depth: Int): String? {
        if (depth > 6) return null
        var remaining = limit
        val hdr = ByteArray(8)
        while (remaining >= 8 && input.readFully(hdr) == 8) {
            val rawSize = be32(hdr, 0).toLong() and 0xFFFF_FFFFL
            val type = String(hdr, 4, 4, Charsets.ISO_8859_1)
            var payload = rawSize - 8L
            var boxTotal = rawSize
            if (rawSize == 1L) {
                val ext = ByteArray(8)
                if (remaining < 16 || input.readFully(ext) < 8) return null
                boxTotal = be64(ext, 0)
                payload = boxTotal - 16L
            } else if (rawSize == 0L) {
                boxTotal = remaining
                payload = remaining - 8L
            }
            if (payload < 0 || boxTotal > remaining) return null
            remaining -= boxTotal
            when (type) {
                "moov", "udta", "ilst", "\u00A9lyr" -> {
                    findMp4Lyrics(input, payload, depth + 1)?.let { return it }
                    return null
                }
                "meta" -> {
                    if (payload < 4) return null
                    if (!input.skipFully(4L)) return null
                    findMp4Lyrics(input, payload - 4L, depth + 1)?.let { return it }
                    return null
                }
                "data" -> {
                    if (payload in 9..MAX_TAG_BYTES.toLong()) {
                        val buf = ByteArray(payload.toInt())
                        val read = input.readFully(buf)
                        if (read > 8) return String(buf, 8, read - 8, Charsets.UTF_8).trim().takeIf { it.isNotEmpty() }
                    }
                    return null
                }
                else -> if (!input.skipFully(payload)) return null
            }
        }
        return null
    }

    private fun syncsafe(b: ByteArray, o: Int) =
        (b[o].toInt() and 0x7F shl 21) or (b[o + 1].toInt() and 0x7F shl 14) or (b[o + 2].toInt() and 0x7F shl 7) or (b[o + 3].toInt() and 0x7F)

    private fun be32(b: ByteArray, o: Int) =
        (b[o].toInt() and 0xFF shl 24) or (b[o + 1].toInt() and 0xFF shl 16) or (b[o + 2].toInt() and 0xFF shl 8) or (b[o + 3].toInt() and 0xFF)

    private fun le32(b: ByteArray, o: Int) =
        (b[o].toInt() and 0xFF) or (b[o + 1].toInt() and 0xFF shl 8) or (b[o + 2].toInt() and 0xFF shl 16) or (b[o + 3].toInt() and 0xFF shl 24)

    private fun be64(b: ByteArray, o: Int): Long =
        ((be32(b, o).toLong() and 0xFFFF_FFFFL) shl 32) or (be32(b, o + 4).toLong() and 0xFFFF_FFFFL)

    private fun InputStream.readFully(buf: ByteArray): Int {
        var off = 0
        while (off < buf.size) {
            val r = read(buf, off, buf.size - off)
            if (r < 0) break
            off += r
        }
        return off
    }

    private fun InputStream.skipFully(count: Long): Boolean {
        var left = count
        val scratch = ByteArray(4096)
        while (left > 0L) {
            val skipped = skip(left)
            if (skipped > 0L) {
                left -= skipped
            } else {
                val n = read(scratch, 0, minOf(left, scratch.size.toLong()).toInt())
                if (n < 0) return false
                left -= n
            }
        }
        return true
    }

    private const val MAX_TAG_BYTES = 8 * 1024 * 1024
}
