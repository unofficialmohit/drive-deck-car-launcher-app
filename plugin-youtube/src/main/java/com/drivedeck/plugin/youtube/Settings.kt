package com.drivedeck.plugin.youtube

import android.content.Context

/** Where search results and video links come from. */
internal enum class SourceId(val key: String, val label: String, val note: String) {
    NEWPIPE(
        "newpipe", "NewPipe",
        "Unofficial: reads YouTube directly, like the NewPipe app. No account or key needed. Recommended.",
    ),
    DATA_API(
        "data_api", "YouTube Data API",
        "Official API for search (needs your own API key from Google Cloud, free daily quota). Videos still play through NewPipe.",
    ),
    PIPED(
        "piped", "Piped",
        "Unofficial: a Piped server (privacy front-end) does the YouTube work. Enter its API address.",
    ),
    INVIDIOUS(
        "invidious", "Invidious",
        "Unofficial: an Invidious server does the YouTube work. Enter its address.",
    ),
}

/** Which player plays videos. */
internal enum class PlayerChoice(val label: String) {
    AUTO("Automatic"),
    EXO("Built-in (ExoPlayer)"),
    VLC("VLC (Video plugin)"),
}

internal object Settings {
    /** Highest picture height for each choice; 0 = audio only (downloads), 9999 = best. */
    val PLAY_QUALITIES = intArrayOf(360, 480, 720, 1080, 9999)
    val DOWNLOAD_QUALITIES = intArrayOf(0, 360, 480, 720, 1080, 9999)
    fun qualityLabel(h: Int) = when (h) { 0 -> "Audio only"; 9999 -> "Best"; else -> "${h}p" }

    val DRIVE_SPEEDS = intArrayOf(0, 5, 10, 20)

    private fun p(c: Context) = c.getSharedPreferences("youtube", Context.MODE_PRIVATE)

    fun source(c: Context) = SourceId.values().firstOrNull { it.key == p(c).getString("source", null) } ?: SourceId.NEWPIPE
    fun setSource(c: Context, s: SourceId) = p(c).edit().putString("source", s.key).apply()

    fun apiKey(c: Context) = p(c).getString("api_key", "").orEmpty().trim()
    fun setApiKey(c: Context, v: String) = p(c).edit().putString("api_key", v.trim()).apply()

    fun pipedUrl(c: Context) = p(c).getString("piped", DEFAULT_PIPED).orEmpty().trim().trimEnd('/')
    fun setPipedUrl(c: Context, v: String) = p(c).edit().putString("piped", v.trim()).apply()

    fun invidiousUrl(c: Context) = p(c).getString("invidious", DEFAULT_INVIDIOUS).orEmpty().trim().trimEnd('/')
    fun setInvidiousUrl(c: Context, v: String) = p(c).edit().putString("invidious", v.trim()).apply()

    /** Try NewPipe when the chosen source fails. */
    fun fallback(c: Context) = p(c).getBoolean("fallback", true)
    fun setFallback(c: Context, on: Boolean) = p(c).edit().putBoolean("fallback", on).apply()

    fun player(c: Context) = PlayerChoice.values().getOrElse(p(c).getInt("player", 0)) { PlayerChoice.AUTO }
    fun setPlayer(c: Context, v: PlayerChoice) = p(c).edit().putInt("player", v.ordinal).apply()

    fun playQuality(c: Context) = p(c).getInt("q_play", 720)
    fun setPlayQuality(c: Context, v: Int) = p(c).edit().putInt("q_play", v).apply()

    fun downloadQuality(c: Context) = p(c).getInt("q_download", 720)
    fun setDownloadQuality(c: Context, v: Int) = p(c).edit().putInt("q_download", v).apply()

    /** H.264 decodes in hardware on almost every head unit; VP9/AV1 often don't. */
    fun preferAvc(c: Context) = p(c).getBoolean("avc", true)
    fun setPreferAvc(c: Context, on: Boolean) = p(c).edit().putBoolean("avc", on).apply()

    fun autoQueue(c: Context) = p(c).getBoolean("auto_queue", true)
    fun setAutoQueue(c: Context, on: Boolean) = p(c).edit().putBoolean("auto_queue", on).apply()

    fun autoNext(c: Context) = p(c).getBoolean("auto_next", true)
    fun setAutoNext(c: Context, on: Boolean) = p(c).edit().putBoolean("auto_next", on).apply()

    fun captions(c: Context) = p(c).getBoolean("captions", false)
    fun setCaptions(c: Context, on: Boolean) = p(c).edit().putBoolean("captions", on).apply()

    /** Hide the picture at or above this speed (built-in player and VLC); 0 = never. */
    fun driveSpeed(c: Context) = p(c).getInt("drive_speed", 10)
    fun setDriveSpeed(c: Context, v: Int) = p(c).edit().putInt("drive_speed", v).apply()

    fun saveHistory(c: Context) = p(c).getBoolean("history", true)
    fun setSaveHistory(c: Context, on: Boolean) = p(c).edit().putBoolean("history", on).apply()

    const val DEFAULT_PIPED = "https://pipedapi.kavin.rocks"
    const val DEFAULT_INVIDIOUS = "https://inv.nadeko.net"
}
