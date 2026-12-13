package com.drivedeck.plugin.lyrics

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import com.drivedeck.plugin.api.DriveDeckPlugin
import com.drivedeck.plugin.api.PluginHost

/** Plugins tab: lyrics settings (enable, online search, providers, saved lyrics). */
class LyricsPlugin : DriveDeckPlugin, PluginHost.Listener {

    private var host: PluginHost? = null
    private var ctx: Context? = null
    private var dp = 1f
    private val titles = ArrayList<TextView>()
    private val labels = ArrayList<TextView>()
    private val switches = ArrayList<Switch>()
    private var card: LinearLayout? = null
    private var enabledSwitch: Switch? = null
    private var onlineSwitch: Switch? = null
    private var onlineRow: View? = null
    private var providerBlock: LinearLayout? = null
    private val providerSwitches = HashMap<Provider, Switch>()
    private var savedText: TextView? = null
    private var clearBtn: TextView? = null

    override fun createView(context: Context, host: PluginHost): View {
        this.host = host
        ctx = context
        dp = context.resources.displayMetrics.density
        host.addListener(this)

        val page = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(px(24), px(18), px(24), px(24))
        }
        page.addView(text(context, "Lyrics", 24f, bold = true, title = true))
        page.addView(text(context, "Synced lyrics on the local music player: from the song file, a .lrc next to it, or downloaded once and kept for offline use.", 13f).apply {
            setPadding(0, px(4), 0, px(8))
        })

        val c = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(px(18), px(6), px(18), px(14))
            background = GradientDrawable().apply { cornerRadius = 18 * dp }
        }
        card = c
        page.addView(c, LinearLayout.LayoutParams(-1, -2).apply { topMargin = px(8) })

        enabledSwitch = toggle(c, "Enable lyrics", "Show a lyrics button in the local music player", LyricsStore.enabled(context)) { on ->
            LyricsStore.setEnabled(context, on)
            render()
            true
        }
        onlineSwitch = toggle(c, "Check online for lyrics", "When a song has no lyrics on this device, search public lyrics sites. Sends the song title and artist.", LyricsStore.online(context)) { on ->
            LyricsStore.setOnline(context, on)
            providerSwitches.forEach { (p, s) -> s.isChecked = LyricsStore.providerOn(context, p) }
            render()
            true
        }
        onlineRow = onlineSwitch?.parent as? View

        val block = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        block.addView(text(context, "LYRICS PROVIDERS · AT LEAST ONE", 12f, bold = true).apply {
            letterSpacing = 0.12f
            setPadding(0, px(18), 0, 0)
        })
        for (p in Provider.entries) {
            providerSwitches[p] = toggle(block, p.label, p.about, LyricsStore.providerOn(context, p)) { on ->
                val ok = LyricsStore.setProvider(context, p, on)
                if (!ok) Toast.makeText(context, "Keep at least one provider on", Toast.LENGTH_SHORT).show()
                ok
            }
        }
        providerBlock = block
        c.addView(block)

        // Saved lyrics
        val saved = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, px(18), 0, 0)
        }
        savedText = text(context, "", 14f)
        saved.addView(savedText, LinearLayout.LayoutParams(0, -2, 1f))
        clearBtn = text(context, "Delete all", 14f, bold = true).apply {
            setPadding(px(16), px(8), px(16), px(8))
            background = GradientDrawable().apply { cornerRadius = 18 * dp }
            setOnClickListener {
                LyricsStore.deleteAll(context)
                render()
                Toast.makeText(context, "Downloaded lyrics deleted", Toast.LENGTH_SHORT).show()
            }
        }
        saved.addView(clearBtn)
        c.addView(saved)

        render()
        onColorsChanged()
        return ScrollView(context).apply {
            isFillViewport = true
            addView(page)
        }
    }

    /** Online and providers only matter while lyrics are on; providers only while online is on. */
    private fun render() {
        val c = ctx ?: return
        val enabled = LyricsStore.enabled(c)
        val online = LyricsStore.online(c)
        onlineRow?.alpha = if (enabled) 1f else 0.4f
        onlineSwitch?.isEnabled = enabled
        providerBlock?.alpha = if (enabled && online) 1f else 0.4f
        providerSwitches.values.forEach { it.isEnabled = enabled && online }
        val n = LyricsStore.savedCount(c)
        savedText?.text = if (n == 0) "No downloaded lyrics yet" else "$n downloaded ${if (n == 1) "song" else "songs"} kept offline"
        clearBtn?.visibility = if (n == 0) View.GONE else View.VISIBLE
    }

    /** A title/subtitle row with a switch; [onChange] returns false to undo the change. */
    private fun toggle(parent: LinearLayout, title: String, sub: String, checked: Boolean, onChange: (Boolean) -> Boolean): Switch {
        val c = parent.context
        val row = LinearLayout(c).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, px(12), 0, px(2))
        }
        val texts = LinearLayout(c).apply { orientation = LinearLayout.VERTICAL }
        texts.addView(text(c, title, 16f, bold = true, title = true))
        texts.addView(text(c, sub, 12f))
        row.addView(texts, LinearLayout.LayoutParams(0, -2, 1f))
        val sw = Switch(c)
        sw.isChecked = checked
        var reverting = false
        sw.setOnCheckedChangeListener { _, on ->
            if (reverting) return@setOnCheckedChangeListener
            if (!onChange(on)) {
                reverting = true
                sw.isChecked = !on
                reverting = false
            }
        }
        row.addView(sw, LinearLayout.LayoutParams(-2, -2).apply { marginStart = px(12) })
        row.setOnClickListener { if (sw.isEnabled) sw.toggle() }
        switches += sw
        parent.addView(row)
        return sw
    }

    private fun text(c: Context, s: String, size: Float, bold: Boolean = false, title: Boolean = false) = TextView(c).apply {
        text = s
        textSize = size
        if (bold) typeface = Typeface.DEFAULT_BOLD
        if (title) titles += this else labels += this
    }

    private fun px(v: Int) = (v * dp).toInt()

    override fun onColorsChanged() {
        val h = host ?: return
        val accent = h.accentColor()
        (card?.background as? GradientDrawable)?.setColor(h.surfaceColor())
        titles.forEach { it.setTextColor(h.textPrimaryColor()) }
        labels.forEach { it.setTextColor(h.textSecondaryColor()) }
        val states = arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf())
        for (sw in switches) {
            sw.thumbTintList = ColorStateList(states, intArrayOf(accent, h.textSecondaryColor()))
            sw.trackTintList = ColorStateList(states, intArrayOf((accent and 0x00FFFFFF) or 0x66000000, (h.textSecondaryColor() and 0x00FFFFFF) or 0x44000000))
        }
        clearBtn?.let {
            (it.background as GradientDrawable).setStroke(px(1).coerceAtLeast(1), accent)
            it.setTextColor(accent)
        }
    }

    override fun onDriveUpdate(speedKmh: Float?, bearing: Float?) = Unit

    override fun onResume() {
        // Lyrics may have been downloaded or deleted from the music screen meanwhile.
        render()
    }

    override fun onPause() = Unit

    override fun onDestroy() {
        host?.removeListener(this)
        host = null
        ctx = null
        titles.clear(); labels.clear(); switches.clear(); providerSwitches.clear()
    }
}
