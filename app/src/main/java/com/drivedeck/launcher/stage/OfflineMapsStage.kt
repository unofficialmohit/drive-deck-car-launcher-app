package com.drivedeck.launcher.stage

import com.drivedeck.launcher.ui.Palette
import android.content.Context
import android.text.format.Formatter
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.content.ContextCompat
import com.drivedeck.launcher.R
import com.drivedeck.launcher.maps.MapDownloads
import com.drivedeck.launcher.maps.MapFile
import com.drivedeck.launcher.maps.MapFiles
import com.drivedeck.launcher.maps.MapImport
import com.drivedeck.launcher.maps.MapUrls
import com.drivedeck.launcher.maps.Region
import com.drivedeck.launcher.maps.Regions
import com.drivedeck.launcher.settings.SettingsRepository
import com.drivedeck.launcher.ui.Fonts
import com.drivedeck.launcher.ui.ProgressLineView
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.net.HttpURLConnection
import java.net.URL

/**
 * Offline maps: what is on the unit (with live download progress) on the
 * left, bundled regions on the right. Polls once a second while visible;
 * downloads themselves run in the system DownloadManager.
 */
class OfflineMapsStage(
    private val scope: CoroutineScope,
    private val settings: SettingsRepository,
    private val pickMapFile: () -> Unit,
    private var accent: Int,
) : Stage(StageId.OFFLINE_MAPS) {

    /** One row on the left side. */
    private data class Entry(
        val key: String,
        val title: String,
        val sub: String,
        val fraction: Float?, // null = no progress bar
        val action: Action,
        val payload: Any?,
    )

    private enum class Action { DELETE, CANCEL, DISMISS, NONE }

    private var root: View? = null
    private var installedBox: LinearLayout? = null
    private var installedEmpty: View? = null
    private var storage: TextView? = null
    private var message: TextView? = null
    private var urlInput: EditText? = null
    private var leftScroll: ScrollView? = null
    private var urlRow: View? = null
    private var keyboardSpacer: View? = null
    private val regionRows = HashMap<String, View>() // by file name

    private var regions: List<Region> = emptyList()
    private var shownKeys: List<String> = emptyList()
    private var pollJob: Job? = null
    private var confirmKey: String? = null
    private var confirmJob: Job? = null

    private val colorPrimary: Int get() = Palette.color(R.color.text_primary)
    private val colorJade: Int get() = Palette.color(R.color.speed_jade)
    private val colorSignal: Int get() = Palette.color(R.color.speed_signal)
    private val colorMuted: Int get() = Palette.color(R.color.text_muted)

    override fun createView(inflater: LayoutInflater, parent: ViewGroup): View {
        val v = inflater.inflate(R.layout.stage_offline_maps, parent, false)
        val ctx = v.context
        root = v

        header(v, R.id.header_installed, R.string.maps_on_unit)
        header(v, R.id.header_own, R.string.maps_own)
        installedBox = v.findViewById(R.id.maps_installed)
        installedEmpty = v.findViewById(R.id.maps_installed_empty)
        storage = v.findViewById(R.id.maps_storage)
        message = v.findViewById(R.id.maps_message)

        v.findViewById<View>(R.id.maps_import).setOnClickListener { pickMapFile() }
        leftScroll = v.findViewById(R.id.maps_left_scroll)
        urlRow = v.findViewById(R.id.maps_url_row)
        keyboardSpacer = v.findViewById(R.id.maps_keyboard_spacer)
        urlInput = v.findViewById<EditText>(R.id.maps_url).apply {
            setOnFocusChangeListener { _, focused -> onUrlFocus(focused) }
            setOnEditorActionListener { _, actionId, event ->
                if (actionId == EditorInfo.IME_ACTION_GO ||
                    (event?.keyCode == KeyEvent.KEYCODE_ENTER && event.action == KeyEvent.ACTION_UP)
                ) {
                    downloadFromUrl()
                    true
                } else {
                    false
                }
            }
        }
        v.findViewById<View>(R.id.maps_url_go).setOnClickListener { downloadFromUrl() }
        accentButtons = listOf(R.id.maps_import, R.id.maps_url_go).mapNotNull { v.findViewById<View>(it) as? android.widget.TextView }

        regions = Regions.load(ctx)
        buildRegions(inflater, v.findViewById(R.id.maps_regions))
        return v
    }

    override fun onVisible() {
        pollJob?.cancel()
        pollJob = scope.launch {
            while (isActive) {
                refresh()
                delay(1_000L)
            }
        }
    }

    override fun onHidden() {
        pollJob?.cancel()
        pollJob = null
        hideKeyboard()
    }

    override fun onDestroyView() {
        accentButtons = emptyList()
        confirmJob?.cancel()
        root = null
        installedBox = null
        installedEmpty = null
        storage = null
        message = null
        urlInput = null
        leftScroll = null
        urlRow = null
        keyboardSpacer = null
        regionRows.clear()
        shownKeys = emptyList()
    }

    private var accentButtons: List<android.widget.TextView> = emptyList()

    fun onAccent(color: Int) {
        accent = color
        accentButtons.forEach { it.setTextColor(color) }
        installedBox?.let { box ->
            for (i in 0 until box.childCount) box.getChildAt(i).findViewById<ProgressLineView>(R.id.row_progress).accent = color
        }
    }

    /** Called by the activity when a SAF import finishes. */
    fun showImportResult(result: MapImport.Result) {
        val ctx = root?.context ?: return
        showMessage(
            when (result) {
                is MapImport.Result.Ok -> ctx.getString(R.string.maps_msg_import_ok, titleFor(result.fileName))
                MapImport.Result.NotAMap -> ctx.getString(R.string.maps_msg_import_not_map)
                MapImport.Result.UnsupportedVersion -> ctx.getString(R.string.maps_msg_import_version)
                MapImport.Result.AlreadyInstalled -> ctx.getString(R.string.maps_msg_import_exists)
                is MapImport.Result.NotEnoughSpace -> ctx.getString(R.string.maps_msg_space, size(ctx, result.needed), size(ctx, result.free))
                MapImport.Result.Failed -> ctx.getString(R.string.maps_msg_import_failed)
            },
            error = result !is MapImport.Result.Ok,
        )
        scope.launch { refresh() }
    }

    fun showNoPicker() {
        root?.context?.let { showMessage(it.getString(R.string.maps_msg_no_picker), error = true) }
    }

    // ------------------------------------------------------------------ refresh

    private data class Snapshot(
        val maps: List<MapFile>,
        val active: List<MapDownloads.Active>,
        val failed: List<MapDownloads.Failed>,
        val import: MapImport.Progress?,
        val used: Long,
        val free: Long,
    )

    private suspend fun refresh() {
        val ctx = root?.context?.applicationContext ?: return
        val snap = withContext(Dispatchers.IO) {
            val maps = MapFiles.list(ctx)
            Snapshot(
                maps, MapDownloads.active(ctx), MapDownloads.failures(ctx), MapImport.progress,
                maps.sumOf { it.size }, MapFiles.freeBytes(ctx),
            )
        }
        render(ctx, snap)
    }

    private fun render(ctx: Context, s: Snapshot) {
        storage?.text = ctx.getString(R.string.maps_storage, size(ctx, s.used), size(ctx, s.free))

        val entries = ArrayList<Entry>()
        s.import?.let { p ->
            val f = if (p.total > 0) p.copied.toFloat() / p.total else 0f
            entries += Entry("import", p.title, ctx.getString(R.string.maps_importing, size(ctx, p.copied), size(ctx, p.total)), f, Action.NONE, null)
        }
        for (a in s.active) {
            val done = size(ctx, a.downloaded)
            val total = if (a.total > 0) size(ctx, a.total) else "?"
            val sub = when (a.state) {
                MapDownloads.State.QUEUED -> ctx.getString(R.string.maps_queued)
                MapDownloads.State.RUNNING -> ctx.getString(R.string.maps_progress, (a.fraction * 100).toInt(), done, total)
                MapDownloads.State.WAITING_FOR_WIFI -> ctx.getString(R.string.maps_waiting_wifi, done, total)
                MapDownloads.State.WAITING_FOR_NETWORK -> ctx.getString(R.string.maps_waiting_network, done, total)
                MapDownloads.State.PAUSED -> ctx.getString(R.string.maps_paused, done, total)
            }
            entries += Entry("dl:${a.id}", a.title, sub, a.fraction, Action.CANCEL, a.id)
        }
        for (f in s.failed) {
            val sub = ctx.getString(
                when (f.reason) {
                    MapDownloads.Reason.NETWORK -> R.string.maps_failed_network
                    MapDownloads.Reason.NO_SPACE -> R.string.maps_failed_space
                    MapDownloads.Reason.NOT_A_MAP -> R.string.maps_failed_not_map
                    MapDownloads.Reason.SERVER -> R.string.maps_failed_server
                    MapDownloads.Reason.UNKNOWN -> R.string.maps_failed_unknown
                },
            )
            entries += Entry("fail:${f.fileName}", f.title, sub, null, Action.DISMISS, f.fileName)
        }
        for (m in s.maps) {
            val sub = if (m.valid) size(ctx, m.size) else ctx.getString(R.string.maps_damaged_sub, size(ctx, m.size))
            entries += Entry("map:${m.name}", titleFor(m.name), sub, null, Action.DELETE, m.file)
        }

        val box = installedBox ?: return
        val keys = entries.map { it.key }
        if (keys != shownKeys) {
            box.removeAllViews()
            val inflater = LayoutInflater.from(box.context)
            for (e in entries) {
                val row = inflater.inflate(R.layout.item_map_row, box, false)
                Fonts.applyTo(row)
                row.findViewById<ProgressLineView>(R.id.row_progress).accent = accent
                box.addView(row)
            }
            shownKeys = keys
        }
        entries.forEachIndexed { i, e -> bindEntry(box.getChildAt(i), e) }
        installedEmpty?.visibility = if (entries.isEmpty()) View.VISIBLE else View.GONE

        // Region states on the right.
        val installedNames = s.maps.filter { it.valid }.map { it.name }.toSet()
        val downloadingNames = s.active.map { it.fileName }.toSet()
        for ((fileName, row) in regionRows) {
            val action = row.findViewById<TextView>(R.id.row_action)
            when {
                fileName in installedNames -> styleAction(action, R.string.maps_action_installed, colorJade, pill = false)
                fileName in downloadingNames -> styleAction(action, R.string.maps_queued, colorMuted, pill = false)
                else -> styleAction(action, R.string.maps_action_download, colorPrimary, pill = true)
            }
        }
    }

    private fun bindEntry(row: View, e: Entry) {
        row.findViewById<TextView>(R.id.row_title).text = e.title
        row.findViewById<TextView>(R.id.row_sub).text = e.sub
        val progress = row.findViewById<ProgressLineView>(R.id.row_progress)
        progress.visibility = if (e.fraction != null) View.VISIBLE else View.GONE
        e.fraction?.let { progress.fraction = it }
        val action = row.findViewById<TextView>(R.id.row_action)
        when (e.action) {
            Action.NONE -> action.visibility = View.GONE
            Action.CANCEL -> {
                styleAction(action, R.string.maps_action_cancel, colorPrimary, pill = true)
                action.setOnClickListener {
                    val ctx = row.context.applicationContext
                    scope.launch {
                        withContext(Dispatchers.IO) { MapDownloads.cancel(ctx, e.payload as Long) }
                        refresh()
                    }
                }
            }
            Action.DISMISS -> {
                styleAction(action, R.string.maps_action_dismiss, colorPrimary, pill = true)
                action.setOnClickListener {
                    MapDownloads.dismissFailure(row.context, e.payload as String)
                    scope.launch { refresh() }
                }
            }
            Action.DELETE -> {
                val confirming = confirmKey == e.key
                styleAction(
                    action,
                    if (confirming) R.string.maps_action_confirm else R.string.maps_action_delete,
                    if (confirming) colorSignal else colorPrimary,
                    pill = true,
                )
                action.setOnClickListener { onDeleteTapped(e) }
            }
        }
    }

    /** Two taps to delete (no dialogs while driving); the second must come within 4 s. */
    private fun onDeleteTapped(e: Entry) {
        if (confirmKey != e.key) {
            confirmKey = e.key
            confirmJob?.cancel()
            confirmJob = scope.launch {
                refresh()
                delay(4_000L)
                confirmKey = null
                refresh()
            }
            return
        }
        confirmKey = null
        confirmJob?.cancel()
        val file = e.payload as java.io.File
        val ctx = root?.context ?: return
        scope.launch {
            withContext(Dispatchers.IO) { file.delete() }
            showMessage(ctx.getString(R.string.maps_msg_deleted, e.title), error = false)
            refresh()
        }
    }

    // ------------------------------------------------------------------ regions

    private fun buildRegions(inflater: LayoutInflater, box: LinearLayout) {
        var group: String? = null
        for (r in regions) {
            if (r.group != group) {
                group = r.group
                val h = inflater.inflate(R.layout.view_settings_header, box, false)
                h.findViewById<TextView>(R.id.header_title).text =
                    if (box.childCount == 0) box.context.getString(R.string.maps_regions) + " · " + r.group else r.group
                Fonts.applyTo(h)
                box.addView(h)
            }
            val row = inflater.inflate(R.layout.item_map_row, box, false)
            Fonts.applyTo(row)
            row.findViewById<TextView>(R.id.row_title).text = r.name
            row.findViewById<TextView>(R.id.row_sub).text = size(box.context, r.size)
            row.findViewById<TextView>(R.id.row_action).setOnClickListener { startRegion(r) }
            regionRows[r.fileName] = row
            box.addView(row)
        }
    }

    private fun startRegion(r: Region) {
        val ctx = root?.context?.applicationContext ?: return
        val wifiOnly = settings.current.mapsWifiOnly
        scope.launch {
            val result = withContext(Dispatchers.IO) { MapDownloads.start(ctx, r.url, r.name, r.fileName, r.size, wifiOnly) }
            report(result, r.name, wifiOnly)
            refresh()
        }
    }

    // ------------------------------------------------------------------ URL

    /** Keeps the URL row visible above the keyboard while typing. */
    private fun onUrlFocus(focused: Boolean) {
        val scroll = leftScroll ?: return
        val spacer = keyboardSpacer ?: return
        spacer.layoutParams.height = if (focused) scroll.height else 0
        spacer.requestLayout()
        if (focused) scroll.post { urlRow?.let { row -> scroll.smoothScrollTo(0, (row.top - row.height).coerceAtLeast(0)) } }
    }

    private fun downloadFromUrl() {
        val input = urlInput ?: return
        val ctx = input.context
        val url = input.text.toString().trim()
        hideKeyboard()
        val problem = when (MapUrls.check(url)) {
            MapUrls.Verdict.OK -> null
            MapUrls.Verdict.NOT_HTTPS -> R.string.maps_msg_url_https
            MapUrls.Verdict.NOT_MAP_FILE -> R.string.maps_msg_url_map
            MapUrls.Verdict.TILE_SERVER -> R.string.maps_msg_url_tiles
            MapUrls.Verdict.INVALID -> R.string.maps_msg_url_invalid
        }
        if (problem != null) {
            showMessage(ctx.getString(problem), error = true)
            return
        }
        hideKeyboard()
        val fileName = MapFiles.safeFileName(url)
        val title = MapFiles.prettyName(fileName)
        val wifiOnly = settings.current.mapsWifiOnly
        val app = ctx.applicationContext
        scope.launch {
            // Ask the server first: catches typos (404) and gives the size for the space check.
            val (code, length) = withContext(Dispatchers.IO) { head(url) }
            if (code in 400..599) {
                showMessage(ctx.getString(R.string.maps_msg_url_missing, code), error = true)
                return@launch
            }
            val result = withContext(Dispatchers.IO) { MapDownloads.start(app, url, title, fileName, length, wifiOnly) }
            if (result is MapDownloads.StartResult.Started) urlInput?.setText("")
            report(result, title, wifiOnly)
            refresh()
        }
    }

    /** HTTP HEAD → (status, content length). (-1, -1) when offline: let DownloadManager retry. */
    private fun head(url: String): Pair<Int, Long> = try {
        val c = URL(url).openConnection() as HttpURLConnection
        c.requestMethod = "HEAD"
        c.connectTimeout = 10_000
        c.readTimeout = 10_000
        c.instanceFollowRedirects = true
        c.setRequestProperty("User-Agent", "DriveDeck")
        val code = c.responseCode
        val len = c.getHeaderField("Content-Length")?.toLongOrNull() ?: -1L
        c.disconnect()
        code to len
    } catch (e: Exception) {
        -1 to -1L
    }

    // ------------------------------------------------------------------ helpers

    private fun report(result: MapDownloads.StartResult, title: String, wifiOnly: Boolean) {
        val ctx = root?.context ?: return
        when (result) {
            MapDownloads.StartResult.Started -> showMessage(
                ctx.getString(if (wifiOnly) R.string.maps_msg_started_wifi else R.string.maps_msg_started, title), error = false,
            )
            MapDownloads.StartResult.AlreadyInstalled -> showMessage(ctx.getString(R.string.maps_msg_installed, title), error = false)
            MapDownloads.StartResult.AlreadyDownloading -> showMessage(ctx.getString(R.string.maps_msg_downloading, title), error = false)
            is MapDownloads.StartResult.NotEnoughSpace -> showMessage(
                ctx.getString(R.string.maps_msg_space, size(ctx, result.needed), size(ctx, result.free)), error = true,
            )
            MapDownloads.StartResult.NoStorage -> showMessage(ctx.getString(R.string.maps_msg_no_storage), error = true)
        }
    }

    private fun showMessage(text: String, error: Boolean) {
        val m = message ?: return
        m.text = text
        m.setTextColor(if (error) colorSignal else colorPrimary)
        m.visibility = View.VISIBLE
        leftScroll?.let { s -> s.post { s.smoothScrollTo(0, (m.top - m.height).coerceAtLeast(0)) } }
    }

    private fun styleAction(view: TextView, text: Int, color: Int, pill: Boolean) {
        val key = text * 31 + color + if (pill) 1 else 0
        if (view.tag == key && view.visibility == View.VISIBLE) return // unchanged: no work, no allocations
        view.tag = key
        view.visibility = View.VISIBLE
        view.setText(text)
        view.setTextColor(color)
        view.isEnabled = pill
        view.background = if (pill) ContextCompat.getDrawable(view.context, R.drawable.bg_pill_ghost) else null
    }

    private fun titleFor(fileName: String): String =
        regions.firstOrNull { it.fileName == fileName }?.name ?: MapFiles.prettyName(fileName)

    private fun hideKeyboard() {
        val input = urlInput ?: return
        input.clearFocus()
        (input.context.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager)
            .hideSoftInputFromWindow(input.windowToken, 0)
    }

    private fun header(root: View, id: Int, title: Int) {
        root.findViewById<View>(id).findViewById<TextView>(R.id.header_title).setText(title)
    }

    private fun size(ctx: Context, bytes: Long): String = Formatter.formatShortFileSize(ctx, bytes.coerceAtLeast(0))
}
