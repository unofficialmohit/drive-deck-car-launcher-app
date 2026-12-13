package com.drivedeck.plugin.online

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.text.InputType
import android.text.TextUtils
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.AbsListView
import android.widget.BaseAdapter
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import com.drivedeck.plugin.api.DriveDeckPlugin
import com.drivedeck.plugin.api.OnlineTrack
import com.drivedeck.plugin.api.PlaybackListener
import com.drivedeck.plugin.api.PluginHost

/**
 * Online songs: search JioSaavn, YouTube Music and Audius, play through
 * DriveDeck's own player (now playing, steering keys, visualizer), keep a queue
 * that fills itself with similar songs, download for offline, lyrics.
 */
class OnlinePlugin : DriveDeckPlugin, PluginHost.Listener, PlaybackListener {

    private enum class Page { HOME, RESULTS, COLLECTION, QUEUE, DOWNLOADS, SETTINGS }

    private sealed class Row {
        class Header(val text: String, val action: String? = null, val onAction: (() -> Unit)? = null) : Row()
        class Note(val text: String) : Row()
        class SongRow(
            val song: Song?,
            val track: OnlineTrack,
            val group: List<Song>?,
            val index: Int,
            val showProvider: Boolean,
            val queueIndex: Int = -1,
            val entry: Downloads.Entry? = null,
        ) : Row()
        class CollRow(val c: Collection) : Row()
        class More(val provider: ProviderId) : Row()
    }

    private var ctx: Context? = null
    private var host: PluginHost? = null
    private var dp = 1f

    private var page = Page.HOME
    private var returnPage = Page.HOME

    // Search
    private var query = ""
    private var kind = Kind.SONGS
    private var tab: ProviderId? = null
    private val results = LinkedHashMap<ProviderId, MutableList<Any>>()
    private val loading = HashSet<ProviderId>()
    private val errors = HashMap<ProviderId, String>()
    private val pageNo = HashMap<ProviderId, Int>()
    private val exhausted = HashSet<ProviderId>()
    private var searchGen = 0

    // Start page
    private var trending: List<Pair<String, List<Song>>>? = null
    private var trendingKey = ""
    private var trendingGen = 0

    // Album / artist
    private var collection: Collection? = null
    private var collectionSongs: List<Song>? = null
    private var collectionError = false
    private var collectionGen = 0

    // Views
    private var searchEdit: EditText? = null
    private var clearBtn: ImageView? = null
    private var backBtn: ImageView? = null
    private val kindChips = ArrayList<TextView>()
    private val topIcons = ArrayList<ImageView>()
    private var tabsScroll: HorizontalScrollView? = null
    private var tabsRow: LinearLayout? = null
    private var list: ListView? = null
    private var message: TextView? = null
    private var settingsScroll: ScrollView? = null
    private var flashView: TextView? = null
    private val rows = ArrayList<Row>()
    private var adapter: Adapter? = null

    // Now playing bar
    private var nowBar: View? = null
    private var nowArt: ImageView? = null
    private var nowTitle: TextView? = null
    private var nowSub: TextView? = null
    private var nowPlay: ImageView? = null
    private var nowLyrics: ImageView? = null
    private var nowDownload: ImageView? = null
    private var nowDownloadPct: TextView? = null
    private val nowIcons = ArrayList<ImageView>()
    private var progress: ProgressLine? = null
    private var shownNowKey: String? = null

    private var resumed = false
    private var shownAccent = 0
    private var shownTheme = 0L
    private val downloadsListener: () -> Unit = { onDownloadsChanged() }

    // ------------------------------------------------------------------ lifecycle

    override fun createView(context: Context, host: PluginHost): View {
        ctx = context
        this.host = host
        dp = context.resources.displayMetrics.density
        Source.init(context)
        Downloads.host = host
        Connectivity.init(context)
        kind = Settings.kind(context)

        val root = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        root.addView(buildTopBar(context), LinearLayout.LayoutParams(-1, px(52)))

        tabsRow = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        tabsScroll = HorizontalScrollView(context).apply {
            isHorizontalScrollBarEnabled = false
            addView(tabsRow)
            visibility = View.GONE
        }
        root.addView(tabsScroll, LinearLayout.LayoutParams(-1, px(48)).apply { topMargin = px(6) })

        val body = FrameLayout(context)
        root.addView(body, LinearLayout.LayoutParams(-1, 0, 1f).apply { topMargin = px(6) })
        val adapter = Adapter().also { this.adapter = it }
        list = ListView(context).apply {
            divider = null
            dividerHeight = 0
            selector = ColorDrawable(0)
            cacheColorHint = 0
            isVerticalScrollBarEnabled = false
            this.adapter = adapter
            setOnItemClickListener { _, _, pos, _ -> onRowClick(rows.getOrNull(pos)) }
            setOnItemLongClickListener { _, _, pos, _ -> onRowLongClick(rows.getOrNull(pos)) }
            setOnScrollListener(object : AbsListView.OnScrollListener {
                override fun onScrollStateChanged(view: AbsListView?, state: Int) {
                    if (state != AbsListView.OnScrollListener.SCROLL_STATE_IDLE) hideKeyboard()
                }
                override fun onScroll(v: AbsListView?, first: Int, visible: Int, total: Int) = Unit
            })
        }
        body.addView(list, FrameLayout.LayoutParams(-1, -1))
        message = TextView(context).apply {
            textSize = 17f
            gravity = Gravity.CENTER
            setPadding(px(40), px(20), px(40), px(20))
            visibility = View.GONE
        }
        body.addView(message, FrameLayout.LayoutParams(-1, -1))
        settingsScroll = ScrollView(context).apply { visibility = View.GONE; isVerticalScrollBarEnabled = false }
        body.addView(settingsScroll, FrameLayout.LayoutParams(-1, -1))
        flashView = TextView(context).apply {
            textSize = 15f
            setPadding(px(18), px(10), px(18), px(10))
            visibility = View.GONE
        }
        body.addView(flashView, FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply { bottomMargin = px(10) })

        root.addView(buildNowBar(context), LinearLayout.LayoutParams(-1, px(68)).apply { topMargin = px(8) })

        host.addListener(this)
        host.addPlaybackListener(this)
        Downloads.addListener(downloadsListener)
        applyColors(force = true)
        showPage(Page.HOME)
        renderNow()
        return root
    }

    override fun onResume() {
        resumed = true
        renderNow()
        tick()
    }

    override fun onPause() {
        resumed = false
        Bg.main.removeCallbacks(ticker)
        hideKeyboard()
    }

    override fun onDestroy() {
        onPause()
        host?.removeListener(this)
        host?.removePlaybackListener(this)
        Downloads.removeListener(downloadsListener)
        searchGen++; trendingGen++; collectionGen++
        list?.adapter = null
        ctx = null
        host = null
    }

    // ------------------------------------------------------------------ top bar

    private fun buildTopBar(c: Context): View {
        val bar = LinearLayout(c).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        backBtn = iconButton(c, R.drawable.ic_back, "Back") { goBack() }.also { it.visibility = View.GONE }
        bar.addView(backBtn, LinearLayout.LayoutParams(px(46), px(46)).apply { marginEnd = px(6) })

        val box = FrameLayout(c)
        searchEdit = EditText(c).apply {
            hint = "Search songs, artists or albums"
            textSize = 16f
            isSingleLine = true
            inputType = InputType.TYPE_CLASS_TEXT
            imeOptions = EditorInfo.IME_ACTION_SEARCH or EditorInfo.IME_FLAG_NO_EXTRACT_UI or EditorInfo.IME_FLAG_NO_FULLSCREEN
            setPadding(px(44), 0, px(44), 0)
            setOnEditorActionListener { _, action, ev ->
                val enter = ev?.keyCode == KeyEvent.KEYCODE_ENTER && ev.action == KeyEvent.ACTION_DOWN
                if (action == EditorInfo.IME_ACTION_SEARCH || enter) { search(text.toString()); true } else false
            }
            addTextChangedListener(object : android.text.TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, d: Int) = Unit
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, d: Int) = Unit
                override fun afterTextChanged(s: android.text.Editable?) {
                    clearBtn?.visibility = if (s.isNullOrEmpty()) View.GONE else View.VISIBLE
                }
            })
        }
        box.addView(searchEdit, FrameLayout.LayoutParams(-1, -1))
        val searchIcon = ImageView(c).apply {
            setImageDrawable(c.getDrawable(R.drawable.ic_search))
            scaleType = ImageView.ScaleType.CENTER
            setOnClickListener { searchEdit?.let { search(it.text.toString()) } }
        }
        topIcons += searchIcon
        box.addView(searchIcon, FrameLayout.LayoutParams(px(44), -1, Gravity.START))
        clearBtn = ImageView(c).apply {
            setImageDrawable(c.getDrawable(R.drawable.ic_close))
            scaleType = ImageView.ScaleType.CENTER
            contentDescription = "Clear"
            visibility = View.GONE
            setOnClickListener {
                searchEdit?.setText("")
                if (page == Page.RESULTS) { query = ""; showPage(Page.HOME) }
            }
        }
        topIcons += clearBtn!!
        box.addView(clearBtn, FrameLayout.LayoutParams(px(44), -1, Gravity.END))
        bar.addView(box, LinearLayout.LayoutParams(0, -1, 1f))

        val kinds = LinearLayout(c).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        for (k in Kind.values()) {
            val chip = chip(c, k.label) {
                if (kind == k) return@chip
                kind = k
                ctx?.let { Settings.setKind(it, k) }
                applyColors(force = true)
                if (query.isNotEmpty()) search(query) else searchEdit?.requestFocus()
            }
            chip.tag = k
            kindChips += chip
            kinds.addView(chip, LinearLayout.LayoutParams(-2, px(40)).apply { marginStart = px(6) })
        }
        bar.addView(kinds, LinearLayout.LayoutParams(-2, -1).apply { marginStart = px(4) })

        for ((icon, label, target) in listOf(
            Triple(R.drawable.ic_queue, "Queue", Page.QUEUE),
            Triple(R.drawable.ic_download, "Downloads", Page.DOWNLOADS),
            Triple(R.drawable.ic_settings, "Settings", Page.SETTINGS),
        )) {
            bar.addView(iconButton(c, icon, label) { openSide(target) }, LinearLayout.LayoutParams(px(46), px(46)).apply { marginStart = px(6) })
        }
        return bar
    }

    private fun openSide(target: Page) {
        hideKeyboard()
        if (page == target) { goBack(); return }
        if (page != Page.QUEUE && page != Page.DOWNLOADS && page != Page.SETTINGS) returnPage = page
        showPage(target)
    }

    private fun goBack() {
        hideKeyboard()
        when (page) {
            Page.RESULTS -> { query = ""; searchEdit?.setText(""); showPage(Page.HOME) }
            Page.COLLECTION -> showPage(if (query.isNotEmpty()) Page.RESULTS else Page.HOME)
            Page.QUEUE, Page.DOWNLOADS, Page.SETTINGS -> showPage(returnPage)
            Page.HOME -> Unit
        }
    }

    // ------------------------------------------------------------------ pages

    private fun showPage(p: Page) {
        page = p
        backBtn?.visibility = if (p == Page.HOME) View.GONE else View.VISIBLE
        settingsScroll?.visibility = if (p == Page.SETTINGS) View.VISIBLE else View.GONE
        list?.visibility = if (p == Page.SETTINGS) View.GONE else View.VISIBLE
        if (p == Page.SETTINGS) buildSettings()
        if (p == Page.HOME) loadTrending()
        render()
        list?.setSelection(0)
    }

    private fun render() {
        val c = ctx ?: return
        rows.clear()
        var empty: String? = null
        when (page) {
            Page.HOME -> buildHome(c).let { empty = it }
            Page.RESULTS -> buildResults(c).let { empty = it }
            Page.COLLECTION -> buildCollection().let { empty = it }
            Page.QUEUE -> buildQueue().let { empty = it }
            Page.DOWNLOADS -> buildDownloads().let { empty = it }
            Page.SETTINGS -> Unit
        }
        renderTabs(c)
        message?.text = empty.orEmpty()
        message?.visibility = if (empty != null && page != Page.SETTINGS) View.VISIBLE else View.GONE
        adapter?.notifyDataSetChanged()
    }

    /** Start page: trending songs in the chosen languages (JioSaavn). */
    private fun buildHome(c: Context): String? {
        if (!Settings.providerOn(c, ProviderId.SAAVN)) return "Search for any song, artist or album above."
        val t = trending ?: return "Loading trending songs…"
        if (t.all { it.second.isEmpty() } && !Connectivity.connected()) {
            trendingKey = "" // load them again when Home opens online
            return "No internet connection.\nYour downloaded songs still play: open Downloads."
        }
        if (t.isEmpty()) return "Search for any song, artist or album above."
        for ((label, songs) in t) {
            if (songs.isEmpty()) continue
            rows += Row.Header("Trending in $label", "Play all") { play(songs, 0) }
            songs.forEachIndexed { i, s -> rows += Row.SongRow(s, Source.track(s), songs, i, showProvider = false) }
        }
        return null
    }

    private fun loadTrending() {
        val c = ctx ?: return
        if (!Settings.providerOn(c, ProviderId.SAAVN)) return
        val langs = Settings.LANGUAGES.filter { Settings.language(c, it.first) }
        val key = langs.joinToString { it.first }
        if (trending != null && key == trendingKey) return
        trendingKey = key
        trending = null
        val g = ++trendingGen
        Bg.run {
            val out = langs.map { (code, label) ->
                label to (runCatching { Saavn.trending(code) }.getOrNull().orEmpty().take(15))
            }
            Source.remember(out.flatMap { it.second })
            Bg.main.post {
                if (g != trendingGen) return@post
                trending = out
                if (page == Page.HOME) render()
            }
        }
    }

    private fun buildResults(c: Context): String? {
        val providers = searchProviders(c)
        if (providers.isEmpty()) return "Turn on a provider that can search ${kind.label.lowercase()} (Settings)."
        val t = tab?.takeIf { it in providers }
        if (t != null) {
            val items = results[t].orEmpty()
            val songs = items.filterIsInstance<Song>()
            when {
                items.isEmpty() && t in loading -> return "Searching ${t.label}…"
                items.isEmpty() -> return errors[t] ?: "Nothing found on ${t.label}."
            }
            items.forEach { item ->
                when (item) {
                    is Song -> rows += Row.SongRow(item, Source.track(item), songs, songs.indexOf(item), showProvider = false)
                    is Collection -> rows += Row.CollRow(item)
                }
            }
            if (t in loading) rows += Row.Note("Loading more…")
            else if (t !in exhausted) rows += Row.More(t)
            return null
        }
        // All: a section per provider; songs from every section form one queue.
        val allSongs = providers.flatMap { p -> results[p].orEmpty().filterIsInstance<Song>().take(SECTION) }
        var any = false
        for (p in providers) {
            val items = results[p].orEmpty()
            val more = items.size > SECTION || p !in exhausted
            rows += Row.Header(p.label, if (more && items.isNotEmpty()) "See all" else null) { tab = p; render(); list?.setSelection(0) }
            when {
                items.isEmpty() && p in loading -> rows += Row.Note("Searching…")
                items.isEmpty() -> rows += Row.Note(errors[p] ?: "Nothing found.")
            }
            for (item in items.take(SECTION)) {
                any = true
                when (item) {
                    is Song -> rows += Row.SongRow(item, Source.track(item), allSongs, allSongs.indexOf(item), showProvider = false)
                    is Collection -> rows += Row.CollRow(item)
                }
            }
        }
        if (!any && loading.isEmpty() && errors.size == providers.size) {
            rows.clear() // one message, not a "couldn't reach" per provider under it
            return if (Connectivity.connected()) {
                "Couldn't search. The internet is slow or not working; try again in a moment."
            } else {
                "No internet connection.\nYour downloaded songs still play: open Downloads."
            }
        }
        return null
    }

    private fun buildCollection(): String? {
        val col = collection ?: return ""
        val songs = collectionSongs
        rows += Row.Header(
            (if (col.isArtist) "Top songs · " else "") + col.title + " · " + col.provider.label,
            if (!songs.isNullOrEmpty()) "Play all" else null,
        ) { songs?.let { play(it, 0) } }
        when {
            songs == null && collectionError -> return "Couldn't load ${col.title}." +
                if (Connectivity.connected()) " Try again in a moment." else "\nNo internet connection."
            songs == null -> return "Loading ${col.title}…"
            songs.isEmpty() -> return "No songs found."
        }
        songs!!.forEachIndexed { i, s -> rows += Row.SongRow(s, Source.track(s), songs, i, showProvider = false) }
        return null
    }

    private fun openCollection(col: Collection) {
        hideKeyboard()
        collection = col
        collectionSongs = null
        collectionError = false
        val g = ++collectionGen
        showPage(Page.COLLECTION)
        Bg.run {
            val res = runCatching { Providers.of(col.provider).songsOf(col) }
            Bg.main.post {
                if (g != collectionGen) return@post
                res.getOrNull()?.let { Source.remember(it) }
                collectionSongs = res.getOrNull()
                collectionError = res.isFailure
                if (page == Page.COLLECTION) render()
            }
        }
    }

    private fun buildQueue(): String? {
        val h = host ?: return ""
        val q = h.onlineQueue()
        if (q.isEmpty()) return "The queue is empty.\n\nPlay a song: the songs after it and similar songs are queued automatically."
        val at = h.onlineIndex()
        val upcoming = (q.size - at - 1).coerceAtLeast(0)
        rows += Row.Header("Queue · $upcoming up next", if (upcoming > 0) "Clear up next" else null) {
            host?.let { hh -> for (i in hh.onlineQueue().size - 1 downTo hh.onlineIndex() + 1) hh.removeFromOnlineQueue(i) }
        }
        q.forEachIndexed { i, t -> rows += Row.SongRow(null, t, null, i, showProvider = true, queueIndex = i) }
        Bg.main.post { if (page == Page.QUEUE) list?.setSelection((at - 1).coerceAtLeast(0)) }
        return null
    }

    private fun buildDownloads(): String? {
        val all = Downloads.all()
        val active = Downloads.active.values.toList()
        if (all.isEmpty() && active.isEmpty()) {
            return "No downloads yet.\n\nTap the download button next to a JioSaavn song (or an Audius song that allows it) to keep it for offline play."
        }
        for (s in active) rows += Row.SongRow(s, Source.track(s), null, -1, showProvider = true)
        if (all.isNotEmpty()) {
            val mb = Downloads.totalBytes() / (1024 * 1024)
            rows += Row.Header("Downloaded · ${all.size} songs · $mb MB", "Play all") { playDownloads(0) }
            all.forEachIndexed { i, e -> rows += Row.SongRow(null, Downloads.toTrack(e), null, i, showProvider = true, entry = e) }
        }
        return null
    }

    // ------------------------------------------------------------------ search

    private fun searchProviders(c: Context): List<ProviderId> =
        Providers.all.filter { Settings.providerOn(c, it.id) && kind in it.kinds }.map { it.id }

    private fun search(text: String) {
        val c = ctx ?: return
        hideKeyboard()
        query = text.trim()
        if (query.isEmpty()) { showPage(Page.HOME); return }
        results.clear(); errors.clear(); loading.clear(); pageNo.clear(); exhausted.clear()
        val g = ++searchGen
        val providers = searchProviders(c)
        if (tab !in providers) tab = null
        for (p in providers) fetch(Providers.of(p), 1, g)
        showPage(Page.RESULTS)
    }

    private fun fetch(p: Provider, n: Int, g: Int) {
        val q = query
        val k = kind
        loading += p.id
        Bg.run {
            val res = runCatching { p.search(q, k, n) }
            Bg.main.post {
                if (g != searchGen) return@post
                loading -= p.id
                res.onSuccess { found ->
                    val have = results.getOrPut(p.id) { ArrayList() }
                    val keys = have.mapTo(HashSet()) { keyOf(it) }
                    val fresh = found.filter { keys.add(keyOf(it)) }
                    have.addAll(fresh)
                    Source.remember(fresh.filterIsInstance<Song>())
                    pageNo[p.id] = n
                    if (fresh.isEmpty() || !p.pages) exhausted += p.id
                }.onFailure {
                    if (n == 1) errors[p.id] = "Couldn't reach ${p.id.label}."
                    exhausted += p.id
                }
                if (page == Page.RESULTS) render()
            }
        }
    }

    private fun keyOf(item: Any) = when (item) {
        is Song -> item.key
        is Collection -> item.provider.key + ":" + item.id
        else -> item.toString()
    }

    private fun renderTabs(c: Context) {
        val row = tabsRow ?: return
        val providers = if (page == Page.RESULTS) searchProviders(c) else emptyList()
        tabsScroll?.visibility = if (providers.size > 1) View.VISIBLE else View.GONE
        row.removeAllViews()
        if (providers.size <= 1) return
        val entries = listOf<ProviderId?>(null) + providers
        for (p in entries) {
            val label = p?.label ?: "All"
            val count = p?.let { results[it]?.size }?.takeIf { it > 0 }
            val chip = chip(c, if (count != null) "$label  $count" else label) { tab = p; render(); list?.setSelection(0) }
            styleChip(chip, selected = tab == p)
            row.addView(chip, LinearLayout.LayoutParams(-2, px(40)).apply { marginEnd = px(8) })
        }
    }

    // ------------------------------------------------------------------ actions

    private fun play(songs: List<Song>, index: Int) {
        val h = host ?: return
        if (songs.isEmpty()) return
        val i = index.coerceIn(0, songs.size - 1)
        if (!Connectivity.connected() && !Downloads.isDownloaded(songs[i].key)) {
            flash("No internet connection. The song will play once you're back online.")
        }
        h.playOnline(Source.tracks(songs), i, Source)
    }

    private fun playDownloads(index: Int) {
        val h = host ?: return
        val all = Downloads.all()
        if (all.isEmpty()) return
        h.playOnline(all.map(Downloads::toTrack), index.coerceIn(0, all.size - 1), Source)
    }

    private fun onRowClick(row: Row?) {
        hideKeyboard()
        when (row) {
            is Row.SongRow -> when {
                row.queueIndex >= 0 -> host?.playOnlineAt(row.queueIndex)
                row.entry != null -> playDownloads(row.index)
                row.group != null && row.index >= 0 -> play(row.group, row.index)
                row.song != null -> play(listOf(row.song), 0)
            }
            is Row.CollRow -> openCollection(row.c)
            is Row.More -> pageNo[row.provider]?.let { n -> fetch(Providers.of(row.provider), n + 1, searchGen); render() }
            is Row.Header -> row.onAction?.invoke()
            else -> Unit
        }
    }

    /** Long press: play it next. */
    private fun onRowLongClick(row: Row?): Boolean {
        val r = row as? Row.SongRow ?: return false
        if (r.queueIndex >= 0) return false
        queueSong(r, next = true)
        return true
    }

    private fun queueSong(r: Row.SongRow, next: Boolean) {
        val h = host ?: return
        r.song?.let { Source.remember(listOf(it)) }
        if (h.onlineTrack() == null) {
            h.playOnline(listOf(r.track), 0, Source)
            flash("Playing ${r.track.title}")
        } else {
            h.addToOnlineQueue(listOf(r.track), next)
            flash(if (next) "Plays next: ${r.track.title}" else "Added to the queue: ${r.track.title}")
        }
    }

    private fun onDownloadsChanged() {
        Downloads.lastError?.let { flash("Couldn't download $it"); Downloads.lastError = null }
        if (page == Page.DOWNLOADS) render() else adapter?.notifyDataSetChanged()
        renderNowDownload()
    }

    // ------------------------------------------------------------------ list rows

    private inner class Adapter : BaseAdapter() {
        override fun getCount() = rows.size
        override fun getItem(position: Int) = rows[position]
        override fun getItemId(position: Int) = position.toLong()
        override fun getViewTypeCount() = 4
        override fun getItemViewType(position: Int) = when (rows[position]) {
            is Row.SongRow -> 0
            is Row.CollRow -> 1
            is Row.Header -> 2
            else -> 3
        }

        override fun isEnabled(position: Int) = when (val r = rows[position]) {
            is Row.Note -> false
            is Row.Header -> r.onAction != null && r.action != null
            else -> true
        }

        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
            val c = ctx ?: return View(parent.context)
            return when (val r = rows[position]) {
                is Row.SongRow -> songView(c, convertView as? SongHolder ?: SongHolder(c), r)
                is Row.CollRow -> collView(c, convertView as? SongHolder ?: SongHolder(c), r)
                is Row.Header -> headerView(c, convertView as? LinearLayout, r)
                is Row.Note -> noteView(c, convertView as? TextView, r.text)
                is Row.More -> noteView(c, convertView as? TextView, "Load more from ${r.provider.label}").apply {
                    setTextColor(host?.accentColor() ?: currentTextColor)
                }
            }
        }
    }

    /** One list row: cover, two lines, up to two buttons. */
    private inner class SongHolder(c: Context) : LinearLayout(c) {
        val art = ImageView(c)
        val title = TextView(c)
        val sub = TextView(c)
        val pct = TextView(c)
        val action1 = ImageView(c)
        val action2 = ImageView(c)

        init {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = px(64)
            setPadding(px(8), px(6), px(4), px(6))
            art.scaleType = ImageView.ScaleType.CENTER_CROP
            art.clipToOutline = true
            addView(art, LayoutParams(px(50), px(50)))
            val texts = LinearLayout(c).apply { orientation = VERTICAL }
            title.textSize = 16f
            title.typeface = Typeface.DEFAULT_BOLD
            title.maxLines = 1
            title.ellipsize = TextUtils.TruncateAt.END
            sub.textSize = 13f
            sub.maxLines = 1
            sub.ellipsize = TextUtils.TruncateAt.END
            texts.addView(title)
            texts.addView(sub)
            addView(texts, LayoutParams(0, -2, 1f).apply { marginStart = px(14); marginEnd = px(6) })
            pct.textSize = 13f
            pct.gravity = Gravity.CENTER
            addView(pct, LayoutParams(px(46), px(46)))
            for (b in listOf(action1, action2)) {
                b.scaleType = ImageView.ScaleType.CENTER
                b.isFocusable = false
                addView(b, LayoutParams(px(48), px(48)))
            }
        }
    }

    private fun songView(c: Context, v: SongHolder, r: Row.SongRow): View {
        val h = host ?: return v
        val t = r.track
        val playing = h.onlineTrack()?.key == t.key && (r.queueIndex < 0 || r.queueIndex == h.onlineIndex())
        v.title.text = t.title
        v.title.setTextColor(if (playing) h.accentColor() else h.textPrimaryColor())
        val parts = ArrayList<String>()
        if (t.artist.isNotBlank()) parts += t.artist
        if (t.album.isNotBlank() && t.album != t.title) parts += t.album
        if (t.durationMs > 0) parts += time(t.durationMs)
        if (r.showProvider) parts += t.provider
        if (r.queueIndex >= 0 && playing) parts.add(0, "Now playing")
        v.sub.text = parts.joinToString(" · ")
        v.sub.setTextColor(h.textSecondaryColor())
        v.art.background = GradientDrawable().apply { cornerRadius = 10 * dp; setColor(soft(h)) }
        Thumbs.load(c, v.art, (r.song?.thumbUrl ?: t.artUrl)) { placeholder(c, v.art, R.drawable.ic_note) }

        v.pct.visibility = View.GONE
        v.action1.visibility = View.GONE
        v.action2.visibility = View.GONE
        v.action1.setOnClickListener(null)
        v.action2.setOnClickListener(null)
        val tint = ColorStateList.valueOf(h.textSecondaryColor())
        when {
            r.queueIndex >= 0 -> if (!playing) {
                button(c, v.action2, R.drawable.ic_close, "Remove", tint) { host?.removeFromOnlineQueue(r.queueIndex) }
            }
            r.entry != null -> button(c, v.action2, R.drawable.ic_delete, "Delete download", tint) {
                Downloads.delete(r.entry.key)
                flash("Deleted ${r.entry.title}")
            }
            else -> {
                val s = r.song
                val pct = Downloads.progress[t.key]
                when {
                    pct != null -> {
                        v.pct.visibility = View.VISIBLE
                        v.pct.text = if (pct >= 0) "$pct%" else "…"
                        v.pct.setTextColor(h.accentColor())
                        v.pct.setOnClickListener { Downloads.cancel(t.key); flash("Download cancelled") }
                    }
                    Downloads.isDownloaded(t.key) -> button(c, v.action1, R.drawable.ic_done, "Downloaded", ColorStateList.valueOf(h.accentColor())) {
                        flash("Downloaded: plays offline")
                    }
                    s != null && Downloads.canDownload(s) -> button(c, v.action1, R.drawable.ic_download, "Download", tint) {
                        Downloads.start(s)
                        flash("Downloading ${s.title}")
                    }
                }
                if (pct == null || r.group != null) button(c, v.action2, R.drawable.ic_add, "Add to queue", tint) { queueSong(r, next = false) }
            }
        }
        return v
    }

    private fun collView(c: Context, v: SongHolder, r: Row.CollRow): View {
        val h = host ?: return v
        v.title.text = r.c.title
        v.title.setTextColor(h.textPrimaryColor())
        v.sub.text = listOf(r.c.subtitle, r.c.provider.label).filter { it.isNotBlank() }.joinToString(" · ")
        v.sub.setTextColor(h.textSecondaryColor())
        v.art.background = GradientDrawable().apply {
            if (r.c.isArtist) shape = GradientDrawable.OVAL else cornerRadius = 10 * dp
            setColor(soft(h))
        }
        Thumbs.load(c, v.art, r.c.artUrl) { placeholder(c, v.art, R.drawable.ic_note) }
        v.pct.visibility = View.GONE
        v.action1.visibility = View.GONE
        v.action2.visibility = View.GONE
        return v
    }

    private fun headerView(c: Context, old: LinearLayout?, r: Row.Header): View {
        val h = host
        val v = old ?: LinearLayout(c).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(px(8), px(16), px(8), px(6))
            addView(TextView(c).apply { textSize = 14f; typeface = Typeface.DEFAULT_BOLD; isAllCaps = true; maxLines = 1; ellipsize = TextUtils.TruncateAt.END },
                LinearLayout.LayoutParams(0, -2, 1f))
            addView(TextView(c).apply { textSize = 14f; typeface = Typeface.DEFAULT_BOLD })
        }
        (v.getChildAt(0) as TextView).apply {
            text = r.text
            h?.let { setTextColor(it.textSecondaryColor()) }
        }
        (v.getChildAt(1) as TextView).apply {
            text = r.action.orEmpty()
            visibility = if (r.action != null) View.VISIBLE else View.GONE
            h?.let { setTextColor(it.accentColor()) }
        }
        return v
    }

    private fun noteView(c: Context, old: TextView?, text: String): TextView {
        val v = old ?: TextView(c).apply { textSize = 14f; setPadding(px(8), px(10), px(8), px(10)) }
        v.text = text
        host?.let { v.setTextColor(it.textSecondaryColor()) }
        return v
    }

    private fun button(c: Context, v: ImageView, icon: Int, label: String, tint: ColorStateList, onClick: () -> Unit) {
        v.visibility = View.VISIBLE
        v.setImageDrawable(c.getDrawable(icon))
        v.imageTintList = tint
        v.contentDescription = label
        v.setOnClickListener { onClick() }
    }

    private fun placeholder(c: Context, v: ImageView, icon: Int) {
        v.setImageDrawable(c.getDrawable(icon))
        v.scaleType = ImageView.ScaleType.CENTER
        host?.let { v.imageTintList = ColorStateList.valueOf(it.textSecondaryColor()) }
    }

    // ------------------------------------------------------------------ now playing bar

    private fun buildNowBar(c: Context): View {
        val bar = FrameLayout(c).apply { visibility = View.GONE }
        val row = LinearLayout(c).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(px(10), 0, px(8), 0)
            setOnClickListener { openSide(Page.QUEUE) }
        }
        nowArt = ImageView(c).apply { scaleType = ImageView.ScaleType.CENTER_CROP; clipToOutline = true }
        row.addView(nowArt, LinearLayout.LayoutParams(px(48), px(48)))
        val texts = LinearLayout(c).apply { orientation = LinearLayout.VERTICAL }
        nowTitle = TextView(c).apply { textSize = 16f; typeface = Typeface.DEFAULT_BOLD; maxLines = 1; ellipsize = TextUtils.TruncateAt.END }
        nowSub = TextView(c).apply { textSize = 13f; maxLines = 1; ellipsize = TextUtils.TruncateAt.END }
        texts.addView(nowTitle)
        texts.addView(nowSub)
        row.addView(texts, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = px(12); marginEnd = px(8) })

        nowLyrics = iconButton(c, R.drawable.ic_lyrics, "Lyrics") { host?.openLyrics() }
        row.addView(nowLyrics, LinearLayout.LayoutParams(px(46), px(46)))
        val dl = FrameLayout(c)
        nowDownload = iconButton(c, R.drawable.ic_download, "Download") { downloadCurrent() }
        dl.addView(nowDownload, FrameLayout.LayoutParams(-1, -1))
        nowDownloadPct = TextView(c).apply { textSize = 12f; gravity = Gravity.CENTER; visibility = View.GONE }
        dl.addView(nowDownloadPct, FrameLayout.LayoutParams(-1, -1))
        row.addView(dl, LinearLayout.LayoutParams(px(46), px(46)).apply { marginStart = px(4) })
        row.addView(iconButton(c, R.drawable.ic_prev, "Previous") { host?.previous() }, LinearLayout.LayoutParams(px(46), px(46)).apply { marginStart = px(4) })
        nowPlay = ImageView(c).apply {
            scaleType = ImageView.ScaleType.CENTER
            contentDescription = "Play or pause"
            setOnClickListener { host?.playPause() }
        }
        row.addView(nowPlay, LinearLayout.LayoutParams(px(52), px(52)).apply { marginStart = px(6); marginEnd = px(6) })
        row.addView(iconButton(c, R.drawable.ic_next, "Next") { host?.next() }, LinearLayout.LayoutParams(px(46), px(46)))
        bar.addView(row, FrameLayout.LayoutParams(-1, -1))
        progress = ProgressLine(c)
        bar.addView(progress, FrameLayout.LayoutParams(-1, px(3), Gravity.BOTTOM).apply { leftMargin = px(12); rightMargin = px(12) })
        nowBar = bar
        return bar
    }

    private fun renderNow() {
        val c = ctx ?: return
        val h = host ?: return
        val t = h.onlineTrack()
        nowBar?.visibility = if (t != null) View.VISIBLE else View.GONE
        if (t == null) { shownNowKey = null; return }
        if (t.key != shownNowKey) {
            shownNowKey = t.key
            nowTitle?.text = t.title
            nowSub?.text = listOf(t.artist, t.provider).filter { it.isNotBlank() }.joinToString(" · ")
            nowArt?.let { a ->
                a.background = GradientDrawable().apply { cornerRadius = 10 * dp; setColor(soft(h)) }
                Thumbs.load(c, a, t.artUrl) { placeholder(c, a, R.drawable.ic_note) }
            }
        }
        nowPlay?.setImageDrawable(c.getDrawable(if (h.isMusicPlaying()) R.drawable.ic_pause else R.drawable.ic_play))
        nowLyrics?.visibility = if (h.lyricsAvailable()) View.VISIBLE else View.GONE
        renderNowDownload()
        updateProgress()
    }

    private fun currentSong(): Song? {
        val t = host?.onlineTrack() ?: return null
        return results.values.flatten().filterIsInstance<Song>().firstOrNull { it.key == t.key }
            ?: collectionSongs?.firstOrNull { it.key == t.key }
            ?: trending?.flatMap { it.second }?.firstOrNull { it.key == t.key }
            ?: Downloads.active[t.key]
            ?: Source.known(t.key)
    }

    private fun renderNowDownload() {
        val h = host ?: return
        val t = h.onlineTrack() ?: return
        val btn = nowDownload ?: return
        val pct = Downloads.progress[t.key]
        val s = currentSong()
        nowDownloadPct?.visibility = if (pct != null) View.VISIBLE else View.GONE
        nowDownloadPct?.text = if (pct != null && pct >= 0) "$pct%" else "…"
        nowDownloadPct?.setTextColor(h.accentColor())
        val done = Downloads.isDownloaded(t.key)
        (btn.parent as? View)?.visibility = if (done || pct != null || (s != null && Downloads.canDownload(s))) View.VISIBLE else View.GONE
        btn.visibility = if (pct != null) View.INVISIBLE else View.VISIBLE
        val c = ctx ?: return
        btn.setImageDrawable(c.getDrawable(if (done) R.drawable.ic_done else R.drawable.ic_download))
        btn.imageTintList = ColorStateList.valueOf(if (done) h.accentColor() else h.textPrimaryColor())
    }

    private fun downloadCurrent() {
        val t = host?.onlineTrack() ?: return
        if (Downloads.isDownloaded(t.key)) { flash("Already downloaded"); return }
        val s = currentSong() ?: return
        Downloads.start(s)
        flash("Downloading ${s.title}")
    }

    private val ticker = object : Runnable {
        override fun run() {
            updateProgress()
            if (resumed) Bg.main.postDelayed(this, 1000)
        }
    }

    private fun tick() {
        Bg.main.removeCallbacks(ticker)
        if (resumed) Bg.main.post(ticker)
    }

    private fun updateProgress() {
        val h = host ?: return
        val p = progress ?: return
        val dur = h.durationMs()
        p.fraction = if (dur > 0 && h.onlineTrack() != null) (h.positionMs().toFloat() / dur).coerceIn(0f, 1f) else 0f
    }

    override fun onPlaybackChanged() {
        renderNow()
        if (page == Page.QUEUE) render() else adapter?.notifyDataSetChanged()
    }

    // ------------------------------------------------------------------ settings page

    private fun buildSettings() {
        val c = ctx ?: return
        val h = host ?: return
        val col = LinearLayout(c).apply { orientation = LinearLayout.VERTICAL; setPadding(px(8), 0, px(8), px(24)) }
        switches.clear()
        settingsScroll?.removeAllViews()
        settingsScroll?.addView(col)

        col.addView(sectionTitle(c, h, "Providers"))
        col.addView(note(c, h, "Search uses the providers that are on. At least one stays on."))
        for (p in ProviderId.values()) {
            col.addView(switchRow(c, h, p.label, p.note, Settings.providerOn(c, p)) { sw, on ->
                if (!Settings.setProvider(c, p, on)) {
                    sw.isChecked = true
                    flash("Keep at least one provider on")
                } else {
                    trending = if (p == ProviderId.SAAVN) null else trending
                    if (query.isNotEmpty()) results.remove(p)
                }
            })
        }

        col.addView(sectionTitle(c, h, "Streaming quality"))
        col.addView(note(c, h, "Higher uses more mobile data. JioSaavn offers up to 320 kbps; others choose their own."))
        col.addView(choiceRow(c, Settings.STREAM_QUALITIES, Settings.streamKbps(c)) { Settings.setStreamKbps(c, it) })

        col.addView(sectionTitle(c, h, "Download quality"))
        col.addView(choiceRow(c, Settings.DOWNLOAD_QUALITIES, Settings.downloadKbps(c)) { Settings.setDownloadKbps(c, it) })

        col.addView(sectionTitle(c, h, "Queue"))
        col.addView(switchRow(c, h, "Keep playing similar songs", "When the queue ends, add songs like the last one", Settings.radio(c)) { _, on ->
            Settings.setRadio(c, on)
        })

        col.addView(sectionTitle(c, h, "Start page"))
        col.addView(note(c, h, "Trending songs from JioSaavn in these languages."))
        val langs = LinearLayout(c).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, px(6), 0, 0) }
        for ((code, label) in Settings.LANGUAGES) {
            lateinit var chipView: TextView
            chipView = chip(c, label) {
                val on = !Settings.language(c, code)
                Settings.setLanguage(c, code, on)
                styleChip(chipView, on)
            }
            styleChip(chipView, Settings.language(c, code))
            langs.addView(chipView, LinearLayout.LayoutParams(-2, px(40)).apply { marginEnd = px(8) })
        }
        col.addView(langs)

        col.addView(sectionTitle(c, h, "Downloads"))
        val n = Downloads.all().size
        col.addView(note(c, h, if (n == 0) "No downloaded songs." else "$n songs · ${Downloads.totalBytes() / (1024 * 1024)} MB in ${Downloads.SHARED_NAME}. Any music app can play them, and they show up in DriveDeck's Local library. Downloads play without internet and include lyrics when the provider has them."))
        if (n > 0) {
            val del = chip(c, "Delete all downloads") {
                Downloads.deleteAll()
                flash("Downloads deleted")
                buildSettings()
            }
            styleChip(del, false)
            col.addView(del, LinearLayout.LayoutParams(-2, px(40)).apply { topMargin = px(8) })
        }

        col.addView(sectionTitle(c, h, "About"))
        col.addView(note(c, h, "Songs come from the providers' public web APIs, as open-source players such as BlackHole, ViMusic and InnerTune use them. They can change without notice; if one stops working, turn it off or try another. Lyrics need the Lyrics plugin."))
        applyColors(force = true)
    }

    private fun sectionTitle(c: Context, h: PluginHost, text: String) = TextView(c).apply {
        this.text = text
        textSize = 14f
        typeface = Typeface.DEFAULT_BOLD
        isAllCaps = true
        setTextColor(h.textSecondaryColor())
        setPadding(0, px(22), 0, px(4))
    }

    private fun note(c: Context, h: PluginHost, text: String) = TextView(c).apply {
        this.text = text
        textSize = 13f
        setTextColor(h.textSecondaryColor())
    }

    private val switches = ArrayList<Switch>()

    private fun switchRow(c: Context, h: PluginHost, title: String, sub: String, on: Boolean, onChange: (Switch, Boolean) -> Unit): View {
        val row = LinearLayout(c).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, px(10), 0, px(4))
        }
        val texts = LinearLayout(c).apply { orientation = LinearLayout.VERTICAL }
        texts.addView(TextView(c).apply { text = title; textSize = 16f; typeface = Typeface.DEFAULT_BOLD; setTextColor(h.textPrimaryColor()) })
        texts.addView(TextView(c).apply { text = sub; textSize = 12f; setTextColor(h.textSecondaryColor()) })
        row.addView(texts, LinearLayout.LayoutParams(0, -2, 1f))
        val sw = Switch(c).apply {
            isChecked = on
            setOnCheckedChangeListener { v, checked -> onChange(v as Switch, checked) }
        }
        switches += sw
        row.addView(sw, LinearLayout.LayoutParams(-2, -2).apply { marginStart = px(8) })
        row.setOnClickListener { sw.toggle() }
        return row
    }

    private fun choiceRow(c: Context, values: IntArray, current: Int, onPick: (Int) -> Unit): View {
        val row = LinearLayout(c).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, px(8), 0, 0) }
        val chips = ArrayList<TextView>()
        for (v in values) {
            val chip = chip(c, "$v kbps") {
                onPick(v)
                chips.forEach { ch -> styleChip(ch, ch.tag == v) }
            }
            chip.tag = v
            chips += chip
            styleChip(chip, v == current)
            row.addView(chip, LinearLayout.LayoutParams(-2, px(40)).apply { marginEnd = px(8) })
        }
        return row
    }

    // ------------------------------------------------------------------ colours

    override fun onColorsChanged() = applyColors(force = false)

    override fun onDriveUpdate(speedKmh: Float?, bearing: Float?) = Unit

    /** Called on every accent change (speed colours): cheap unless something actually changed. */
    private fun applyColors(force: Boolean) {
        val h = host ?: return
        val accent = h.accentColor()
        val theme = (h.textPrimaryColor().toLong() shl 32) xor h.surfaceColor().toLong() xor (h.backgroundColor().toLong() shl 7)
        if (!force && accent == shownAccent && theme == shownTheme) return
        val themeChanged = force || theme != shownTheme
        shownAccent = accent
        shownTheme = theme
        val primary = ColorStateList.valueOf(h.textPrimaryColor())
        if (themeChanged) {
            searchEdit?.apply {
                setTextColor(h.textPrimaryColor())
                setHintTextColor(h.textSecondaryColor())
                background = GradientDrawable().apply { cornerRadius = 22 * dp; setColor(soft(h)) }
            }
            topIcons.forEach { it.imageTintList = ColorStateList.valueOf(h.textSecondaryColor()) }
            nowIcons.forEach { it.imageTintList = primary }
            nowBar?.background = GradientDrawable().apply { cornerRadius = 16 * dp; setColor(soft(h)) }
            nowTitle?.setTextColor(h.textPrimaryColor())
            nowSub?.setTextColor(h.textSecondaryColor())
            message?.setTextColor(h.textSecondaryColor())
            flashView?.apply {
                setTextColor(h.backgroundColor())
                background = GradientDrawable().apply { cornerRadius = 20 * dp; setColor(h.textPrimaryColor()) }
            }
        }
        for (chip in kindChips) styleChip(chip, chip.tag == kind)
        nowPlay?.apply {
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(accent) }
            imageTintList = ColorStateList.valueOf(h.backgroundColor())
        }
        progress?.color = accent
        progress?.track = soft(h)
        val states = arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf())
        for (sw in switches) {
            sw.thumbTintList = ColorStateList(states, intArrayOf(accent, h.textSecondaryColor()))
            sw.trackTintList = ColorStateList(states, intArrayOf((accent and 0x00FFFFFF) or 0x66000000, (h.textSecondaryColor() and 0x00FFFFFF) or 0x44000000))
        }
        tabsRow?.let { row -> for (i in 0 until row.childCount) (row.getChildAt(i) as? TextView)?.let { styleChip(it, it.isSelected) } }
        adapter?.notifyDataSetChanged()
        renderNowDownload()
    }

    // ------------------------------------------------------------------ building blocks

    private fun iconButton(c: Context, icon: Int, label: String, onClick: () -> Unit) = ImageView(c).apply {
        setImageDrawable(c.getDrawable(icon))
        scaleType = ImageView.ScaleType.CENTER
        contentDescription = label
        background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(0x00000000) }
        setOnClickListener { onClick() }
        nowIcons += this
    }

    private fun chip(c: Context, label: String, onClick: () -> Unit) = TextView(c).apply {
        text = label
        textSize = 14f
        typeface = Typeface.DEFAULT_BOLD
        isSingleLine = true
        gravity = Gravity.CENTER
        setPadding(px(14), 0, px(14), 0)
        setOnClickListener { onClick() }
    }

    private fun styleChip(chip: TextView, selected: Boolean) {
        val h = host ?: return
        chip.isSelected = selected
        chip.setTextColor(if (selected) h.backgroundColor() else h.textPrimaryColor())
        chip.background = GradientDrawable().apply {
            cornerRadius = 20 * dp
            setColor(if (selected) h.accentColor() else soft(h))
        }
    }

    /** Text colour at low alpha: a surface that works on light and dark themes. */
    private fun soft(h: PluginHost) = (h.textPrimaryColor() and 0x00FFFFFF) or 0x16000000

    private fun flash(text: String) {
        val v = flashView ?: return
        v.text = text
        v.visibility = View.VISIBLE
        v.removeCallbacks(hideFlash)
        v.postDelayed(hideFlash, 2200)
    }

    private val hideFlash = Runnable { flashView?.visibility = View.GONE }

    private fun hideKeyboard() {
        val e = searchEdit ?: return
        (e.context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager)?.hideSoftInputFromWindow(e.windowToken, 0)
        e.clearFocus()
    }

    private fun time(ms: Long): String {
        val s = ms / 1000
        return "%d:%02d".format(s / 60, s % 60)
    }

    private fun px(v: Int) = (v * dp).toInt()

    /** Thin playback progress line under the now-playing bar. */
    private class ProgressLine(c: Context) : View(c) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        var color = 0
        var track = 0
        var fraction = 0f
            set(v) { if (field != v) { field = v; invalidate() } }

        override fun onDraw(canvas: Canvas) {
            val r = height / 2f
            paint.color = track
            canvas.drawRoundRect(0f, 0f, width.toFloat(), height.toFloat(), r, r, paint)
            if (fraction <= 0f) return
            paint.color = color
            canvas.drawRoundRect(0f, 0f, width * fraction, height.toFloat(), r, r, paint)
        }
    }

    private companion object {
        const val SECTION = 8
    }
}
