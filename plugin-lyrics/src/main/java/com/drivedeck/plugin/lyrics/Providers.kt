package com.drivedeck.plugin.lyrics

import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/**
 * Public / unofficial lyrics sources that need no account or key. Each one
 * searches by song and then fetches the chosen result's lyrics.
 * All calls block: run them on a worker thread.
 */
internal enum class Provider(val key: String, val label: String, val about: String) {
    LRCLIB("lrclib", "LRCLIB", "Open lyrics database, mostly synced"),
    NETEASE("netease", "NetEase", "NetEase Cloud Music: huge catalogue, strong for Asian and Indian songs"),
    KUGOU("kugou", "Kugou", "Kugou Music: synced lyrics, Chinese and international"),
    LYRICS_OVH("ovh", "lyrics.ovh", "Plain (unsynced) lyrics, needs the artist name"),
    LYRICA("lyrica", "Lyrica", "Open-source lyrics aggregator, best single match. Free server: the first search can take up to 45 s");

    companion object {
        fun byLabel(label: String?) = entries.firstOrNull { it.label == label }
    }
}

/** One search result. [text] is filled when the search already returned the lyrics. */
internal class Candidate(
    val provider: Provider,
    val title: String,
    val artist: String,
    val album: String,
    val durationMs: Long,
    /** true / false when known before downloading, null when unknown. */
    var synced: Boolean?,
    var text: String?,
    /** Provider-specific id(s) for [Search.fetch]. */
    val ref: String,
    val ref2: String = "",
) {
    var score = 0.0
}

internal object Search {

    /** Lowercase letters/digits only, so "Kesariya (From \"Brahmastra\")" ~ "kesariya". */
    fun norm(s: String): String = clean(s).lowercase().filter { it.isLetterOrDigit() }

    /** Drop "(Official Video)", "[Lyrics]", "feat. …", file extensions and track numbers. */
    fun clean(s: String): String = s
        .replace(Regex("""\.(mp3|m4a|flac|ogg|wav|aac|opus)$""", RegexOption.IGNORE_CASE), "")
        .replace(Regex("""[(\[][^)\]]*[)\]]"""), " ")
        .replace(Regex("""\s(feat\.?|ft\.?|featuring)\s.*$""", RegexOption.IGNORE_CASE), "")
        .replace(Regex("""^\d{1,3}[\s.\-_]+"""), "")
        .replace('_', ' ')
        .replace(Regex("""\s+"""), " ")
        .trim()

    /** Title and artist to search for, guessing "Artist - Title" file names when the artist is unknown. */
    fun query(title: String, artist: String): Pair<String, String> {
        var t = clean(title)
        var a = artist.trim()
        if (a.isEmpty() || a.equals("<unknown>", true) || a.equals("unknown", true) || a.equals("unknown artist", true)) {
            a = ""
            val dash = t.indexOf(" - ")
            if (dash > 0) { a = t.substring(0, dash).trim(); t = t.substring(dash + 3).trim() }
        }
        // Several artists: the first one finds the song best.
        a = a.split(Regex("""\s*[,&/;]\s*|\s+x\s+""")).firstOrNull()?.trim().orEmpty()
        return t to a
    }

    fun search(p: Provider, title: String, artist: String, durationMs: Long): List<Candidate> {
        val list = when (p) {
            Provider.LRCLIB -> lrclib(title, artist)
            Provider.NETEASE -> netease(title, artist)
            Provider.KUGOU -> kugou(title, artist, durationMs)
            Provider.LYRICS_OVH -> ovh(title, artist)
            Provider.LYRICA -> lyrica(title, artist)
        }
        list.forEach { it.score = score(it, title, artist, durationMs) }
        return withLyrics(list.sortedByDescending { it.score }.take(MAX_RESULTS))
    }

    /**
     * NetEase and Kugou list songs that have no lyrics text at all. Download
     * each result's lyrics now (in parallel) and keep only those with text, so
     * every listed result works, shows a preview and a true Synced/Plain badge.
     */
    private fun withLyrics(list: List<Candidate>): List<Candidate> {
        val need = list.filter { it.text == null }
        if (need.isEmpty()) return list
        val threads = need.map { c ->
            Thread {
                c.text = runCatching { fetch(c) }.getOrNull()
                c.synced = c.text?.let { LyricsReader.parseLrc(it).synced }
            }.apply { isDaemon = true; start() }
        }
        threads.forEach { it.join(15_000) }
        return list.filter { !it.text.isNullOrBlank() }
    }

    /** Lyrics text (LRC or plain) for [c], or null. */
    fun fetch(c: Candidate): String? = (c.text ?: when (c.provider) {
        Provider.NETEASE -> JSONObject(get("https://music.163.com/api/song/lyric?id=${c.ref}&lv=1&kv=1&tv=-1", NETEASE_HEADERS))
            .optJSONObject("lrc")?.optString("lyric")
        Provider.KUGOU -> JSONObject(get("https://lyrics.kugou.com/download?ver=1&client=pc&id=${c.ref}&accesskey=${c.ref2}&fmt=lrc&charset=utf8"))
            .optString("content").takeIf { it.isNotEmpty() }
            ?.let { String(Base64.decode(it, Base64.DEFAULT), Charsets.UTF_8) }
        else -> null
    })?.let { stripCredits(it, c.title) }?.takeIf { it.isNotBlank() }

    // ------------------------------------------------------------------ providers

    private fun lrclib(title: String, artist: String): List<Candidate> {
        val url = "https://lrclib.net/api/search?" +
            if (artist.isEmpty()) "q=${enc(title)}" else "track_name=${enc(title)}&artist_name=${enc(artist)}"
        var arr = JSONArray(get(url))
        if (arr.length() == 0 && artist.isNotEmpty()) arr = JSONArray(get("https://lrclib.net/api/search?q=${enc("$title $artist")}"))
        return (0 until minOf(arr.length(), 15)).mapNotNull { i ->
            val o = arr.getJSONObject(i)
            val synced = o.str("syncedLyrics")
            val plain = o.str("plainLyrics")
            val text = synced ?: plain ?: return@mapNotNull null // instrumental
            Candidate(
                Provider.LRCLIB, o.optString("trackName"), o.optString("artistName"), o.optString("albumName"),
                (o.optDouble("duration", 0.0) * 1000).toLong(), synced != null, text, o.optString("id"),
            )
        }
    }

    private fun netease(title: String, artist: String): List<Candidate> {
        val json = JSONObject(get("https://music.163.com/api/search/get?s=${enc("$title $artist".trim())}&type=1&limit=12", NETEASE_HEADERS))
        val songs = json.optJSONObject("result")?.optJSONArray("songs") ?: return emptyList()
        return (0 until songs.length()).map { i ->
            val o = songs.getJSONObject(i)
            val artists = o.optJSONArray("artists")
            val names = if (artists == null) "" else (0 until artists.length()).joinToString(", ") { artists.getJSONObject(it).optString("name") }
            Candidate(
                Provider.NETEASE, o.optString("name"), names, o.optJSONObject("album")?.optString("name").orEmpty(),
                o.optLong("duration"), null, null, o.optLong("id").toString(),
            )
        }
    }

    private fun kugou(title: String, artist: String, durationMs: Long): List<Candidate> {
        fun find(keyword: String): JSONArray? = JSONObject(
            get("https://krcs.kugou.com/search?ver=1&man=yes&client=mobi&keyword=${enc(keyword)}&duration=${if (durationMs > 0) durationMs else ""}&hash="),
        ).optJSONArray("candidates")
        var arr = find(if (artist.isEmpty()) title else "$artist - $title")
        if ((arr == null || arr.length() == 0) && artist.isNotEmpty()) arr = find(title)
        if (arr == null) return emptyList()
        return (0 until arr.length()).map { i ->
            val o = arr.getJSONObject(i)
            Candidate(
                Provider.KUGOU, o.optString("song"), o.optString("singer"), "",
                o.optLong("duration"), true, null, o.optString("id"), o.optString("accesskey"),
            )
        }
    }

    private fun ovh(title: String, artist: String): List<Candidate> {
        if (artist.isEmpty()) return emptyList()
        val text = runCatching { JSONObject(get("https://api.lyrics.ovh/v1/${path(artist)}/${path(title)}")).str("lyrics") }
            .getOrNull() ?: return emptyList() // 404 = not found
        return listOf(Candidate(Provider.LYRICS_OVH, title, artist, "", 0L, false, text.trim(), ""))
    }

    /**
     * Lyrica returns its single best match (it tries its own sources in turn).
     * Single-source queries return nothing on the public server, so it's one call.
     */
    private fun lyrica(title: String, artist: String): List<Candidate> {
        if (artist.isEmpty()) return emptyList() // artist is required
        val out = java.util.Collections.synchronizedList(ArrayList<Candidate>())
        val threads = LYRICA_SOURCES.map { seq ->
            Thread {
                runCatching {
                    val q = "artist=${enc(artist)}&song=${enc(title)}&timestamps=true" +
                        if (seq.isEmpty()) "" else "&sequence=$seq&pass=true"
                    val o = JSONObject(get("$LYRICA/lyrics/?$q", timeoutMs = 45_000))
                    val d = o.optJSONObject("data") ?: return@runCatching
                    val text = d.str("lyrics") ?: return@runCatching
                    if (d.optBoolean("instrumental")) return@runCatching
                    val src = d.optString("source").replaceFirstChar { it.uppercase() }
                    out += Candidate(
                        Provider.LYRICA, d.optString("title", title), d.optString("artist", artist),
                        listOf(d.optString("album"), "via $src").filter { it.isNotBlank() }.joinToString(" · "),
                        (d.optDouble("duration", 0.0) * 1000).toLong(),
                        LyricsReader.parseLrc(text).synced, text, src,
                    )
                }
            }.apply { isDaemon = true; start() }
        }
        threads.forEach { it.join(50_000) }
        // Same text from two sources: keep one.
        return synchronized(out) { out.distinctBy { norm(it.text!!.take(300)) } }
    }

    private const val LYRICA = "https://test-0k.onrender.com"
    private val LYRICA_SOURCES = listOf("")

    // ------------------------------------------------------------------ helpers

    /** Higher is better: title and artist match, close duration, synced. */
    private fun score(c: Candidate, title: String, artist: String, durationMs: Long): Double {
        var s = 0.0
        val t = norm(title)
        val ct = norm(c.title)
        s += when {
            t.isEmpty() -> 0.0
            ct == t -> 4.0
            ct.contains(t) || t.contains(ct) && ct.isNotEmpty() -> 2.0
            else -> 0.0
        }
        val a = norm(artist)
        if (a.isNotEmpty() && norm(c.artist).contains(a)) s += 2.0
        if (durationMs > 0 && c.durationMs > 0) {
            val diff = kotlin.math.abs(durationMs - c.durationMs) / 1000.0
            s += when { diff <= 3 -> 2.0; diff <= 10 -> 1.0; diff > 30 -> -1.0; else -> 0.0 }
        }
        if (c.synced != false) s += 1.0
        return s
    }

    private val CREDIT = Regex(
        """^\s*(作词|作曲|编曲|制作人|制作|混音|和声|吉他|监制|出品|词|曲|lyrics? by|lyricists?|composers?|producers?|arrangers?|written by|composed by|music by)\s*[:：]""",
        RegexOption.IGNORE_CASE,
    )
    private val TAGS = Regex("""^(\s*\[[^\]]*])+""")

    /** Remove credit lines ("作词 : …") and a leading "Artist - Title" line some sources add. */
    private fun stripCredits(text: String, title: String): String {
        val nt = norm(title)
        var firstLyric = true
        return text.replace("\r\n", "\n").split('\n').filter { raw ->
            val body = raw.replace(TAGS, "").trim()
            if (body.isEmpty()) return@filter true
            if (CREDIT.containsMatchIn(body)) return@filter false
            val drop = firstLyric && TAGS.containsMatchIn(raw) && body.contains("-") && nt.isNotEmpty() && norm(body).contains(nt)
            firstLyric = false
            !drop
        }.joinToString("\n").trim()
    }

    private const val MAX_RESULTS = 10

    private val NETEASE_HEADERS = mapOf("Referer" to "https://music.163.com/")

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")
    private fun path(s: String) = enc(s).replace("+", "%20")

    private fun JSONObject.str(name: String): String? = if (isNull(name)) null else optString(name).takeIf { it.isNotBlank() }

    private fun get(url: String, headers: Map<String, String> = emptyMap(), timeoutMs: Int = 10_000): String {
        val c = URL(url).openConnection() as HttpURLConnection
        try {
            c.connectTimeout = minOf(timeoutMs, 15_000)
            c.readTimeout = timeoutMs
            c.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 8.1) DriveDeck-Lyrics/1.0")
            c.setRequestProperty("Accept", "application/json")
            headers.forEach { (k, v) -> c.setRequestProperty(k, v) }
            if (c.responseCode !in 200..299) throw java.io.IOException("HTTP ${c.responseCode}")
            return c.inputStream.use { it.readBytes().toString(Charsets.UTF_8) }
        } finally {
            c.disconnect()
        }
    }
}
