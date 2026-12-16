package com.drivedeck.plugin.video

import android.content.Context
import com.drivedeck.plugin.api.PluginHost
import com.drivedeck.plugin.api.VideoController
import com.drivedeck.plugin.api.VideoEvents
import com.drivedeck.plugin.api.VideoItem
import com.drivedeck.plugin.api.VideoProvider

/**
 * API 7: lets other plugins (YouTube) play streams with this plugin's VLC player,
 * full screen with all its controls. DriveDeck creates it by name (manifest meta-data).
 */
class VlcVideoProvider : VideoProvider() {
    override fun create(context: Context, host: PluginHost, events: VideoEvents): VideoController {
        val player = Player(context, host, emptyList(), 0, events) {}
        return object : VideoController() {
            override val view get() = player
            override fun play(item: VideoItem) = player.playExternal(item)
            override fun positionMs() = player.positionMs()
            override fun release() = player.close(notify = false)
            override fun back() = player.back()
            override fun showMessage(text: String) = player.showNotice(text)
            override fun setHideAboveSpeed(kmh: Int) = player.setHideAboveSpeedOverride(kmh)
            override fun pause() = player.pauseExternal()
            override fun resume() = player.resumeExternal()
            override fun seekTo(ms: Long) = player.seekToExternal(ms)
            override fun setVolume(percent: Int) = player.setVolumeExternal(percent)
            override fun durationMs() = player.durationMs()
            override fun isPlaying() = player.isPlayingNow()
        }
    }
}
