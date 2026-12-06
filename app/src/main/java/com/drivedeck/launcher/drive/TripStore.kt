package com.drivedeck.launcher.drive

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File
import java.util.Calendar

/**
 * Process-wide trip history: the service records into it, the Trips screen and
 * Home tile read it. Kept in memory (a few KB even after years) and written to
 * filesDir/trips.tsv at most once a minute while driving, and when the screen
 * goes off or the service stops.
 */
object TripStore {
    private const val FILE = "trips.tsv"
    private const val SAVE_EVERY_MS = 60_000L

    private var file: File? = null
    private var book = TripBook()
    private var dirty = false
    private var lastSaveMs = 0L

    private val mutableRevision = MutableStateFlow(0)
    /** Changes whenever the data changes (UI refresh trigger). */
    val revision: StateFlow<Int> = mutableRevision.asStateFlow()

    @Synchronized
    fun init(context: Context) {
        if (file != null) return
        val f = File(context.applicationContext.filesDir, FILE)
        file = f
        book = TripBook(if (f.exists()) runCatching { TripBook.decode(f.readText()) }.getOrDefault(emptyList()) else emptyList())
        mutableRevision.value++
    }

    /** A copy safe to read on any thread. */
    @Synchronized
    fun snapshot(): TripBook = TripBook(book.all.toList())

    @Synchronized
    fun today(): DayStat? = book.day(dayKey(System.currentTimeMillis()))

    @Synchronized
    fun record(step: TripRecorder.Step, nowMs: Long) {
        book.add(dayKey(System.currentTimeMillis()), step)
        dirty = true
        mutableRevision.value++
        if (nowMs - lastSaveMs >= SAVE_EVERY_MS) save(nowMs)
    }

    @Synchronized
    fun flush(nowMs: Long) {
        if (dirty) save(nowMs)
    }

    private fun save(nowMs: Long) {
        val f = file ?: return
        lastSaveMs = nowMs
        dirty = false
        // Write-then-rename so a power cut mid-write can't wipe the history.
        runCatching {
            val tmp = File(f.parentFile, "$FILE.tmp")
            tmp.writeText(TripBook.encode(book.all))
            if (!tmp.renameTo(f)) {
                f.writeText(tmp.readText())
                tmp.delete()
            }
        }
    }

    fun dayKey(wallMs: Long): Int {
        val c = Calendar.getInstance().apply { timeInMillis = wallMs }
        return c.get(Calendar.YEAR) * 10_000 + (c.get(Calendar.MONTH) + 1) * 100 + c.get(Calendar.DAY_OF_MONTH)
    }
}
