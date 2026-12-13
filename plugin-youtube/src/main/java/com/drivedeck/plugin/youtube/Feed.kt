package com.drivedeck.plugin.youtube

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * "Suggested for you" on the home screen: videos related to the ones watched
 * lately, mixed with results for recent searches (popular music when there's no
 * history yet). Kept on disk, so the list is there offline and opens instantly.
 */
internal object Feed {
    private const val MAX = 40
    private const val FRESH_MS = 30 * 60_000L
    private const val SEED = "popular music videos"
    private val pool = Executors.newFixedThreadPool(3) { r -> Thread(r, "youtube-feed").apply { isDaemon = true } }

    private fun prefs(c: Context) = c.getSharedPreferences("feed", Context.MODE_PRIVATE)

    fun cached(c: Context): List<Video> = runCatching {
        val a = JSONArray(prefs(c).getString("v", "[]"))
        List(a.length()) { Video.fromJson(a.getJSONObject(it)) }
    }.getOrDefault(emptyList())

    /** Due for a refresh: old, empty, or made before the latest watch/search. */
    fun stale(c: Context): Boolean {
        val p = prefs(c)
        return System.currentTimeMillis() - p.getLong("t", 0L) > FRESH_MS || p.getString("k", "") != key(c) || cached(c).isEmpty()
    }

    fun clear(c: Context) = prefs(c).edit().clear().apply()

    /** What the feed was built from: a new watch or search makes it stale. */
    private fun key(c: Context): String {
        if (!Settings.saveHistory(c)) return ""
        return (Watched.all(c).take(3).map { it.id } + History.all(c).take(2)).joinToString("|")
    }

    /** Background thread. Fetches and saves a new list; throws when nothing could be loaded. */
    fun fetch(c: Context): List<Video> {
        Connectivity.requireOnline()
        val history = Settings.saveHistory(c)
        val watched = if (history) Watched.all(c) else emptyList()
        val searches = if (history) History.all(c) else emptyList()
        val tasks = ArrayList<() -> List<Video>>()
        watched.take(3).forEach { v -> tasks += { Sources.details(c, v.id).related } }
        searches.take(2).forEach { q -> tasks += { Sources.search(c, q, null).items } }
        if (tasks.isEmpty()) tasks += { Sources.search(c, SEED, null).items }

        val futures = tasks.map { t -> pool.submit(Callable { runCatching(t) }) }
        val results = futures.map { f -> runCatching { f.get(60, TimeUnit.SECONDS) }.getOrElse { Result.failure(it) } }
        val lists = results.mapNotNull { it.getOrNull() }
        if (lists.isEmpty()) throw results.firstNotNullOfOrNull { it.exceptionOrNull() } ?: IllegalStateException("No suggestions")

        // A few from each source in turn, so one video's relatives don't fill the screen.
        val seen = watched.mapTo(HashSet()) { it.id }
        val out = ArrayList<Video>()
        var i = 0
        while (out.size < MAX && lists.any { i < it.size }) {
            for (l in lists) {
                val v = l.getOrNull(i) ?: continue
                if (!v.live && v.title.isNotBlank() && seen.add(v.id)) out += v
            }
            i++
        }
        prefs(c).edit()
            .putString("v", JSONArray(out.map(Video::toJson)).toString())
            .putLong("t", System.currentTimeMillis())
            .putString("k", key(c))
            .apply()
        return out
    }
}
