package com.drivedeck.plugin.online

import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import javax.crypto.Cipher
import javax.crypto.spec.SecretKeySpec

internal enum class Kind(val label: String) { SONGS("Songs"), ALBUMS("Albums"), ARTISTS("Artists") }

internal enum class ProviderId(val key: String, val label: String, val note: String) {
    SAAVN("saavn", "JioSaavn", "Hindi, Punjabi, English and more · up to 320 kbps · lyrics · downloads"),
    YOUTUBE("yt", "YouTube Music", "Biggest catalogue · playback may not work on every network"),
    AUDIUS("audius", "Audius", "Free music from independent artists · downloads when the artist allows"),
    ;

    companion object {
        fun of(key: String): ProviderId? = values().firstOrNull { key.startsWith(it.key + ":") }
    }
}

/** A song from a provider. [key] is "provider:id". */
internal class Song(
    val provider: ProviderId,
    val id: String,
    val title: String,
    val artist: String,
    val album: String,
    val durationMs: Long,
    /** Large cover (≈500 px) and small thumbnail. */
    val artUrl: String?,
    val thumbUrl: String?,
    /** Saavn: CDN URL for any quality (see [Saavn.urlFor]); Audius: stream URL; YouTube: null (resolved later). */
    val streamBase: String?,
    val maxKbps: Int,
    val hasLyrics: Boolean,
    val downloadable: Boolean,
    /** Audius genre (for "similar songs"). */
    val extra: String? = null,
) {
    val key: String get() = provider.key + ":" + id
}

/** An album/playlist or an artist; its songs come from [Provider.songsOf]. */
internal class Collection(
    val provider: ProviderId,
    val id: String,
    val title: String,
    val subtitle: String,
    val artUrl: String?,
    val isArtist: Boolean,
)

internal interface Provider {
    val id: ProviderId
    val kinds: Set<Kind>
    val pages: Boolean

    /** Song or Collection items. */
    fun search(q: String, kind: Kind, page: Int): List<Any>
    fun songsOf(c: Collection): List<Song>
    fun radio(seed: Song?, key: String, title: String, artist: String): List<Song>
    fun streamUrl(song: Song?, id: String, kbps: Int): String?
    fun downloadUrl(song: Song, kbps: Int): String?
    fun lyrics(id: String): String?
}

internal object Providers {
    val all: List<Provider> = listOf(Saavn, YouTube, Audius)
    fun of(id: ProviderId): Provider = all.first { it.id == id }
    fun forKey(key: String): Provider? = ProviderId.of(key)?.let(::of)
}

private fun JSONArray?.objects(): List<JSONObject> {
    if (this == null) return emptyList()
    return (0 until length()).mapNotNull { optJSONObject(it) }
}

private fun JSONObject.str(name: String): String = Net.unescape(optString(name, "").takeIf { it != "null" })

// ====================================================================== JioSaavn

/**
 * JioSaavn's own web API (the one the website uses), as many open-source
 * players do (sumitkolhe/jiosaavn-api, cyberboysumanjay/JioSaavnAPI, BlackHole).
 * Song links come encrypted (DES, a key that is public in those projects); the
 * decrypted CDN link works for 12/48/96/160/320 kbps by changing its suffix.
 * If jiosaavn.com fails, search falls back to a community mirror of saavn.dev.
 */
internal object Saavn : Provider {
    override val id = ProviderId.SAAVN
    override val kinds = setOf(Kind.SONGS, Kind.ALBUMS, Kind.ARTISTS)
    override val pages = true

    private const val BASE = "https://www.jiosaavn.com/api.php?_format=json&_marker=0&api_version=4&ctx=web6dot0"
    private const val ANDROID = "https://www.jiosaavn.com/api.php?_format=json&_marker=0&api_version=4&ctx=android"
    private const val MIRROR = "https://jiosaavn-api-privatecvc2.vercel.app"
    private val QUALITY = Regex("_(12|48|96|160|320)\\.mp4")

    private fun call(params: String, base: String = BASE): String = Net.get("$base&$params", mapOf("Accept" to "application/json"))

    override fun search(q: String, kind: Kind, page: Int): List<Any> = when (kind) {
        Kind.SONGS -> try {
            JSONObject(call("__call=search.getResults&n=25&p=$page&q=${Net.enc(q)}")).optJSONArray("results").objects().mapNotNull(::song)
        } catch (e: Exception) {
            mirrorSearch(q, page).ifEmpty { throw e }
        }
        Kind.ALBUMS -> JSONObject(call("__call=search.getAlbumResults&n=25&p=$page&q=${Net.enc(q)}"))
            .optJSONArray("results").objects().map { o ->
                Collection(id, o.str("id"), o.str("title"), listOf(o.str("subtitle"), o.str("year")).filter { it.isNotBlank() }.joinToString(" · "),
                    big(o.str("image")), isArtist = false)
            }
        Kind.ARTISTS -> JSONObject(call("__call=search.getArtistResults&n=25&p=$page&q=${Net.enc(q)}"))
            .optJSONArray("results").objects().map { o ->
                Collection(id, o.str("id"), o.str("name"), "Artist", big(o.str("image")), isArtist = true)
            }
    }

    override fun songsOf(c: Collection): List<Song> = if (c.isArtist) {
        JSONObject(call("__call=artist.getArtistPageDetails&artistId=${c.id}&n_song=50&page=0&category=popularity&sort_order=desc"))
            .optJSONArray("topSongs").objects().mapNotNull(::song)
    } else {
        JSONObject(call("__call=content.getAlbumDetails&albumid=${c.id}")).optJSONArray("list").objects().mapNotNull(::song)
    }

    /** Trending songs in [language] ("hindi", "punjabi", "english"). */
    fun trending(language: String): List<Song> =
        JSONArray(call("__call=content.getTrending&entity_type=song&entity_language=$language")).objects().mapNotNull(::song)

    /** JioSaavn's song radio (a "station" seeded with the song). */
    override fun radio(seed: Song?, key: String, title: String, artist: String): List<Song> {
        val songId = key.substringAfter(':')
        val station = JSONObject(call("__call=webradio.createEntityStation&entity_id=${Net.enc("[\"$songId\"]")}&entity_type=queue", ANDROID))
            .optString("stationid").takeIf { it.isNotBlank() } ?: return emptyList()
        val o = JSONObject(call("__call=webradio.getSong&stationid=${Net.enc(station)}&k=20&next=1", ANDROID))
        return o.keys().asSequence().mapNotNull { k -> o.optJSONObject(k)?.optJSONObject("song") }.mapNotNull(::song).toList()
    }

    override fun streamUrl(song: Song?, id: String, kbps: Int): String? {
        val s = song ?: details(id) ?: return null
        return s.streamBase?.let { urlFor(it, kbps.coerceAtMost(s.maxKbps)) }
    }

    override fun downloadUrl(song: Song, kbps: Int): String? = streamUrl(song, song.id, kbps)

    override fun lyrics(id: String): String? {
        val text = JSONObject(call("__call=lyrics.getLyrics&lyrics_id=$id")).optString("lyrics")
        if (text.isBlank()) return null
        return Net.unescape(text.replace("<br>", "\n").replace("<br/>", "\n").replace("<br />", "\n"))
    }

    private fun details(songId: String): Song? =
        JSONObject(call("__call=song.getDetails&pids=$songId")).let { o ->
            o.optJSONObject(songId)?.let(::song) ?: o.optJSONArray("songs").objects().firstOrNull()?.let(::song)
        }

    fun urlFor(base: String, kbps: Int): String = base.replace(QUALITY, "_$kbps.mp4")

    private fun song(o: JSONObject): Song? {
        if (o.has("type") && o.optString("type") != "song") return null
        val mi = o.optJSONObject("more_info") ?: return null
        val enc = mi.optString("encrypted_media_url").takeIf { it.isNotBlank() } ?: return null
        val base = decrypt(enc) ?: return null
        val primary = mi.optJSONObject("artistMap")?.optJSONArray("primary_artists").objects().map { it.str("name") }.filter { it.isNotBlank() }
        val artist = primary.distinct().joinToString(", ").ifBlank { o.str("subtitle").substringBefore(" - ") }
        val image = o.str("image")
        return Song(
            provider = id, id = o.str("id"), title = o.str("title"), artist = artist, album = mi.str("album"),
            durationMs = (mi.optString("duration").toLongOrNull() ?: 0L) * 1000,
            artUrl = big(image), thumbUrl = image.ifBlank { null },
            streamBase = base, maxKbps = if (mi.optString("320kbps") == "true") 320 else 160,
            hasLyrics = mi.optString("has_lyrics") == "true", downloadable = true,
        )
    }

    private fun mirrorSearch(q: String, page: Int): List<Song> {
        val o = JSONObject(Net.get("$MIRROR/search/songs?query=${Net.enc(q)}&page=$page&limit=25"))
        return o.optJSONObject("data")?.optJSONArray("results").objects().mapNotNull { r ->
            val links = r.optJSONArray("downloadUrl").objects()
            val best = links.lastOrNull()?.str("link")?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            val images = r.optJSONArray("image").objects()
            Song(
                provider = id, id = r.str("id"), title = r.str("name"), artist = r.str("primaryArtists"),
                album = r.optJSONObject("album")?.str("name").orEmpty(),
                durationMs = (r.optString("duration").toLongOrNull() ?: 0L) * 1000,
                artUrl = images.lastOrNull()?.str("link"), thumbUrl = images.firstOrNull()?.str("link"),
                streamBase = best, maxKbps = if (links.any { it.optString("quality").startsWith("320") }) 320 else 160,
                hasLyrics = r.optString("hasLyrics") == "true", downloadable = true,
            )
        }
    }

    private fun big(image: String): String? = image.ifBlank { null }
        ?.replace("150x150", "500x500")?.replace("50x50", "500x500")

    private fun decrypt(enc: String): String? = runCatching {
        val cipher = Cipher.getInstance("DES/ECB/PKCS5Padding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec("38346591".toByteArray(), "DES"))
        String(cipher.doFinal(Base64.decode(enc, Base64.DEFAULT)), Charsets.UTF_8).trim()
            .replace("http://", "https://")
            .takeIf { it.startsWith("https://") }
    }.getOrNull()
}

// ====================================================================== YouTube Music

/**
 * YouTube Music through its own "InnerTube" API, like ViMusic, InnerTune,
 * Metrolist and NewPipe do: search and "up next" radio with the web client,
 * audio links from the Android VR / iOS player clients (no signature to
 * decipher). YouTube asks some networks (data centres, some VPNs) to sign in;
 * then playback falls back to public Piped servers, and may still fail.
 */
internal object YouTube : Provider {
    override val id = ProviderId.YOUTUBE
    override val kinds = setOf(Kind.SONGS)
    override val pages = false

    private const val MUSIC = "https://music.youtube.com/youtubei/v1"
    private const val REMIX = "{\"client\":{\"clientName\":\"WEB_REMIX\",\"clientVersion\":\"1.20241211.07.00\",\"hl\":\"en\",\"gl\":\"IN\"}}"
    private const val SONGS_FILTER = "EgWKAQIIAWoQEAMQBBAJEAoQBRAREBAQFQ=="
    private val PIPED = listOf("https://api.piped.private.coffee", "https://pipedapi.kavin.rocks", "https://pipedapi.adminforge.de")
    private val DURATION = Regex("^\\d{1,2}(:\\d{2}){1,2}$")

    private class Client(val name: String, val version: String, val ua: String, val extra: String)

    private val CLIENTS = listOf(
        Client(
            "ANDROID_VR", "1.62.27",
            "com.google.android.apps.youtube.vr.oculus/1.62.27 (Linux; U; Android 12L; eureka-user Build/SQ3A.220605.009.A1) gzip",
            ",\"androidSdkVersion\":32,\"deviceMake\":\"Oculus\",\"deviceModel\":\"Quest 3\",\"osName\":\"Android\",\"osVersion\":\"12L\"",
        ),
        Client(
            "IOS", "20.10.4",
            "com.google.ios.youtube/20.10.4 (iPhone16,2; U; CPU iOS 18_3_2 like Mac OS X;)",
            ",\"deviceMake\":\"Apple\",\"deviceModel\":\"iPhone16,2\",\"osName\":\"iPhone\",\"osVersion\":\"18.3.2.22D82\"",
        ),
    )

    override fun search(q: String, kind: Kind, page: Int): List<Any> {
        if (kind != Kind.SONGS || page > 1) return emptyList()
        val body = "{\"context\":$REMIX,\"query\":${JSONObject.quote(q)},\"params\":\"$SONGS_FILTER\"}"
        val root = JSONObject(Net.postJson("$MUSIC/search?prettyPrint=false", body, mapOf("Origin" to "https://music.youtube.com")))
        val out = ArrayList<Song>()
        walk(root, "musicResponsiveListItemRenderer") { r -> listItem(r)?.let(out::add) }
        return out.distinctBy { it.id }
    }

    override fun songsOf(c: Collection): List<Song> = emptyList()

    /** YouTube Music's "up next" mix for the song. */
    override fun radio(seed: Song?, key: String, title: String, artist: String): List<Song> {
        val vid = key.substringAfter(':')
        val body = "{\"context\":$REMIX,\"videoId\":\"$vid\",\"playlistId\":\"RDAMVM$vid\",\"isAudioOnly\":true}"
        val root = JSONObject(Net.postJson("$MUSIC/next?prettyPrint=false", body, mapOf("Origin" to "https://music.youtube.com")))
        val out = ArrayList<Song>()
        walk(root, "playlistPanelVideoRenderer") { r -> panelItem(r)?.let(out::add) }
        return out.filter { it.id != vid }.distinctBy { it.id }
    }

    override fun streamUrl(song: Song?, id: String, kbps: Int): String? {
        for (client in CLIENTS) {
            runCatching { player(client, id, kbps) }.getOrNull()?.let { return it }
        }
        for (base in PIPED) {
            runCatching { piped(base, id, kbps) }.getOrNull()?.let { return it }
        }
        return null
    }

    override fun downloadUrl(song: Song, kbps: Int): String? = null
    override fun lyrics(id: String): String? = null

    private fun player(c: Client, vid: String, kbps: Int): String? {
        val body = "{\"context\":{\"client\":{\"clientName\":\"${c.name}\",\"clientVersion\":\"${c.version}\",\"hl\":\"en\",\"gl\":\"IN\"${c.extra}}}," +
            "\"videoId\":\"$vid\",\"contentCheckOk\":true,\"racyCheckOk\":true}"
        val o = JSONObject(Net.postJson("https://www.youtube.com/youtubei/v1/player?prettyPrint=false", body, mapOf("User-Agent" to c.ua)))
        if (o.optJSONObject("playabilityStatus")?.optString("status") != "OK") return null
        val formats = o.optJSONObject("streamingData")?.optJSONArray("adaptiveFormats").objects()
            .filter { it.optString("mimeType").startsWith("audio/") && it.optString("url").isNotBlank() }
        return pick(formats.map { Triple(it.optString("mimeType"), it.optInt("bitrate"), it.optString("url")) }, kbps)
    }

    private fun piped(base: String, vid: String, kbps: Int): String? {
        val o = JSONObject(Net.get("$base/streams/$vid", timeoutMs = 12_000))
        val streams = o.optJSONArray("audioStreams").objects()
        return pick(streams.map { Triple(it.optString("mimeType"), it.optInt("bitrate"), it.optString("url")) }, kbps)
    }

    /** AAC (m4a) plays everywhere: prefer it; low quality picks the smallest. */
    private fun pick(list: List<Triple<String, Int, String>>, kbps: Int): String? {
        val usable = list.filter { it.third.startsWith("http") }
        val aac = usable.filter { it.first.contains("mp4") }.ifEmpty { usable }
        if (aac.isEmpty()) return null
        val sorted = aac.sortedBy { it.second }
        return (if (kbps <= 64) sorted.first() else sorted.last()).third
    }

    private fun listItem(r: JSONObject): Song? {
        val vid = r.optJSONObject("playlistItemData")?.optString("videoId")?.takeIf { it.isNotBlank() } ?: return null
        val cols = r.optJSONArray("flexColumns").objects().map { col ->
            col.optJSONObject("musicResponsiveListItemFlexColumnRenderer")?.optJSONObject("text")?.optJSONArray("runs")
                .objects().joinToString("") { it.optString("text") }
        }
        val title = cols.getOrNull(0)?.takeIf { it.isNotBlank() } ?: return null
        val parts = cols.getOrNull(1).orEmpty().split(" • ").map { it.trim() }.filter { it.isNotEmpty() }
        val dur = parts.lastOrNull()?.takeIf { DURATION.matches(it) }
        val meta = if (dur != null) parts.dropLast(1) else parts
        val thumbs = r.optJSONObject("thumbnail")?.optJSONObject("musicThumbnailRenderer")?.optJSONObject("thumbnail")
            ?.optJSONArray("thumbnails").objects()
        val thumb = thumbs.lastOrNull()?.optString("url")
        return Song(
            provider = id, id = vid, title = title, artist = meta.getOrNull(0).orEmpty(), album = meta.getOrNull(1).orEmpty(),
            durationMs = dur?.let(::parseDuration) ?: 0L, artUrl = thumb?.let(::bigThumb), thumbUrl = thumb,
            streamBase = null, maxKbps = 160, hasLyrics = false, downloadable = false,
        )
    }

    private fun panelItem(r: JSONObject): Song? {
        val vid = r.optString("videoId").takeIf { it.isNotBlank() } ?: return null
        val title = r.optJSONObject("title")?.optJSONArray("runs").objects().joinToString("") { it.optString("text") }
        if (title.isBlank()) return null
        val by = r.optJSONObject("longBylineText")?.optJSONArray("runs").objects().joinToString("") { it.optString("text") }
        val parts = by.split(" • ").map { it.trim() }
        val len = r.optJSONObject("lengthText")?.optJSONArray("runs").objects().firstOrNull()?.optString("text")
        val thumb = r.optJSONObject("thumbnail")?.optJSONArray("thumbnails").objects().lastOrNull()?.optString("url")
        return Song(
            provider = id, id = vid, title = title, artist = parts.getOrNull(0).orEmpty(), album = parts.getOrNull(1).orEmpty(),
            durationMs = len?.let(::parseDuration) ?: 0L, artUrl = thumb?.let(::bigThumb), thumbUrl = thumb,
            streamBase = null, maxKbps = 160, hasLyrics = false, downloadable = false,
        )
    }

    private fun bigThumb(url: String) = url.replace(Regex("=w\\d+-h\\d+"), "=w500-h500")

    private fun parseDuration(s: String): Long =
        s.split(":").fold(0L) { acc, p -> acc * 60 + (p.toLongOrNull() ?: 0L) } * 1000

    /** Depth-first search for every object stored under [name]. */
    private fun walk(node: Any?, name: String, found: (JSONObject) -> Unit) {
        when (node) {
            is JSONObject -> {
                node.optJSONObject(name)?.let(found)
                val keys = node.keys()
                while (keys.hasNext()) {
                    val k = keys.next()
                    if (k != name) walk(node.opt(k), name, found)
                }
            }
            is JSONArray -> for (i in 0 until node.length()) walk(node.opt(i), name, found)
        }
    }
}

// ====================================================================== Audius

/** Audius' public API: free, legal streams from independent artists (some allow downloads). */
internal object Audius : Provider {
    override val id = ProviderId.AUDIUS
    override val kinds = setOf(Kind.SONGS, Kind.ALBUMS, Kind.ARTISTS)
    override val pages = true

    private const val API = "https://api.audius.co/v1"
    private const val APP = "app_name=DriveDeck"
    private const val PAGE = 25

    override fun search(q: String, kind: Kind, page: Int): List<Any> {
        val offset = (page - 1) * PAGE
        return when (kind) {
            Kind.SONGS -> data("$API/tracks/search?query=${Net.enc(q)}&limit=$PAGE&offset=$offset&$APP").mapNotNull(::track)
            Kind.ALBUMS -> data("$API/playlists/search?query=${Net.enc(q)}&limit=$PAGE&offset=$offset&$APP").map { o ->
                Collection(id, o.str("id"), o.str("playlist_name"), o.optJSONObject("user")?.str("name").orEmpty(),
                    o.optJSONObject("artwork")?.str("480x480")?.ifBlank { null }, isArtist = false)
            }
            Kind.ARTISTS -> data("$API/users/search?query=${Net.enc(q)}&limit=$PAGE&offset=$offset&$APP").map { o ->
                Collection(id, o.str("id"), o.str("name"), "Artist", o.optJSONObject("profile_picture")?.str("480x480")?.ifBlank { null }, isArtist = true)
            }
        }
    }

    override fun songsOf(c: Collection): List<Song> =
        data(if (c.isArtist) "$API/users/${c.id}/tracks?limit=50&$APP" else "$API/playlists/${c.id}/tracks?$APP").mapNotNull(::track)

    /** Trending in the same genre. */
    override fun radio(seed: Song?, key: String, title: String, artist: String): List<Song> {
        val genre = seed?.extra?.takeIf { it.isNotBlank() }
        return data("$API/tracks/trending?${if (genre != null) "genre=${Net.enc(genre)}&" else ""}$APP").mapNotNull(::track)
    }

    override fun streamUrl(song: Song?, id: String, kbps: Int) = "$API/tracks/$id/stream?$APP"

    override fun downloadUrl(song: Song, kbps: Int): String? =
        if (song.downloadable) "$API/tracks/${song.id}/download?$APP" else null

    override fun lyrics(id: String): String? = null

    private fun data(url: String) = JSONObject(Net.get(url)).optJSONArray("data").objects()

    private fun track(o: JSONObject): Song? {
        val tid = o.str("id").ifBlank { return null }
        if (o.optBoolean("is_streamable", true).not()) return null
        val art = o.optJSONObject("artwork")
        return Song(
            provider = id, id = tid, title = o.str("title"), artist = o.optJSONObject("user")?.str("name").orEmpty(),
            album = o.str("genre"), durationMs = o.optLong("duration") * 1000,
            artUrl = art?.str("480x480")?.ifBlank { null }, thumbUrl = art?.str("150x150")?.ifBlank { null },
            streamBase = "$API/tracks/$tid/stream?$APP", maxKbps = 320, hasLyrics = false,
            downloadable = o.optBoolean("is_downloadable"), extra = o.str("genre"),
        )
    }
}
