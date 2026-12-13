package com.drivedeck.plugin.youtube

import android.os.Handler
import android.os.Looper
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.concurrent.Executors

internal object Bg {
    val pool = Executors.newFixedThreadPool(4) { r -> Thread(r, "youtube").apply { isDaemon = true } }
    val main = Handler(Looper.getMainLooper())
    fun run(task: () -> Unit) { pool.execute { runCatching(task) } }
}

/** Small blocking HTTP helpers. Call from a background thread only. */
internal object Net {
    const val UA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64; rv:140.0) Gecko/20100101 Firefox/140.0"

    fun enc(s: String): String = URLEncoder.encode(s, "UTF-8")

    fun get(url: String, headers: Map<String, String> = emptyMap(), timeoutMs: Int = 15_000): String {
        val c = open(url, headers, timeoutMs)
        try {
            val code = c.responseCode
            if (code !in 200..299) throw IOException("HTTP $code")
            return c.inputStream.use { it.readBytes().toString(Charsets.UTF_8) }
        } finally {
            c.disconnect()
        }
    }

    fun open(url: String, headers: Map<String, String>, timeoutMs: Int): HttpURLConnection {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = timeoutMs
        c.readTimeout = timeoutMs
        c.instanceFollowRedirects = true
        c.setRequestProperty("User-Agent", UA)
        for ((k, v) in headers) c.setRequestProperty(k, v)
        return c
    }

    /** Small files (thumbnails, captions). */
    fun fetch(url: String, dest: File, headers: Map<String, String> = emptyMap()): Boolean {
        val c = open(url, headers, 20_000)
        try {
            if (c.responseCode !in 200..299) return false
            val tmp = File(dest.path + ".tmp")
            c.inputStream.use { i -> tmp.outputStream().use { o -> i.copyTo(o) } }
            return tmp.renameTo(dest)
        } finally {
            c.disconnect()
        }
    }

    /**
     * Downloads a (large) stream to [dest] in ranges of a few MB, the way YouTube's
     * servers deliver quickly, resuming where a broken request stopped.
     * [progress] gets bytes done and total (0 when unknown). False when cancelled.
     */
    fun download(
        url: String, dest: File, headers: Map<String, String>, knownLength: Long,
        cancelled: () -> Boolean, waiting: (Boolean) -> Unit = {}, progress: (Long, Long) -> Unit,
    ): Boolean {
        var total = knownLength
        var done = 0L
        var failures = 0
        RandomAccessFile(dest, "rw").use { out ->
            out.setLength(0)
            while (total <= 0 || done < total) {
                if (cancelled()) return false
                val end = done + CHUNK - 1
                val sep = if ('?' in url) '&' else '?'
                // YouTube takes the range in the URL; other servers use the header.
                val u = if (url.contains("googlevideo.com")) "$url${sep}range=$done-${if (total > 0) minOf(end, total - 1) else end}" else url
                val c = open(u, headers, 30_000)
                try {
                    if (!url.contains("googlevideo.com")) c.setRequestProperty("Range", "bytes=$done-")
                    val code = c.responseCode
                    if (code !in 200..299) throw IOException("HTTP $code")
                    // Resuming, but this server sent the whole file again: start over.
                    if (code == 200 && done > 0 && !url.contains("googlevideo.com")) { done = 0; out.setLength(0) }
                    if (total <= 0) {
                        total = c.getHeaderField("Content-Range")?.substringAfter('/')?.toLongOrNull()
                            ?: c.contentLengthLong.takeIf { it > 0 && code == 200 && !url.contains("googlevideo.com") } ?: 0L
                    }
                    val before = done
                    c.inputStream.use { input ->
                        val buf = ByteArray(64 * 1024)
                        while (true) {
                            if (cancelled()) return false
                            val n = input.read(buf)
                            if (n < 0) break
                            out.seek(done)
                            out.write(buf, 0, n)
                            done += n
                            progress(done, total)
                        }
                    }
                    failures = 0
                    // A server that ignored the range sent everything at once.
                    if (!url.contains("googlevideo.com") || done - before < CHUNK) {
                        if (total <= 0 || done >= total) break
                    }
                } catch (e: IOException) {
                    // The connection went away: wait for it (up to 10 minutes), then go on
                    // from the byte where it stopped.
                    if (!Connectivity.connected()) {
                        waiting(true)
                        val back = Connectivity.awaitOnline(10 * 60_000L, cancelled)
                        waiting(false)
                        if (!back) {
                            if (cancelled()) return false
                            throw e
                        }
                        failures = 0
                        continue
                    }
                    if (++failures >= 4) throw e
                    Thread.sleep(1500L * failures)
                } finally {
                    c.disconnect()
                }
            }
        }
        return true
    }

    private const val CHUNK = 8L * 1024 * 1024
}
