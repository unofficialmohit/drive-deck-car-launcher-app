package com.drivedeck.launcher.drive

enum class GpsStatus {
    /** Location permission not granted. */
    NO_PERMISSION,
    /** GPS provider switched off in system settings. */
    DISABLED,
    /** Listening, no fix yet. */
    SEARCHING,
    /** Fresh fix (younger than 3 s). */
    FIXED,
    /** Had a fix, but none for 3 s or more (tunnel, garage). */
    LOST,
}

enum class RepeatMode { OFF, ALL, ONE }

enum class AudioSource { LOCAL, BLUETOOTH }

/** The playing track, as the UI needs it (no Uri, no big objects). */
data class TrackInfo(
    val id: Long,
    val title: String,
    val artist: String,
    val album: String,
    val albumId: Long,
    /** Online songs: cover URL (may be null) and provider name (null for local files). */
    val artUrl: String? = null,
    val provider: String? = null,
)

/** Everything the UI renders, produced by DriveService. */
data class DriveState(
    /** Smoothed speed in km/h, or null when it must be shown as "--". */
    val speedKmh: Float? = null,
    /** GPS lost but [speedKmh] is the last known speed, held briefly (tunnel). */
    val speedHeld: Boolean = false,
    /** Direction of travel in degrees (0 = north), or null if unknown. */
    val bearing: Float? = null,
    val gpsStatus: GpsStatus = GpsStatus.SEARCHING,
    /** Horizontal accuracy of the last fix in metres, or null. */
    val accuracy: Float? = null,
    /** Last known position; stays set while LOST (check [gpsStatus]). */
    val latitude: Double? = null,
    val longitude: Double? = null,
    val track: TrackInfo? = null,
    val isPlaying: Boolean = false,
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    val shuffle: Boolean = false,
    val repeat: RepeatMode = RepeatMode.OFF,
    /** Speed-based volume steps currently added (0 = off or idle). */
    val volumeBoost: Int = 0,
    val audioSource: AudioSource = AudioSource.LOCAL,
    /** Settings → Bluetooth music. False: no Bluetooth tile, switch or takeover. */
    val btEnabled: Boolean = true,
    val btConnected: Boolean = false,
    val btDeviceName: String? = null,
    val btHasPermission: Boolean = true,
    val btNeedsNotificationAccess: Boolean = false,
    /** Changes whenever a plugin's online queue changes. */
    val onlineRevision: Int = 0,
    /** The online queue is the player's source (Online tab). */
    val onlineActive: Boolean = false,
    /** An online queue exists (maybe parked while the library plays). */
    val hasOnlineQueue: Boolean = false,
)
