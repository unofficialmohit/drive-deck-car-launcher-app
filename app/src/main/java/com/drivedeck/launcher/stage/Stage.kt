package com.drivedeck.launcher.stage

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup

/** Screens shown on the Stage. [dockIndex] = which dock tab is highlighted. */
enum class StageId(val dockIndex: Int) {
    HOME(0),
    MAP(1),
    MUSIC(2),
    APPS(3),
    SETTINGS(4),
    OFFLINE_MAPS(4), // lives under Settings
    FAVOURITES(4),   // lives under Settings
    TRIPS(4),        // opened from the Settings tile
    PLUGINS(1),      // replaces Map in the dock when a plugin is installed
    PLUGIN(1),       // one plugin, opened from the Plugins grid
}

/**
 * A lightweight screen (no Fragment library). A Stage owns its view only
 * while it is on screen; leaving the stage destroys it so its memory
 * (e.g. map caches later) is released immediately.
 */
abstract class Stage(val id: StageId) {
    abstract fun createView(inflater: LayoutInflater, parent: ViewGroup): View

    /** Stage became visible (shown, or activity resumed). Start work here. */
    open fun onVisible() = Unit

    /** Stage is no longer visible (switched away, or activity paused). Stop work. */
    open fun onHidden() = Unit

    /** View is being removed for good. Drop every reference to it. */
    open fun onDestroyView() = Unit
}
