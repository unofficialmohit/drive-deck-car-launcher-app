package com.drivedeck.plugin.api

/**
 * API 5: a song from the internet (or a plugin's own download) that a plugin asks
 * DriveDeck's player to play with [PluginHost.playOnline]. DriveDeck shows it like
 * any local song: now playing, mini player, steering-wheel keys, visualizer, lyrics.
 *
 * @property key unique and stable, e.g. "saavn:AbC123"; songs with the same key are one song.
 * @property durationMs 0 if unknown.
 * @property artUrl http(s) or file URL of the cover, or null.
 * @property url playable http(s) or file:// URL, or null to ask [OnlineSource.resolve] when it's needed.
 * @property provider name shown to the user, e.g. "JioSaavn".
 * @property hasLyrics the provider has lyrics for it ([OnlineSource.lyrics]).
 */
class OnlineTrack(
    val key: String,
    val title: String,
    val artist: String,
    val album: String,
    val durationMs: Long,
    val artUrl: String?,
    val url: String?,
    val provider: String,
    val hasLyrics: Boolean,
)

/**
 * API 5: the plugin's side of an online queue. DriveDeck calls these on a
 * background thread, never on the main thread; each may take seconds (network).
 * Exceptions are caught and treated as "nothing".
 */
interface OnlineSource {
    /** A playable http(s) or file:// URL for [track], or null if it can't be played. */
    fun resolve(track: OnlineTrack): String?

    /** Songs to play after [last] when the queue runs out ("radio"), or an empty list. */
    fun more(last: OnlineTrack): List<OnlineTrack>

    /** Lyrics for [track] (LRC or plain text), or null. */
    fun lyrics(track: OnlineTrack): String?
}

/** API 5: told when the song, play state or online queue changes. Main thread. */
interface PlaybackListener {
    fun onPlaybackChanged()
}
