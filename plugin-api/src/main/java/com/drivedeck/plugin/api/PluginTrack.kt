package com.drivedeck.plugin.api

/**
 * API 3: the song DriveDeck is playing, as [PluginHost.currentTrack] reports it.
 *
 * @property id stable for this song (MediaStore id, or a hash for files found on USB/SD).
 * @property durationMs 0 if unknown.
 * @property uri content:// or file:// URI of the audio, for local songs.
 * @property path file path, when known (for a "song.lrc" next to it).
 * @property local true for DriveDeck's own player, false for Bluetooth.
 */
class PluginTrack(
    val id: Long,
    val title: String,
    val artist: String,
    val album: String,
    val durationMs: Long,
    val uri: String?,
    val path: String?,
    val local: Boolean,
)
