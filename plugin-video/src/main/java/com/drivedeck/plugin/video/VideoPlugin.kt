package com.drivedeck.plugin.video

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.text.Editable
import android.text.InputType
import android.text.TextUtils
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.AbsListView
import android.widget.BaseAdapter
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.GridView
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import com.drivedeck.plugin.api.DriveDeckPlugin
import com.drivedeck.plugin.api.PluginHost

/**
 * Video player: every video on the unit, USB sticks and SD cards in a grid;
 * tap one to play it full screen with VLC. Settings cover VLC's options.
 */
class VideoPlugin : DriveDeckPlugin, PluginHost.Listener {

    private var ctx: Context? = null
    private var host: PluginHost? = null
    private var dp = 1f

    private var source: Source? = null
    private var query = ""
    private var shown: List<Video> = emptyList()
    private var showingSettings = false
    private var player: Player? = null

    private var searchEdit: EditText? = null
    private var sortChip: TextView? = null
    private var chipsRow: LinearLayout? = null
    private var chipsScroll: HorizontalScrollView? = null
    private var grid: GridView? = null
    private var message: TextView? = null
    private var action: TextView? = null
    private var settingsScroll: ScrollView? = null
    private val icons = ArrayList<ImageView>()
    private val switches = ArrayList<Switch>()
    private var adapter: Adapter? = null
    private var shownAccent = 0

    // ------------------------------------------------------------------ lifecycle

    override fun createView(context: Context, host: PluginHost): View {
        ctx = context
        this.host = host
        dp = context.resources.displayMetrics.density

        val root = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        root.addView(buildTopBar(context), LinearLayout.LayoutParams(-1, px(52)))
        chipsRow = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        chipsScroll = HorizontalScrollView(context).apply { isHorizontalScrollBarEnabled = false; addView(chipsRow); visibility = View.GONE }
        root.addView(chipsScroll, LinearLayout.LayoutParams(-1, px(48)).apply { topMargin = px(6) })

        val body = FrameLayout(context)
        root.addView(body, LinearLayout.LayoutParams(-1, 0, 1f).apply { topMargin = px(8) })
        val a = Adapter().also { adapter = it }
        grid = GridView(context).apply {
            numColumns = GridView.AUTO_FIT
            columnWidth = px(220)
            stretchMode = GridView.STRETCH_COLUMN_WIDTH
            horizontalSpacing = px(14)
            verticalSpacing = px(16)
            selector = ColorDrawable(0)
            isVerticalScrollBarEnabled = false
            this.adapter = a
            setOnItemClickListener { _, _, pos, _ -> play(pos) }
            setOnScrollListener(object : AbsListView.OnScrollListener {
                override fun onScrollStateChanged(v: AbsListView?, state: Int) { if (state != 0) hideKeyboard() }
                override fun onScroll(v: AbsListView?, f: Int, vis: Int, t: Int) = Unit
            })
        }
        body.addView(grid, FrameLayout.LayoutParams(-1, -1))
        val empty = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER }
        message = TextView(context).apply { textSize = 17f; gravity = Gravity.CENTER; setPadding(px(40), 0, px(40), px(12)) }
        action = TextView(context).apply {
            textSize = 16f; typeface = Typeface.DEFAULT_BOLD; gravity = Gravity.CENTER
            setPadding(px(20), px(10), px(20), px(10)); visibility = View.GONE
        }
        empty.addView(message)
        empty.addView(action)
        body.addView(empty, FrameLayout.LayoutParams(-1, -1))
        settingsScroll = ScrollView(context).apply { visibility = View.GONE; isVerticalScrollBarEnabled = false }
        body.addView(settingsScroll, FrameLayout.LayoutParams(-1, -1))

        host.addListener(this)
        applyColors()
        load(force = false)
        return root
    }

    override fun onResume() {
        // Back from Android's permission dialog: scan now.
        if (Library.videos == null || shown.isEmpty()) load(force = false)
        player?.onHostResume()
    }

    override fun onPause() {
        hideKeyboard()
        player?.onHostPause()
    }

    override fun onDestroy() {
        player?.close()
        player = null
        host?.removeListener(this)
        grid?.adapter = null
        ctx = null
        host = null
    }

    // ------------------------------------------------------------------ list

    private fun buildTopBar(c: Context): View {
        val bar = LinearLayout(c).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        val box = FrameLayout(c)
        searchEdit = EditText(c).apply {
            hint = "Search videos"
            textSize = 16f
            isSingleLine = true
            inputType = InputType.TYPE_CLASS_TEXT
            imeOptions = EditorInfo.IME_ACTION_SEARCH or EditorInfo.IME_FLAG_NO_EXTRACT_UI or EditorInfo.IME_FLAG_NO_FULLSCREEN
            setPadding(px(44), 0, px(16), 0)
            setOnEditorActionListener { _, _, _ -> hideKeyboard(); true }
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, d: Int) = Unit
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, d: Int) = Unit
                override fun afterTextChanged(s: Editable?) { query = s?.toString()?.trim().orEmpty(); refresh() }
            })
        }
        box.addView(searchEdit, FrameLayout.LayoutParams(-1, -1))
        box.addView(ImageView(c).apply {
            setImageDrawable(c.getDrawable(R.drawable.ic_search))
            scaleType = ImageView.ScaleType.CENTER
            icons += this
        }, FrameLayout.LayoutParams(px(44), -1, Gravity.START))
        bar.addView(box, LinearLayout.LayoutParams(0, -1, 1f))
        sortChip = chip(c, SORTS[Prefs.sort(c)]) {
            val next = (Prefs.sort(c) + 1) % SORTS.size
            Prefs.setSort(c, next)
            sortChip?.text = SORTS[next]
            refresh()
        }
        bar.addView(sortChip, LinearLayout.LayoutParams(-2, px(40)).apply { marginStart = px(10) })
        bar.addView(iconButton(c, R.drawable.ic_refresh, "Scan again") { load(force = true) }, LinearLayout.LayoutParams(px(46), px(46)).apply { marginStart = px(6) })
        bar.addView(iconButton(c, R.drawable.ic_settings, "Settings") { toggleSettings() }, LinearLayout.LayoutParams(px(46), px(46)).apply { marginStart = px(4) })
        return bar
    }

    private fun readPermission() =
        if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_VIDEO else Manifest.permission.READ_EXTERNAL_STORAGE

    private fun hasPermission(c: Context) =
        Build.VERSION.SDK_INT < 23 || c.checkSelfPermission(readPermission()) == PackageManager.PERMISSION_GRANTED

    private fun load(force: Boolean) {
        val c = ctx ?: return
        if (!hasPermission(c)) {
            showMessage("DriveDeck needs access to the unit's storage to find videos.", "Allow access") { host?.requestPermission(readPermission()) }
            return
        }
        if (Library.videos == null || force) showMessage("Looking for videos on the unit, USB and SD card…", null, null)
        Library.scan(c, force) { refresh() }
    }

    private fun filtered(c: Context): List<Video> {
        val all = Library.videos.orEmpty().filter { v ->
            when (v.source) {
                Source.INTERNAL -> Prefs.flag(c, Prefs.SHOW_INTERNAL, true)
                Source.USB -> Prefs.flag(c, Prefs.SHOW_USB, true)
                Source.SD -> Prefs.flag(c, Prefs.SHOW_SD, true)
            } && !(Prefs.flag(c, Prefs.HIDE_SHORT, false) && v.durationMs in 1 until 60_000)
        }
        return all
    }

    private fun refresh() {
        val c = ctx ?: return
        val all = filtered(c)
        renderChips(c, all)
        val q = query.lowercase()
        val list = all.filter { (source == null || it.source == source) && (q.isEmpty() || q in it.name.lowercase() || q in it.folder.lowercase()) }
        shown = when (Prefs.sort(c)) {
            1 -> list.sortedByDescending { it.modifiedMs }
            2 -> list.sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER, Video::folder).thenBy(String.CASE_INSENSITIVE_ORDER, Video::name))
            3 -> list.sortedByDescending { it.sizeBytes }
            else -> list.sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER, Video::name))
        }
        adapter?.notifyDataSetChanged()
        if (showingSettings) return
        when {
            Library.videos == null -> Unit
            shown.isEmpty() && query.isNotEmpty() -> showMessage("No video matches “$query”.", null, null)
            shown.isEmpty() -> showMessage("No videos found.\n\nPut videos on a USB stick or SD card (MP4, MKV, AVI and most other formats) and tap Scan again.", "Scan again") { load(force = true) }
            else -> showMessage(null, null, null)
        }
    }

    private fun renderChips(c: Context, all: List<Video>) {
        val row = chipsRow ?: return
        row.removeAllViews()
        val sources = Source.values().filter { s -> all.any { it.source == s } }
        if (source != null && source !in sources) source = null
        chipsScroll?.visibility = if (sources.size > 1 && !showingSettings) View.VISIBLE else View.GONE
        if (sources.size <= 1) return
        for (s in listOf<Source?>(null) + sources) {
            val n = if (s == null) all.size else all.count { it.source == s }
            val ch = chip(c, "${s?.label ?: "All"}  $n") { source = s; refresh(); grid?.setSelection(0) }
            style(ch, s == source)
            row.addView(ch, LinearLayout.LayoutParams(-2, px(40)).apply { marginEnd = px(8) })
        }
    }

    private fun showMessage(text: String?, button: String?, onClick: (() -> Unit)?) {
        message?.text = text.orEmpty()
        (message?.parent as? View)?.visibility = if (text != null && !showingSettings) View.VISIBLE else View.GONE
        grid?.visibility = if (text == null && !showingSettings) View.VISIBLE else View.GONE
        action?.apply {
            visibility = if (button != null) View.VISIBLE else View.GONE
            this.text = button.orEmpty()
            setOnClickListener { onClick?.invoke() }
        }
    }

    private fun play(pos: Int) {
        val c = ctx ?: return
        val h = host ?: return
        if (pos !in shown.indices || player != null) return
        hideKeyboard()
        val p = try {
            Player(c, h, shown.toList(), pos) {
                player = null
                adapter?.notifyDataSetChanged() // resume marks
            }
        } catch (t: Throwable) {
            showToast("VLC couldn't start (${t.javaClass.simpleName}).")
            return
        }
        player = p
        h.showFullScreen(p, Runnable { p.back() })
        p.requestFocus()
    }

    private fun showToast(text: String) {
        message?.text = text
        (message?.parent as? View)?.visibility = View.VISIBLE
        message?.postDelayed({ refresh() }, 3000)
    }

    private inner class Adapter : BaseAdapter() {
        override fun getCount() = shown.size
        override fun getItem(position: Int) = shown[position]
        override fun getItemId(position: Int) = position.toLong()

        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
            val c = ctx ?: return View(parent.context)
            val h = host ?: return View(parent.context)
            val card = convertView as? Card ?: Card(c)
            val v = shown[position]
            card.title.text = v.name
            card.title.setTextColor(h.textPrimaryColor())
            card.sub.text = listOf(v.folder, v.source.label).filter { it.isNotBlank() }.joinToString(" · ")
            card.sub.setTextColor(h.textSecondaryColor())
            card.length.text = if (v.durationMs > 0) time(v.durationMs) else ""
            card.length.visibility = if (v.durationMs > 0) View.VISIBLE else View.GONE
            val pos = Prefs.position(c, v)
            card.progress.visibility = if (pos > 0 && v.durationMs > 0) View.VISIBLE else View.GONE
            if (pos > 0 && v.durationMs > 0) {
                card.progress.setBackgroundColor(h.accentColor())
                (card.progress.layoutParams as FrameLayout.LayoutParams).width =
                    ((card.thumbBox.width.takeIf { it > 0 } ?: px(220)) * (pos.toFloat() / v.durationMs)).toInt().coerceAtLeast(px(4))
                card.progress.requestLayout()
            }
            card.thumb.background = GradientDrawable().apply { cornerRadius = 12 * dp; setColor((h.textPrimaryColor() and 0x00FFFFFF) or 0x16000000) }
            Library.thumb(c, card.thumb, v, placeholder = {
                card.thumb.setImageDrawable(c.getDrawable(R.drawable.ic_movie))
                card.thumb.scaleType = ImageView.ScaleType.CENTER
                card.thumb.imageTintList = ColorStateList.valueOf(h.textSecondaryColor())
            }) { notifyDataSetChanged() }
            return card
        }
    }

    private inner class Card(c: Context) : LinearLayout(c) {
        val thumbBox = FrameLayout(c)
        val thumb = ImageView(c)
        val length = TextView(c)
        val progress = View(c)
        val title = TextView(c)
        val sub = TextView(c)

        init {
            orientation = VERTICAL
            thumb.clipToOutline = true
            thumbBox.addView(thumb, FrameLayout.LayoutParams(-1, -1))
            length.apply {
                textSize = 12f
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(0xFFFFFFFF.toInt())
                setPadding(px(6), px(2), px(6), px(2))
                background = GradientDrawable().apply { cornerRadius = 6 * dp; setColor(0xB0000000.toInt()) }
            }
            thumbBox.addView(length, FrameLayout.LayoutParams(-2, -2, Gravity.END or Gravity.BOTTOM).apply { setMargins(0, 0, px(6), px(8)) })
            thumbBox.addView(progress, FrameLayout.LayoutParams(px(4), px(4), Gravity.START or Gravity.BOTTOM))
            addView(thumbBox, LayoutParams(-1, px(124)))
            title.apply { textSize = 15f; typeface = Typeface.DEFAULT_BOLD; maxLines = 2; ellipsize = TextUtils.TruncateAt.END }
            sub.apply { textSize = 12f; maxLines = 1; ellipsize = TextUtils.TruncateAt.END }
            addView(title, LayoutParams(-1, -2).apply { topMargin = px(6) })
            addView(sub)
        }
    }

    // ------------------------------------------------------------------ settings

    private fun toggleSettings() {
        hideKeyboard()
        showingSettings = !showingSettings
        settingsScroll?.visibility = if (showingSettings) View.VISIBLE else View.GONE
        if (showingSettings) {
            buildSettings()
            grid?.visibility = View.GONE
            (message?.parent as? View)?.visibility = View.GONE
            chipsScroll?.visibility = View.GONE
        } else {
            refresh()
        }
    }

    private fun buildSettings() {
        val c = ctx ?: return
        val h = host ?: return
        switches.clear()
        val col = LinearLayout(c).apply { orientation = LinearLayout.VERTICAL; setPadding(px(8), 0, px(8), px(24)) }
        settingsScroll?.removeAllViews()
        settingsScroll?.addView(col)
        col.addView(back(c, h))

        section(col, c, h, "Videos list")
        col.addView(switchRow(c, h, "Internal storage", "Videos saved on the unit", Prefs.SHOW_INTERNAL, true))
        col.addView(switchRow(c, h, "USB", "Videos on USB sticks", Prefs.SHOW_USB, true))
        col.addView(switchRow(c, h, "SD card", "Videos on SD cards", Prefs.SHOW_SD, true))
        col.addView(switchRow(c, h, "Hide short clips", "Leave out videos under a minute (once their length is known)", Prefs.HIDE_SHORT, false))

        section(col, c, h, "Playback")
        col.addView(switchRow(c, h, "Resume", "Continue a video where you stopped it", Prefs.RESUME, true))
        col.addView(switchRow(c, h, "Play the next video", "When a video ends, play the next one in the list", Prefs.AUTO_NEXT, true))
        col.addView(switchRow(c, h, "Volume boost", "Let the player's volume go up to 200 % for quiet videos", Prefs.BOOST, false))
        choice(col, c, h, Prefs.SCALE)
        choice(col, c, h, Prefs.DRIVE_SPEED)

        section(col, c, h, "Subtitles")
        col.addView(switchRow(c, h, "Load subtitle files", "Use “video.srt” (or .ass, .ssa, .vtt, .sub, .smi) next to the video", Prefs.SUB_AUTO, true))
        choice(col, c, h, Prefs.SUB_SIZE)
        choice(col, c, h, Prefs.SUB_COLOR)
        col.addView(switchRow(c, h, "Bold", "Thicker letters, easier to read", Prefs.SUB_BOLD, true))
        col.addView(switchRow(c, h, "Background box", "A dark box behind the text", Prefs.SUB_BG, false))
        choice(col, c, h, Prefs.SUB_ENC)

        section(col, c, h, "VLC engine")
        col.addView(note(c, h, "Changes apply from the next video."))
        choice(col, c, h, Prefs.HW)
        choice(col, c, h, Prefs.DEBLOCK)
        col.addView(switchRow(c, h, "Drop late frames", "Keeps sound and picture in sync on slow units", Prefs.SKIP_FRAMES, true))
        choice(col, c, h, Prefs.CACHE)
        choice(col, c, h, Prefs.AOUT)
        choice(col, c, h, Prefs.VOUT)
        col.addView(switchRow(c, h, "Keep voice pitch", "At other speeds voices sound normal", Prefs.TIME_STRETCH, true))

        section(col, c, h, "About")
        col.addView(note(c, h, "Plays with libVLC 3.7 (VideoLAN), which handles almost every video, audio and subtitle format. " +
            "While a video plays, DriveDeck's music pauses and the phone's Bluetooth sound is silenced on the unit; it comes back when you close the video."))
        applyColors(force = true)
    }

    private fun back(c: Context, h: PluginHost) = LinearLayout(c).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(0, px(4), 0, px(4))
        addView(ImageView(c).apply {
            setImageDrawable(c.getDrawable(R.drawable.ic_back))
            imageTintList = ColorStateList.valueOf(h.textPrimaryColor())
        }, LinearLayout.LayoutParams(px(24), px(24)))
        addView(TextView(c).apply { text = "Settings"; textSize = 20f; typeface = Typeface.DEFAULT_BOLD; setTextColor(h.textPrimaryColor()) },
            LinearLayout.LayoutParams(-2, -2).apply { marginStart = px(10) })
        setOnClickListener { toggleSettings() }
    }

    private fun section(col: LinearLayout, c: Context, h: PluginHost, text: String) {
        col.addView(TextView(c).apply {
            this.text = text
            textSize = 14f
            typeface = Typeface.DEFAULT_BOLD
            isAllCaps = true
            setTextColor(h.textSecondaryColor())
            setPadding(0, px(22), 0, px(4))
        })
    }

    private fun note(c: Context, h: PluginHost, text: String) = TextView(c).apply {
        this.text = text
        textSize = 13f
        setTextColor(h.textSecondaryColor())
    }

    private fun switchRow(c: Context, h: PluginHost, title: String, sub: String, key: String, def: Boolean): View {
        val row = LinearLayout(c).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(0, px(10), 0, px(4)) }
        val texts = LinearLayout(c).apply { orientation = LinearLayout.VERTICAL }
        texts.addView(TextView(c).apply { text = title; textSize = 16f; typeface = Typeface.DEFAULT_BOLD; setTextColor(h.textPrimaryColor()) })
        texts.addView(TextView(c).apply { text = sub; textSize = 12f; setTextColor(h.textSecondaryColor()) })
        row.addView(texts, LinearLayout.LayoutParams(0, -2, 1f))
        val sw = Switch(c).apply {
            isChecked = Prefs.flag(c, key, def)
            setOnCheckedChangeListener { _, on -> Prefs.setFlag(c, key, on) }
        }
        switches += sw
        row.addView(sw, LinearLayout.LayoutParams(-2, -2).apply { marginStart = px(8) })
        row.setOnClickListener { sw.toggle() }
        return row
    }

    private fun choice(col: LinearLayout, c: Context, h: PluginHost, ch: Prefs.Choice) {
        col.addView(TextView(c).apply { text = ch.title; textSize = 16f; typeface = Typeface.DEFAULT_BOLD; setTextColor(h.textPrimaryColor()); setPadding(0, px(12), 0, 0) })
        if (ch.note.isNotEmpty()) col.addView(note(c, h, ch.note))
        val chips = ArrayList<TextView>()
        val row = LinearLayout(c).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, px(6), 0, 0) }
        ch.labels.forEachIndexed { i, label ->
            val chip = chip(c, label) {
                Prefs.set(c, ch, i)
                chips.forEachIndexed { j, x -> style(x, j == i) }
            }
            style(chip, i == Prefs.get(c, ch))
            chips += chip
            row.addView(chip, LinearLayout.LayoutParams(-2, px(40)).apply { marginEnd = px(8) })
        }
        col.addView(HorizontalScrollView(c).apply { isHorizontalScrollBarEnabled = false; addView(row) })
    }

    // ------------------------------------------------------------------ colours

    override fun onColorsChanged() = applyColors(force = false)
    override fun onDriveUpdate(speedKmh: Float?, bearing: Float?) = Unit

    private fun applyColors(force: Boolean = true) {
        val h = host ?: return
        val accent = h.accentColor()
        if (!force && accent == shownAccent) return
        shownAccent = accent
        searchEdit?.apply {
            setTextColor(h.textPrimaryColor())
            setHintTextColor(h.textSecondaryColor())
            background = GradientDrawable().apply { cornerRadius = 22 * dp; setColor(soft(h)) }
        }
        icons.forEach { it.imageTintList = ColorStateList.valueOf(h.textSecondaryColor()) }
        message?.setTextColor(h.textSecondaryColor())
        action?.apply { setTextColor(h.backgroundColor()); background = GradientDrawable().apply { cornerRadius = 20 * dp; setColor(accent) } }
        sortChip?.let { style(it, false) }
        chipsRow?.let { r -> for (i in 0 until r.childCount) (r.getChildAt(i) as? TextView)?.let { style(it, it.isSelected) } }
        val states = arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf())
        for (sw in switches) {
            sw.thumbTintList = ColorStateList(states, intArrayOf(accent, h.textSecondaryColor()))
            sw.trackTintList = ColorStateList(states, intArrayOf((accent and 0x00FFFFFF) or 0x66000000, (h.textSecondaryColor() and 0x00FFFFFF) or 0x44000000))
        }
        settingsScroll?.let { s -> if (s.visibility == View.VISIBLE) restyleChips(s) }
        adapter?.notifyDataSetChanged()
    }

    private fun restyleChips(v: View) {
        if (v is TextView && v.tag == CHIP) style(v, v.isSelected)
        if (v is ViewGroup) for (i in 0 until v.childCount) restyleChips(v.getChildAt(i))
    }

    // ------------------------------------------------------------------ building blocks

    private fun iconButton(c: Context, icon: Int, label: String, onClick: () -> Unit) = ImageView(c).apply {
        setImageDrawable(c.getDrawable(icon))
        scaleType = ImageView.ScaleType.CENTER
        contentDescription = label
        setOnClickListener { onClick() }
        icons += this
    }

    private fun chip(c: Context, label: String, onClick: () -> Unit) = TextView(c).apply {
        text = label
        tag = CHIP
        textSize = 14f
        typeface = Typeface.DEFAULT_BOLD
        isSingleLine = true
        gravity = Gravity.CENTER
        setPadding(px(14), 0, px(14), 0)
        setOnClickListener { onClick() }
    }

    private fun style(chip: TextView, selected: Boolean) {
        val h = host ?: return
        chip.isSelected = selected
        chip.setTextColor(if (selected) h.backgroundColor() else h.textPrimaryColor())
        chip.background = GradientDrawable().apply { cornerRadius = 20 * dp; setColor(if (selected) h.accentColor() else soft(h)) }
    }

    private fun soft(h: PluginHost) = (h.textPrimaryColor() and 0x00FFFFFF) or 0x16000000

    private fun hideKeyboard() {
        val e = searchEdit ?: return
        (e.context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager)?.hideSoftInputFromWindow(e.windowToken, 0)
        e.clearFocus()
    }

    private fun px(v: Int) = (v * dp).toInt()

    private fun time(ms: Long): String {
        val s = ms / 1000
        return if (s >= 3600) "%d:%02d:%02d".format(s / 3600, s / 60 % 60, s % 60) else "%d:%02d".format(s / 60, s % 60)
    }

    private companion object {
        const val CHIP = "chip"
        val SORTS = listOf("Name", "Newest", "Folder", "Largest")
    }
}
