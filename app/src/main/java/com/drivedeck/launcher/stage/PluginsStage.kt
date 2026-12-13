package com.drivedeck.launcher.stage

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Space
import android.widget.TextView
import com.drivedeck.launcher.R
import com.drivedeck.launcher.plugin.PluginInfo

/**
 * Plugins tab: one tile per installed plugin (a one-colour icon in DriveDeck's
 * style, name, description), in rows of three like Settings. Tapping a tile
 * opens the plugin in place.
 */
class PluginsStage(
    private val plugins: () -> List<PluginInfo>,
    private var accent: Int,
    private val open: (PluginInfo) -> Unit,
) : Stage(StageId.PLUGINS) {

    private var grid: LinearLayout? = null
    private var inflater: LayoutInflater? = null
    private var tileIcons: List<ImageView> = emptyList()

    /** Tile icons follow the live accent (speed colour), like Home and Settings. */
    fun onAccent(color: Int) {
        accent = color
        com.drivedeck.launcher.ui.TileAccent.apply(tileIcons, color)
    }

    override fun createView(inflater: LayoutInflater, parent: ViewGroup): View {
        this.inflater = inflater
        val ctx = parent.context
        val res = ctx.resources
        val pad = res.getDimensionPixelSize(R.dimen.stage_padding_settings)
        val grid = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, res.getDimensionPixelSize(R.dimen.gutter), pad, res.getDimensionPixelSize(R.dimen.stage_padding))
        }
        this.grid = grid
        refresh()
        return ScrollView(ctx).apply {
            isVerticalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_NEVER
            addView(grid)
        }
    }

    /** Rebuild the tiles (plugins were installed or removed). */
    fun refresh() {
        val grid = grid ?: return
        val inflater = inflater ?: return
        val ctx = grid.context
        val res = ctx.resources
        grid.removeAllViews()
        val list = plugins()
        if (list.isEmpty()) {
            grid.addView(TextView(ctx).apply {
                setText(R.string.plugins_none)
                setTextColor(com.drivedeck.launcher.ui.Palette.color(R.color.text_secondary))
                textSize = 16f
                setPadding(0, res.getDimensionPixelSize(R.dimen.stage_padding), 0, 0)
            })
            return
        }
        val gap = res.getDimensionPixelSize(R.dimen.tile_gap)
        val tileH = res.getDimensionPixelSize(R.dimen.plugin_tile_h)
        for (rowStart in list.indices step COLUMNS) {
            val row = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
            for (c in 0 until COLUMNS) {
                if (c > 0) row.addView(Space(ctx), LinearLayout.LayoutParams(gap, 1))
                val p = list.getOrNull(rowStart + c)
                val cell: View = if (p == null) Space(ctx) else tile(inflater, row, p)
                row.addView(cell, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f))
            }
            grid.addView(row, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, tileH).apply {
                if (rowStart > 0) topMargin = gap
            })
        }
        com.drivedeck.launcher.ui.Fonts.applyTo(grid)
        tileIcons = com.drivedeck.launcher.ui.TileAccent.collect(grid)
        com.drivedeck.launcher.ui.TileAccent.apply(tileIcons, accent)
    }

    private fun tile(inflater: LayoutInflater, parent: ViewGroup, p: PluginInfo): View {
        val v = inflater.inflate(R.layout.view_home_tile, parent, false)
        v.findViewById<ImageView>(R.id.tile_icon).apply {
            val mono = p.tileIcon?.constantState?.newDrawable(resources)?.mutate()
            if (mono != null) setImageDrawable(mono) else setImageResource(R.drawable.ic_plugins)
        }
        v.findViewById<TextView>(R.id.tile_title).text = p.name
        v.findViewById<TextView>(R.id.tile_sub).text = p.description.ifEmpty { "v${p.versionName}" }
        v.contentDescription = p.name
        v.setOnClickListener { open(p) }
        // Hold a plugin: open its Android "App info" (uninstall, storage, version…).
        v.setOnLongClickListener {
            val ctx = it.context
            val intent = android.content.Intent(
                android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                android.net.Uri.fromParts("package", p.packageName, null),
            ).addFlags(
                // Fresh App info screen every time, not an old Settings task brought to front.
                android.content.Intent.FLAG_ACTIVITY_NEW_TASK or android.content.Intent.FLAG_ACTIVITY_CLEAR_TASK,
            )
            try {
                ctx.startActivity(intent)
            } catch (e: Exception) { // some head units strip the Settings screen
                android.widget.Toast.makeText(ctx, R.string.plugin_info_failed, android.widget.Toast.LENGTH_SHORT).show()
            }
            true
        }
        return v
    }

    override fun onDestroyView() {
        tileIcons = emptyList()
        grid = null
        inflater = null
    }

    private companion object {
        const val COLUMNS = 3
    }
}
