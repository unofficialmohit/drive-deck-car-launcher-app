package com.drivedeck.plugin.visualizer

import android.content.Context
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.TextView
import com.drivedeck.plugin.api.DriveDeckPlugin
import com.drivedeck.plugin.api.PluginHost

/**
 * Shown by DriveDeck inside the music screen (API 2 MUSIC_VIEW): the default
 * style, full size. DriveDeck closes it on tap.
 */
class MusicVisualizer : DriveDeckPlugin {

    private var context: Context? = null
    private var host: PluginHost? = null
    private var viz: VisualizerView? = null
    private var hint: TextView? = null

    override fun createView(context: Context, host: PluginHost): View {
        this.context = context
        this.host = host
        val dp = context.resources.displayMetrics.density
        val style = VizSettings.defaultStyle(context)
        val viz = VisualizerView(context, host).apply {
            this.style = style
            params = VizSettings.params(context, style)
        }.also { viz = it }
        val hint = TextView(context).apply {
            text = "Tap to close"
            textSize = 13f
            setTextColor(host.textSecondaryColor())
            alpha = 0f
        }.also { hint = it }
        return FrameLayout(context).apply {
            val pad = (12 * dp).toInt()
            setPadding(pad, pad, pad, pad)
            addView(viz, FrameLayout.LayoutParams(-1, -1))
            addView(hint, FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL))
        }
    }

    override fun onResume() {
        val ctx = context ?: return
        val host = host ?: return
        AudioCapture.acquire(ctx, host)
        viz?.message = AudioCapture.problem()
        viz?.running = true
        // Brief hint, then get out of the way.
        hint?.animate()?.cancel()
        hint?.alpha = 1f
        hint?.animate()?.alpha(0f)?.setStartDelay(2500)?.setDuration(600)?.start()
    }

    override fun onPause() {
        viz?.running = false
        hint?.animate()?.cancel()
        AudioCapture.release()
    }

    override fun onDestroy() {
        context = null
        host = null
        viz = null
        hint = null
    }
}
