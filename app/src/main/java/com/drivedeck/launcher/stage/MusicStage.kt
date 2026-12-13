package com.drivedeck.launcher.stage

import com.drivedeck.launcher.ui.Palette
import com.drivedeck.launcher.ui.HoldSeek
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.provider.Settings
import android.text.Editable
import android.text.TextWatcher
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.drivedeck.launcher.R
import com.drivedeck.launcher.drive.AudioSource
import com.drivedeck.launcher.drive.DriveState
import com.drivedeck.launcher.drive.RepeatMode
import com.drivedeck.launcher.drive.TrackInfo
import com.drivedeck.launcher.music.AlbumArt
import com.drivedeck.launcher.music.LibraryState
import com.drivedeck.launcher.music.MusicControls
import com.drivedeck.launcher.music.Track
import com.drivedeck.launcher.music.TrackAdapter
import com.drivedeck.launcher.ui.SegmentedView
import com.drivedeck.launcher.ui.SliderView
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Full music screen: one album cover (≤ 256 px, RGB_565, only the current
 * one in memory), title/artist, seek bar, transport, and the library list.
 */
class MusicStage(
    private val scope: CoroutineScope,
    private val controls: () -> MusicControls?,
    private val onAllowAccess: () -> Unit,
    private var accent: Int,
    private var lastState: DriveState,
    private var lastLibrary: LibraryState,
    /** A lyrics plugin is installed and enabled (re-read on every render). */
    private val lyricsAvailable: () -> Boolean = { false },
    private val onOpenLyrics: () -> Unit = {},
    private var visualizer: com.drivedeck.launcher.plugin.PluginInfo? = null,
    /** True while something else covers the music screen (lyrics, full screen). */
    private val covered: () -> Boolean = { false },
    /** The visualizer plugin's own "open when idle" switch. */
    private val autoAllowed: () -> Boolean = { true },
    /** …and how long "idle" is (plugin setting, 10 s – 5 min). */
    private val autoDelayMs: () -> Long = { 10_000L },
    /** The installed online-songs plugin (adds the Online tab), or null. */
    private val onlinePlugin: () -> com.drivedeck.launcher.plugin.PluginInfo? = { null },
    /** Opens the online-songs plugin to pick a song or playlist. */
    private val onOpenOnline: () -> Unit = {},
) : Stage(StageId.MUSIC) {

    private enum class Tab { LOCAL, BT, ONLINE }

    private var art: ImageView? = null
    private var title: TextView? = null
    private var artist: TextView? = null
    private var seek: SliderView? = null
    private var elapsed: TextView? = null
    private var total: TextView? = null
    private var play: ImageButton? = null
    private var shuffle: ImageButton? = null
    private var repeat: ImageButton? = null
    private var list: RecyclerView? = null
    private var sourcePicker: SegmentedView? = null
    private var listLabel: TextView? = null
    private var side: View? = null
    private var divider: View? = null
    private var listToggle: ImageButton? = null
    private var lyricsBtn: ImageButton? = null
    private var vizBtn: ImageButton? = null
    private var vizHost: com.drivedeck.launcher.plugin.MusicViewHost? = null
    private var playerView: View? = null
    private var visible = false
    private var btNotice: TextView? = null
    private var transport: List<ImageButton> = emptyList()
    private var btStatus: TextView? = null
    private var count: TextView? = null
    private var empty: View? = null
    private var emptyText: TextView? = null
    private var emptyAction: TextView? = null
    private var searchBox: View? = null
    private var searchInput: EditText? = null
    private var searchClear: ImageButton? = null
    private var adapter: TrackAdapter? = null
    private var searchQuery = ""

    // Online tab
    private var tabs: List<Tab> = emptyList()
    private var shownTab: Tab? = null
    private var content: View? = null
    private var onlineEmpty: View? = null
    private var onlinePick: TextView? = null
    private var onlineIcon: ImageView? = null
    private var browseBtn: ImageButton? = null
    private var onlineAdapter: TrackAdapter? = null
    private var onlineTracks: List<Track> = emptyList()
    private var shownOnlineRev = Int.MIN_VALUE

    private var artJob: Job? = null
    private var artTrackId = Long.MIN_VALUE
    private var artSource: AudioSource? = null
    private var artBitmap: Bitmap? = null
    private var shownPlayIcon = 0
    private var shownTrack: TrackInfo? = UNSET_TRACK
    private var shownSource: AudioSource? = null
    private var shownModesKey = Int.MIN_VALUE
    private var shownElapsedSec = -1L
    private var shownTotalSec = -1L
    private var scrolledToCurrent = false

    private val colorSecondary: Int get() = Palette.color(R.color.text_secondary)
    private val colorMuted: Int get() = Palette.color(R.color.text_muted)

    override fun createView(inflater: LayoutInflater, parent: ViewGroup): View {
        val v = inflater.inflate(R.layout.stage_music, parent, false)
        val ctx = v.context

        art = v.findViewById<ImageView>(R.id.music_art)
        title = v.findViewById(R.id.music_title)
        artist = v.findViewById(R.id.music_artist)
        // Short screens (e.g. phones in landscape) can't fit the big cover above the
        // controls: put a small cover beside the title instead.
        if (!ctx.resources.getBoolean(R.bool.show_music_art)) compactArt(v)
        elapsed = v.findViewById(R.id.music_elapsed)
        total = v.findViewById(R.id.music_total)
        sourcePicker = v.findViewById<SegmentedView>(R.id.music_source).apply {
            onSelected = { i -> onTabSelected(tabs.getOrNull(i)) }
        }
        content = v.findViewById(R.id.music_content)
        onlineEmpty = v.findViewById(R.id.music_online_empty)
        onlineIcon = v.findViewById(R.id.music_online_icon)
        onlinePick = v.findViewById<TextView>(R.id.music_online_pick).apply { setOnClickListener { onOpenOnline() } }
        browseBtn = v.findViewById<ImageButton>(R.id.music_online_browse).apply { setOnClickListener { onOpenOnline() } }
        onlineAdapter = TrackAdapter { id ->
            val i = onlineTracks.indexOfFirst { it.id == id }
            if (i >= 0) controls()?.playOnlineAt(i)
        }
        listLabel = v.findViewById(R.id.music_list_label)
        side = v.findViewById(R.id.music_side)
        divider = v.findViewById(R.id.music_divider)
        btStatus = v.findViewById(R.id.music_bt_status)
        btNotice = v.findViewById(R.id.music_bt_notice)
        listToggle = v.findViewById<ImageButton>(R.id.music_list_toggle).apply {
            setOnClickListener {
                listOpen = !listOpen
                renderRightPanel(lastState, lastLibrary)
                if (listOpen) scrollToCurrent()
            }
        }
        lyricsBtn = v.findViewById<ImageButton>(R.id.music_lyrics).apply {
            setOnClickListener { onOpenLyrics() }
        }
        playerView = v.findViewById(R.id.music_player)
        vizBtn = v.findViewById<ImageButton>(R.id.music_visualizer).apply {
            setOnClickListener { openVisualizer() }
        }
        renderVisualizerButton()
        count = v.findViewById(R.id.music_count)
        empty = v.findViewById(R.id.music_empty)
        emptyText = v.findViewById(R.id.music_empty_text)
        emptyAction = v.findViewById(R.id.music_empty_action)

        seek = v.findViewById<SliderView>(R.id.music_seek).apply {
            min = 0
            max = 1
            step = 1
            onChange = { sec -> showElapsed(sec.toLong()) }
            onRelease = { sec -> controls()?.seekTo(sec * 1000L) }
        }
        play = v.findViewById<ImageButton>(R.id.music_play).apply { setOnClickListener { controls()?.playPause() } }
        transport = listOf(R.id.music_prev, R.id.music_next).map { v.findViewById(it) }
        HoldSeek.attach(v.findViewById(R.id.music_prev), -HoldSeek.STEP_MS, { controls()?.previous() }) { controls()?.seekBy(it) }
        HoldSeek.attach(v.findViewById(R.id.music_next), HoldSeek.STEP_MS, { controls()?.next() }) { controls()?.seekBy(it) }
        shuffle = v.findViewById<ImageButton>(R.id.music_shuffle).apply { setOnClickListener { controls()?.toggleShuffle() } }
        repeat = v.findViewById<ImageButton>(R.id.music_repeat).apply { setOnClickListener { controls()?.cycleRepeat() } }

        adapter = TrackAdapter { id ->
            hideSearchKeyboard()
            controls()?.playTrack(id)
        }
        list = v.findViewById<RecyclerView>(R.id.music_list).apply {
            layoutManager = LinearLayoutManager(ctx)
            adapter = this@MusicStage.adapter
            setHasFixedSize(true)
            itemAnimator = null // no change flashes; calm list
        }

        searchBox = v.findViewById(R.id.music_search_box)
        searchClear = v.findViewById<ImageButton>(R.id.music_search_clear).apply {
            setOnClickListener {
                searchInput?.setText("")
                searchInput?.requestFocus()
            }
        }
        searchInput = v.findViewById<EditText>(R.id.music_search).apply {
            if (searchQuery.isNotEmpty()) setText(searchQuery)
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
                override fun afterTextChanged(s: Editable?) {
                    val next = s?.toString().orEmpty()
                    if (next == searchQuery) return
                    val wasBlank = searchQuery.isBlank()
                    searchQuery = next
                    updateSearchClear()
                    val filtered = filterTracks(lastLibrary.tracks, searchQuery)
                    adapter?.submit(filtered)
                    renderRightPanel(lastState, lastLibrary)
                    if (searchQuery.isNotBlank()) {
                        list?.scrollToPosition(0)
                    } else if (!wasBlank && lastState.audioSource == AudioSource.LOCAL) {
                        scrollToCurrent()
                    }
                }
            })
            setOnEditorActionListener { _, actionId, event ->
                if (actionId == EditorInfo.IME_ACTION_SEARCH ||
                    (event?.keyCode == KeyEvent.KEYCODE_ENTER && event.action == KeyEvent.ACTION_UP)
                ) {
                    hideSearchKeyboard()
                    true
                } else {
                    false
                }
            }
        }
        updateSearchClear()

        onAccent(accent)
        setLibrary(lastLibrary)
        render(lastState)
        return v
    }

    override fun onDestroyView() {
        hideSearchKeyboard()
        searchQuery = ""
        listOpen = false
        closeOverlay()
        closeVisualizer()
        vizBtn?.removeCallbacks(autoOpen)
        vizBtn = null
        tabs = emptyList(); shownTab = null; content = null; onlineEmpty = null; onlinePick = null
        onlineIcon = null; browseBtn = null; onlineAdapter = null; onlineTracks = emptyList()
        shownOnlineRev = Int.MIN_VALUE
        playerView = null
        artJob?.cancel()
        artJob = null
        art?.setImageDrawable(null)
        artBitmap = null // only reference → collectible
        artTrackId = Long.MIN_VALUE
        artSource = null
        list?.adapter = null
        art = null; title = null; artist = null; seek = null; elapsed = null; total = null
        play = null; shuffle = null; repeat = null; list = null; sourcePicker = null; listLabel = null; count = null
        side = null; divider = null; listToggle = null; lyricsBtn = null; btStatus = null; btNotice = null; transport = emptyList()
        empty = null; emptyText = null; emptyAction = null
        searchBox = null; searchInput = null; searchClear = null; adapter = null
        shownPlayIcon = 0
        shownTrack = UNSET_TRACK
        shownSource = null
        shownModesKey = Int.MIN_VALUE
        scrolledToCurrent = false
        shownElapsedSec = -1
        shownTotalSec = -1
    }

    // ------------------------------------------------------------------ input from activity

    fun onAccent(color: Int) {
        accent = color
        play?.backgroundTintList = ColorStateList.valueOf(color)
        seek?.activeColor = color
        adapter?.setAccent(color)
        onlineAdapter?.setAccent(color)
        onlinePick?.setTextColor(color)
        renderModes(lastState)
        // Previous / Next and the notice button follow the live (speed) accent.
        transport.forEach { it.imageTintList = ColorStateList.valueOf(color) }
        emptyAction?.setTextColor(color)
        // Theme changes also land here: refresh the list button's icon colour.
        updateSearchClear()
        if (listToggle != null) renderRightPanel(lastState, lastLibrary)
    }

    /** The lyrics plugin was installed, removed or toggled. */
    fun refreshLyricsButton() = renderLyricsButton(lastState)

    // ------------------------------------------------------------------ online tab

    /** The online-songs plugin was installed or removed: show or drop the Online tab. */
    fun refreshOnlineTab() {
        if (title != null) render(lastState)
    }

    private fun tabOf(state: DriveState): Tab = when {
        state.onlineActive -> Tab.ONLINE
        onlineWanted && onlinePlugin() != null -> Tab.ONLINE
        state.audioSource == AudioSource.BLUETOOTH -> Tab.BT
        else -> Tab.LOCAL
    }

    /** Online tab before any online song: only the "play a song or playlist" page shows. */
    private fun onlineEmpty(state: DriveState) = tabOf(state) == Tab.ONLINE && !state.hasOnlineQueue

    private fun onTabSelected(tab: Tab?) {
        when (tab) {
            Tab.LOCAL -> {
                onlineWanted = false
                controls()?.setAudioSource(AudioSource.LOCAL)
            }
            Tab.BT -> {
                onlineWanted = false
                controls()?.setAudioSource(AudioSource.BLUETOOTH)
            }
            Tab.ONLINE -> {
                // A queue from earlier continues right here; none yet: the "pick a song" page.
                onlineWanted = true
                wantedAtTrack = lastState.track?.id
                wantedAtSource = lastState.audioSource
                controls()?.selectOnline()
            }
            null -> Unit
        }
        render(lastState)
    }

    /** Local / Bluetooth / Online: only the tabs that apply; hidden when there's just one. */
    private fun renderTabs(state: DriveState, tab: Tab) {
        val picker = sourcePicker ?: return
        val want = buildList {
            if (onlinePlugin() != null) add(Tab.ONLINE)
            add(Tab.LOCAL)
            if (state.btEnabled) add(Tab.BT)
        }
        if (want != tabs) {
            tabs = want
            val ctx = picker.context
            picker.setOptions(
                want.map {
                    ctx.getString(
                        when (it) {
                            Tab.LOCAL -> R.string.music_source_local
                            Tab.BT -> R.string.music_source_bt
                            Tab.ONLINE -> R.string.music_source_online
                        },
                    )
                }.toTypedArray(),
            )
            shownTab = null
        }
        picker.visibility = if (want.size > 1) View.VISIBLE else View.GONE
        if (tab != shownTab) {
            val first = shownTab == null
            shownTab = tab
            picker.select(want.indexOf(tab).coerceAtLeast(0), animate = !first)
        }
    }

    /** Online tab without an online song: the "pick a song" page replaces the player. */
    private fun renderOnlineEmpty(show: Boolean) {
        val vis = if (show) View.VISIBLE else View.GONE
        if (onlineEmpty?.visibility != vis) {
            onlineEmpty?.visibility = vis
            content?.visibility = if (show) View.GONE else View.VISIBLE
            if (show) closeVisualizer()
            renderVisualizerButton()
        }
        if (show) onlineIcon?.imageTintList = ColorStateList.valueOf(colorMuted)
    }

    private fun refreshOnlineQueue(state: DriveState) {
        if (state.onlineRevision == shownOnlineRev) return
        shownOnlineRev = state.onlineRevision
        val queue = controls()?.onlineQueue().orEmpty()
        onlineTracks = queue.map {
            Track(
                id = com.drivedeck.launcher.music.MusicController.onlineId(it.key), title = it.title,
                artist = listOf(it.artist, it.provider).filter { s -> s.isNotBlank() }.joinToString(" · "),
                album = it.album, albumId = -1L, durationMs = it.durationMs, provider = it.provider,
            )
        }
        onlineAdapter?.submit(onlineTracks)
    }

    // ------------------------------------------------------------------ visualizer plugin

    /** A visualizer plugin was installed or removed (null = none). */
    fun setVisualizer(info: com.drivedeck.launcher.plugin.PluginInfo?) {
        // Same plugin, same installed APK: nothing to do. An update changes the APK
        // path; the open visualizer is then running old code, so close it.
        if (visualizer?.packageName == info?.packageName && visualizer?.musicViewClass == info?.musicViewClass &&
            visualizer?.apkPath == info?.apkPath
        ) {
            visualizer = info
            return
        }
        closeVisualizer()
        visualizer = info
        renderVisualizerButton()
        scheduleAutoVisualizer()
    }

    // Auto-open: the music screen untouched for the plugin's interval while music plays.
    private val autoOpen = Runnable {
        if (vizHost != null || !visible || visualizer == null) return@Runnable
        val busy = !lastState.isPlaying || listOpen || searchQuery.isNotEmpty() || onlineEmpty(lastState) ||
            searchInput?.hasFocus() == true || covered() || !autoAllowed()
        if (busy) scheduleAutoVisualizer() else openVisualizer()
    }

    /** Any touch anywhere on screen (from MainActivity) restarts the wait. */
    fun onUserInteraction() = scheduleAutoVisualizer()

    private fun scheduleAutoVisualizer() {
        val v = vizBtn ?: return
        v.removeCallbacks(autoOpen)
        if (visible && visualizer != null && vizHost == null) v.postDelayed(autoOpen, autoDelayMs())
    }

    private fun renderVisualizerButton() {
        val btn = vizBtn ?: return
        btn.visibility = if (visualizer != null && !onlineEmpty(lastState)) View.VISIBLE else View.GONE
        btn.imageTintList = ColorStateList.valueOf(Palette.color(R.color.text_primary))
    }

    /** Shows the visualizer in place of the player until it's tapped. */
    private fun openVisualizer() {
        if (vizHost != null) return
        val info = visualizer ?: return
        val player = playerView ?: return
        val row = player.parent as? ViewGroup ?: return
        if (listOpen) closeList()
        val host = com.drivedeck.launcher.plugin.MusicViewHost.create(player.context, info) { closeVisualizer() } ?: return
        row.addView(host, row.indexOfChild(player), player.layoutParams)
        player.visibility = View.GONE
        vizHost = host
        vizBtn?.removeCallbacks(autoOpen)
        if (visible) host.resume()
    }

    /** @return true if the visualizer was showing (Back closes it first). */
    fun closeVisualizer(): Boolean {
        val host = vizHost ?: return false
        vizHost = null
        host.destroy()
        (host.parent as? ViewGroup)?.removeView(host)
        playerView?.visibility = View.VISIBLE
        scheduleAutoVisualizer()
        return true
    }

    private fun renderLyricsButton(state: DriveState) {
        val btn = lyricsBtn ?: return
        val visible = state.audioSource == AudioSource.LOCAL && lyricsAvailable() && !onlineEmpty(state)
        btn.visibility = if (visible) View.VISIBLE else View.GONE
        if (visible) btn.imageTintList = ColorStateList.valueOf(Palette.color(R.color.text_primary))
    }

    fun setLibrary(lib: LibraryState) {
        lastLibrary = lib
        val a = adapter ?: return
        a.submit(filterTracks(lib.tracks, searchQuery))
        renderRightPanel(lastState, lib)
        if (lastState.audioSource == AudioSource.LOCAL && searchQuery.isBlank()) scrollToCurrent()
    }

    fun render(state: DriveState) {
        lastState = state
        val track = state.track
        if (title == null) return

        val isBt = state.audioSource == AudioSource.BLUETOOTH
        // The online queue itself picks the tab once it plays. The empty Online page
        // gives way when the source changes or a local song is started elsewhere (home screen).
        if (state.onlineActive || onlineWanted && !state.hasOnlineQueue && (
                state.audioSource != wantedAtSource ||
                    state.audioSource == AudioSource.LOCAL && state.track?.id != wantedAtTrack
                )
        ) onlineWanted = false
        val tab = tabOf(state)
        renderTabs(state, tab)
        renderOnlineEmpty(onlineEmpty(state))
        if (state.audioSource != shownSource) {
            shownSource = state.audioSource
            val modeVis = if (isBt) View.INVISIBLE else View.VISIBLE
            shuffle?.visibility = modeVis
            repeat?.visibility = modeVis
            shuffle?.isEnabled = !isBt
            repeat?.isEnabled = !isBt
        }
        renderRightPanel(state, lastLibrary)

        if (track != shownTrack) {
            shownTrack = track
            title?.text = track?.title ?: title!!.context.getString(R.string.player_idle)
            artist?.text = when {
                track == null -> ""
                track.provider != null -> listOf(track.artist, track.provider).filter { it.isNotBlank() }.joinToString(" · ")
                else -> track.artist
            }
        }
        adapter?.setCurrent(if (isBt) Long.MIN_VALUE else (track?.id ?: Long.MIN_VALUE))
        onlineAdapter?.setCurrent(if (state.onlineActive) (track?.id ?: Long.MIN_VALUE) else Long.MIN_VALUE)
        if (!isBt && track != null && !scrolledToCurrent) scrollToCurrent()

        val playIcon = when {
            isBt -> R.drawable.ic_play_pause
            state.isPlaying -> R.drawable.ic_pause
            else -> R.drawable.ic_play
        }
        if (playIcon != shownPlayIcon) {
            shownPlayIcon = playIcon
            play?.setImageResource(playIcon)
        }

        val durSec = state.durationMs / 1000
        val posSec = state.positionMs / 1000
        // Bluetooth without a known length (e.g. Topway units): hide the whole
        // progress row. An app-side clock would keep counting when the phone pauses.
        val noLength = state.audioSource == AudioSource.BLUETOOTH && state.durationMs <= 0L
        val barVis = if (noLength) View.INVISIBLE else View.VISIBLE
        if (seek?.visibility != barVis) {
            seek?.visibility = barVis
            total?.visibility = barVis
            elapsed?.visibility = barVis
        }
        seek?.max = durSec.toInt().coerceAtLeast(1)
        seek?.setValue(posSec.toInt())
        if (seek?.isDragging != true) showElapsed(posSec)
        if (durSec != shownTotalSec) {
            shownTotalSec = durSec
            total?.text = formatTime(durSec)
        }

        renderModes(state)
        loadArt(state)
    }

    private fun renderRightPanel(state: DriveState, lib: LibraryState) {
        val ctx = count?.context ?: return
        if (tabOf(state) == Tab.ONLINE) {
            btStatus?.visibility = View.INVISIBLE
            btNotice?.visibility = View.INVISIBLE
            renderOnlinePanel(state)
            return
        }
        if (state.audioSource == AudioSource.BLUETOOTH) {
            listLabel?.setText(R.string.music_source_bt)
            count?.text = state.btDeviceName ?: ""
            list?.visibility = View.INVISIBLE
            empty?.visibility = View.VISIBLE
            when {
                !state.btHasPermission -> {
                    emptyText?.setText(R.string.music_bt_no_permission)
                    emptyAction?.visibility = View.VISIBLE
                    emptyAction?.setText(R.string.music_allow)
                    emptyAction?.setOnClickListener { onAllowAccess() }
                }
                !state.btConnected -> {
                    emptyText?.setText(R.string.music_bt_disconnected)
                    emptyAction?.visibility = View.GONE
                }
                state.btNeedsNotificationAccess -> {
                    emptyText?.setText(R.string.music_bt_need_notif)
                    emptyAction?.visibility = View.VISIBLE
                    emptyAction?.setText(R.string.music_bt_allow_notif)
                    emptyAction?.setOnClickListener {
                        try {
                            ctx.startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
                        } catch (_: Exception) {
                        }
                    }
                }
                else -> {
                    emptyText?.text = if (!state.btDeviceName.isNullOrBlank()) {
                        ctx.getString(R.string.music_bt_streaming, state.btDeviceName)
                    } else {
                        ctx.getString(R.string.music_bt_streaming_plain)
                    }
                    emptyAction?.visibility = View.GONE
                }
            }
            // Bluetooth: no list. The side panel only appears when something needs
            // fixing; otherwise a small status line sits under the song.
            val problem = !state.btHasPermission || !state.btConnected || state.btNeedsNotificationAccess
            if (listOpen) closeList()
            // Never a side panel in Bluetooth mode: problems show as one line under the controls.
            setSide(false)
            btNotice?.visibility = if (problem) View.VISIBLE else View.INVISIBLE
            when {
                !state.btHasPermission -> {
                    btNotice?.setText(R.string.music_bt_no_permission_tap)
                    btNotice?.setOnClickListener { onAllowAccess() }
                }
                !state.btConnected -> {
                    btNotice?.setText(R.string.music_bt_disconnected)
                    btNotice?.setOnClickListener(null)
                    btNotice?.isClickable = false
                }
                state.btNeedsNotificationAccess -> {
                    btNotice?.setText(R.string.music_bt_need_notif_tap)
                    btNotice?.setOnClickListener {
                        try {
                            ctx.startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
                        } catch (_: Exception) {
                        }
                    }
                }
            }
            listToggle?.visibility = View.INVISIBLE
            browseBtn?.visibility = View.GONE
            renderLyricsButton(state)
            btStatus?.visibility = if (problem) View.INVISIBLE else View.VISIBLE
            btStatus?.text = if (!state.btDeviceName.isNullOrBlank()) {
                ctx.getString(R.string.music_bt_status, state.btDeviceName)
            } else {
                ctx.getString(R.string.music_bt_status_plain)
            }
            return
        }

        // Local: list hidden until the list button is pressed.
        // INVISIBLE, not GONE: the Bluetooth lines keep their space so the
        // controls stay put when switching source.
        btStatus?.visibility = View.INVISIBLE
        btNotice?.visibility = View.INVISIBLE
        browseBtn?.visibility = View.GONE
        if (list?.adapter !== adapter) {
            list?.adapter = adapter
            scrolledToCurrent = false
        }
        listToggle?.visibility = View.VISIBLE
        listToggle?.contentDescription = ctx.getString(if (listOpen) R.string.music_hide_list else R.string.music_show_list)
        listToggle?.imageTintList = android.content.res.ColorStateList.valueOf(
            if (listOpen) accent else Palette.color(R.color.text_primary),
        )
        renderLyricsButton(state)
        setSide(false)
        if (listOpen) openOverlay() else closeOverlay()

        val shown = filterTracks(lib.tracks, searchQuery)
        listLabel?.setText(R.string.music_library)
        count?.text = if (lib.status == LibraryState.Status.READY) {
            ctx.resources.getQuantityString(R.plurals.music_count, shown.size, shown.size)
        } else ""
        searchBox?.visibility = if (lib.tracks.isNotEmpty()) View.VISIBLE else View.GONE

        val (text, action) = when {
            lib.status == LibraryState.Status.NO_PERMISSION -> R.string.music_no_permission to R.string.music_allow
            lib.status == LibraryState.Status.SCANNING && lib.tracks.isEmpty() -> R.string.music_scanning to 0
            lib.tracks.isEmpty() -> R.string.music_empty to R.string.music_rescan
            shown.isEmpty() -> R.string.music_search_empty to 0
            else -> 0 to 0
        }
        empty?.visibility = if (text != 0) View.VISIBLE else View.GONE
        list?.visibility = if (text != 0) View.INVISIBLE else View.VISIBLE
        if (text != 0) emptyText?.setText(text)
        emptyAction?.visibility = if (action != 0) View.VISIBLE else View.GONE
        if (action != 0) {
            emptyAction?.setText(action)
            emptyAction?.setOnClickListener {
                if (lib.status == LibraryState.Status.NO_PERMISSION) onAllowAccess() else controls()?.rescan()
            }
        }
    }

    /** Online tab: the list button shows the online queue; tap a song to jump to it. */
    private fun renderOnlinePanel(state: DriveState) {
        val ctx = count?.context ?: return
        val active = state.onlineActive
        // Until an online song exists the page's own button is the only control.
        browseBtn?.visibility = if (state.hasOnlineQueue) View.VISIBLE else View.GONE
        browseBtn?.imageTintList = ColorStateList.valueOf(Palette.color(R.color.text_primary))
        listToggle?.visibility = if (active) View.VISIBLE else View.INVISIBLE
        listToggle?.contentDescription = ctx.getString(if (listOpen) R.string.music_hide_list else R.string.music_show_list)
        listToggle?.imageTintList = ColorStateList.valueOf(if (listOpen) accent else Palette.color(R.color.text_primary))
        renderLyricsButton(state)
        if (!active && listOpen) {
            listOpen = false
            closeOverlay()
        }
        setSide(false)
        if (listOpen) openOverlay() else closeOverlay()
        if (list?.adapter !== onlineAdapter) {
            list?.adapter = onlineAdapter
            scrolledToCurrent = false
        }
        refreshOnlineQueue(state)
        listLabel?.setText(R.string.music_online_queue)
        count?.text = ctx.resources.getQuantityString(R.plurals.music_count, onlineTracks.size, onlineTracks.size)
        searchBox?.visibility = View.GONE
        val none = onlineTracks.isEmpty()
        empty?.visibility = if (none) View.VISIBLE else View.GONE
        list?.visibility = if (none) View.INVISIBLE else View.VISIBLE
        if (none) emptyText?.setText(R.string.music_online_queue_empty)
        emptyAction?.visibility = if (none) View.VISIBLE else View.GONE
        if (none) {
            emptyAction?.setText(R.string.music_online_browse)
            emptyAction?.setOnClickListener { onOpenOnline() }
        }
        if (listOpen && !scrolledToCurrent) scrollToCurrent()
    }

    private var overlay: FrameLayout? = null
    private var sideHome: ViewGroup? = null
    private var sideIndex = 0
    private var sideParams: ViewGroup.LayoutParams? = null

    private fun closeList() {
        listOpen = false
        renderRightPanel(lastState, lastLibrary)
    }

    /**
     * The local list floats over the speedometer panel. A transparent layer over
     * the whole screen closes it on any tap outside the list (the list button
     * included, since it sits under that layer).
     */
    private fun openOverlay() {
        val s = side ?: return
        if (s.parent === overlay && overlay != null) return
        val root = s.rootView.findViewById<ViewGroup>(R.id.root) ?: return
        val panel = root.findViewById<View>(R.id.drive_panel) ?: return
        if (panel.width == 0) { panel.post { if (listOpen) openOverlay() }; return }
        val home = s.parent as ViewGroup
        sideHome = home
        sideIndex = home.indexOfChild(s)
        sideParams = s.layoutParams
        home.removeView(s)
        val rootLoc = IntArray(2).also { root.getLocationInWindow(it) }
        val panelLoc = IntArray(2).also { panel.getLocationInWindow(it) }
        val layer = overlay ?: FrameLayout(root.context).apply {
            isClickable = true
            setOnClickListener { closeList() }
            this@MusicStage.overlay = this
        }
        s.background = android.graphics.drawable.GradientDrawable().apply {
            setColor(Palette.color(R.color.surface)) // solid: the speedometer must not show through
            cornerRadius = 16f * root.resources.displayMetrics.density
            setStroke(root.resources.displayMetrics.density.toInt().coerceAtLeast(1), Palette.color(R.color.hairline))
        }
        s.isClickable = true // taps inside the list never reach the layer
        s.setPadding(s.paddingLeft, s.paddingLeft, s.paddingLeft, s.paddingLeft)
        s.visibility = View.VISIBLE
        layer.addView(s, FrameLayout.LayoutParams(panel.width, panel.height).apply {
            leftMargin = panelLoc[0] - rootLoc[0]
            topMargin = panelLoc[1] - rootLoc[1]
        })
        if (layer.parent == null) {
            root.addView(layer, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        }
    }

    private fun closeOverlay() {
        hideSearchKeyboard()
        val layer = overlay ?: return
        val s = side
        if (s != null && s.parent === layer) {
            layer.removeView(s)
            s.background = null
            s.isClickable = false
            s.setPadding(s.paddingLeft, 0, 0, 0)
            s.visibility = View.GONE
            sideHome?.addView(s, sideIndex, sideParams)
        }
        (layer.parent as? ViewGroup)?.removeView(layer)
        overlay = null
        sideHome = null
        sideParams = null
    }

    override fun onVisible() {
        visible = true
        vizHost?.resume()
        scheduleAutoVisualizer()
    }

    override fun onHidden() {
        visible = false
        vizBtn?.removeCallbacks(autoOpen)
        vizHost?.pause()
        hideSearchKeyboard()
        if (listOpen) closeList()
    }

    private fun updateSearchClear() {
        val btn = searchClear ?: return
        val hasText = searchQuery.isNotEmpty()
        btn.visibility = if (hasText) View.VISIBLE else View.GONE
        if (hasText) {
            btn.imageTintList = ColorStateList.valueOf(Palette.color(R.color.text_primary))
        }
    }

    private fun hideSearchKeyboard() {
        val et = searchInput ?: return
        // Only our own search box: the window is shared, so hiding unconditionally
        // closed the keyboard for any other field (e.g. the lyrics search).
        if (!et.hasFocus()) return
        val imm = et.context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
        imm?.hideSoftInputFromWindow(et.windowToken, 0)
        et.clearFocus()
    }

    private fun setSide(show: Boolean) {
        // While floating over the speedometer the list manages its own visibility;
        // hiding it here closed it on the next render (every speed change).
        if (overlay != null && side?.parent === overlay) return
        val vis = if (show) View.VISIBLE else View.GONE
        if (side?.visibility != vis) {
            side?.visibility = vis
            divider?.visibility = vis
        }
    }

    /** onTrimMemory: drop the cover (it reloads next time the track changes or the screen opens). */
    fun dropArt() {
        artJob?.cancel()
        art?.let { showPlaceholder(it) }
        artBitmap = null
    }

    // ------------------------------------------------------------------ helpers

    private fun renderModes(state: DriveState) {
        // Runs every second while playing: only allocate tints when something changed.
        val key = (if (state.shuffle) 1 else 0) + state.repeat.ordinal * 2 + accent * 8
        if (key == shownModesKey) return
        shownModesKey = key
        shuffle?.imageTintList = ColorStateList.valueOf(if (state.shuffle) accent else colorSecondary)
        repeat?.setImageResource(if (state.repeat == RepeatMode.ONE) R.drawable.ic_repeat_one else R.drawable.ic_repeat)
        repeat?.imageTintList = ColorStateList.valueOf(if (state.repeat != RepeatMode.OFF) accent else colorSecondary)
    }

    private fun showElapsed(sec: Long) {
        if (sec == shownElapsedSec) return
        shownElapsedSec = sec
        elapsed?.text = formatTime(sec)
    }

    private fun scrollToCurrent() {
        val id = lastState.track?.id ?: return
        val i = (list?.adapter as? TrackAdapter)?.indexOf(id) ?: -1
        if (i < 0) return
        (list?.layoutManager as? LinearLayoutManager)?.scrollToPositionWithOffset(i, 0)
        scrolledToCurrent = true
    }

    private fun loadArt(state: DriveState) {
        val view = art ?: return
        if (view.visibility != View.VISIBLE) return
        val track = state.track
        val id = track?.id ?: Long.MIN_VALUE
        if (id == artTrackId && state.audioSource == artSource) {
            // Same Bluetooth track, but the phone may have sent its cover just now.
            if (state.audioSource == AudioSource.BLUETOOTH) {
                val late = controls()?.bluetoothArt()
                if (late != null && late !== artBitmap) {
                    artBitmap = late
                    setCover(view, late)
                }
            }
            return
        }
        artTrackId = id
        artSource = state.audioSource
        artJob?.cancel()
        showPlaceholder(view)
        if (track == null) return
        if (state.audioSource == AudioSource.BLUETOOTH) {
            val bmp = controls()?.bluetoothArt()
            if (bmp != null) {
                artBitmap = bmp
                setCover(view, bmp)
            }
            return
        }
        val localTrack = Track(track.id, track.title, track.artist, track.album, track.albumId, 0, artUrl = track.artUrl, provider = track.provider)
        val ctx = view.context.applicationContext
        artJob = scope.launch {
            val bmp = withContext(Dispatchers.IO) { AlbumArt.load(ctx, localTrack) }
            val target = art
            if (bmp != null && target != null && artTrackId == id && artSource == AudioSource.LOCAL) {
                artBitmap = bmp // replaces the previous one: only one cover in memory
                setCover(target, bmp)
            }
        }
    }

    private fun compactArt(root: View) {
        val cover = art ?: return
        val titleBlock = (root.findViewById<View>(R.id.music_title).parent as? ViewGroup) ?: return
        val column = titleBlock.parent as? ViewGroup ?: return
        val d = root.resources.displayMetrics.density
        // Remove the cover first: it sits above the title in the same column, so
        // the title's index is only right once the cover is gone.
        (cover.parent as? ViewGroup)?.removeView(cover)
        val index = column.indexOfChild(titleBlock)
        column.removeView(titleBlock)
        val row = android.widget.LinearLayout(root.context).apply {
            orientation = android.widget.LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.CENTER_VERTICAL
        }
        row.addView(cover, android.widget.LinearLayout.LayoutParams((64 * d).toInt(), (64 * d).toInt()).apply {
            marginEnd = (14 * d).toInt()
        })
        row.addView(titleBlock, android.widget.LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        column.addView(row, index, android.widget.LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
        ))
        for (id in intArrayOf(R.id.music_title, R.id.music_artist, R.id.music_bt_status)) {
            root.findViewById<TextView>(id)?.gravity = android.view.Gravity.START
        }
    }

    /**
     * Cover in a squircle (smooth continuous-corner square), anti-aliased and
     * centre-cropped. Same shape for every cover regardless of image resolution.
     */
    private fun setCover(view: ImageView, bmp: android.graphics.Bitmap) {
        view.setPadding(0, 0, 0, 0)
        view.imageTintList = null
        view.scaleType = ImageView.ScaleType.FIT_XY
        view.background = null // the cover is the shape: no grey tile peeking out at the corners
        view.setImageDrawable(com.drivedeck.launcher.ui.SquircleDrawable(bmp))
    }

    private fun showPlaceholder(view: ImageView) {
        artBitmap = null
        com.drivedeck.launcher.ui.ThemeInflater.setBackground(view, R.drawable.bg_art)
        val pad = (view.layoutParams.width * 0.36f).toInt()
        view.setPadding(pad, pad, pad, pad)
        view.scaleType = ImageView.ScaleType.FIT_CENTER
        view.imageTintList = ColorStateList.valueOf(colorMuted)
        view.setImageResource(R.drawable.ic_music)
    }

    companion object {
        /** Song list open/closed; kept while the app runs. */
        private var listOpen = false

        /** The Online tab was chosen before any online song existed (shows the "pick a song" page). */
        private var onlineWanted = false
        private var wantedAtTrack: Long? = null
        private var wantedAtSource: AudioSource? = null

        /** Home tiles / mini player open a specific source: leave the empty Online page. */
        fun forgetOnlineTab() {
            onlineWanted = false
        }

        private val UNSET_TRACK = TrackInfo(Long.MIN_VALUE, "", "", "", Long.MIN_VALUE)

        private fun filterTracks(tracks: List<Track>, query: String): List<Track> {
            val q = query.trim()
            if (q.isEmpty()) return tracks
            return tracks.filter {
                it.title.contains(q, ignoreCase = true) ||
                    it.artist.contains(q, ignoreCase = true) ||
                    it.album.contains(q, ignoreCase = true)
            }
        }

        fun formatTime(totalSec: Long): String {
            val s = totalSec.coerceAtLeast(0)
            val h = s / 3600
            val m = (s % 3600) / 60
            val sec = s % 60
            return if (h > 0) "%d:%02d:%02d".format(h, m, sec) else "%d:%02d".format(m, sec)
        }
    }
}
