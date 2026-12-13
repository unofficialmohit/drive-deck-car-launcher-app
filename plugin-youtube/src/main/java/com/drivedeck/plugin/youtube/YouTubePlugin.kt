package com.drivedeck.plugin.youtube

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Outline
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.text.InputType
import android.text.TextUtils
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.AbsListView
import android.widget.BaseAdapter
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.GridView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import com.drivedeck.plugin.api.DriveDeckPlugin
import com.drivedeck.plugin.api.PluginHost

/** DriveDeck plugin: search YouTube, play with related videos queued, download. */
class YouTubePlugin : DriveDeckPlugin, PluginHost.Listener {
    private enum class Page { HOME, RESULTS, QUEUE, DOWNLOADS, SETTINGS }

    private var ctx: Context? = null
    private var host: PluginHost? = null
    private var dp = 1f
    private fun px(v: Int) = (v * dp).toInt()

    private var page = Page.HOME
    private var returnPage = Page.HOME
    private var query = ""
    private val results = ArrayList<Video>()
    private var next: Any? = null
    private var loading = false
    private var searchGen = 0
    private var suggestGen = 0
    private var feedGen = 0
    private var feedLoading = false
    private var feedError: String? = null
    /** Cards on the home page, to refresh their download buttons. */
    private val homeCards = ArrayList<Pair<Card, Video>>()

    private var searchEdit: EditText? = null
    private var clearBtn: ImageView? = null
    private var backBtn: ImageView? = null
    private val topIcons = ArrayList<ImageView>()
    private var grid: GridView? = null
    private var list: ListView? = null
    private var homeScroll: ScrollView? = null
    private var settingsScroll: ScrollView? = null
    private var message: TextView? = null
    private var spinner: ProgressBar? = null
    private var suggestBox: LinearLayout? = null
    private var suggestList: ListView? = null
    private var flashView: TextView? = null
    private var menuLayer: FrameLayout? = null
    private var resumeBar: LinearLayout? = null
    private var resumeTitle: TextView? = null
    private var resumeSub: TextView? = null
    private var resumeThumb: ImageView? = null
    private var resumeBtn: TextView? = null
    private val gridAdapter = GridAdapter()
    private val rowAdapter = RowAdapter()
    private val suggestAdapter = SuggestAdapter()
    private val switches = ArrayList<Switch>()

    // ------------------------------------------------------------------ lifecycle

    override fun createView(context: Context, host: PluginHost): View {
        ctx = context
        this.host = host
        dp = context.resources.displayMetrics.density
        Connectivity.init(context)
        Downloads.init(context)
        Downloads.host = host
        Session.attach(context, host)
        Session.onMessage = { flash(it) }

        val root = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        root.addView(buildTopBar(context), LinearLayout.LayoutParams(-1, px(52)))

        val body = FrameLayout(context)
        root.addView(body, LinearLayout.LayoutParams(-1, 0, 1f).apply { topMargin = px(10) })

        grid = GridView(context).apply {
            numColumns = GridView.AUTO_FIT
            columnWidth = px(290)
            stretchMode = GridView.STRETCH_COLUMN_WIDTH
            horizontalSpacing = px(14)
            verticalSpacing = px(16)
            selector = ColorDrawable(0)
            cacheColorHint = 0
            isVerticalScrollBarEnabled = false
            adapter = gridAdapter
            setOnItemClickListener { _, _, pos, _ -> results.getOrNull(pos)?.let { play(it) } }
            setOnItemLongClickListener { _, _, pos, _ -> results.getOrNull(pos)?.let { showMenu(it) }; true }
            setOnScrollListener(object : AbsListView.OnScrollListener {
                override fun onScrollStateChanged(view: AbsListView?, state: Int) {
                    if (state != AbsListView.OnScrollListener.SCROLL_STATE_IDLE) hideKeyboard()
                }
                override fun onScroll(v: AbsListView?, first: Int, visible: Int, total: Int) {
                    if (page == Page.RESULTS && total > 0 && first + visible >= total - 6) loadMore()
                }
            })
        }
        body.addView(grid, FrameLayout.LayoutParams(-1, -1))
        list = ListView(context).apply {
            divider = null
            dividerHeight = 0
            selector = ColorDrawable(0)
            cacheColorHint = 0
            isVerticalScrollBarEnabled = false
            adapter = rowAdapter
            visibility = View.GONE
        }
        body.addView(list, FrameLayout.LayoutParams(-1, -1))
        homeScroll = ScrollView(context).apply { isVerticalScrollBarEnabled = false; visibility = View.GONE }
        body.addView(homeScroll, FrameLayout.LayoutParams(-1, -1))
        settingsScroll = ScrollView(context).apply { isVerticalScrollBarEnabled = false; visibility = View.GONE }
        body.addView(settingsScroll, FrameLayout.LayoutParams(-1, -1))
        message = TextView(context).apply {
            textSize = 17f
            gravity = Gravity.CENTER
            setPadding(px(40), px(20), px(40), px(20))
            visibility = View.GONE
        }
        body.addView(message, FrameLayout.LayoutParams(-1, -1))
        spinner = ProgressBar(context).apply { visibility = View.GONE }
        body.addView(spinner, FrameLayout.LayoutParams(px(48), px(48), Gravity.CENTER))

        suggestBox = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL; visibility = View.GONE; elevation = 12 * dp }
        suggestList = ListView(context).apply {
            divider = null
            selector = ColorDrawable(0)
            adapter = suggestAdapter
            setOnItemClickListener { _, _, pos, _ -> suggestAdapter.items.getOrNull(pos)?.let { searchEdit?.setText(it.first); search(it.first) } }
        }
        suggestBox!!.addView(suggestList, LinearLayout.LayoutParams(-1, -2))
        body.addView(suggestBox, FrameLayout.LayoutParams(-1, -2, Gravity.TOP).apply { setMargins(px(52), 0, px(170), 0) })

        flashView = TextView(context).apply {
            textSize = 15f
            setPadding(px(18), px(10), px(18), px(10))
            visibility = View.GONE
            elevation = 16 * dp
        }
        body.addView(flashView, FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply { bottomMargin = px(10) })
        menuLayer = FrameLayout(context).apply {
            visibility = View.GONE
            setBackgroundColor(0x88000000.toInt())
            setOnClickListener { visibility = View.GONE }
            elevation = 20 * dp
        }
        body.addView(menuLayer, FrameLayout.LayoutParams(-1, -1))

        root.addView(buildResumeBar(context), LinearLayout.LayoutParams(-1, px(64)).apply { topMargin = px(8) })

        host.addListener(this)
        Downloads.addListener(downloadsListener)
        Session.addListener(sessionListener)
        applyColors()
        showPage(Page.HOME)
        renderResume()
        return root
    }

    override fun onResume() = renderResume()

    override fun onPause() = hideKeyboard()

    override fun onDestroy() {
        hideKeyboard()
        host?.removeListener(this)
        Downloads.removeListener(downloadsListener)
        Session.removeListener(sessionListener)
        Session.detach()
        searchGen++; suggestGen++; feedGen++
        feedLoading = false
        homeCards.clear()
        ctx = null
        host = null
    }

    private val downloadsListener: () -> Unit = {
        Downloads.lastMessage?.let { flash(it); Downloads.lastMessage = null }
        gridAdapter.notifyDataSetChanged()
        if (page == Page.DOWNLOADS) renderRows()
        if (page == Page.HOME) homeCards.forEach { (card, v) -> bindCard(card, v) }
    }

    private val sessionListener: () -> Unit = {
        renderResume()
        if (page == Page.QUEUE) renderRows()
    }

    // ------------------------------------------------------------------ top bar

    private fun buildTopBar(c: Context): View {
        val bar = LinearLayout(c).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        backBtn = iconButton(c, R.drawable.ic_back, "Back") { goBack() }.also { it.visibility = View.GONE }
        bar.addView(backBtn, LinearLayout.LayoutParams(px(46), px(46)).apply { marginEnd = px(6) })

        val box = FrameLayout(c)
        searchEdit = EditText(c).apply {
            hint = "Search YouTube"
            textSize = 16f
            isSingleLine = true
            inputType = InputType.TYPE_CLASS_TEXT
            imeOptions = EditorInfo.IME_ACTION_SEARCH or EditorInfo.IME_FLAG_NO_EXTRACT_UI or EditorInfo.IME_FLAG_NO_FULLSCREEN
            setPadding(px(44), 0, px(44), 0)
            setOnEditorActionListener { _, action, ev ->
                val enter = ev?.keyCode == KeyEvent.KEYCODE_ENTER && ev.action == KeyEvent.ACTION_DOWN
                if (action == EditorInfo.IME_ACTION_SEARCH || enter) { search(text.toString()); true } else false
            }
            setOnFocusChangeListener { _, has -> if (has) suggest(text.toString()) else Bg.main.postDelayed({ hideSuggestions() }, 150) }
            setOnClickListener { suggest(text.toString()) }
            addTextChangedListener(object : android.text.TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, d: Int) = Unit
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, d: Int) = Unit
                override fun afterTextChanged(s: android.text.Editable?) {
                    clearBtn?.visibility = if (s.isNullOrEmpty()) View.GONE else View.VISIBLE
                    if (hasFocus()) suggest(s?.toString().orEmpty())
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
                searchEdit?.requestFocus()
                showKeyboard()
            }
        }
        topIcons += clearBtn!!
        box.addView(clearBtn, FrameLayout.LayoutParams(px(44), -1, Gravity.END))
        bar.addView(box, LinearLayout.LayoutParams(0, -1, 1f))

        for ((icon, label, target) in listOf(
            Triple(R.drawable.ic_queue, "Queue", Page.QUEUE),
            Triple(R.drawable.ic_download, "Downloads", Page.DOWNLOADS),
            Triple(R.drawable.ic_settings, "Settings", Page.SETTINGS),
        )) {
            bar.addView(iconButton(c, icon, label) { openSide(target) }, LinearLayout.LayoutParams(px(46), px(46)).apply { marginStart = px(8) })
        }
        return bar
    }

    private fun openSide(target: Page) {
        hideKeyboard()
        hideSuggestions()
        if (page == target) { goBack(); return }
        if (page == Page.HOME || page == Page.RESULTS) returnPage = page
        showPage(target)
    }

    private fun goBack() {
        hideKeyboard()
        hideSuggestions()
        when (page) {
            Page.RESULTS -> { query = ""; searchEdit?.setText(""); showPage(Page.HOME) }
            Page.QUEUE, Page.DOWNLOADS, Page.SETTINGS -> showPage(returnPage)
            Page.HOME -> Unit
        }
    }

    private fun showPage(p: Page) {
        page = p
        backBtn?.visibility = if (p == Page.HOME) View.GONE else View.VISIBLE
        grid?.visibility = if (p == Page.RESULTS) View.VISIBLE else View.GONE
        list?.visibility = if (p == Page.QUEUE || p == Page.DOWNLOADS) View.VISIBLE else View.GONE
        homeScroll?.visibility = if (p == Page.HOME) View.VISIBLE else View.GONE
        settingsScroll?.visibility = if (p == Page.SETTINGS) View.VISIBLE else View.GONE
        message?.visibility = View.GONE
        spinner?.visibility = if (p == Page.RESULTS && loading && results.isEmpty()) View.VISIBLE else View.GONE
        when (p) {
            Page.HOME -> buildHome()
            Page.RESULTS -> { gridAdapter.notifyDataSetChanged(); if (results.isEmpty() && !loading) showMessage("No videos found") }
            Page.QUEUE, Page.DOWNLOADS -> renderRows()
            Page.SETTINGS -> buildSettings()
        }
    }

    // ------------------------------------------------------------------ search

    private fun search(text: String) {
        val c = ctx ?: return
        val q = text.trim()
        if (q.isEmpty()) return
        hideKeyboard()
        hideSuggestions()
        if (Settings.saveHistory(c)) History.add(c, q)
        query = q
        results.clear()
        next = null
        loading = true
        showPage(Page.RESULTS)
        grid?.setSelection(0)
        val gen = ++searchGen
        Bg.run {
            val r = runCatching { Sources.search(c, q, null) }
            Bg.main.post {
                if (gen != searchGen) return@post
                loading = false
                spinner?.visibility = View.GONE
                r.onSuccess {
                    results.addAll(it.items.distinctBy { v -> v.id })
                    next = it.next
                    gridAdapter.notifyDataSetChanged()
                    if (results.isEmpty()) showMessage("No videos found for \"$q\"")
                }.onFailure { e ->
                    showMessage(
                        when {
                            !Connectivity.connected() -> "No internet connection.\nDownloaded videos still play: open Downloads."
                            Connectivity.isNetworkError(e) -> "Couldn't reach YouTube. The internet is slow or not working.\nSearch again in a moment."
                            else -> "Search failed: ${Connectivity.describe(e)}\nTry another source in settings."
                        },
                    )
                }
            }
        }
    }

    private fun loadMore() {
        val c = ctx ?: return
        val n = next ?: return
        if (loading) return
        loading = true
        val gen = searchGen
        val q = query
        Bg.run {
            val r = runCatching { Sources.search(c, q, n) }
            Bg.main.post {
                if (gen != searchGen) return@post
                loading = false
                r.onSuccess {
                    val have = results.map { v -> v.id }.toHashSet()
                    results.addAll(it.items.filter { v -> have.add(v.id) })
                    next = it.next
                    gridAdapter.notifyDataSetChanged()
                    // Connection trouble: keep the page so scrolling down tries again.
                }.onFailure { e -> if (!Connectivity.isNetworkError(e)) next = null }
            }
        }
    }

    private fun suggest(text: String) {
        val c = ctx ?: return
        val q = text.trim()
        val gen = ++suggestGen
        if (q.isEmpty()) {
            showSuggestions(History.all(c).take(8).map { it to true })
            return
        }
        val past = History.all(c).filter { it.startsWith(q, ignoreCase = true) && !it.equals(q, true) }.take(3)
        showSuggestions(past.map { it to true })
        Bg.main.postDelayed({
            if (gen != suggestGen) return@postDelayed
            Bg.run {
                val s = runCatching { Sources.suggestions(c, q) }.getOrDefault(emptyList())
                Bg.main.post {
                    if (gen != suggestGen || searchEdit?.hasFocus() != true) return@post
                    showSuggestions(past.map { it to true } + s.filter { it !in past }.take(8 - past.size).map { it to false })
                }
            }
        }, 250)
    }

    private fun showSuggestions(items: List<Pair<String, Boolean>>) {
        suggestAdapter.items = items
        suggestAdapter.notifyDataSetChanged()
        suggestBox?.visibility = if (items.isEmpty() || searchEdit?.hasFocus() != true) View.GONE else View.VISIBLE
    }

    private fun hideSuggestions() {
        suggestGen++
        suggestBox?.visibility = View.GONE
    }

    // ------------------------------------------------------------------ playing

    private fun play(v: Video) {
        hideKeyboard()
        hideSuggestions()
        val saved = Downloads.get(v.id)
        if (saved != null) Session.playFile(saved.video, saved.file) else Session.play(listOf(v), 0)
    }

    private fun buildResumeBar(c: Context): View {
        val bar = LinearLayout(c).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(px(8), px(6), px(12), px(6))
            visibility = View.GONE
            setOnClickListener { if (Session.current != null) Session.playAt(Session.index) }
        }
        resumeThumb = ImageView(c).apply { scaleType = ImageView.ScaleType.CENTER_CROP; rounded(this, 8f) }
        bar.addView(resumeThumb, LinearLayout.LayoutParams(px(92), px(52)))
        val texts = LinearLayout(c).apply { orientation = LinearLayout.VERTICAL; setPadding(px(12), 0, px(8), 0) }
        resumeTitle = TextView(c).apply { textSize = 15f; typeface = Typeface.DEFAULT_BOLD; isSingleLine = true; ellipsize = TextUtils.TruncateAt.END }
        resumeSub = TextView(c).apply { textSize = 12f; isSingleLine = true; ellipsize = TextUtils.TruncateAt.END }
        texts.addView(resumeTitle); texts.addView(resumeSub)
        bar.addView(texts, LinearLayout.LayoutParams(0, -2, 1f))
        resumeBtn = chip(c, "Resume") { if (Session.current != null) Session.playAt(Session.index) }
        bar.addView(resumeBtn, LinearLayout.LayoutParams(-2, px(40)))
        resumeBar = bar
        return bar
    }

    private fun renderResume() {
        val c = ctx ?: return
        val h = host ?: return
        val v = Session.current
        val bar = resumeBar ?: return
        if (v == null || Session.isOpen) { bar.visibility = View.GONE; return }
        bar.visibility = View.VISIBLE
        bar.background = GradientDrawable().apply { cornerRadius = 16 * dp; setColor(soft(h)) }
        resumeTitle?.text = v.title
        resumeTitle?.setTextColor(h.textPrimaryColor())
        val upcoming = Session.queue.size - Session.index - 1
        resumeSub?.text = listOf(v.channel, if (upcoming > 0) "$upcoming up next" else "").filter { it.isNotBlank() }.joinToString(" · ")
        resumeSub?.setTextColor(h.textSecondaryColor())
        resumeThumb?.let { Thumbs.load(c, it, v.thumb) }
        resumeBtn?.let { styleChip(it, true) }
    }

    // ------------------------------------------------------------------ home

    private fun buildHome() {
        val c = ctx ?: return
        val h = host ?: return
        val col = LinearLayout(c).apply { orientation = LinearLayout.VERTICAL; setPadding(px(4), 0, px(4), px(20)) }
        val history = if (Settings.saveHistory(c)) History.all(c) else emptyList()
        if (history.isNotEmpty()) {
            col.addView(sectionTitle(c, h, "Recent searches").apply { setPadding(0, px(4), 0, px(4)) })
            val flow = Flow(c, px(8))
            for (q in history.take(10)) flow.addView(chip(c, q) { searchEdit?.setText(q); search(q) }.also { styleChip(it, false) }, ViewGroup.LayoutParams(-2, px(40)))
            col.addView(flow)
        }

        // Suggested videos (saved copy first; a fresh one loads behind it).
        val feed = Feed.cached(c)
        val online = Connectivity.connected()
        if (online && !feedLoading && Feed.stale(c)) refreshFeed()
        val head = LinearLayout(c).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.BOTTOM }
        head.addView(sectionTitle(c, h, "Suggested for you"), LinearLayout.LayoutParams(0, -2, 1f))
        head.addView(
            chip(c, if (feedLoading) "Updating…" else "Refresh") { if (!feedLoading) { refreshFeed(); buildHome() } }.also { styleChip(it, false) },
            LinearLayout.LayoutParams(-2, px(36)),
        )
        col.addView(head)
        val status = when {
            !online -> if (feed.isEmpty()) "No internet connection. Suggestions appear once you're online." else "Offline: showing saved suggestions."
            feed.isEmpty() && feedLoading -> "Finding videos for you…"
            feed.isEmpty() && feedError != null -> "Couldn't load suggestions: $feedError"
            else -> null
        }
        if (status != null) col.addView(note(c, h, status))
        homeCards.clear()
        if (feed.isNotEmpty()) {
            val grid = CardGrid(c, px(290), px(14), px(18))
            for (v in feed) {
                val card = Card(c)
                bindCard(card, v)
                card.root.setOnClickListener { play(v) }
                card.root.setOnLongClickListener { showMenu(v); true }
                grid.addView(card.root)
                homeCards += card to v
            }
            col.addView(grid, LinearLayout.LayoutParams(-1, -2).apply { topMargin = px(8) })
        }

        val saved = Downloads.all()
        if (saved.isNotEmpty()) {
            col.addView(sectionTitle(c, h, "Downloaded"))
            val flow = Flow(c, px(8))
            for (e in saved.take(12)) flow.addView(chip(c, e.video.title.take(40)) { Session.playFile(e.video, e.file) }.also { styleChip(it, false) }, ViewGroup.LayoutParams(-2, px(40)))
            col.addView(flow)
        }
        val scroll = homeScroll
        val y = scroll?.scrollY ?: 0
        scroll?.removeAllViews()
        scroll?.addView(col)
        scroll?.post { scroll.scrollTo(0, y) }
    }

    private fun refreshFeed() {
        val c = ctx ?: return
        feedLoading = true
        feedError = null
        val g = ++feedGen
        Bg.run {
            val r = runCatching { Feed.fetch(c) }
            Bg.main.post {
                if (g != feedGen) return@post
                feedLoading = false
                feedError = r.exceptionOrNull()?.let { Connectivity.describe(it) }
                if (page == Page.HOME) buildHome()
            }
        }
    }

    // ------------------------------------------------------------------ long-press menu

    private fun showMenu(v: Video) {
        val c = ctx ?: return
        val h = host ?: return
        val layer = menuLayer ?: return
        layer.removeAllViews()
        val card = LinearLayout(c).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(px(18), px(16), px(18), px(12))
            background = GradientDrawable().apply { cornerRadius = 20 * dp; setColor(h.surfaceColor()) }
            isClickable = true
        }
        card.addView(TextView(c).apply {
            text = v.title; textSize = 16f; typeface = Typeface.DEFAULT_BOLD; setTextColor(h.textPrimaryColor())
            maxLines = 2; ellipsize = TextUtils.TruncateAt.END
        })
        card.addView(TextView(c).apply { text = v.channel; textSize = 13f; setTextColor(h.textSecondaryColor()); setPadding(0, px(2), 0, px(8)) })
        fun action(label: String, icon: Int, run: () -> Unit) {
            val row = LinearLayout(c).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, px(4), 0, px(4))
                setOnClickListener { layer.visibility = View.GONE; run() }
            }
            row.addView(ImageView(c).apply {
                setImageDrawable(c.getDrawable(icon)); imageTintList = ColorStateList.valueOf(h.textPrimaryColor()); scaleType = ImageView.ScaleType.CENTER
            }, LinearLayout.LayoutParams(px(40), px(44)))
            row.addView(TextView(c).apply { text = label; textSize = 16f; setTextColor(h.textPrimaryColor()); setPadding(px(10), 0, 0, 0) })
            card.addView(row, LinearLayout.LayoutParams(-1, px(50)))
        }
        action("Play", R.drawable.ic_play) { play(v) }
        action("Play next", R.drawable.ic_next) { Session.playNext(v); flash("Plays next") }
        action("Add to queue", R.drawable.ic_add) { Session.add(v); flash("Added to the queue") }
        action("Download (${Settings.qualityLabel(Settings.downloadQuality(c))})", R.drawable.ic_download) { download(v, null) }
        card.addView(TextView(c).apply { text = "Download as"; textSize = 12f; setTextColor(h.textSecondaryColor()); setPadding(0, px(8), 0, px(4)) })
        val flow = Flow(c, px(6))
        for (q in Settings.DOWNLOAD_QUALITIES) {
            flow.addView(chip(c, Settings.qualityLabel(q)) { layer.visibility = View.GONE; download(v, q) }.also { styleChip(it, false) }, ViewGroup.LayoutParams(-2, px(38)))
        }
        card.addView(flow)
        val scroll = ScrollView(c).apply { addView(card) }
        layer.addView(scroll, FrameLayout.LayoutParams(px(460), -2, Gravity.CENTER))
        layer.visibility = View.VISIBLE
    }

    private fun download(v: Video, height: Int?) {
        if (Downloads.get(v.id) != null && height == null) { flash("Already downloaded"); return }
        Downloads.start(v, height)
        flash("Downloading ${v.title}")
    }

    // ------------------------------------------------------------------ grid

    /** Fills a video card (results grid and the home page's suggestions). */
    private fun bindCard(holder: Card, v: Video) {
        val c = holder.root.context
        val h = host ?: return
        Thumbs.load(ctx ?: c, holder.thumb, v.thumb)
        holder.duration.text = if (v.live) "LIVE" else formatDuration(v.durationSec)
        holder.duration.visibility = if (v.live || v.durationSec > 0) View.VISIBLE else View.GONE
        holder.duration.background = GradientDrawable().apply { cornerRadius = 4 * dp; setColor(if (v.live) 0xFFCC0000.toInt() else 0xCC000000.toInt()) }
        holder.title.text = v.title
        holder.title.setTextColor(h.textPrimaryColor())
        holder.meta.text = listOf(v.channel, formatViews(v.views), v.uploaded.orEmpty()).filter { it.isNotBlank() }.joinToString(" · ")
        holder.meta.setTextColor(h.textSecondaryColor())
        val pct = Downloads.progress[v.id]
        val done = Downloads.get(v.id) != null
        holder.pct.visibility = if (pct != null) View.VISIBLE else View.GONE
        holder.dl.visibility = if (pct != null) View.GONE else View.VISIBLE
        if (pct != null) {
            holder.pct.text = if (pct < 0) "…" else "$pct%"
            holder.pct.setTextColor(h.accentColor())
            holder.pct.setOnClickListener { Downloads.cancel(v.id); flash("Download cancelled") }
        } else {
            holder.dl.setImageDrawable(c.getDrawable(if (done) R.drawable.ic_done else R.drawable.ic_download))
            holder.dl.imageTintList = ColorStateList.valueOf(if (done) h.accentColor() else h.textPrimaryColor())
            holder.dl.contentDescription = if (done) "Downloaded" else "Download"
            holder.dl.setOnClickListener { if (done) flash("Downloaded: plays offline") else download(v, null) }
        }
        holder.more.imageTintList = ColorStateList.valueOf(h.textSecondaryColor())
        holder.more.setOnClickListener { showMenu(v) }
    }

    private inner class GridAdapter : BaseAdapter() {
        override fun getCount() = if (page == Page.RESULTS) results.size else 0
        override fun getItem(position: Int) = results[position]
        override fun getItemId(position: Int) = position.toLong()

        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
            val c = parent.context
            val holder = (convertView?.tag as? Card) ?: Card(c)
            bindCard(holder, results[position])
            return holder.root
        }
    }

    private inner class Card(c: Context) {
        val root = LinearLayout(c).apply { orientation = LinearLayout.VERTICAL }
        val thumb = ImageView(c).apply { scaleType = ImageView.ScaleType.CENTER_CROP; setBackgroundColor(0x22808080) }
        val duration = TextView(c).apply { textSize = 12f; typeface = Typeface.DEFAULT_BOLD; setTextColor(Color.WHITE); setPadding(px(6), px(2), px(6), px(2)) }
        val title = TextView(c).apply { textSize = 15f; typeface = Typeface.DEFAULT_BOLD; maxLines = 2; ellipsize = TextUtils.TruncateAt.END }
        val meta = TextView(c).apply { textSize = 12f; isSingleLine = true; ellipsize = TextUtils.TruncateAt.END }
        val dl = ImageView(c).apply { scaleType = ImageView.ScaleType.CENTER }
        val pct = TextView(c).apply { textSize = 13f; typeface = Typeface.DEFAULT_BOLD; gravity = Gravity.CENTER }
        val more = ImageView(c).apply { scaleType = ImageView.ScaleType.CENTER; setImageDrawable(c.getDrawable(R.drawable.ic_more)); contentDescription = "More" }

        init {
            val frame = Ratio(c)
            frame.addView(thumb, FrameLayout.LayoutParams(-1, -1))
            frame.addView(duration, FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.END).apply { setMargins(0, 0, px(6), px(6)) })
            rounded(frame, 12f)
            root.addView(frame, LinearLayout.LayoutParams(-1, -2))
            val row = LinearLayout(c).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, px(6), 0, 0) }
            val texts = LinearLayout(c).apply { orientation = LinearLayout.VERTICAL }
            texts.addView(title); texts.addView(meta)
            row.addView(texts, LinearLayout.LayoutParams(0, -2, 1f))
            val btn = FrameLayout(c)
            btn.addView(dl, FrameLayout.LayoutParams(-1, -1))
            btn.addView(pct, FrameLayout.LayoutParams(-1, -1))
            row.addView(btn, LinearLayout.LayoutParams(px(44), px(44)))
            row.addView(more, LinearLayout.LayoutParams(px(32), px(44)))
            root.addView(row)
            root.tag = this
        }
    }

    // ------------------------------------------------------------------ queue & downloads

    private class Row(val video: Video, val sub: String, val current: Boolean, val onClick: () -> Unit,
                      val action: Int?, val actionLabel: String, val onAction: (() -> Unit)?, val progress: String? = null)

    private val rows = ArrayList<Any>()

    private fun renderRows() {
        if (ctx == null) return
        rows.clear()
        if (page == Page.QUEUE) {
            if (Session.queue.isEmpty()) {
                rows += "The queue is empty. Play a video: related videos are added automatically."
            } else {
                rows += Header("Queue · ${Session.queue.size} videos", if (Session.queue.size > Session.index + 1) "Clear up next" else null) { Session.clearUpcoming() }
                Session.queue.forEachIndexed { i, v ->
                    val now = i == Session.index
                    rows += Row(v, listOf(v.channel, formatDuration(v.durationSec)).filter { it.isNotBlank() }.joinToString(" · "), now,
                        { Session.playAt(i) }, if (now) null else R.drawable.ic_close, "Remove", if (now) null else ({ Session.remove(i) }))
                }
            }
        } else {
            val active = Downloads.active.values.toList()
            val saved = Downloads.all()
            rows += Header("Saved to ${Downloads.VIDEO_FOLDER} (audio: ${Downloads.AUDIO_FOLDER}) · ${Downloads.totalBytes() / (1024 * 1024)} MB", null) {}
            if (active.isEmpty() && saved.isEmpty()) rows += "No downloads yet. Tap the download button on any video."
            for (v in active) {
                val p = Downloads.progress[v.id] ?: -1
                rows += Row(v, when { v.id in Downloads.waiting -> "Waiting for internet · ${p.coerceAtLeast(0)}%"; p < 0 -> "Preparing…"; else -> "Downloading $p%" }, false, {}, R.drawable.ic_close, "Cancel", { Downloads.cancel(v.id); flash("Download cancelled") }, if (p < 0) "…" else "$p%")
            }
            for (e in saved) {
                val what = if (e.audioOnly) "Audio" else if (e.height > 0) "${e.height}p" else "Video"
                rows += Row(e.video, "$what · ${e.file.length() / (1024 * 1024)} MB · ${e.file.parentFile?.name}", false,
                    { Session.playFile(e.video, e.file) }, R.drawable.ic_delete, "Delete", { Downloads.delete(e.video.id); flash("Deleted") })
            }
        }
        rowAdapter.notifyDataSetChanged()
    }

    private class Header(val text: String, val action: String?, val onAction: () -> Unit)

    private inner class RowAdapter : BaseAdapter() {
        override fun getCount() = rows.size
        override fun getItem(position: Int) = rows[position]
        override fun getItemId(position: Int) = position.toLong()
        override fun getViewTypeCount() = 3
        override fun getItemViewType(position: Int) = when (rows[position]) { is Row -> 0; is Header -> 1; else -> 2 }

        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
            val c = parent.context
            val h = host!!
            return when (val r = rows[position]) {
                is Row -> rowView(c, h, r)
                is Header -> LinearLayout(c).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(px(4), px(4), px(4), px(10))
                    addView(TextView(c).apply { text = r.text; textSize = 13f; setTextColor(h.textSecondaryColor()) }, LinearLayout.LayoutParams(0, -2, 1f))
                    if (r.action != null) addView(chip(c, r.action) { r.onAction() }.also { styleChip(it, false) }, LinearLayout.LayoutParams(-2, px(38)))
                }
                else -> TextView(c).apply {
                    text = r.toString(); textSize = 16f; gravity = Gravity.CENTER; setTextColor(h.textSecondaryColor()); setPadding(px(30), px(60), px(30), 0)
                }
            }
        }
    }

    private fun rowView(c: Context, h: PluginHost, r: Row): View {
        val row = LinearLayout(c).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(px(8), px(6), px(8), px(6))
            background = GradientDrawable().apply { cornerRadius = 14 * dp; setColor(if (r.current) soft(h) else 0) }
            setOnClickListener { r.onClick() }
        }
        val thumb = ImageView(c).apply { scaleType = ImageView.ScaleType.CENTER_CROP; setBackgroundColor(0x22808080) }
        rounded(thumb, 8f)
        Thumbs.load(ctx ?: c, thumb, r.video.thumb)
        row.addView(thumb, LinearLayout.LayoutParams(px(112), px(63)))
        val texts = LinearLayout(c).apply { orientation = LinearLayout.VERTICAL; setPadding(px(14), 0, px(8), 0) }
        texts.addView(TextView(c).apply {
            text = r.video.title; textSize = 15f; typeface = Typeface.DEFAULT_BOLD; maxLines = 2; ellipsize = TextUtils.TruncateAt.END
            setTextColor(if (r.current) h.accentColor() else h.textPrimaryColor())
        })
        texts.addView(TextView(c).apply { text = r.sub; textSize = 12f; isSingleLine = true; setTextColor(h.textSecondaryColor()) })
        row.addView(texts, LinearLayout.LayoutParams(0, -2, 1f))
        if (r.action != null && r.onAction != null) {
            row.addView(ImageView(c).apply {
                setImageDrawable(c.getDrawable(r.action)); imageTintList = ColorStateList.valueOf(h.textSecondaryColor())
                scaleType = ImageView.ScaleType.CENTER; contentDescription = r.actionLabel
                setOnClickListener { r.onAction.invoke() }
            }, LinearLayout.LayoutParams(px(48), px(48)))
        }
        return FrameLayout(c).apply { setPadding(0, 0, 0, px(6)); addView(row) }
    }

    // ------------------------------------------------------------------ settings

    private fun buildSettings() {
        val c = ctx ?: return
        val h = host ?: return
        switches.clear()
        val col = LinearLayout(c).apply { orientation = LinearLayout.VERTICAL; setPadding(px(8), 0, px(8), px(30)) }

        col.addView(sectionTitle(c, h, "Source"))
        col.addView(note(c, h, "Where search results and video links come from."))
        val current = Settings.source(c)
        col.addView(choiceRow(c, SourceId.values().map { it.label }, current.ordinal) { i ->
            Settings.setSource(c, SourceId.values()[i]); buildSettings()
        })
        col.addView(note(c, h, current.note).apply { setPadding(0, px(8), 0, 0) })
        when (current) {
            SourceId.DATA_API -> col.addView(textField(c, h, "API key", Settings.apiKey(c), "AIza…") { Settings.setApiKey(c, it) })
            SourceId.PIPED -> {
                col.addView(textField(c, h, "Piped API address", Settings.pipedUrl(c), Settings.DEFAULT_PIPED) { Settings.setPipedUrl(c, it) })
                col.addView(serverChips(c, Instances.piped(c), Settings.pipedUrl(c)) { Settings.setPipedUrl(c, it); buildSettings() })
            }
            SourceId.INVIDIOUS -> {
                col.addView(textField(c, h, "Invidious address", Settings.invidiousUrl(c), Settings.DEFAULT_INVIDIOUS) { Settings.setInvidiousUrl(c, it) })
                col.addView(serverChips(c, Instances.invidious(c), Settings.invidiousUrl(c)) { Settings.setInvidiousUrl(c, it); buildSettings() })
            }
            SourceId.NEWPIPE -> Unit
        }
        if (current != SourceId.NEWPIPE) {
            col.addView(switchRow(c, h, "Fall back to NewPipe", "If this source fails, use NewPipe instead.", Settings.fallback(c)) { _, on -> Settings.setFallback(c, on) })
        }

        col.addView(sectionTitle(c, h, "Update sources"))
        val engineNote = note(c, h, "Engine: ${Engines.info.ifBlank { "NewPipeExtractor ${Engines.builtInNewPipe()} (built in)" }}")
        col.addView(engineNote)
        col.addView(note(c, h, "Gets the newest NewPipe engine (when YouTube changes, NewPipe fixes reach the unit without reinstalling) and refreshes the Piped / Invidious server lists.").apply { setPadding(0, px(4), 0, 0) })
        val status = note(c, h, "")
        val buttons = LinearLayout(c).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, px(10), 0, 0) }
        var busy = false
        val update = chip(c, "Update sources") {
            if (busy) return@chip
            busy = true
            status.text = "Checking for updates…"
            Bg.run {
                val engine = runCatching { Engines.update(c) }.getOrElse { "Engine: couldn't check for updates (${Connectivity.describe(it)})." }
                val servers = runCatching { Instances.refresh(c) }.getOrElse { "Couldn't refresh the server lists." }
                Bg.main.post {
                    busy = false
                    lastUpdate = "$engine\n$servers"
                    if (ctx == null) return@post
                    flash(engine)
                    if (page == Page.SETTINGS) buildSettings()
                }
            }
        }
        styleChip(update, true)
        buttons.addView(update, LinearLayout.LayoutParams(-2, px(42)))
        if (Engines.info.contains("updated")) {
            val reset = chip(c, "Use built-in engine") { Engines.reset(c); Bg.run { Engines.get(c) }; flash("Using the built-in engine"); Bg.main.postDelayed({ buildSettings() }, 400) }
            styleChip(reset, false)
            buttons.addView(reset, LinearLayout.LayoutParams(-2, px(42)).apply { marginStart = px(8) })
        }
        col.addView(buttons)
        status.text = lastUpdate.orEmpty()
        status.setPadding(0, px(6), 0, 0)
        col.addView(status)

        col.addView(sectionTitle(c, h, "Player"))
        val vlc = runCatching { h.hasVideoPlayer() }.getOrDefault(false)
        col.addView(choiceRow(c, PlayerChoice.values().map { it.label }, Settings.player(c).ordinal) { i ->
            Settings.setPlayer(c, PlayerChoice.values()[i]); buildSettings()
        })
        col.addView(note(c, h, when {
            vlc -> "Automatic uses VLC from the Video plugin (installed), else the built-in player."
            else -> "Automatic uses VLC when the Video plugin is installed (it isn't), else the built-in ExoPlayer."
        }).apply { setPadding(0, px(8), 0, 0) })

        col.addView(sectionTitle(c, h, "Playback quality"))
        col.addView(note(c, h, "Highest picture quality to stream. Change it while playing with the quality button (built-in player)."))
        col.addView(choiceRow(c, Settings.PLAY_QUALITIES.map { Settings.qualityLabel(it) }, Settings.PLAY_QUALITIES.indexOf(Settings.playQuality(c))) { i ->
            Settings.setPlayQuality(c, Settings.PLAY_QUALITIES[i])
        })
        col.addView(sectionTitle(c, h, "Download quality"))
        col.addView(note(c, h, "Videos go to ${Downloads.VIDEO_FOLDER}, audio-only to ${Downloads.AUDIO_FOLDER}: playable from the Video plugin, the Music library or any app."))
        col.addView(choiceRow(c, Settings.DOWNLOAD_QUALITIES.map { Settings.qualityLabel(it) }, Settings.DOWNLOAD_QUALITIES.indexOf(Settings.downloadQuality(c))) { i ->
            Settings.setDownloadQuality(c, Settings.DOWNLOAD_QUALITIES[i])
        })
        col.addView(switchRow(c, h, "Prefer H.264", "Plays smoothly on most head units (VP9 may not have hardware decoding).", Settings.preferAvc(c)) { _, on -> Settings.setPreferAvc(c, on) })

        col.addView(sectionTitle(c, h, "Queue"))
        col.addView(switchRow(c, h, "Queue related videos", "Add related videos after the one you play.", Settings.autoQueue(c)) { _, on -> Settings.setAutoQueue(c, on) })
        col.addView(switchRow(c, h, "Autoplay", "Play the next video in the queue when one ends.", Settings.autoNext(c)) { _, on -> Settings.setAutoNext(c, on) })
        col.addView(switchRow(c, h, "Captions", "Show subtitles when the video has them.", Settings.captions(c)) { _, on -> Settings.setCaptions(c, on) })

        col.addView(sectionTitle(c, h, "While driving"))
        col.addView(note(c, h, "Hide the picture at this speed; sound keeps playing (built-in player; VLC uses the Video plugin's setting)."))
        col.addView(choiceRow(c, Settings.DRIVE_SPEEDS.map { if (it == 0) "Never" else "$it km/h" }, Settings.DRIVE_SPEEDS.indexOf(Settings.driveSpeed(c))) { i ->
            Settings.setDriveSpeed(c, Settings.DRIVE_SPEEDS[i])
        })

        col.addView(sectionTitle(c, h, "Search history"))
        col.addView(switchRow(c, h, "Save history", "Remember searches and watched videos, for recent searches and suggested videos on the home page.", Settings.saveHistory(c)) { _, on -> Settings.setSaveHistory(c, on) })
        val clear = chip(c, "Clear history") { History.clear(c); Watched.clear(c); Feed.clear(c); flash("Search and watch history cleared") }
        styleChip(clear, false)
        col.addView(clear, LinearLayout.LayoutParams(-2, px(40)).apply { topMargin = px(8) })

        applySwitchColors()
        settingsScroll?.removeAllViews()
        settingsScroll?.addView(col)
    }

    private var lastUpdate: String? = null

    private fun serverChips(c: Context, servers: List<String>, current: String, onPick: (String) -> Unit): View {
        val flow = Flow(c, px(6))
        for (s in servers.take(10)) {
            flow.addView(chip(c, s.removePrefix("https://")) { onPick(s) }.also { styleChip(it, s.trimEnd('/') == current.trimEnd('/')) }, ViewGroup.LayoutParams(-2, px(36)))
        }
        return flow.apply { setPadding(0, px(8), 0, 0) }
    }

    private fun textField(c: Context, h: PluginHost, label: String, value: String, hint: String, onSave: (String) -> Unit): View {
        val col = LinearLayout(c).apply { orientation = LinearLayout.VERTICAL; setPadding(0, px(10), 0, 0) }
        col.addView(TextView(c).apply { text = label; textSize = 13f; setTextColor(h.textSecondaryColor()) })
        col.addView(EditText(c).apply {
            setText(value)
            this.hint = hint
            textSize = 15f
            isSingleLine = true
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            imeOptions = EditorInfo.IME_ACTION_DONE or EditorInfo.IME_FLAG_NO_EXTRACT_UI or EditorInfo.IME_FLAG_NO_FULLSCREEN
            setTextColor(h.textPrimaryColor())
            setHintTextColor(h.textSecondaryColor())
            setPadding(px(14), 0, px(14), 0)
            background = GradientDrawable().apply { cornerRadius = 12 * dp; setColor(soft(h)) }
            setOnEditorActionListener { v, _, _ -> onSave(v.text.toString()); hideKeyboardFor(this); flash("Saved"); true }
            setOnFocusChangeListener { _, has -> if (!has) onSave(text.toString()) }
        }, LinearLayout.LayoutParams(-1, px(46)).apply { topMargin = px(4) })
        return col
    }

    private fun choiceRow(c: Context, labels: List<String>, selected: Int, onPick: (Int) -> Unit): View {
        val flow = Flow(c, px(8))
        val chips = ArrayList<TextView>()
        labels.forEachIndexed { i, label ->
            val ch = chip(c, label) {
                onPick(i)
                chips.forEachIndexed { j, x -> styleChip(x, j == i) }
            }
            chips += ch
            styleChip(ch, i == selected)
            flow.addView(ch, ViewGroup.LayoutParams(-2, px(40)))
        }
        return flow.apply { setPadding(0, px(8), 0, 0) }
    }

    private fun switchRow(c: Context, h: PluginHost, title: String, sub: String, on: Boolean, onChange: (Switch, Boolean) -> Unit): View {
        val row = LinearLayout(c).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(0, px(10), 0, px(4)) }
        val texts = LinearLayout(c).apply { orientation = LinearLayout.VERTICAL }
        texts.addView(TextView(c).apply { text = title; textSize = 16f; typeface = Typeface.DEFAULT_BOLD; setTextColor(h.textPrimaryColor()) })
        texts.addView(TextView(c).apply { text = sub; textSize = 12f; setTextColor(h.textSecondaryColor()) })
        row.addView(texts, LinearLayout.LayoutParams(0, -2, 1f))
        val sw = Switch(c).apply { isChecked = on; setOnCheckedChangeListener { v, checked -> onChange(v as Switch, checked) } }
        switches += sw
        row.addView(sw, LinearLayout.LayoutParams(-2, -2).apply { marginStart = px(8) })
        row.setOnClickListener { sw.toggle() }
        return row
    }

    private fun applySwitchColors() {
        val h = host ?: return
        val accent = h.accentColor()
        val states = arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf())
        for (sw in switches) {
            sw.thumbTintList = ColorStateList(states, intArrayOf(accent, h.textSecondaryColor()))
            sw.trackTintList = ColorStateList(states, intArrayOf((accent and 0x00FFFFFF) or 0x66000000, (h.textSecondaryColor() and 0x00FFFFFF) or 0x44000000))
        }
    }

    // ------------------------------------------------------------------ colours

    override fun onColorsChanged() {
        applyColors()
        when (page) {
            Page.HOME -> buildHome()
            Page.SETTINGS -> buildSettings()
            Page.QUEUE, Page.DOWNLOADS -> renderRows()
            Page.RESULTS -> gridAdapter.notifyDataSetChanged()
        }
        renderResume()
    }

    override fun onDriveUpdate(speedKmh: Float?, bearing: Float?) = Unit

    private fun applyColors() {
        val h = host ?: return
        searchEdit?.apply {
            setTextColor(h.textPrimaryColor())
            setHintTextColor(h.textSecondaryColor())
            background = GradientDrawable().apply { cornerRadius = 22 * dp; setColor(soft(h)) }
        }
        topIcons.forEach { it.imageTintList = ColorStateList.valueOf(h.textSecondaryColor()) }
        navIcons.forEach { it.imageTintList = ColorStateList.valueOf(h.textPrimaryColor()) }
        message?.setTextColor(h.textSecondaryColor())
        spinner?.indeterminateTintList = ColorStateList.valueOf(h.accentColor())
        suggestBox?.background = GradientDrawable().apply { cornerRadius = 16 * dp; setColor(h.surfaceColor()); setStroke(px(1), soft(h)) }
        flashView?.apply {
            setTextColor(h.backgroundColor())
            background = GradientDrawable().apply { cornerRadius = 20 * dp; setColor(h.textPrimaryColor()) }
        }
        applySwitchColors()
    }

    // ------------------------------------------------------------------ building blocks

    private val navIcons = ArrayList<ImageView>()

    private fun iconButton(c: Context, icon: Int, label: String, onClick: () -> Unit) = ImageView(c).apply {
        setImageDrawable(c.getDrawable(icon))
        scaleType = ImageView.ScaleType.CENTER
        contentDescription = label
        setOnClickListener { onClick() }
        navIcons += this
    }

    private fun chip(c: Context, label: String, onClick: () -> Unit) = TextView(c).apply {
        text = label
        textSize = 14f
        typeface = Typeface.DEFAULT_BOLD
        isSingleLine = true
        ellipsize = TextUtils.TruncateAt.END
        maxWidth = px(420)
        gravity = Gravity.CENTER
        setPadding(px(14), 0, px(14), 0)
        setOnClickListener { onClick() }
    }

    private fun styleChip(chip: TextView, selected: Boolean) {
        val h = host ?: return
        chip.isSelected = selected
        chip.setTextColor(if (selected) h.backgroundColor() else h.textPrimaryColor())
        chip.background = GradientDrawable().apply { cornerRadius = 20 * dp; setColor(if (selected) h.accentColor() else soft(h)) }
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

    private fun rounded(v: View, radiusDp: Float) {
        v.outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(view: View, outline: Outline) = outline.setRoundRect(0, 0, view.width, view.height, radiusDp * dp)
        }
        v.clipToOutline = true
    }

    /** Text colour at low alpha: a surface that works on light and dark themes. */
    private fun soft(h: PluginHost) = (h.textPrimaryColor() and 0x00FFFFFF) or 0x16000000

    private fun showMessage(text: String) {
        message?.text = text
        message?.visibility = View.VISIBLE
    }

    private fun flash(text: String) {
        val v = flashView ?: return
        v.text = text
        v.visibility = View.VISIBLE
        v.removeCallbacks(hideFlash)
        v.postDelayed(hideFlash, 2600)
    }

    private val hideFlash = Runnable { flashView?.visibility = View.GONE }

    private fun hideKeyboard() {
        val e = searchEdit ?: return
        hideKeyboardFor(e)
        e.clearFocus()
    }

    private fun hideKeyboardFor(v: View) {
        (v.context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager)?.hideSoftInputFromWindow(v.windowToken, 0)
    }

    private fun showKeyboard() {
        val e = searchEdit ?: return
        (e.context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager)?.showSoftInput(e, 0)
    }

    private inner class SuggestAdapter : BaseAdapter() {
        var items: List<Pair<String, Boolean>> = emptyList()
        override fun getCount() = items.size
        override fun getItem(position: Int) = items[position]
        override fun getItemId(position: Int) = position.toLong()
        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
            val c = parent.context
            val h = host!!
            val (text, past) = items[position]
            val row = LinearLayout(c).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(px(6), 0, px(6), 0) }
            row.addView(ImageView(c).apply {
                setImageDrawable(c.getDrawable(if (past) R.drawable.ic_history else R.drawable.ic_search))
                imageTintList = ColorStateList.valueOf(h.textSecondaryColor())
                scaleType = ImageView.ScaleType.CENTER
            }, LinearLayout.LayoutParams(px(40), px(46)))
            row.addView(TextView(c).apply { this.text = text; textSize = 16f; isSingleLine = true; ellipsize = TextUtils.TruncateAt.END; setTextColor(h.textPrimaryColor()) },
                LinearLayout.LayoutParams(0, -2, 1f))
            if (past) row.addView(ImageView(c).apply {
                setImageDrawable(c.getDrawable(R.drawable.ic_close))
                imageTintList = ColorStateList.valueOf(h.textSecondaryColor())
                scaleType = ImageView.ScaleType.CENTER
                contentDescription = "Remove from history"
                setOnClickListener { ctx?.let { History.remove(it, text) }; suggest(searchEdit?.text?.toString().orEmpty()) }
            }, LinearLayout.LayoutParams(px(44), px(46)))
            return row
        }
    }

    /** 16:9 box. */
    private class Ratio(c: Context) : FrameLayout(c) {
        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val w = MeasureSpec.getSize(widthMeasureSpec)
            super.onMeasure(MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(w * 9 / 16, MeasureSpec.EXACTLY))
        }
    }

    /** Equal columns at least [minCol] wide, as many as fit; rows as tall as their tallest card. */
    private class CardGrid(c: Context, private val minCol: Int, private val gapX: Int, private val gapY: Int) : ViewGroup(c) {
        private var cols = 1
        private var colW = 0

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val w = MeasureSpec.getSize(widthMeasureSpec)
            cols = ((w + gapX) / (minCol + gapX)).coerceAtLeast(1)
            colW = (w - gapX * (cols - 1)) / cols
            var h = 0
            var rowH = 0
            for (i in 0 until childCount) {
                val ch = getChildAt(i)
                ch.measure(MeasureSpec.makeMeasureSpec(colW, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
                rowH = maxOf(rowH, ch.measuredHeight)
                val rowEnds = i % cols == cols - 1 || i == childCount - 1
                if (rowEnds) { h += rowH + if (i >= cols) gapY else 0; rowH = 0 } // a gap above every row but the first
            }
            setMeasuredDimension(w, h)
        }

        override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
            var y = 0
            var rowH = 0
            for (i in 0 until childCount) {
                val ch = getChildAt(i)
                val x = (i % cols) * (colW + gapX)
                ch.layout(x, y, x + ch.measuredWidth, y + ch.measuredHeight)
                rowH = maxOf(rowH, ch.measuredHeight)
                if (i % cols == cols - 1) { y += rowH + gapY; rowH = 0 }
            }
        }
    }

    /** Lays children out in rows, wrapping. */
    private class Flow(c: Context, private val gap: Int) : ViewGroup(c) {
        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val maxW = MeasureSpec.getSize(widthMeasureSpec) - paddingLeft - paddingRight
            var x = 0
            var y = 0
            var rowH = 0
            for (i in 0 until childCount) {
                val ch = getChildAt(i)
                val lp = ch.layoutParams
                ch.measure(
                    if (lp.width >= 0) MeasureSpec.makeMeasureSpec(lp.width, MeasureSpec.EXACTLY) else MeasureSpec.makeMeasureSpec(maxW, MeasureSpec.AT_MOST),
                    if (lp.height >= 0) MeasureSpec.makeMeasureSpec(lp.height, MeasureSpec.EXACTLY) else MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED),
                )
                if (x > 0 && x + ch.measuredWidth > maxW) { x = 0; y += rowH + gap; rowH = 0 }
                x += ch.measuredWidth + gap
                rowH = maxOf(rowH, ch.measuredHeight)
            }
            setMeasuredDimension(MeasureSpec.getSize(widthMeasureSpec), y + rowH + paddingTop + paddingBottom)
        }

        override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
            val maxW = r - l - paddingLeft - paddingRight
            var x = 0
            var y = 0
            var rowH = 0
            for (i in 0 until childCount) {
                val ch = getChildAt(i)
                if (x > 0 && x + ch.measuredWidth > maxW) { x = 0; y += rowH + gap; rowH = 0 }
                ch.layout(paddingLeft + x, paddingTop + y, paddingLeft + x + ch.measuredWidth, paddingTop + y + ch.measuredHeight)
                x += ch.measuredWidth + gap
                rowH = maxOf(rowH, ch.measuredHeight)
            }
        }
    }
}
