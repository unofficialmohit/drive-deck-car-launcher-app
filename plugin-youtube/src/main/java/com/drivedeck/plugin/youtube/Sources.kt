package com.drivedeck.plugin.youtube

import android.content.Context
import android.os.Build
import android.text.Html
import org.json.JSONArray
import org.json.JSONObject

/** A place search results and video links come from. Blocking: background threads only. */
internal interface Source {
    fun search(query: String, next: String?): Results
    fun suggestions(query: String): List<String>
    fun details(id: String): Details
}

/** The chosen source, falling back to NewPipe when it fails (if allowed). */
internal object Sources {
    /** Page token remembering which source made it. */
    private class Next(val source: SourceId, val token: String)

    fun of(c: Context, id: SourceId): Source = when (id) {
        SourceId.NEWPIPE -> NewPipeSource(c)
        SourceId.DATA_API -> DataApiSource(c, Settings.apiKey(c))
        SourceId.PIPED -> PipedSource(Settings.pipedUrl(c))
        SourceId.INVIDIOUS -> InvidiousSource(Settings.invidiousUrl(c))
    }

    private fun <T> withFallback(c: Context, block: (Source, SourceId) -> T): T {
        // No network at all: say so now rather than after every source times out.
        Connectivity.requireOnline()
        val chosen = Settings.source(c)
        return try {
            block(of(c, chosen), chosen)
        } catch (e: Throwable) {
            if (chosen == SourceId.NEWPIPE || !Settings.fallback(c) || !Connectivity.connected()) throw e
            block(of(c, SourceId.NEWPIPE), SourceId.NEWPIPE)
        }
    }

    fun search(c: Context, query: String, next: Any?): Results {
        if (next is Next) {
            Connectivity.requireOnline()
            val r = of(c, next.source).search(query, next.token)
            return Results(r.items, (r.next as? String)?.let { Next(next.source, it) })
        }
        return withFallback(c) { s, id ->
            val r = s.search(query, null)
            Results(r.items, (r.next as? String)?.let { Next(id, it) })
        }
    }

    fun suggestions(c: Context, query: String): List<String> = withFallback(c) { s, _ -> s.suggestions(query) }

    fun details(c: Context, id: String): Details = withFallback(c) { s, _ -> s.details(id) }
}

// ---------------------------------------------------------------------- NewPipe

internal class NewPipeSource(private val c: Context) : Source {
    override fun search(query: String, next: String?): Results {
        val o = JSONObject(Engines.get(c).search(query, next))
        return Results(videos(o.optJSONArray("items")), o.optString("next").takeIf { !o.isNull("next") && it.isNotBlank() })
    }

    override fun suggestions(query: String): List<String> = strings(JSONArray(Engines.get(c).suggestions(query)))

    override fun details(id: String): Details {
        val o = JSONObject(Engines.get(c).details(id))
        val vs = o.optJSONArray("videos") ?: JSONArray()
        val aus = o.optJSONArray("audios") ?: JSONArray()
        val caps = o.optJSONArray("captions") ?: JSONArray()
        val h = o.optJSONObject("headers") ?: JSONObject()
        return Details(
            video = video(o.getJSONObject("video")),
            videos = (0 until vs.length()).map { vs.getJSONObject(it) }.map {
                VStream(it.getString("url"), it.optInt("height"), it.optInt("fps"), it.optString("mime"), it.optString("codec"),
                    it.optBoolean("videoOnly"), it.optInt("bitrate"), it.optLong("length", -1), it.optString("manifest").takeIf { m -> m.isNotBlank() && m != "null" })
            },
            audios = (0 until aus.length()).map { aus.getJSONObject(it) }.map {
                AStream(it.getString("url"), it.optInt("bitrate"), it.optString("mime"), it.optString("codec"), it.optLong("length", -1),
                    it.optString("manifest").takeIf { m -> m.isNotBlank() && m != "null" }, it.optBoolean("isDefault", true))
            },
            hls = o.optString("hls").takeIf { !o.isNull("hls") && it.isNotBlank() },
            captions = (0 until caps.length()).map { caps.getJSONObject(it) }.map {
                Caption(it.optString("lang"), it.optString("name"), it.getString("url"), it.optBoolean("auto"))
            },
            related = videos(o.optJSONArray("related")),
            headers = h.keys().asSequence().associateWith { h.getString(it) },
            source = SourceId.NEWPIPE,
        )
    }

    private fun video(o: JSONObject) = Video(
        o.getString("id"), o.optString("title"), o.optString("channel"), o.optLong("duration"),
        o.optLong("views", -1), o.optString("uploaded").ifBlank { null }, o.optBoolean("live"),
    )

    private fun videos(a: JSONArray?): List<Video> =
        if (a == null) emptyList() else (0 until a.length()).map { video(a.getJSONObject(it)) }
}

// ---------------------------------------------------------------------- YouTube Data API v3

/** Official API for search; video links and related videos come from NewPipe. */
internal class DataApiSource(private val c: Context, private val key: String) : Source {
    private val api = "https://www.googleapis.com/youtube/v3"

    override fun search(query: String, next: String?): Results {
        if (key.isBlank()) error("Add your YouTube Data API key in settings")
        val page = next?.let { "&pageToken=" + Net.enc(it) } ?: ""
        val o = JSONObject(Net.get("$api/search?part=snippet&type=video&maxResults=25&q=${Net.enc(query)}&key=${Net.enc(key)}$page"))
        val items = o.optJSONArray("items") ?: JSONArray()
        val ids = (0 until items.length()).mapNotNull { items.getJSONObject(it).optJSONObject("id")?.optString("videoId")?.takeIf { s -> s.isNotBlank() } }
        // Durations and views need a second call.
        val extra = HashMap<String, JSONObject>()
        if (ids.isNotEmpty()) runCatching {
            val d = JSONObject(Net.get("$api/videos?part=contentDetails,statistics&id=${ids.joinToString(",")}&key=${Net.enc(key)}"))
            val a = d.optJSONArray("items") ?: JSONArray()
            for (i in 0 until a.length()) a.getJSONObject(i).let { extra[it.getString("id")] = it }
        }
        val list = (0 until items.length()).mapNotNull { i ->
            val it = items.getJSONObject(i)
            val id = it.optJSONObject("id")?.optString("videoId")?.takeIf { s -> s.isNotBlank() } ?: return@mapNotNull null
            val sn = it.optJSONObject("snippet") ?: JSONObject()
            val x = extra[id]
            Video(
                id, unescape(sn.optString("title")), unescape(sn.optString("channelTitle")),
                iso8601(x?.optJSONObject("contentDetails")?.optString("duration").orEmpty()),
                x?.optJSONObject("statistics")?.optString("viewCount")?.toLongOrNull() ?: -1,
                sn.optString("publishedAt").take(10).ifBlank { null },
                sn.optString("liveBroadcastContent") == "live",
            )
        }
        return Results(list, o.optString("nextPageToken").ifBlank { null })
    }

    override fun suggestions(query: String) = NewPipeSource(c).suggestions(query)
    override fun details(id: String) = NewPipeSource(c).details(id)

    private fun unescape(s: String): String =
        if (Build.VERSION.SDK_INT >= 24) Html.fromHtml(s, Html.FROM_HTML_MODE_LEGACY).toString() else @Suppress("DEPRECATION") Html.fromHtml(s).toString()

    /** "PT1H2M3S" → seconds. */
    private fun iso8601(s: String): Long {
        val m = Regex("P(?:(\\d+)D)?T?(?:(\\d+)H)?(?:(\\d+)M)?(?:(\\d+)S)?").find(s) ?: return 0
        val (d, h, mi, se) = m.destructured
        return (d.toLongOrNull() ?: 0) * 86400 + (h.toLongOrNull() ?: 0) * 3600 + (mi.toLongOrNull() ?: 0) * 60 + (se.toLongOrNull() ?: 0)
    }
}

// ---------------------------------------------------------------------- Piped

internal class PipedSource(private val base: String) : Source {
    override fun search(query: String, next: String?): Results {
        val o = JSONObject(
            if (next == null) Net.get("$base/search?q=${Net.enc(query)}&filter=videos")
            else Net.get("$base/nextpage/search?nextpage=${Net.enc(next)}&q=${Net.enc(query)}&filter=videos"),
        )
        return Results(items(o.optJSONArray("items")), o.optString("nextpage").takeIf { !o.isNull("nextpage") && it.isNotBlank() && it != "null" })
    }

    override fun suggestions(query: String) = strings(JSONArray(Net.get("$base/suggestions?query=${Net.enc(query)}")))

    override fun details(id: String): Details {
        val o = JSONObject(Net.get("$base/streams/$id", timeoutMs = 25_000))
        o.optString("error").takeIf { it.isNotBlank() }?.let { error(o.optString("message", it)) }
        val vs = o.optJSONArray("videoStreams") ?: JSONArray()
        val aus = o.optJSONArray("audioStreams") ?: JSONArray()
        val subs = o.optJSONArray("subtitles") ?: JSONArray()
        return Details(
            video = Video(id, o.optString("title"), o.optString("uploader"), o.optLong("duration"), o.optLong("views", -1),
                o.optString("uploadDate").take(10).ifBlank { null }, o.optBoolean("livestream")),
            videos = (0 until vs.length()).map { vs.getJSONObject(it) }.filter { it.optString("url").isNotBlank() }.map {
                VStream(it.getString("url"), it.optInt("height").takeIf { h -> h > 0 } ?: height(it.optString("quality")), it.optInt("fps"),
                    it.optString("mimeType", "video/mp4"), it.optString("codec"), it.optBoolean("videoOnly"), it.optInt("bitrate"), it.optLong("contentLength", -1))
            },
            audios = (0 until aus.length()).map { aus.getJSONObject(it) }.filter { it.optString("url").isNotBlank() }.map {
                val type = it.optString("audioTrackType")
                AStream(it.getString("url"), it.optInt("bitrate"), it.optString("mimeType", "audio/mp4"), it.optString("codec"), it.optLong("contentLength", -1),
                    isDefault = type.isBlank() || type == "null" || type.equals("ORIGINAL", true))
            },
            hls = o.optString("hls").takeIf { it.isNotBlank() && it != "null" && o.optBoolean("livestream") },
            captions = (0 until subs.length()).map { subs.getJSONObject(it) }.filter { it.optString("mimeType").contains("vtt") }.map {
                Caption(it.optString("code"), it.optString("name"), it.getString("url"), it.optBoolean("autoGenerated"))
            },
            related = items(o.optJSONArray("relatedStreams")),
            headers = emptyMap(),
            source = SourceId.PIPED,
        )
    }

    private fun items(a: JSONArray?): List<Video> {
        a ?: return emptyList()
        return (0 until a.length()).map { a.getJSONObject(it) }.filter { it.optString("type", "stream") == "stream" }.mapNotNull {
            val id = it.optString("url").substringAfter("v=", "").substringBefore('&').ifBlank { null } ?: return@mapNotNull null
            Video(id, it.optString("title"), it.optString("uploaderName"), it.optLong("duration"), it.optLong("views", -1),
                it.optString("uploadedDate").ifBlank { null }?.takeIf { s -> s != "null" }, it.optLong("duration") < 0)
        }
    }
}

// ---------------------------------------------------------------------- Invidious

internal class InvidiousSource(private val base: String) : Source {
    override fun search(query: String, next: String?): Results {
        val page = next?.toIntOrNull() ?: 1
        val a = JSONArray(Net.get("$base/api/v1/search?q=${Net.enc(query)}&type=video&page=$page"))
        val list = items(a)
        return Results(list, if (list.isEmpty()) null else (page + 1).toString())
    }

    override fun suggestions(query: String): List<String> =
        strings(JSONObject(Net.get("$base/api/v1/search/suggestions?q=${Net.enc(query)}")).optJSONArray("suggestions") ?: JSONArray())
            .map { unescape(it) }

    override fun details(id: String): Details {
        // local=true: the server relays the streams (YouTube's links are tied to its address).
        val o = JSONObject(Net.get("$base/api/v1/videos/$id?local=true", timeoutMs = 25_000))
        o.optString("error").takeIf { it.isNotBlank() }?.let { error(it) }
        val muxed = o.optJSONArray("formatStreams") ?: JSONArray()
        val adaptive = o.optJSONArray("adaptiveFormats") ?: JSONArray()
        val caps = o.optJSONArray("captions") ?: JSONArray()
        val videos = ArrayList<VStream>()
        val audios = ArrayList<AStream>()
        for (i in 0 until muxed.length()) {
            val f = muxed.getJSONObject(i)
            val (mime, codec) = type(f.optString("type"))
            videos += VStream(abs(f.optString("url")), height(f.optString("resolution").ifBlank { f.optString("qualityLabel") }), 30, mime, codec, false, 0, -1)
        }
        for (i in 0 until adaptive.length()) {
            val f = adaptive.getJSONObject(i)
            val (mime, codec) = type(f.optString("type"))
            val len = f.optString("clen").toLongOrNull() ?: -1
            if (mime.startsWith("audio")) {
                audios += AStream(abs(f.optString("url")), f.optString("bitrate").toIntOrNull() ?: 0, mime, codec, len)
            } else if (mime.startsWith("video")) {
                videos += VStream(abs(f.optString("url")), height(f.optString("resolution").ifBlank { f.optString("qualityLabel") }),
                    f.optInt("fps", 30), mime, codec, true, f.optString("bitrate").toIntOrNull() ?: 0, len)
            }
        }
        val rec = o.optJSONArray("recommendedVideos") ?: JSONArray()
        return Details(
            video = Video(id, o.optString("title"), o.optString("author"), o.optLong("lengthSeconds"), o.optLong("viewCount", -1),
                o.optString("publishedText").ifBlank { null }, o.optBoolean("liveNow")),
            videos = videos,
            audios = audios,
            hls = o.optString("hlsUrl").takeIf { it.isNotBlank() }?.let { abs(it) },
            captions = (0 until caps.length()).map { caps.getJSONObject(it) }.map {
                Caption(it.optString("language_code", it.optString("languageCode")), it.optString("label"), abs(it.optString("url")),
                    it.optString("label").contains("auto", ignoreCase = true))
            },
            related = items(rec, recommended = true),
            headers = emptyMap(),
            source = SourceId.INVIDIOUS,
        )
    }

    private fun abs(u: String) = if (u.startsWith("/")) base + u else u

    private fun type(t: String): Pair<String, String> {
        val mime = t.substringBefore(';').trim()
        val codec = t.substringAfter("codecs=\"", "").substringBefore('"').substringBefore(',').trim()
        return mime to codec
    }

    private fun items(a: JSONArray, recommended: Boolean = false): List<Video> =
        (0 until a.length()).map { a.getJSONObject(it) }.filter { recommended || it.optString("type") == "video" }.mapNotNull {
            val id = it.optString("videoId").ifBlank { null } ?: return@mapNotNull null
            Video(id, it.optString("title"), it.optString("author"), it.optLong("lengthSeconds"), it.optLong("viewCount", -1),
                it.optString("publishedText").ifBlank { null }, it.optBoolean("liveNow"))
        }

    private fun unescape(s: String) = s.replace("&amp;", "&").replace("&#39;", "'").replace("&quot;", "\"")
}

// ---------------------------------------------------------------------- server lists

/** Public Piped / Invidious servers, refreshed by "Update sources". */
internal object Instances {
    private fun p(c: Context) = c.getSharedPreferences("instances", Context.MODE_PRIVATE)

    fun piped(c: Context): List<String> = list(c, "piped").ifEmpty { listOf(Settings.DEFAULT_PIPED) }
    fun invidious(c: Context): List<String> = list(c, "invidious").ifEmpty { listOf(Settings.DEFAULT_INVIDIOUS) }

    private fun list(c: Context, key: String) = runCatching { strings(JSONArray(p(c).getString(key, "[]"))) }.getOrDefault(emptyList())

    /** Background thread. Returns a line for the user. */
    fun refresh(c: Context): String {
        val piped = runCatching {
            val a = JSONArray(Net.get("https://piped-instances.kavin.rocks/"))
            (0 until a.length()).map { a.getJSONObject(it) }
                .filter { it.optString("api_url").startsWith("https://") && it.optBoolean("up_to_date", true) }
                .sortedByDescending { it.optDouble("uptime_24h", 0.0) }
                .map { it.getString("api_url").trimEnd('/') }
        }.getOrNull()
        val invidious = runCatching {
            val a = JSONArray(Net.get("https://api.invidious.io/instances.json?sort_by=health"))
            (0 until a.length()).mapNotNull { i ->
                val o = a.getJSONArray(i).getJSONObject(1)
                o.optString("uri").takeIf { o.optString("type") == "https" && o.optBoolean("api") && it.startsWith("https://") }?.trimEnd('/')
            }
        }.getOrNull()
        piped?.takeIf { it.isNotEmpty() }?.let { p(c).edit().putString("piped", JSONArray(it.take(12)).toString()).apply() }
        invidious?.takeIf { it.isNotEmpty() }?.let { p(c).edit().putString("invidious", JSONArray(it.take(12)).toString()).apply() }
        // A chosen server that's gone from the list: switch to the healthiest one.
        if (piped != null && piped.isNotEmpty() && Settings.pipedUrl(c) !in piped && !works { PipedSource(Settings.pipedUrl(c)).suggestions("a") }) {
            Settings.setPipedUrl(c, piped.first())
        }
        if (invidious != null && invidious.isNotEmpty() && Settings.invidiousUrl(c) !in invidious && !works { InvidiousSource(Settings.invidiousUrl(c)).suggestions("a") }) {
            Settings.setInvidiousUrl(c, invidious.first())
        }
        return when {
            piped == null && invidious == null -> "Couldn't refresh the Piped / Invidious server lists."
            else -> "Servers: ${piped?.size ?: 0} Piped, ${invidious?.size ?: 0} Invidious."
        }
    }

    private fun works(test: () -> Unit) = runCatching { test() }.isSuccess
}

internal fun strings(a: JSONArray): List<String> = (0 until a.length()).mapNotNull { a.optString(it).takeIf { s -> s.isNotBlank() } }

private fun height(label: String): Int = Regex("(\\d{3,4})p").find(label)?.groupValues?.get(1)?.toIntOrNull()
    ?: Regex("x(\\d{3,4})").find(label)?.groupValues?.get(1)?.toIntOrNull() ?: 0
