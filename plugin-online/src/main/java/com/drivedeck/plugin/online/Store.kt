package com.drivedeck.plugin.online

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.Looper
import com.drivedeck.plugin.api.OnlineSource
import com.drivedeck.plugin.api.OnlineTrack
import com.drivedeck.plugin.api.PluginHost
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.Executors

internal object Bg {
    val pool = Executors.newFixedThreadPool(4) { r -> Thread(r, "online-songs").apply { isDaemon = true } }
    val main = Handler(Looper.getMainLooper())
    fun run(task: () -> Unit) { pool.execute { runCatching(task) } }
}

/** Settings. Kept by DriveDeck for this plugin. */
internal object Settings {
    val STREAM_QUALITIES = intArrayOf(48, 96, 160, 320)
    val DOWNLOAD_QUALITIES = intArrayOf(96, 160, 320)
    val LANGUAGES = listOf("hindi" to "Hindi", "punjabi" to "Punjabi", "english" to "English")

    private fun prefs(c: Context) = c.getSharedPreferences("online", Context.MODE_PRIVATE)

    fun providerOn(c: Context, p: ProviderId) = prefs(c).getBoolean("p_" + p.key, true)

    /** False when that would turn off the last provider. */
    fun setProvider(c: Context, p: ProviderId, on: Boolean): Boolean {
        if (!on && enabled(c).let { it.size == 1 && it[0] == p }) return false
        prefs(c).edit().putBoolean("p_" + p.key, on).apply()
        return true
    }

    fun enabled(c: Context): List<ProviderId> = ProviderId.values().filter { providerOn(c, it) }

    fun streamKbps(c: Context) = prefs(c).getInt("q_stream", 160)
    fun setStreamKbps(c: Context, v: Int) = prefs(c).edit().putInt("q_stream", v).apply()
    fun downloadKbps(c: Context) = prefs(c).getInt("q_download", 320)
    fun setDownloadKbps(c: Context, v: Int) = prefs(c).edit().putInt("q_download", v).apply()

    /** Keep the queue going with similar songs when it runs out. */
    fun radio(c: Context) = prefs(c).getBoolean("radio", true)
    fun setRadio(c: Context, on: Boolean) = prefs(c).edit().putBoolean("radio", on).apply()

    fun language(c: Context, lang: String) = prefs(c).getBoolean("lang_$lang", true)
    fun setLanguage(c: Context, lang: String, on: Boolean) = prefs(c).edit().putBoolean("lang_$lang", on).apply()

    fun kind(c: Context) = Kind.values().getOrElse(prefs(c).getInt("kind", 0)) { Kind.SONGS }
    fun setKind(c: Context, k: Kind) = prefs(c).edit().putInt("kind", k.ordinal).apply()
}

/**
 * Songs saved for offline play. They go to the shared Music/DriveDeck Online folder, so any
 * music app (and DriveDeck's Local library) can play them without this plugin. DriveDeck's
 * private folder is only a fallback when shared storage can't be written.
 */
internal object Downloads {
    class Entry(
        val key: String, val title: String, val artist: String, val album: String, val durationMs: Long,
        val provider: String, val file: File, val art: File?, val lyrics: File?,
    )

    private var ctx: Context? = null
    /** Read from DriveDeck's background threads too: always use under synchronized(entries). */
    private val entries = LinkedHashMap<String, Entry>()
    /** key → percent (-1 = unknown size) while downloading; songs being downloaded. Main thread. */
    val progress = LinkedHashMap<String, Int>()
    val active = LinkedHashMap<String, Song>()
    private val cancelled = HashSet<String>()
    private val listeners = ArrayList<() -> Unit>()
    private val worker = Executors.newSingleThreadExecutor { r -> Thread(r, "online-downloads").apply { isDaemon = true } }

    /** DriveDeck, for the storage permission and the media scan. Kept while downloads run. */
    @Volatile var host: PluginHost? = null

    fun init(c: Context) {
        if (ctx != null) return
        ctx = c
        worker.execute { runCatching { moveToShared(c) } }
        runCatching {
            val arr = JSONArray(index(c).readText())
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                val f = File(o.getString("file"))
                if (!f.exists()) continue
                synchronized(entries) { entries[o.getString("key")] = Entry(
                    o.getString("key"), o.optString("title"), o.optString("artist"), o.optString("album"),
                    o.optLong("durationMs"), o.optString("provider"), f,
                    o.optString("art").takeIf { it.isNotBlank() }?.let(::File)?.takeIf { it.exists() },
                    o.optString("lyrics").takeIf { it.isNotBlank() }?.let(::File)?.takeIf { it.exists() },
                ) }
            }
        }
    }

    private fun privateDir(c: Context) = File(c.filesDir, "downloads").apply { mkdirs() }
    private fun index(c: Context) = File(privateDir(c), "index.json")

    /** Where downloads are shown to the user (settings text). */
    val SHARED_NAME = "Music/DriveDeck Online"

    private fun sharedDir(): File? = runCatching {
        File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MUSIC), "DriveDeck Online")
            .takeIf { Environment.getExternalStorageState() == Environment.MEDIA_MOUNTED }
            ?.apply { mkdirs() }?.takeIf { it.isDirectory && it.canWrite() }
    }.getOrNull()

    private fun needsPermission(c: Context) = Build.VERSION.SDK_INT in 23..29 &&
        c.checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED

    /** Worker thread. Asks for the storage permission once and waits a little for the answer. */
    private fun targetDir(c: Context): File {
        if (needsPermission(c)) {
            Bg.main.post { runCatching { host?.requestPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) } }
            var waited = 0
            while (needsPermission(c) && waited < 30_000) { Thread.sleep(500); waited += 500 }
        }
        return sharedDir() ?: privateDir(c)
    }

    private fun scan(f: File?) {
        f ?: return
        Bg.main.post { runCatching { host?.scanMediaFile(f.path) } }
    }

    /** Writes next to the song if possible, else in the private folder (Android 11+ may refuse non-audio files in Music). */
    private fun sideFile(c: Context, dir: File, name: String, write: (File) -> Boolean): File? {
        for (d in listOf(dir, privateDir(c)).distinct()) {
            val f = File(d, name)
            if (runCatching { write(f) }.getOrDefault(false) && f.exists()) return f
            f.delete()
        }
        return null
    }

    /** Worker thread. Moves songs saved privately by older versions into the shared folder. */
    private fun moveToShared(c: Context) {
        val old = synchronized(entries) { entries.values.toList() }.filter { it.file.path.startsWith(privateDir(c).path) }
        if (old.isEmpty() || needsPermission(c)) return
        val shared = sharedDir() ?: return
        var moved = false
        for (e in old) {
            val audio = File(shared, e.file.name)
            if (!copy(e.file, audio)) continue
            fun side(f: File?) = f?.let { src -> sideFile(c, shared, src.name) { copy(src, it) } }
            val art = side(e.art)
            val lrc = side(e.lyrics)
            if (art != e.art) e.art?.delete()
            if (lrc != e.lyrics) e.lyrics?.delete()
            e.file.delete()
            val ne = Entry(e.key, e.title, e.artist, e.album, e.durationMs, e.provider, audio, art, lrc)
            synchronized(entries) { if (entries.containsKey(e.key)) entries[e.key] = ne }
            scan(audio)
            moved = true
        }
        if (moved) Bg.main.post { save(c); changed() }
    }

    private fun copy(src: File, dst: File): Boolean = runCatching {
        if (dst.exists() && dst.length() == src.length()) return true
        src.inputStream().use { i -> dst.outputStream().use { o -> i.copyTo(o) } }
        dst.length() == src.length()
    }.getOrDefault(false)

    fun all(): List<Entry> = synchronized(entries) { entries.values.reversed() }
    fun get(key: String): Entry? = synchronized(entries) { entries[key] }?.takeIf { it.file.exists() }
    fun isDownloaded(key: String) = get(key) != null
    fun totalBytes() = all().sumOf { it.file.length() }

    fun addListener(l: () -> Unit) { listeners += l }
    fun removeListener(l: () -> Unit) { listeners -= l }
    private fun changed() = Bg.main.post { listeners.toList().forEach { runCatching { it() } } }

    fun canDownload(s: Song) = s.downloadable && s.provider != ProviderId.YOUTUBE

    /** Main thread. */
    fun start(song: Song) {
        val c = ctx ?: return
        if (!canDownload(song) || song.key in progress || isDownloaded(song.key)) return
        progress[song.key] = 0
        active[song.key] = song
        cancelled -= song.key
        changed()
        val kbps = Settings.downloadKbps(c)
        worker.execute {
            var ok = false
            try {
                runCatching { moveToShared(c) }
                val dir = targetDir(c)
                val url = Providers.of(song.provider).downloadUrl(song, kbps) ?: error("No link")
                val base = safeName(song)
                val ext = if (song.provider == ProviderId.SAAVN) "m4a" else "mp3"
                // Download privately (Android 11+ won't take a .part file in Music), then copy over.
                val temp = File(privateDir(c), "$base.$ext")
                val stop = { song.key in cancelled }
                if (fetchWaiting(stop) { Net.download(url, temp, stop) { pct -> Bg.main.post { if (song.key in progress) { progress[song.key] = pct; changed() } } } }) {
                    val audio = if (dir == privateDir(c)) temp else File(dir, temp.name).let { f ->
                        if (copy(temp, f)) { temp.delete(); f } else { f.delete(); temp }
                    }
                    val art = song.artUrl?.let { u -> sideFile(c, dir, "$base.jpg") { f -> Net.download(u, f, { false }) {} } }
                    // Lyrics as song.lrc next to the song: the Lyrics plugin finds them offline.
                    val lrc = if (song.hasLyrics) runCatching {
                        Providers.of(song.provider).lyrics(song.id)?.let { t -> sideFile(c, dir, "$base.lrc") { f -> f.writeText(t); true } }
                    }.getOrNull() else null
                    scan(audio)
                    val e = Entry(song.key, song.title, song.artist, song.album, song.durationMs, song.provider.label, audio, art, lrc)
                    Bg.main.post {
                        synchronized(entries) { entries[song.key] = e }
                        save(c)
                    }
                    ok = true
                }
            } catch (_: Throwable) {
            }
            Bg.main.post {
                progress.remove(song.key)
                active.remove(song.key)
                if (!ok && song.key !in cancelled) lastError = if (Connectivity.connected()) song.title else "${song.title} (no internet connection)"
                changed()
            }
        }
    }

    /**
     * Runs a download; when the connection drops, waits for it (up to 10 minutes)
     * and starts that file again. False when cancelled.
     */
    private fun fetchWaiting(cancelled: () -> Boolean, download: () -> Boolean): Boolean {
        while (true) {
            try {
                return download()
            } catch (e: java.io.IOException) {
                if (cancelled()) return false
                if (Connectivity.connected() || !Connectivity.awaitOnline(10 * 60_000L, cancelled)) throw e
            }
        }
    }

    /** Title of the last song that failed to download (shown once by the UI). */
    var lastError: String? = null

    fun cancel(key: String) {
        cancelled += key
    }

    fun delete(key: String) {
        val c = ctx ?: return
        val e = synchronized(entries) { entries.remove(key) } ?: return
        e.file.delete(); e.art?.delete(); e.lyrics?.delete()
        scan(e.file)
        save(c)
        changed()
    }

    fun deleteAll() {
        val c = ctx ?: return
        val gone = synchronized(entries) { entries.values.toList().also { entries.clear() } }
        for (e in gone) { e.file.delete(); e.art?.delete(); e.lyrics?.delete(); scan(e.file) }
        save(c)
        changed()
    }

    private fun save(c: Context) {
        val arr = JSONArray()
        for (e in synchronized(entries) { entries.values.toList() }) arr.put(
            JSONObject().put("key", e.key).put("title", e.title).put("artist", e.artist).put("album", e.album)
                .put("durationMs", e.durationMs).put("provider", e.provider).put("file", e.file.path)
                .put("art", e.art?.path ?: "").put("lyrics", e.lyrics?.path ?: ""),
        )
        runCatching { index(c).writeText(arr.toString()) }
    }

    private fun safeName(s: Song): String {
        val name = "${s.artist} - ${s.title}".replace(Regex("[^\\p{L}\\p{N} ._()-]"), "").trim().take(80).ifBlank { "song" }
        return "$name [${s.provider.key}-${s.id.replace(Regex("[^A-Za-z0-9_-]"), "")}]"
    }

    fun toTrack(e: Entry) = OnlineTrack(
        key = e.key, title = e.title, artist = e.artist, album = e.album, durationMs = e.durationMs,
        artUrl = e.art?.let { "file://" + it.path }, url = "file://" + e.file.path,
        provider = e.provider, hasLyrics = e.lyrics != null,
    )
}

/**
 * The plugin's side of DriveDeck's online queue: links, more songs, lyrics.
 * DriveDeck calls it on background threads.
 */
internal object Source : OnlineSource {
    private var ctx: Context? = null
    /** Song details by key, for links and radio (bounded). */
    private val cache = object : LinkedHashMap<String, Song>(256, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Song>?) = size > 3000
    }

    fun init(c: Context) {
        ctx = c
        Downloads.init(c)
    }

    fun remember(songs: List<Song>) = synchronized(cache) { for (s in songs) cache[s.key] = s }
    private fun song(key: String) = synchronized(cache) { cache[key] }
    fun known(key: String): Song? = song(key)

    /** Builds the queue item: the downloaded file when there is one, else the stream. */
    fun track(s: Song): OnlineTrack {
        Downloads.get(s.key)?.let { return Downloads.toTrack(it) }
        val c = ctx
        val url = when (s.provider) {
            ProviderId.SAAVN -> s.streamBase?.let { Saavn.urlFor(it, (c?.let(Settings::streamKbps) ?: 160).coerceAtMost(s.maxKbps)) }
            ProviderId.AUDIUS -> s.streamBase
            ProviderId.YOUTUBE -> null // resolved when it's about to play (links expire)
        }
        return OnlineTrack(s.key, s.title, s.artist, s.album, s.durationMs, s.artUrl, url, s.provider.label, s.hasLyrics)
    }

    fun tracks(songs: List<Song>): List<OnlineTrack> {
        remember(songs)
        return songs.map(::track)
    }

    override fun resolve(track: OnlineTrack): String? {
        Downloads.get(track.key)?.let { return "file://" + it.file.path }
        val p = Providers.forKey(track.key) ?: return null
        val kbps = ctx?.let(Settings::streamKbps) ?: 160
        return p.streamUrl(song(track.key), track.key.substringAfter(':'), kbps)
    }

    override fun more(last: OnlineTrack): List<OnlineTrack> {
        val c = ctx ?: return emptyList()
        if (!Settings.radio(c)) return emptyList()
        val p = Providers.forKey(last.key) ?: return emptyList()
        if (!Settings.providerOn(c, p.id)) return emptyList()
        val songs = p.radio(song(last.key), last.key, last.title, last.artist)
        return tracks(songs)
    }

    override fun lyrics(track: OnlineTrack): String? {
        Downloads.get(track.key)?.lyrics?.let { f -> runCatching { f.readText() }.getOrNull()?.let { return it } }
        val p = Providers.forKey(track.key) ?: return null
        return p.lyrics(track.key.substringAfter(':'))
    }
}
