package com.drivedeck.launcher.maps

import android.content.Context
import android.os.StatFs
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer

/** One offline map on this unit. */
data class MapFile(val file: File, val valid: Boolean) {
    val name: String get() = file.name
    val size: Long get() = file.length()
}

/**
 * Where maps live and how to tell a real Mapsforge file from anything else.
 * Maps are kept in the app's own external files dir (no storage permission
 * needed; removed with the app).
 */
object MapFiles {
    const val EXTENSION = ".map"
    const val PARTIAL = ".part"

    /** Mapsforge binary header: magic, int32 header size, int32 version, int64 file size. */
    private val MAGIC = "mapsforge binary OSM".toByteArray(Charsets.US_ASCII)
    const val HEADER_PROBE_BYTES = 36

    enum class Check { VALID, NOT_MAPSFORGE, UNSUPPORTED_VERSION, INCOMPLETE, UNREADABLE }

    fun dir(context: Context): File {
        val dir = context.getExternalFilesDir("maps") ?: File(context.filesDir, "maps")
        if (!dir.exists()) dir.mkdirs()
        return dir
    }

    /** Valid and damaged .map files, newest first. Partial downloads are not listed. */
    fun list(context: Context): List<MapFile> =
        dir(context).listFiles { f -> f.isFile && f.name.endsWith(EXTENSION, ignoreCase = true) }
            .orEmpty()
            .sortedByDescending { it.lastModified() }
            .map { MapFile(it, check(it) == Check.VALID) }

    fun validFiles(context: Context): List<File> = list(context).filter { it.valid }.map { it.file }

    fun usedBytes(context: Context): Long = list(context).sumOf { it.size }

    fun freeBytes(context: Context): Long = try {
        StatFs(dir(context).path).availableBytes
    } catch (e: Exception) {
        0L
    }

    fun check(file: File): Check = try {
        RandomAccessFile(file, "r").use { raf ->
            val bytes = ByteArray(HEADER_PROBE_BYTES)
            val read = raf.read(bytes)
            if (read < HEADER_PROBE_BYTES) Check.NOT_MAPSFORGE else checkHeader(bytes, raf.length())
        }
    } catch (e: Exception) {
        Check.UNREADABLE
    }

    /**
     * Pure header check (unit tested). [actualLength] < 0 skips the
     * completeness check (e.g. a stream whose size is unknown).
     */
    fun checkHeader(bytes: ByteArray, actualLength: Long): Check {
        if (bytes.size < HEADER_PROBE_BYTES) return Check.NOT_MAPSFORGE
        for (i in MAGIC.indices) if (bytes[i] != MAGIC[i]) return Check.NOT_MAPSFORGE
        val buf = ByteBuffer.wrap(bytes) // big-endian, like the format
        val headerSize = buf.getInt(20)
        val version = buf.getInt(24)
        val declaredSize = buf.getLong(28)
        if (headerSize < 70 || headerSize > 1_000_000) return Check.NOT_MAPSFORGE
        if (version !in 3..5) return Check.UNSUPPORTED_VERSION
        if (actualLength >= 0 && declaredSize != actualLength) return Check.INCOMPLETE
        return Check.VALID
    }

    /** "india-northern-zone.map" → "India northern zone". */
    fun prettyName(fileName: String): String {
        val base = fileName.removeSuffix(EXTENSION).replace('-', ' ').replace('_', ' ').trim()
        return base.replaceFirstChar { it.uppercase() }
    }

    /** Safe file name for a downloaded/imported map. */
    fun safeFileName(raw: String): String {
        val cleaned = raw.substringAfterLast('/').substringBefore('?')
            .replace(Regex("[^A-Za-z0-9._-]"), "-")
            .trim('-', '.')
            .ifEmpty { "map" }
        return if (cleaned.endsWith(EXTENSION, ignoreCase = true)) cleaned else cleaned + EXTENSION
    }
}

/** Rules for "Download from URL". Pure → unit tested. */
object MapUrls {
    enum class Verdict { OK, NOT_HTTPS, NOT_MAP_FILE, TILE_SERVER, INVALID }

    fun check(raw: String): Verdict {
        val url = raw.trim()
        val uri = try {
            java.net.URI(url)
        } catch (e: Exception) {
            return Verdict.INVALID
        }
        val host = uri.host?.lowercase() ?: return Verdict.INVALID
        if (!uri.scheme.equals("https", ignoreCase = true)) return Verdict.NOT_HTTPS
        // Bulk-downloading OSM tiles breaks the OSM tile usage policy.
        if (host == "tile.openstreetmap.org" || host.endsWith(".tile.openstreetmap.org")) return Verdict.TILE_SERVER
        val path = uri.path ?: return Verdict.INVALID
        if (!path.endsWith(".map", ignoreCase = true)) return Verdict.NOT_MAP_FILE
        return Verdict.OK
    }
}
