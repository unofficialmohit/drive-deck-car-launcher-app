package com.drivedeck.launcher.stage

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import com.drivedeck.launcher.R
import com.drivedeck.launcher.plugin.HostBridge
import com.drivedeck.launcher.plugin.PluginInfo
import com.drivedeck.launcher.plugin.Plugins
import com.drivedeck.plugin.api.DriveDeckPlugin

/**
 * One plugin, running inside DriveDeck's stage area (speed panel and dock stay
 * visible). A back row returns to the Plugins grid. Every call into plugin code
 * is guarded so a faulty plugin shows an error instead of crashing the launcher.
 */
class PluginStage(
    private val info: PluginInfo,
    private val onBack: () -> Unit,
) : Stage(StageId.PLUGIN) {

    private var plugin: DriveDeckPlugin? = null
    private var listenerMark: Pair<Set<Any>, Set<Any>>? = null
    private var box: FrameLayout? = null

    override fun createView(inflater: LayoutInflater, parent: ViewGroup): View {
        val v = inflater.inflate(R.layout.stage_plugin, parent, false)
        v.findViewById<TextView>(R.id.plugin_title).text = info.name
        v.findViewById<View>(R.id.plugin_back).setOnClickListener { onBack() }
        val box = v.findViewById<FrameLayout>(R.id.plugin_container)
        this.box = box
        listenerMark = HostBridge.listenerMark()
        try {
            val (p, ctx) = Plugins.load(parent.context, info)
            val content = p.createView(ctx, HostBridge)
            box.addView(content, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
            plugin = p
        } catch (t: Throwable) {
            box.addView(TextView(parent.context).apply {
                text = parent.context.getString(R.string.plugin_failed, info.name, t.javaClass.simpleName)
                setTextColor(com.drivedeck.launcher.ui.Palette.color(R.color.text_secondary))
                textSize = 16f
            })
        }
        com.drivedeck.launcher.ui.Fonts.applyTo(v.findViewById(R.id.plugin_back))
        return v
    }

    override fun onVisible() {
        plugin?.let { p -> runCatching { p.onResume() } }
    }

    override fun onHidden() {
        plugin?.let { p -> runCatching { p.onPause() } }
    }

    override fun onDestroyView() {
        plugin?.let { p -> runCatching { p.onDestroy() } }
        plugin = null
        box = null
        // Whatever the plugin left behind (API 6): its full-screen view, its claim on the audio.
        HostBridge.closeFullScreen()
        HostBridge.setMediaControls(null)
        HostBridge.setPluginAudio(false)
        // In case the plugin forgot to remove its own (keeps the background plugin's).
        listenerMark?.let { HostBridge.removeListenersSince(it) }
        listenerMark = null
    }
}
