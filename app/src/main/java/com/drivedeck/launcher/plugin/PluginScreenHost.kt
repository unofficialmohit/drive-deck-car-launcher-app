package com.drivedeck.launcher.plugin

import android.annotation.SuppressLint
import android.content.Context
import android.view.ViewGroup
import android.widget.FrameLayout
import com.drivedeck.plugin.api.DriveDeckPlugin

/**
 * A plugin view shown full screen over the whole launcher (API 3, e.g. lyrics).
 * The plugin handles its own touches and closes itself with
 * PluginHost.closeScreen(). Every call into plugin code is guarded.
 */
@SuppressLint("ViewConstructor")
class PluginScreenHost private constructor(
    context: Context,
    val info: PluginInfo,
    private val plugin: DriveDeckPlugin,
) : FrameLayout(context) {

    private var resumed = false

    init {
        isClickable = true // nothing behind receives touches
    }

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
        /** @param background a layer behind everything: transparent and not touchable. */
        fun create(context: Context, info: PluginInfo, cls: String, background: Boolean = false): PluginScreenHost? = try {
            val (plugin, ctx) = Plugins.load(context, info, cls)
            val view = plugin.createView(ctx, HostBridge)
            PluginScreenHost(context, info, plugin).apply {
                if (background) isClickable = false else setBackgroundColor(HostBridge.backgroundColor())
                addView(view, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
            }
        } catch (t: Throwable) {
            null
        }
    }
}
