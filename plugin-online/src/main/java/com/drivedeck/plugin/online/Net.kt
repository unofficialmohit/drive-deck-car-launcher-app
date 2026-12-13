package com.drivedeck.plugin.online

import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/** Small blocking HTTP helpers. Call from a background thread only. */
internal object Net {
    const val UA = "Mozilla/5.0 (Linux; Android 8.1.0) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0 Mobile Safari/537.36"

    fun enc(s: String): String = URLEncoder.encode(s, "UTF-8")

    fun get(url: String, headers: Map<String, String> = emptyMap(), timeoutMs: Int = 15_000): String =
        request(url, null, headers, timeoutMs)

    fun postJson(url: String, body: String, headers: Map<String, String> = emptyMap(), timeoutMs: Int = 15_000): String =
        request(url, body, headers + ("Content-Type" to "application/json"), timeoutMs)

    private fun request(url: String, body: String?, headers: Map<String, String>, timeoutMs: Int): String {
        val c = open(url, headers, timeoutMs)
        try {
            if (body != null) {
                c.requestMethod = "POST"
                c.doOutput = true
                c.outputStream.use { it.write(body.toByteArray()) }
            }
            val code = c.responseCode
            if (code !in 200..299) throw IOException("HTTP $code")
            return c.inputStream.use { it.readBytes().toString(Charsets.UTF_8) }
        } finally {
            c.disconnect()
        }
    }

    private fun open(url: String, headers: Map<String, String>, timeoutMs: Int): HttpURLConnection {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = timeoutMs
        c.readTimeout = timeoutMs
        c.instanceFollowRedirects = true
        c.setRequestProperty("User-Agent", UA)
        for ((k, v) in headers) c.setRequestProperty(k, v)
        return c
    }

    /**
     * Downloads [url] to [dest] (via a .part file). [progress] gets 0..100, or -1
     * when the size is unknown. Returns false if cancelled by [cancelled].
     */
    fun download(url: String, dest: File, cancelled: () -> Boolean, progress: (Int) -> Unit): Boolean {
        var current = url
        var c: HttpURLConnection
        var hops = 0
        // Follow redirects by hand: HttpURLConnection won't switch http ↔ https.
        while (true) {
            c = open(current, emptyMap(), 30_000)
            c.instanceFollowRedirects = false
            val code = c.responseCode
            if (code in 300..399 && hops < 5) {
                val loc = c.getHeaderField("Location") ?: throw IOException("Redirect without location")
                c.disconnect()
                current = URL(URL(current), loc).toString()
                hops++
                continue
            }
            if (code !in 200..299) {
                c.disconnect()
                throw IOException("HTTP $code")
            }
            break
        }
        val part = File(dest.path + ".part")
        try {
            val total = c.contentLength.toLong()
            var done = 0L
            var shown = -2
            c.inputStream.use { input ->
                part.outputStream().use { out ->
                    val buf = ByteArray(32 * 1024)
                    while (true) {
                        if (cancelled()) return false
                        val n = input.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                        done += n
                        val pct = if (total > 0) (done * 100 / total).toInt() else -1
                        if (pct != shown) { shown = pct; progress(pct) }
                    }
                }
            }
            if (total > 0 && done < total) throw IOException("Incomplete")
            if (!part.renameTo(dest)) throw IOException("Can't save")
            return true
        } finally {
            c.disconnect()
            if (part.exists()) part.delete()
        }
    }

    /** "&quot;" etc. in titles from some APIs. */
    fun unescape(s: String?): String {
        if (s.isNullOrEmpty()) return ""
        if ('&' !in s) return s.trim()
        return s.replace("&quot;", "\"").replace("&#039;", "'").replace("&#39;", "'")
            .replace("&lt;", "<").replace("&gt;", ">").replace("&amp;", "&").trim()
    }
}
