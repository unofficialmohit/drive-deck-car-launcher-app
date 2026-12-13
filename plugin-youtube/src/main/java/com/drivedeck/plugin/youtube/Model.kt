package com.drivedeck.plugin.youtube

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/** One video in a list (search results, related videos, the queue). */
internal class Video(
    val id: String,
    val title: String,
    val channel: String,
    val durationSec: Long,
    val views: Long = -1,
    val uploaded: String? = null,
    val live: Boolean = false,
) {
    /** 320×180, served by YouTube's image servers whatever source found the video. */
    val thumb get() = "https://i.ytimg.com/vi/$id/mqdefault.jpg"
    val url get() = "https://www.youtube.com/watch?v=$id"

    fun toJson(): JSONObject = JSONObject().put("id", id).put("t", title).put("c", channel).put("d", durationSec)
        .put("v", views).put("u", uploaded ?: "").put("l", live)

    companion object {
        fun fromJson(o: JSONObject) = Video(
            o.getString("id"), o.optString("t"), o.optString("c"), o.optLong("d"), o.optLong("v", -1),
            o.optString("u").ifBlank { null }, o.optBoolean("l"),
        )
    }
}

/** A video picture stream. [manifest]: a DASH manifest (NewPipe) for smooth seeking, if any. */
internal class VStream(
    val url: String,
    val height: Int,
    val fps: Int,
    val mime: String,
    val codec: String,
    val videoOnly: Boolean,
    val bitrate: Int,
    val length: Long,
    val manifest: String? = null,
) {
    val isMp4 get() = mime.contains("mp4")
    val isAvc get() = codec.startsWith("avc")
    val label get() = "${height}p" + if (fps > 30) "$fps" else ""
}

internal class AStream(
    val url: String,
    val bitrate: Int,
    val mime: String,
    val codec: String,
    val length: Long,
    val manifest: String? = null,
    /** Original / dubbed / descriptive track; default first. */
    val isDefault: Boolean = true,
) {
    val isM4a get() = mime.contains("mp4")
}

internal class Caption(val lang: String, val name: String, val url: String, val auto: Boolean)

/** Everything needed to play or download one video. */
internal class Details(
    val video: Video,
    val videos: List<VStream>,
    val audios: List<AStream>,
    val hls: String?,
    val captions: List<Caption>,
    val related: List<Video>,
    /** Headers the stream URLs need (User-Agent…). */
    val headers: Map<String, String>,
    val source: SourceId,
) {
    val userAgent get() = headers["User-Agent"]
}

internal class Results(val items: List<Video>, val next: Any?)

/** Search history, newest first. */
internal object History {
    private fun prefs(c: Context) = c.getSharedPreferences("history", Context.MODE_PRIVATE)

    fun all(c: Context): List<String> = runCatching {
        val a = JSONArray(prefs(c).getString("q", "[]"))
        List(a.length()) { a.getString(it) }
    }.getOrDefault(emptyList())

    fun add(c: Context, q: String) {
        val list = listOf(q) + all(c).filter { !it.equals(q, ignoreCase = true) }
        prefs(c).edit().putString("q", JSONArray(list.take(30)).toString()).apply()
    }

    fun remove(c: Context, q: String) = prefs(c).edit().putString("q", JSONArray(all(c) - q).toString()).apply()
    fun clear(c: Context) = prefs(c).edit().remove("q").apply()
}

/** Videos played lately, newest first (for the home screen's suggestions). */
internal object Watched {
    private fun prefs(c: Context) = c.getSharedPreferences("history", Context.MODE_PRIVATE)

    fun all(c: Context): List<Video> = runCatching {
        val a = JSONArray(prefs(c).getString("w", "[]"))
        List(a.length()) { Video.fromJson(a.getJSONObject(it)) }
    }.getOrDefault(emptyList())

    fun add(c: Context, v: Video) {
        if (v.title.isBlank()) return
        val list = listOf(v) + all(c).filter { it.id != v.id }
        prefs(c).edit().putString("w", JSONArray(list.take(20).map { it.toJson() }).toString()).apply()
    }

    fun clear(c: Context) = prefs(c).edit().remove("w").apply()
}

internal fun formatDuration(sec: Long): String {
    if (sec <= 0) return ""
    val h = sec / 3600
    val m = sec % 3600 / 60
    val s = sec % 60
    return if (h > 0) "%d:%02d:%02d".format(h, m, s) else "%d:%02d".format(m, s)
}

internal fun formatViews(n: Long): String = when {
    n < 0 -> ""
    n >= 1_000_000_000 -> "%.1fB views".format(n / 1e9).replace(".0B", "B")
    n >= 1_000_000 -> "%.1fM views".format(n / 1e6).replace(".0M", "M")
    n >= 1_000 -> "%.1fK views".format(n / 1e3).replace(".0K", "K")
    n == 1L -> "1 view"
    else -> "$n views"
}
