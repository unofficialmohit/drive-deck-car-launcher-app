package com.drivedeck.plugin.lyrics

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.text.InputType
import android.text.SpannableString
import android.text.Spanned
import android.text.TextUtils
import android.text.style.ForegroundColorSpan
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import com.drivedeck.plugin.api.DriveDeckPlugin
import com.drivedeck.plugin.api.PluginHost
import com.drivedeck.plugin.api.PluginTrack

/**
 * Full-screen lyrics, opened from the lyrics button on the local player.
 *
 * Local lyrics first (downloaded earlier, embedded in the file, or song.lrc).
 * Without any, and with "Check online" on, it searches every enabled provider
 * at once and lists the results: an "All" tab (merged, best first) plus one tab
 * per provider. The chosen lyrics are saved on the device and play offline
 * from then on. "Search online" (top right) replaces them; "Delete" removes a
 * download. Synced lyrics follow the song; tap a line to jump there.
 */
@SuppressLint("SetTextI18n", "ClickableViewAccessibility")
class LyricsScreen : DriveDeckPlugin, PluginHost.Listener {

    private val main = Handler(Looper.getMainLooper())
    private var host: PluginHost? = null
    private var ctx: Context? = null
    private var dp = 1f

    // header
    private var titleView: TextView? = null
    private var artistView: TextView? = null
    private var sourceView: TextView? = null
    private var searchBtn: TextView? = null
    private var deleteBtn: TextView? = null
    private var closeBtn: TextView? = null

    // body
    private var lyricsScroll: ScrollView? = null
    private var column: LinearLayout? = null
    private var message: TextView? = null
    private var results: LinearLayout? = null
    private var titleEdit: EditText? = null
    private var artistEdit: EditText? = null
    private var goBtn: TextView? = null
    private var tabsRow: LinearLayout? = null
    private var list: LinearLayout? = null
    private var listScroll: ScrollView? = null

    // state
    private var track: PluginTrack? = null
    private var lyrics: Lyrics? = null
    private var downloaded = false
    private var lineViews: List<TextView> = emptyList()
    private var shownIndex = -2
    private var shownWords = -1
    private var following = true
    private var touching = false
    private var lastTouchMs = 0L
    private var resumed = false
    private var showingResults = false
    private var sourceLabel = ""

    /** Bumped on every new load/search so late answers from old threads are dropped. */
    private var gen = 0
    private var providers: List<Provider> = emptyList()
    private val found = LinkedHashMap<Provider, List<Candidate>>()
    private val failed = HashMap<Provider, String>()
    private var tab: Provider? = null // null = All
    private var fetching = false

    override fun createView(context: Context, host: PluginHost): View {
        this.host = host
        ctx = context
        dp = context.resources.displayMetrics.density
        host.addListener(this)

        val root = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }

        // Header: song | Search online · Delete · ×
        val header = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(px(28), px(14), px(14), px(6))
        }
        val names = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        titleView = line(context, 20f, bold = true)
        artistView = line(context, 14f)
        sourceView = line(context, 12f)
        names.addView(titleView); names.addView(artistView); names.addView(sourceView)
        header.addView(names, LinearLayout.LayoutParams(0, -2, 1f))
        searchBtn = pill(context, "Search online") { if (showingResults) cancelResults() else startSearch(auto = false) }
        deleteBtn = pill(context, "Delete") { deleteDownloaded() }
        closeBtn = pill(context, "✕") { host.closeScreen() }.apply {
            textSize = 20f
            contentDescription = "Close lyrics"
            setPadding(px(16), px(6), px(16), px(6))
        }
        header.addView(searchBtn, pillParams())
        header.addView(deleteBtn, pillParams())
        header.addView(closeBtn, pillParams())
        root.addView(header)

        val body = FrameLayout(context)
        root.addView(body, LinearLayout.LayoutParams(-1, 0, 1f))

        // Lyrics
        val col = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        column = col
        lyricsScroll = object : ScrollView(context) {
            override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
                when (ev.actionMasked) {
                    MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE -> {
                        touching = true; following = false; lastTouchMs = SystemClock.uptimeMillis()
                    }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                        touching = false; lastTouchMs = SystemClock.uptimeMillis()
                    }
                }
                return super.dispatchTouchEvent(ev)
            }
        }.apply {
            isVerticalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_NEVER
            isVerticalFadingEdgeEnabled = true
            setFadingEdgeLength(px(48))
            addView(col)
        }
        body.addView(lyricsScroll, FrameLayout.LayoutParams(-1, -1))

        // Message (loading, nothing found…)
        message = TextView(context).apply {
            textSize = 18f
            gravity = Gravity.CENTER
            setPadding(px(40), px(20), px(40), px(20))
        }
        body.addView(message, FrameLayout.LayoutParams(-1, -1))

        body.addView(buildResults(context), FrameLayout.LayoutParams(-1, -1))

        onColorsChanged()
        load()
        return root
    }

    // ------------------------------------------------------------------ results UI

    private fun buildResults(context: Context): View {
        val panel = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(px(24), 0, px(24), 0)
            visibility = View.GONE
        }
        results = panel

        // Editable search: file names are often messy.
        val q = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        titleEdit = edit(context, "Title")
        artistEdit = edit(context, "Artist")
        q.addView(titleEdit, LinearLayout.LayoutParams(0, -2, 1.4f))
        q.addView(artistEdit, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = px(10) })
        goBtn = pill(context, "Search") { startSearch(auto = false, fromFields = true) }
        q.addView(goBtn, pillParams())
        panel.addView(q)

        tabsRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, px(10), 0, px(6))
        }
        panel.addView(HorizontalScrollView(context).apply {
            isHorizontalScrollBarEnabled = false
            addView(tabsRow)
        })

        list = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, 0, 0, px(16))
        }
        listScroll = ScrollView(context).apply {
            isVerticalScrollBarEnabled = false
            addView(list)
        }
        panel.addView(listScroll, LinearLayout.LayoutParams(-1, 0, 1f))
        return panel
    }

    private fun edit(context: Context, hint: String) = EditText(context).apply {
        this.hint = hint
        textSize = 15f
        isSingleLine = true
        inputType = InputType.TYPE_CLASS_TEXT
        imeOptions = EditorInfo.IME_ACTION_SEARCH or EditorInfo.IME_FLAG_NO_EXTRACT_UI or EditorInfo.IME_FLAG_NO_FULLSCREEN
        setPadding(px(14), px(10), px(14), px(10))
        background = GradientDrawable().apply { cornerRadius = 12 * dp }
        setOnEditorActionListener { _, action, _ ->
            if (action == EditorInfo.IME_ACTION_SEARCH) { startSearch(auto = false, fromFields = true); true } else false
        }
    }

    // ------------------------------------------------------------------ loading

    /** (Re)load for the song playing now: saved download, then the file's own lyrics. */
    private fun load() {
        val c = ctx ?: return
        val h = host ?: return
        val t = h.currentTrack()
        track = t
        val g = ++gen
        showingResults = false
        lyrics = null
        downloaded = false
        titleView?.text = t?.title ?: "Nothing playing"
        artistView?.text = t?.artist.orEmpty()
        artistView?.visibility = if (t?.artist.isNullOrBlank()) View.GONE else View.VISIBLE
        sourceView?.text = ""
        showMessage(if (t == null) "Play a song to see its lyrics." else "Looking for lyrics…")
        renderButtons()
        if (t == null || !t.local) return
        Thread {
            val saved = LyricsStore.load(c, t)
            val local = if (saved == null) LyricsReader.load(c, t) else null
            // An online song (DriveDeck 1.1+): the provider's own lyrics, e.g. JioSaavn.
            val online = if (saved == null && local == null) runCatching {
                h.onlineTrack()?.takeIf { it.hasLyrics }?.let { o -> h.onlineLyrics()?.let { o.provider to it } }
            }.getOrNull() else null
            main.post {
                if (g != gen) return@post
                when {
                    saved != null -> showLyrics(saved.lyrics, "Downloaded · ${saved.provider ?: "online"} · works offline", isDownload = true)
                    local != null -> showLyrics(
                        local.lyrics,
                        if (local.source == LyricsReader.Source.SIDECAR) "From the .lrc file next to the song" else "From the song file",
                        isDownload = false,
                    )
                    online != null -> showLyrics(LyricsReader.parseLrc(online.second), "From ${online.first}", isDownload = false)
                    LyricsStore.activeProviders(c).isNotEmpty() -> startSearch(auto = true)
                    else -> showMessage(
                        if (LyricsStore.online(c)) "No lyrics on this device for this song."
                        else "No lyrics on this device for this song.\n\nTurn on “Check online for lyrics” in Plugins › Lyrics to search the web.",
                    )
                }
            }
        }.apply { isDaemon = true }.start()
    }

    private fun showMessage(text: String) {
        message?.text = text
        message?.visibility = View.VISIBLE
        lyricsScroll?.visibility = View.GONE
        results?.visibility = View.GONE
    }

    private fun showLyrics(l: Lyrics, source: String, isDownload: Boolean) {
        val c = ctx ?: return
        val h = host ?: return
        lyrics = l
        downloaded = isDownload
        showingResults = false
        sourceLabel = source
        sourceView?.text = source
        message?.visibility = View.GONE
        results?.visibility = View.GONE
        hideKeyboard()
        val scroll = lyricsScroll ?: return
        val col = column ?: return
        scroll.visibility = View.VISIBLE
        col.removeAllViews()
        shownIndex = -2
        shownWords = -1
        following = true
        touching = false
        val synced = l.synced
        lineViews = l.lines.map { line ->
            TextView(c).apply {
                text = line.text.ifEmpty { "♪" }
                textSize = if (synced) 26f else 22f
                setTextColor(if (synced) muted(h) else h.textPrimaryColor())
                setLineSpacing(0f, 1.1f)
                setPadding(px(28), px(10), px(28), px(10))
                val t = line.timeMs
                if (synced && t != null) setOnClickListener { h.seekTo(t); following = true }
            }.also { col.addView(it) }
        }
        scroll.scrollTo(0, 0)
        // Room so the first and last lines can sit in the middle, then jump to the current line.
        scroll.post {
            val pad = scroll.height / 2
            col.setPadding(0, if (synced) pad else px(16), 0, pad)
            if (synced) scroll.post { if (lyrics === l && following) centre(l.indexAt(h.positionMs()), smooth = false) }
        }
        renderButtons()
    }

    private fun renderButtons() {
        val c = ctx ?: return
        val local = track?.local == true
        val online = local && LyricsStore.activeProviders(c).isNotEmpty()
        searchBtn?.visibility = if (online) View.VISIBLE else View.GONE
        searchBtn?.text = if (showingResults && lyrics != null) "Cancel" else "Search online"
        if (showingResults && lyrics == null) searchBtn?.visibility = View.GONE
        deleteBtn?.visibility = if (downloaded && !showingResults) View.VISIBLE else View.GONE
    }

    // ------------------------------------------------------------------ online search

    private fun startSearch(auto: Boolean, fromFields: Boolean = false) {
        val c = ctx ?: return
        val t = track ?: return
        providers = LyricsStore.activeProviders(c)
        if (providers.isEmpty()) {
            Toast.makeText(c, "Turn on “Check online for lyrics” in Plugins › Lyrics", Toast.LENGTH_LONG).show()
            return
        }
        val (title, artist) = if (fromFields) {
            titleEdit?.text?.toString()?.trim().orEmpty() to artistEdit?.text?.toString()?.trim().orEmpty()
        } else {
            Search.query(t.title, t.artist).also { (qt, qa) ->
                titleEdit?.setText(qt)
                artistEdit?.setText(qa)
            }
        }
        if (title.isEmpty()) return
        hideKeyboard()
        val g = ++gen
        fetching = false
        showingResults = true
        found.clear()
        failed.clear()
        if (tab != null && tab !in providers) tab = null
        message?.visibility = View.GONE
        lyricsScroll?.visibility = View.GONE
        results?.visibility = View.VISIBLE
        if (auto) sourceView?.text = "No lyrics on this device · pick one to save it"
        renderButtons()
        renderResults()
        for (p in providers) {
            Thread {
                val r = runCatching { Search.search(p, title, artist, t.durationMs) }
                main.post {
                    if (g != gen) return@post
                    r.onSuccess { found[p] = it }.onFailure { failed[p] = if (it is java.io.IOException) "No connection" else "Failed" }
                    renderResults()
                }
            }.apply { isDaemon = true }.start()
        }
    }

    private fun cancelResults() {
        val l = lyrics ?: return
        gen++
        showingResults = false
        results?.visibility = View.GONE
        lyricsScroll?.visibility = View.VISIBLE
        sourceView?.text = sourceLabel
        hideKeyboard()
        renderButtons()
        if (l.synced) host?.let { centre(l.indexAt(it.positionMs()), smooth = false) }
    }

    private fun merged(): List<Candidate> = found.values.flatten().sortedByDescending { it.score }

    private fun renderResults() {
        val c = ctx ?: return
        val h = host ?: return
        val row = tabsRow ?: return
        val box = list ?: return
        row.removeAllViews()
        val allDone = providers.all { it in found || it in failed }
        addTab(c, h, null, "All" + if (allDone || found.isNotEmpty()) " ${merged().size}" else "")
        for (p in providers) {
            val n = when {
                p in found -> " ${found[p]!!.size}"
                p in failed -> " !"
                else -> " …"
            }
            addTab(c, h, p, p.label + n)
        }

        box.removeAllViews()
        val sel = tab
        val items = if (sel == null) merged() else found[sel].orEmpty()
        val status = when {
            sel != null && sel in failed -> "${sel.label}: ${failed[sel]}"
            sel != null && sel !in found -> "Searching ${sel.label}…"
            items.isEmpty() && sel == null && !allDone -> "Searching ${providers.joinToString(", ") { it.label }}…"
            items.isEmpty() -> if (failed.size == providers.size && sel == null) "Couldn't reach any lyrics site. Check the internet connection." else "No lyrics found. Try editing the title or artist."
            else -> null
        }
        if (status != null) {
            box.addView(TextView(c).apply {
                text = status
                textSize = 16f
                setTextColor(h.textSecondaryColor())
                gravity = Gravity.CENTER
                setPadding(px(20), px(40), px(20), px(20))
            })
        }
        for (cand in items) box.addView(resultRow(c, h, cand, showProvider = sel == null))
        if (sel == null && !allDone && items.isNotEmpty()) {
            box.addView(TextView(c).apply {
                text = "Still searching…"
                textSize = 13f
                setTextColor(h.textSecondaryColor())
                gravity = Gravity.CENTER
                setPadding(0, px(12), 0, 0)
            })
        }
    }

    private fun addTab(c: Context, h: PluginHost, p: Provider?, label: String) {
        val selected = tab == p
        tabsRow?.addView(TextView(c).apply {
            text = label
            textSize = 14f
            isSingleLine = true
            typeface = Typeface.DEFAULT_BOLD
            setPadding(px(16), px(8), px(16), px(8))
            background = GradientDrawable().apply {
                cornerRadius = 18 * dp
                if (selected) setColor(h.accentColor()) else setStroke(px(1).coerceAtLeast(1), (h.textSecondaryColor() and 0x00FFFFFF) or 0x66000000)
            }
            setTextColor(if (selected) h.backgroundColor() else h.textPrimaryColor())
            setOnClickListener {
                tab = p
                renderResults()
                listScroll?.scrollTo(0, 0)
            }
        }, LinearLayout.LayoutParams(-2, -2).apply { marginEnd = px(8) })
    }

    private fun resultRow(c: Context, h: PluginHost, cand: Candidate, showProvider: Boolean): View {
        val row = LinearLayout(c).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(px(16), px(12), px(16), px(12))
            background = GradientDrawable().apply {
                cornerRadius = 14 * dp
                setColor(h.surfaceColor())
            }
            setOnClickListener { choose(cand) }
        }
        val top = LinearLayout(c).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        top.addView(TextView(c).apply {
            text = cand.title.ifEmpty { "Untitled" }
            textSize = 17f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(h.textPrimaryColor())
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }, LinearLayout.LayoutParams(0, -2, 1f))
        val badges = buildList {
            when (cand.synced) { true -> add("Synced"); false -> add("Plain"); null -> Unit }
            if (showProvider) add(cand.provider.label)
        }
        for (b in badges) {
            top.addView(TextView(c).apply {
                text = b
                textSize = 11f
                typeface = Typeface.DEFAULT_BOLD
                val accent = b == "Synced"
                setTextColor(if (accent) h.accentColor() else h.textSecondaryColor())
                setPadding(px(8), px(2), px(8), px(2))
                background = GradientDrawable().apply {
                    cornerRadius = 10 * dp
                    setStroke(px(1).coerceAtLeast(1), if (accent) h.accentColor() else (h.textSecondaryColor() and 0x00FFFFFF) or 0x66000000)
                }
            }, LinearLayout.LayoutParams(-2, -2).apply { marginStart = px(6) })
        }
        row.addView(top)
        val meta = listOf(cand.artist, cand.album, if (cand.durationMs > 0) time(cand.durationMs) else "")
            .filter { it.isNotBlank() }.joinToString(" · ")
        if (meta.isNotEmpty()) row.addView(TextView(c).apply {
            text = meta
            textSize = 13f
            setTextColor(h.textSecondaryColor())
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        })
        cand.text?.let { preview(it) }?.let { p ->
            row.addView(TextView(c).apply {
                text = "“$p”"
                textSize = 13f
                setTextColor(muted(h))
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                setPadding(0, px(2), 0, 0)
            })
        }
        return FrameLayout(c).apply {
            setPadding(0, px(4), 0, px(4))
            addView(row)
        }
    }

    /** First real lyric line, to tell versions apart. */
    private fun preview(text: String): String? =
        LyricsReader.parseLrc(text).lines.firstOrNull { it.text.isNotBlank() }?.text

    /** Download (if needed), save for offline use and show. */
    private fun choose(cand: Candidate) {
        val c = ctx ?: return
        val t = track ?: return
        if (fetching) return
        fetching = true
        val g = gen
        Toast.makeText(c, "Getting lyrics from ${cand.provider.label}…", Toast.LENGTH_SHORT).show()
        Thread {
            val got = runCatching { Search.fetch(cand) }
            val text = got.getOrNull()
            val parsed = text?.let { LyricsReader.parseLrc(it) }?.takeIf { it.lines.isNotEmpty() }
            val ok = parsed != null && LyricsStore.save(c, t, text!!, cand.provider.label)
            main.post {
                fetching = false
                if (g != gen || track !== t) return@post
                if (parsed == null) {
                    val why = if (got.exceptionOrNull() is java.io.IOException) "Couldn't reach ${cand.provider.label}. Check the internet connection."
                    else "${cand.provider.label} has no lyrics text for this result. Try another."
                    Toast.makeText(c, why, Toast.LENGTH_LONG).show()
                    return@post
                }
                if (!ok) Toast.makeText(c, "Couldn't save the lyrics on this device", Toast.LENGTH_LONG).show()
                gen++
                showLyrics(parsed, "Downloaded · ${cand.provider.label} · works offline", isDownload = ok)
            }
        }.apply { isDaemon = true }.start()
    }

    private fun deleteDownloaded() {
        val c = ctx ?: return
        val t = track ?: return
        LyricsStore.delete(c, t)
        Toast.makeText(c, "Downloaded lyrics deleted", Toast.LENGTH_SHORT).show()
        // Fall back to the song's own lyrics, if any; don't search again by itself.
        val g = ++gen
        downloaded = false
        lyrics = null
        showMessage("Looking for lyrics…")
        renderButtons()
        Thread {
            val local = LyricsReader.load(c, t)
            main.post {
                if (g != gen) return@post
                if (local != null) {
                    showLyrics(local.lyrics, if (local.source == LyricsReader.Source.SIDECAR) "From the .lrc file next to the song" else "From the song file", isDownload = false)
                } else {
                    sourceView?.text = ""
                    showMessage("No lyrics on this device for this song." + if (LyricsStore.activeProviders(c).isNotEmpty()) "\n\nTap “Search online” to find some." else "")
                    renderButtons()
                }
            }
        }.apply { isDaemon = true }.start()
    }

    // ------------------------------------------------------------------ sync

    private val ticker = object : Runnable {
        override fun run() {
            tick()
            if (resumed) main.postDelayed(this, TICK_MS)
        }
    }

    private fun tick() {
        val h = host ?: return
        // New song: start over.
        val now = h.currentTrack()
        val t = track
        if (now?.id != t?.id || now?.title != t?.title) {
            load()
            return
        }
        val l = lyrics ?: return
        if (!l.synced || showingResults) return
        val pos = h.positionMs()
        val i = l.indexAt(pos)
        val line = l.lines.getOrNull(i)
        val wordCount = line?.words?.count { it.first <= pos } ?: -1
        if (i != shownIndex || wordCount != shownWords) {
            val prev = shownIndex
            lineViews.getOrNull(prev)?.let {
                it.text = l.lines[prev].text.ifEmpty { "♪" }
                it.setTextColor(muted(h))
            }
            highlight(l, i, wordCount)
            shownIndex = i
            shownWords = wordCount
            if (i != prev && following && (lyricsScroll?.height ?: 0) > 0) centre(i, smooth = true)
        }
        // Hands off for a while: glide back to the current line.
        if (!following && !touching && SystemClock.uptimeMillis() - lastTouchMs >= RESUME_MS) {
            following = true
            centre(i, smooth = true)
        }
    }

    private fun highlight(l: Lyrics, i: Int, wordCount: Int) {
        val h = host ?: return
        val line = l.lines.getOrNull(i) ?: return
        val tv = lineViews.getOrNull(i) ?: return
        val words = line.words
        if (words == null) {
            tv.setTextColor(h.accentColor())
        } else {
            // Word-timed: sung words in the accent, the rest of the line bright.
            tv.setTextColor(h.textPrimaryColor())
            val text = words.joinToString("") { it.second }
            val sung = words.take(wordCount.coerceAtLeast(0)).sumOf { it.second.length }
            tv.text = SpannableString(text).apply {
                if (sung > 0) setSpan(ForegroundColorSpan(h.accentColor()), 0, sung, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
        }
    }

    private fun centre(i: Int, smooth: Boolean) {
        val scroll = lyricsScroll ?: return
        val y = if (i < 0) 0 else {
            val tv = lineViews.getOrNull(i) ?: return
            (tv.top + tv.height / 2 - scroll.height / 2).coerceAtLeast(0)
        }
        if (smooth) scroll.smoothScrollTo(0, y) else scroll.scrollTo(0, y)
    }

    // ------------------------------------------------------------------ building blocks

    private fun line(c: Context, size: Float, bold: Boolean = false) = TextView(c).apply {
        textSize = size
        if (bold) typeface = Typeface.DEFAULT_BOLD
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
    }

    private fun pill(c: Context, label: String, onClick: () -> Unit) = TextView(c).apply {
        text = label
        textSize = 15f
        typeface = Typeface.DEFAULT_BOLD
        isSingleLine = true
        gravity = Gravity.CENTER
        setPadding(px(16), px(10), px(16), px(10))
        background = GradientDrawable().apply { cornerRadius = 22 * dp }
        setOnClickListener { onClick() }
    }

    private fun pillParams() = LinearLayout.LayoutParams(-2, -2).apply { marginStart = px(10) }

    private fun muted(h: PluginHost) = (h.textSecondaryColor() and 0x00FFFFFF) or 0x99000000.toInt()

    private fun time(ms: Long): String {
        val s = ms / 1000
        return "%d:%02d".format(s / 60, s % 60)
    }

    private fun hideKeyboard() {
        val c = ctx ?: return
        val v = titleEdit ?: return
        (c.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager)?.hideSoftInputFromWindow(v.windowToken, 0)
        titleEdit?.clearFocus()
        artistEdit?.clearFocus()
    }

    private fun px(v: Int) = (v * dp).toInt()

    // ------------------------------------------------------------------ host callbacks

    override fun onColorsChanged() {
        val h = host ?: return
        val accent = h.accentColor()
        titleView?.setTextColor(h.textPrimaryColor())
        artistView?.setTextColor(h.textSecondaryColor())
        sourceView?.setTextColor(accent)
        message?.setTextColor(h.textSecondaryColor())
        for (b in listOfNotNull(searchBtn, goBtn)) {
            (b.background as GradientDrawable).setColor(accent)
            b.setTextColor(h.backgroundColor())
        }
        for (b in listOfNotNull(deleteBtn, closeBtn)) {
            (b.background as GradientDrawable).apply {
                setColor((h.textSecondaryColor() and 0x00FFFFFF) or 0x22000000)
                setStroke(0, 0)
            }
            b.setTextColor(h.textPrimaryColor())
        }
        for (e in listOfNotNull(titleEdit, artistEdit)) {
            (e.background as GradientDrawable).setColor(h.surfaceColor())
            e.setTextColor(h.textPrimaryColor())
            e.setHintTextColor(muted(h))
            e.backgroundTintList = null
            e.highlightColor = (accent and 0x00FFFFFF) or 0x55000000
        }
        // Repaint lines and results in the new colours.
        lyrics?.let { l ->
            lineViews.forEachIndexed { i, tv -> tv.setTextColor(if (l.synced && i != shownIndex) muted(h) else if (l.synced) accent else h.textPrimaryColor()) }
            if (l.synced) highlight(l, shownIndex, shownWords)
        }
        if (showingResults) renderResults()
    }

    override fun onDriveUpdate(speedKmh: Float?, bearing: Float?) = Unit

    override fun onResume() {
        if (resumed) return
        resumed = true
        main.post(ticker)
    }

    override fun onPause() {
        resumed = false
        main.removeCallbacks(ticker)
        hideKeyboard()
    }

    override fun onDestroy() {
        onPause()
        gen++
        host?.removeListener(this)
        host = null
        ctx = null
        lineViews = emptyList()
    }

    private companion object {
        const val TICK_MS = 200L
        const val RESUME_MS = 4500L
    }
}
