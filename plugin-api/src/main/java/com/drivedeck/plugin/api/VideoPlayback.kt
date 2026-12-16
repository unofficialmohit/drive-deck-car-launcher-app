package com.drivedeck.plugin.api

import android.content.Context
import android.view.View

/**
 * API 7: one video for another plugin's player (e.g. the YouTube plugin playing
 * through the Video plugin's VLC). [url] is the video (or a stream with both);
 * [audioUrl] a separate audio stream to play with it, if any.
 */
class VideoItem(
    val key: String,
    val title: String,
    /** Second line under the title (channel, position in the queue…). */
    val subtitle: String,
    val url: String,
    val audioUrl: String? = null,
    /** User-Agent the stream URLs need, if any. */
    val userAgent: String? = null,
    val startMs: Long = 0L,
    /** A WebVTT/SRT subtitle file to offer, if any. */
    val subtitleUrl: String? = null,
    val hasPrevious: Boolean = false,
    val hasNext: Boolean = false,
)

/** What the player tells the plugin that asked for it. Called on the main thread. */
abstract class VideoEvents {
    /** The video played to its end. */
    open fun onEnded() {}
    /** The user pressed next / previous. */
    open fun onNext() {}
    open fun onPrevious() {}
    /** The first picture is showing. */
    open fun onStarted() {}
    /** The user closed the player (back). The controller is released after this. */
    open fun onClosed() {}
    open fun onError(message: String) {}
}

/** A player another plugin provides (see [PluginHost.videoPlayer]). Main thread only. */
abstract class VideoController {
    /** Full-screen view: show it with [PluginHost.showFullScreen]. */
    abstract val view: View
    abstract fun play(item: VideoItem)
    /** Current position of the video, ms. */
    open fun positionMs(): Long = 0L
    /** Stops playback and frees the player. */
    abstract fun release()
    /**
     * Back was pressed while the player is full screen (pass it as showFullScreen's onBack).
     * The player may just close a panel; when it closes, [VideoEvents.onClosed] is called.
     */
    open fun back() = release()
    /**
     * A message over the video that stays until the next [play] (e.g. "waiting for
     * the internet"). Video plugins built before this ignore it; callers should
     * guard the call (an older DriveDeck lacks the method).
     */
    open fun showMessage(text: String) = Unit

    /**
     * New in plugin API 7.2: override the provider's own "hide the picture above
     * this speed" setting with the caller's, in km/h (0 = never hide). Call once
     * after obtaining the controller. Video plugins built before this ignore it
     * and keep hiding at their own setting; guard the call (an older one lacks
     * the method).
     */
    open fun setHideAboveSpeed(kmh: Int) = Unit

    /**
     * New in plugin API 7.3: remote control, for receivers (DLNA, AirPlay) whose sender
     * pauses, seeks and changes the volume. Video plugins built before this ignore them
     * and report 0 / not playing; guard the calls (an older one lacks the methods).
     */
    open fun pause() = Unit
    open fun resume() = Unit
    open fun seekTo(ms: Long) = Unit
    /** 0–100. */
    open fun setVolume(percent: Int) = Unit
    open fun durationMs(): Long = 0L
    open fun isPlaying(): Boolean = false
}

/**
 * Implemented by a video plugin and named in its manifest meta-data
 * [PluginContract.META_VIDEO_PLAYER]; DriveDeck creates it for other plugins.
 */
abstract class VideoProvider {
    /** [context] is the providing plugin's own context. */
    abstract fun create(context: Context, host: PluginHost, events: VideoEvents): VideoController
}
