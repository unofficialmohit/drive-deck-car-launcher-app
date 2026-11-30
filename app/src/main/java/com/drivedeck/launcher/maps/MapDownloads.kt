package com.drivedeck.launcher.maps

import android.app.DownloadManager
import android.content.Context
import android.net.Uri
import java.io.File

/**
 * Map downloads through the system DownloadManager, so they keep going if
 * DriveDeck is closed or the head unit's screen turns off, and resume after
 * network drops. Files land as "<name>.map.part" and are only renamed to
 * ".map" after the header check passes ([finalize]).
 */
object MapDownloads {

    data class Active(
        val id: Long,
        val fileName: String,
        val title: String,
        val downloaded: Long,
        val total: Long,
        val state: State,
    ) {
        val fraction: Float get() = if (total > 0) (downloaded.toFloat() / total).coerceIn(0f, 1f) else 0f
    }

    enum class State { QUEUED, RUNNING, WAITING_FOR_WIFI, WAITING_FOR_NETWORK, PAUSED }

    data class Failed(val fileName: String, val title: String, val reason: Reason)

    enum class Reason { NETWORK, NO_SPACE, NOT_A_MAP, SERVER, UNKNOWN }

    sealed class StartResult {
        object Started : StartResult()
        object AlreadyInstalled : StartResult()
        object AlreadyDownloading : StartResult()
        data class NotEnoughSpace(val needed: Long, val free: Long) : StartResult()
        object NoStorage : StartResult()
    }

    private const val PREFS = "map_downloads"
    private const val K_FAILED = "failed"   // "fileName|title|reason"
    private const val SPACE_MARGIN = 50L * 1024 * 1024

    private fun prefs(c: Context) = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private fun dm(c: Context) = c.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager

    fun start(context: Context, url: String, title: String, fileName: String, expectedSize: Long, wifiOnly: Boolean): StartResult {
        val dir = context.getExternalFilesDir("maps") ?: return StartResult.NoStorage
        dir.mkdirs()
        if (File(dir, fileName).exists()) return StartResult.AlreadyInstalled
        if (tracked(context).any { it.fileName == fileName }) return StartResult.AlreadyDownloading
        if (expectedSize > 0) {
            val free = MapFiles.freeBytes(context)
            if (free < expectedSize + SPACE_MARGIN) return StartResult.NotEnoughSpace(expectedSize + SPACE_MARGIN, free)
        }
        File(dir, fileName + MapFiles.PARTIAL).delete() // stale leftovers

        val request = DownloadManager.Request(Uri.parse(url))
            .setTitle(title)
            .setDescription(fileName)
            .setDestinationInExternalFilesDir(context, "maps", fileName + MapFiles.PARTIAL)
            .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE)
            .setAllowedOverRoaming(false)
            .setAllowedOverMetered(!wifiOnly)
            .setAllowedNetworkTypes(
                if (wifiOnly) DownloadManager.Request.NETWORK_WIFI
                else DownloadManager.Request.NETWORK_WIFI or DownloadManager.Request.NETWORK_MOBILE,
            )
        dm(context).enqueue(request)
        dismissFailure(context, fileName)
        return StartResult.Started
    }

    /** Current progress of every download we started (finished ones are finalised first). */
    fun active(context: Context): List<Active> {
        finalizeAll(context)
        val tracked = tracked(context)
        if (tracked.isEmpty()) return emptyList()
        val byId = tracked.associateBy { it.id }
        val result = ArrayList<Active>()
        val cursor = try {
            dm(context).query(DownloadManager.Query().setFilterById(*tracked.map { it.id }.toLongArray()))
        } catch (e: Exception) {
            null
        } ?: return emptyList()
        cursor.use { c ->
            val iId = c.getColumnIndexOrThrow(DownloadManager.COLUMN_ID)
            val iStatus = c.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS)
            val iReason = c.getColumnIndexOrThrow(DownloadManager.COLUMN_REASON)
            val iDone = c.getColumnIndexOrThrow(DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR)
            val iTotal = c.getColumnIndexOrThrow(DownloadManager.COLUMN_TOTAL_SIZE_BYTES)
            while (c.moveToNext()) {
                val t = byId[c.getLong(iId)] ?: continue
                val state = when (c.getInt(iStatus)) {
                    DownloadManager.STATUS_PENDING -> State.QUEUED
                    DownloadManager.STATUS_RUNNING -> State.RUNNING
                    DownloadManager.STATUS_PAUSED -> when (c.getInt(iReason)) {
                        DownloadManager.PAUSED_QUEUED_FOR_WIFI -> State.WAITING_FOR_WIFI
                        DownloadManager.PAUSED_WAITING_FOR_NETWORK, DownloadManager.PAUSED_WAITING_TO_RETRY -> State.WAITING_FOR_NETWORK
                        else -> State.PAUSED
                    }
                    else -> continue
                }
                result += Active(t.id, t.fileName, t.title, c.getLong(iDone), c.getLong(iTotal), state)
            }
        }
        return result
    }

    fun cancel(context: Context, id: Long) {
        val t = tracked(context).firstOrNull { it.id == id }
        removeTracked(context, id) // DownloadManager also deletes the partial file
        t?.let { File(MapFiles.dir(context), it.fileName + MapFiles.PARTIAL).delete() }
    }

    fun failures(context: Context): List<Failed> =
        prefs(context).getStringSet(K_FAILED, emptySet()).orEmpty().mapNotNull { s ->
            val p = s.split('|')
            if (p.size < 3) null
            else Failed(p[0], p[1], Reason.values().firstOrNull { it.name == p[2] } ?: Reason.UNKNOWN)
        }

    fun dismissFailure(context: Context, fileName: String) {
        val set = prefs(context).getStringSet(K_FAILED, emptySet()).orEmpty().filterNot { it.startsWith("$fileName|") }.toSet()
        prefs(context).edit().putStringSet(K_FAILED, set).apply()
    }

    /** Moves finished downloads into place. Safe to call often (also from the receiver). */
    @Synchronized
    fun finalizeAll(context: Context) {
        for (t in tracked(context)) finalize(context, t)
    }

    @Synchronized
    fun finalize(context: Context, id: Long) {
        tracked(context).firstOrNull { it.id == id }?.let { finalize(context, it) }
    }

    private fun finalize(context: Context, t: Tracked) {
        val c = try {
            dm(context).query(DownloadManager.Query().setFilterById(t.id))
        } catch (e: Exception) {
            null
        }
        var status = -1
        var reason = 0
        c?.use {
            if (it.moveToFirst()) {
                status = it.getInt(it.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS))
                reason = it.getInt(it.getColumnIndexOrThrow(DownloadManager.COLUMN_REASON))
            }
        }
        val dir = MapFiles.dir(context)
        val part = File(dir, t.fileName + MapFiles.PARTIAL)
        when (status) {
            DownloadManager.STATUS_SUCCESSFUL -> {
                val target = File(dir, t.fileName)
                when {
                    // Rename first, then drop the DownloadManager row (it would delete the .part path only).
                    MapFiles.check(part) == MapFiles.Check.VALID && part.renameTo(target) -> removeTracked(context, t.id)
                    !part.exists() && target.exists() -> removeTracked(context, t.id) // finished earlier
                    else -> {
                        part.delete()
                        fail(context, t, Reason.NOT_A_MAP)
                    }
                }
            }
            DownloadManager.STATUS_FAILED -> {
                part.delete()
                fail(context, t, when (reason) {
                    DownloadManager.ERROR_INSUFFICIENT_SPACE -> Reason.NO_SPACE
                    DownloadManager.ERROR_HTTP_DATA_ERROR, DownloadManager.ERROR_CANNOT_RESUME,
                    DownloadManager.ERROR_TOO_MANY_REDIRECTS -> Reason.NETWORK
                    in 400..599 -> Reason.SERVER
                    else -> Reason.UNKNOWN
                })
            }
            else -> Unit // still running (or already gone)
        }
    }

    private fun fail(context: Context, t: Tracked, reason: Reason) {
        removeTracked(context, t.id)
        val set = prefs(context).getStringSet(K_FAILED, emptySet()).orEmpty()
            .filterNot { it.startsWith("${t.fileName}|") }.toMutableSet()
        set += "${t.fileName}|${t.title.replace('|', ' ')}|${reason.name}"
        prefs(context).edit().putStringSet(K_FAILED, set).apply()
    }

    // ------------------------------------------------------------------ tracking

    /**
     * Our map downloads, read straight from DownloadManager (it only returns
     * this app's rows). The map file name is stored in the description, so a
     * download is never lost, even if the app dies right after enqueueing.
     */
    private data class Tracked(val id: Long, val fileName: String, val title: String)

    private fun tracked(context: Context): List<Tracked> {
        val c = try {
            dm(context).query(DownloadManager.Query())
        } catch (e: Exception) {
            null
        } ?: return emptyList()
        val out = ArrayList<Tracked>()
        c.use {
            val iId = it.getColumnIndexOrThrow(DownloadManager.COLUMN_ID)
            val iTitle = it.getColumnIndexOrThrow(DownloadManager.COLUMN_TITLE)
            val iDesc = it.getColumnIndexOrThrow(DownloadManager.COLUMN_DESCRIPTION)
            while (it.moveToNext()) {
                val fileName = it.getString(iDesc) ?: continue
                if (!fileName.endsWith(MapFiles.EXTENSION, ignoreCase = true)) continue
                out += Tracked(it.getLong(iId), fileName, it.getString(iTitle) ?: MapFiles.prettyName(fileName))
            }
        }
        return out
    }

    /** Forget a finished/failed row so it is not processed twice. */
    private fun removeTracked(context: Context, id: Long) {
        try {
            dm(context).remove(id)
        } catch (e: Exception) {
            // already gone
        }
    }
}
