package com.drivedeck.plugin.api

/**
 * How DriveDeck finds a plugin. A plugin APK declares a service with this
 * intent action and meta-data (see the sample plugins' AndroidManifest.xml):
 *
 * ```
 * <service android:name=".PluginService" android:exported="true"
 *     android:label="@string/plugin_name" android:icon="@drawable/ic_plugin">
 *   <intent-filter><action android:name="com.drivedeck.launcher.PLUGIN" /></intent-filter>
 *   <meta-data android:name="com.drivedeck.plugin.ENTRY" android:value="com.example.MyPlugin" />
 *   <meta-data android:name="com.drivedeck.plugin.API" android:value="1" />
 *   <meta-data android:name="com.drivedeck.plugin.DESCRIPTION" android:resource="@string/plugin_description" />
 * </service>
 * ```
 *
 * API 2 adds an optional second view for DriveDeck's music screen (a
 * visualizer, for example): declare
 * `<meta-data android:name="com.drivedeck.plugin.MUSIC_VIEW" android:value="com.example.MyMusicView" />`
 * (another [DriveDeckPlugin]) and set API to 2. DriveDeck then shows a button in
 * the music player that opens it over the player; a tap closes it.
 *
 * Plugins can't write to their own data folder (they run inside DriveDeck), so
 * `context.getSharedPreferences(...)` on the context DriveDeck passes is stored
 * by DriveDeck, separately for each plugin.
 *
 * The service itself is never started; it only makes the plugin discoverable.
 * DriveDeck only loads plugins signed with the same key as DriveDeck itself.
 */
object PluginContract {
    /** Current plugin API version. Plugins declaring a higher version are ignored. */
    const val API_VERSION = 7

    const val ACTION = "com.drivedeck.launcher.PLUGIN"
    const val META_ENTRY = "com.drivedeck.plugin.ENTRY"
    const val META_API = "com.drivedeck.plugin.API"
    const val META_DESCRIPTION = "com.drivedeck.plugin.DESCRIPTION"

    /** API 2: class name of a [DriveDeckPlugin] shown inside the music screen. */
    const val META_MUSIC_VIEW = "com.drivedeck.plugin.MUSIC_VIEW"

    /**
     * API 3: class name of a [DriveDeckPlugin] shown full screen when the lyrics
     * button on the local music player is tapped. The button appears while the
     * plugin stores `true` (the default) under [PREF_LYRICS_ENABLED] in
     * `context.getSharedPreferences(SHARED_PREFS, 0)`. Use [PluginHost.currentTrack],
     * [PluginHost.positionMs] and [PluginHost.closeScreen].
     */
    const val META_LYRICS = "com.drivedeck.plugin.LYRICS"
    const val PREF_LYRICS_ENABLED = "lyrics_enabled"

    /**
     * API 3: a music-view plugin stores `false` here (in [SHARED_PREFS]) to stay
     * open while lyrics are shown; by default DriveDeck closes it when lyrics open.
     */
    const val PREF_HIDE_FOR_LYRICS = "hide_for_lyrics"

    /**
     * API 4: class name of a [DriveDeckPlugin] drawn behind all of DriveDeck's
     * screens (a background pattern, for example). Its view must be
     * transparent where it draws nothing: DriveDeck paints the theme colour
     * underneath. It's resumed only while it can be seen; read the speed from
     * [PluginHost.Listener.onDriveUpdate] and re-read colours in onColorsChanged.
     * The first installed plugin with a background wins.
     */
    const val META_BACKGROUND = "com.drivedeck.plugin.BACKGROUND"

    /**
     * API 5: set to "true" on a plugin that plays songs into DriveDeck's player
     * (online songs, for example). Its songs get the music screen's Online tab,
     * whose buttons open this plugin.
     */
    const val META_MEDIA = "com.drivedeck.plugin.MEDIA"

    /**
     * Optional: a one-colour line icon (white on transparent, 24 dp, like DriveDeck's
     * own icons) for the plugin's tile; DriveDeck tints it with its accent colour.
     * Value: a drawable resource (`android:resource="@drawable/..."`).
     */
    const val META_ICON = "com.drivedeck.plugin.ICON"

    /** API 7: a [VideoProvider] class other plugins can play videos with (see [PluginHost.videoPlayer]). */
    const val META_VIDEO_PLAYER = "com.drivedeck.plugin.VIDEO_PLAYER"
    /** No longer used: the visualizer no longer opens over a media plugin's screen. */
    const val PREF_AUTO_MEDIA_VIEW = "auto_media_view"

    /**
     * API 2: DriveDeck opens a plugin's music view by itself after a while without
     * a touch on the music screen (while music plays), unless the plugin stores
     * `false` under [PREF_AUTO_MUSIC_VIEW] in `context.getSharedPreferences(SHARED_PREFS, 0)`.
     * The wait is [PREF_AUTO_MUSIC_VIEW_DELAY] seconds (Int, [AUTO_DELAY_MIN_S]..[AUTO_DELAY_MAX_S],
     * default [AUTO_DELAY_DEFAULT_S]) in the same preferences.
     */
    const val SHARED_PREFS = "drivedeck"
    const val PREF_AUTO_MUSIC_VIEW = "auto_music_view"
    const val PREF_AUTO_MUSIC_VIEW_DELAY = "auto_music_view_delay"
    const val AUTO_DELAY_DEFAULT_S = 10
    const val AUTO_DELAY_MIN_S = 10
    const val AUTO_DELAY_MAX_S = 300
}
