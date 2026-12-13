package com.drivedeck.plugin.api

import android.content.Context
import android.view.View

/**
 * A plugin screen shown inside DriveDeck (in the stage area, next to the
 * speedometer and above the dock). Needs a public no-argument constructor.
 *
 * Rules for plugin code (it runs inside DriveDeck's process):
 *  - Build the UI with [context]: it holds the plugin's own resources and classes.
 *  - Do no work on the main thread that takes longer than a frame.
 *  - Stop timers/animations in [onPause]; free everything in [onDestroy].
 *  - Permissions are DriveDeck's, not the plugin's.
 *  - Files: use context.filesDir / cacheDir (DriveDeck gives each plugin its own
 *    folders; the plugin's own data folder isn't writable from DriveDeck).
 */
interface DriveDeckPlugin {
    /** Create the plugin's view. Called once each time the plugin is opened. */
    fun createView(context: Context, host: PluginHost): View

    /** Plugin is on screen (also after the app comes back to the front). */
    fun onResume()

    /** Plugin left the screen or the app went to the background. */
    fun onPause()

    /** Plugin closed: release everything. */
    fun onDestroy()
}
