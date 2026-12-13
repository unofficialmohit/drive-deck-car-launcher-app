package com.drivedeck.launcher.plugin

import android.annotation.SuppressLint
import android.content.Context
import android.view.MotionEvent
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.widget.FrameLayout
import com.drivedeck.plugin.api.DriveDeckPlugin
import kotlin.math.abs

/**
 * A plugin's music-screen view (API 2, e.g. a visualizer) shown in place of the
 * player. Any tap on it closes it; the plugin view itself never gets touches.
 * Every call into plugin code is guarded so a faulty plugin can't crash DriveDeck.
 */
@SuppressLint("ViewConstructor")
class MusicViewHost private constructor(
    context: Context,
    private val plugin: DriveDeckPlugin,
    private val onClose: () -> Unit,
) : FrameLayout(context) {

    private val slop = ViewConfiguration.get(context).scaledTouchSlop
    private var downX = 0f
    private var downY = 0f
    private var resumed = false

    init {
        isClickable = true
        contentDescription = context.getString(com.drivedeck.launcher.R.string.music_visualizer_close)
    }

    override fun onInterceptTouchEvent(ev: MotionEvent): Boolean = true

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(ev: MotionEvent): Boolean {
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> { downX = ev.x; downY = ev.y }
            MotionEvent.ACTION_UP ->
                if (abs(ev.x - downX) < slop * 4 && abs(ev.y - downY) < slop * 4) { performClick(); onClose() }
        }
        return true
    }

    override fun performClick(): Boolean = super.performClick()

    fun resume() {
        if (resumed) return
        resumed = true
        runCatching { plugin.onResume() }
    }

    fun pause() {
        if (!resumed) return
        resumed = false
        runCatching { plugin.onPause() }
    }

    fun destroy() {
        pause()
        runCatching { plugin.onDestroy() }
        removeAllViews()
    }

    companion object {
        /** @return the host view, or null if the plugin couldn't be loaded. */
        fun create(context: Context, info: PluginInfo, onClose: () -> Unit): MusicViewHost? {
            val cls = info.musicViewClass ?: return null
            return try {
                val (plugin, ctx) = Plugins.load(context, info, cls)
                val view = plugin.createView(ctx, HostBridge)
                MusicViewHost(context, plugin, onClose).apply {
                    addView(view, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
                }
            } catch (t: Throwable) {
                null
            }
        }
    }
}
