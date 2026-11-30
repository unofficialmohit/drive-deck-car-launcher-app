package com.drivedeck.launcher.maps

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import java.io.File

/**
 * Copies a .map file picked with the Storage Access Framework (e.g. a
 * BBBike or self-made extract on a USB stick) into DriveDeck's map folder.
 * The header is checked before copying and the whole file after.
 */
object MapImport {

    sealed class Result {
        data class Ok(val fileName: String) : Result()
        object NotAMap : Result()
        object UnsupportedVersion : Result()
        data class NotEnoughSpace(val needed: Long, val free: Long) : Result()
        object AlreadyInstalled : Result()
        object Failed : Result()
    }

    /** Progress of the running import (for the UI to poll); null when idle. */
    @Volatile var progress: Progress? = null
        private set

    data class Progress(val title: String, val copied: Long, val total: Long)

    /** Blocking; call on a background thread. */
    fun import(context: Context, uri: Uri): Result {
        val resolver = context.contentResolver
        var displayName = "imported.map"
        var size = -1L
        try {
            resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { c ->
                if (c.moveToFirst()) {
                    c.getString(0)?.let { displayName = it }
                    if (!c.isNull(1)) size = c.getLong(1)
                }
            }
        } catch (e: Exception) {
            // keep defaults
        }
        val fileName = MapFiles.safeFileName(displayName)
        val dir = MapFiles.dir(context)
        val target = File(dir, fileName)
        if (target.exists()) return Result.AlreadyInstalled

        // 1. Header first: refuse non-map files before copying gigabytes.
        val header = ByteArray(MapFiles.HEADER_PROBE_BYTES)
        try {
            resolver.openInputStream(uri)?.use { input ->
                var read = 0
                while (read < header.size) {
                    val n = input.read(header, read, header.size - read)
                    if (n < 0) break
                    read += n
                }
                if (read < header.size) return Result.NotAMap
            } ?: return Result.Failed
        } catch (e: Exception) {
            return Result.Failed
        }
        when (MapFiles.checkHeader(header, size)) {
            MapFiles.Check.VALID -> Unit
            MapFiles.Check.UNSUPPORTED_VERSION -> return Result.UnsupportedVersion
            MapFiles.Check.INCOMPLETE -> return Result.NotAMap
            else -> return Result.NotAMap
        }

        // 2. Space.
        val free = MapFiles.freeBytes(context)
        if (size > 0 && free < size + 50L * 1024 * 1024) return Result.NotEnoughSpace(size, free)

        // 3. Copy to a partial file, verify, then rename.
        val part = File(dir, fileName + MapFiles.PARTIAL)
        progress = Progress(MapFiles.prettyName(fileName), 0, size)
        try {
            resolver.openInputStream(uri)?.use { input ->
                part.outputStream().use { out ->
                    val buf = ByteArray(256 * 1024)
                    var copied = 0L
                    var lastReport = 0L
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                        copied += n
                        if (copied - lastReport > 4L * 1024 * 1024) {
                            progress = Progress(MapFiles.prettyName(fileName), copied, size)
                            lastReport = copied
                        }
                    }
                }
            } ?: return Result.Failed
            if (MapFiles.check(part) != MapFiles.Check.VALID || !part.renameTo(target)) {
                part.delete()
                return Result.NotAMap
            }
            return Result.Ok(fileName)
        } catch (e: Exception) {
            part.delete()
            return Result.Failed
        } finally {
            progress = null
        }
    }
}
