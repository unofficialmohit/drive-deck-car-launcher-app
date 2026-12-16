package com.drivedeck.plugin.castscreen

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.drivedeck.plugin.api.DriveDeckPlugin
import com.drivedeck.plugin.api.PluginHost
import com.drivedeck.plugin.castscreen.core.CastEnv
import com.drivedeck.plugin.castscreen.core.CastHub
import com.drivedeck.plugin.castscreen.core.MiracastAccess
import com.drivedeck.plugin.castscreen.core.Net
import com.drivedeck.plugin.castscreen.core.State
import com.drivedeck.plugin.castscreen.core.Status

/**
 * DriveDeck plugin: Cast Screen. Three receivers (AirPlay, Miracast, DLNA) that run while
 * this screen is open, each shown as a tile with its live status and address, plus the
 * settings (name, receivers, player for links, Miracast setup).
 */
class CastScreenPlugin : DriveDeckPlugin, PluginHost.Listener {
    private enum class Page { HOME, SETTINGS }

    private var ui: Ui? = null
    private var hub: CastHub? = null
    private var page = Page.HOME
    private var resumed = false

    private var rootView: LinearLayout? = null
    private var backBtn: ImageView? = null
    private var settingsBtn: ImageView? = null
    private var titleView: TextView? = null
    private var homeScroll: ScrollView? = null
    private var settingsScroll: ScrollView? = null

    // home
    private var nameView: TextView? = null
    private var ipView: TextView? = null
    private val tiles = LinkedHashMap<String, Tile>()

    // settings: Miracast setup
    private var setupDot: View? = null
    private var setupTitle: TextView? = null
    private var setupDetail: TextView? = null
    private var setupResult: TextView? = null
    private val setupInputs = ArrayList<View>()
    private var rootBtn: TextView? = null
    private var pairForm: View? = null
    private var pairedBox: View? = null
    private var shizukuBtn: TextView? = null
    private var busy = false

    private val accessListener = Runnable { refreshSetup(); refreshTiles() }
    private val ticker = object : Runnable {
        override fun run() {
            if (ui == null) return
            hub?.checkNetwork()
            refreshHeader()
            refreshSetup()
            rootView?.postDelayed(this, 4000)
        }
    }

    private class Tile(
        val protocol: String,
        val icon: ImageView,
        val title: TextView,
        val sub: TextView,
        val dot: View,
        val status: TextView,
        val address: TextView,
        val hint: TextView,
    )

    // ------------------------------------------------------------------ lifecycle

    override fun createView(context: Context, host: PluginHost): View {
        val u = Ui(context, host)
        ui = u
        val env = CastEnv(context, host)
        val hub = CastHub(env)
        this.hub = hub

        val root = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        rootView = root
        root.addView(buildTopBar(u), LinearLayout.LayoutParams(-1, u.px(52)))
        val body = FrameLayout(context)
        root.addView(body, LinearLayout.LayoutParams(-1, 0, 1f).apply { topMargin = u.px(6) })
        homeScroll = ScrollView(context).apply { isVerticalScrollBarEnabled = false }
        body.addView(homeScroll, FrameLayout.LayoutParams(-1, -1))
        settingsScroll = ScrollView(context).apply { isVerticalScrollBarEnabled = false; visibility = View.GONE }
        body.addView(settingsScroll, FrameLayout.LayoutParams(-1, -1))

        env.onStatus = { refreshTiles() }
        hub.access.addListener(accessListener)
        host.addListener(this)
        buildHome()
        showPage(Page.HOME)
        hub.start()
        askWifiPermission(host, context)
        return root
    }

    override fun onResume() {
        resumed = true
        rootView?.removeCallbacks(ticker)
        rootView?.post(ticker)
    }

    override fun onPause() {
        resumed = false
        rootView?.removeCallbacks(ticker)
    }

    override fun onDestroy() {
        rootView?.removeCallbacks(ticker)
        ui?.h?.removeListener(this)
        hub?.access?.removeListener(accessListener)
        runCatching { hub?.stop() }
        hub = null
        ui = null
        rootView = null
        tiles.clear()
        setupInputs.clear()
    }

    /** Android 13+: finding the firmware's own Miracast display needs "Nearby devices". */
    private fun askWifiPermission(host: PluginHost, c: Context) {
        if (Build.VERSION.SDK_INT < 33 || !Settings.enabled(c, Settings.MIRACAST)) return
        val granted = Net.app(c).checkSelfPermission(Manifest.permission.NEARBY_WIFI_DEVICES) == PackageManager.PERMISSION_GRANTED
        if (!granted) runCatching { host.requestPermission(Manifest.permission.NEARBY_WIFI_DEVICES) }
    }

    // ------------------------------------------------------------------ top bar / pages

    private fun buildTopBar(u: Ui): View {
        val bar = u.horizontal().apply { setPadding(u.px(4), 0, u.px(4), 0) }
        backBtn = ImageView(u.c).apply {
            setImageResource(R.drawable.ic_back)
            scaleType = ImageView.ScaleType.CENTER
            contentDescription = "Back"
            setOnClickListener { showPage(Page.HOME) }
        }
        bar.addView(backBtn, LinearLayout.LayoutParams(u.px(52), u.px(52)))
        titleView = u.title("Cast Screen", 20f).apply { setPadding(u.px(8), 0, 0, 0) }
        bar.addView(titleView, LinearLayout.LayoutParams(0, -2, 1f))
        settingsBtn = ImageView(u.c).apply {
            setImageResource(R.drawable.ic_settings)
            scaleType = ImageView.ScaleType.CENTER
            contentDescription = "Settings"
            setOnClickListener { showPage(Page.SETTINGS) }
        }
        bar.addView(settingsBtn, LinearLayout.LayoutParams(u.px(52), u.px(52)))
        return bar
    }

    private fun showPage(p: Page) {
        val u = ui ?: return
        page = p
        u.hideKeyboard(rootView ?: return)
        if (p == Page.SETTINGS) buildSettings() else { buildHome() }
        homeScroll?.visibility = if (p == Page.HOME) View.VISIBLE else View.GONE
        settingsScroll?.visibility = if (p == Page.SETTINGS) View.VISIBLE else View.GONE
        backBtn?.visibility = if (p == Page.SETTINGS) View.VISIBLE else View.GONE
        settingsBtn?.visibility = if (p == Page.HOME) View.VISIBLE else View.GONE
        titleView?.text = if (p == Page.HOME) "Cast Screen" else "Cast Screen settings"
        titleView?.setPadding(u.px(if (p == Page.HOME) 16 else 4), 0, 0, 0)
        applyColors()
    }

    // ------------------------------------------------------------------ home

    private fun buildHome() {
        val u = ui ?: return
        val c = u.c
        tiles.clear()
        val col = u.vertical(16, 4)

        col.addView(u.note("Visible to phones as"))
        nameView = u.title(Settings.deviceName(c), 24f)
        col.addView(nameView)
        ipView = u.note("").apply { setPadding(0, u.px(2), 0, 0) }
        col.addView(ipView)

        val row = AdaptiveRow(c, u.px(760), u.px(14))
        tile(u, row, Settings.AIRPLAY, R.drawable.ic_airplay, "AirPlay", "iPhone · iPad · Mac · Screen Mirroring")
        tile(u, row, Settings.MIRACAST, R.drawable.ic_miracast, "Cast Screen", "Android · Windows · Miracast")
        tile(u, row, Settings.DLNA, R.drawable.ic_dlna, "DLNA", "Videos from apps · Media Renderer")
        col.addView(row, LinearLayout.LayoutParams(-1, -2).apply { topMargin = u.px(16) })

        col.addView(
            u.note("AirPlay and DLNA need the phone on the same Wi-Fi as this unit (or on its hotspot). Cast Screen connects directly over Wi-Fi Direct.")
                .apply { setPadding(0, u.px(16), 0, u.px(20)) },
        )
        homeScroll?.removeAllViews()
        homeScroll?.addView(col)
        refreshHeader()
        refreshTiles()
    }

    private fun tile(u: Ui, parent: LinearLayout, protocol: String, iconRes: Int, title: String, sub: String) {
        val c = u.c
        val card = u.vertical(20, 18).apply { background = u.card() }
        val icon = ImageView(c).apply {
            setImageResource(iconRes)
            scaleType = ImageView.ScaleType.FIT_CENTER
            setPadding(u.px(14), u.px(14), u.px(14), u.px(14))
        }
        card.addView(icon, LinearLayout.LayoutParams(u.px(64), u.px(64)))
        val t = u.title(title, 20f).apply { setPadding(0, u.px(12), 0, 0) }
        card.addView(t)
        val s = u.note(sub)
        card.addView(s)
        val statusRow = u.horizontal().apply { setPadding(0, u.px(14), 0, 0) }
        val dot = u.dot(0)
        statusRow.addView(dot, LinearLayout.LayoutParams(u.px(10), u.px(10)).apply { marginEnd = u.px(8) })
        val status = u.title("", 15f)
        statusRow.addView(status, LinearLayout.LayoutParams(0, -2, 1f))
        card.addView(statusRow)
        val address = TextView(c).apply { textSize = 15f; typeface = Typeface.MONOSPACE; setTextColor(u.h.textSecondaryColor()); setPadding(u.px(18), u.px(2), 0, 0) }
        card.addView(address)
        val hint = u.note("").apply { setPadding(0, u.px(12), 0, 0) }
        card.addView(hint)
        card.setOnClickListener {
            if (protocol == Settings.MIRACAST && hub?.receiver(protocol)?.status()?.state == State.NEEDS_SETUP) showPage(Page.SETTINGS)
            else if (hub?.receiver(protocol)?.status()?.state == State.OFF) showPage(Page.SETTINGS)
        }
        parent.addView(card)
        tiles[protocol] = Tile(protocol, icon, t, s, dot, status, address, hint)
    }

    private fun refreshHeader() {
        val u = ui ?: return
        nameView?.text = Settings.deviceName(u.c)
        val ips = Net.allIps()
        ipView?.text = if (ips.isEmpty()) "No network: connect this unit to Wi-Fi or turn on its hotspot"
        else "This unit: " + ips.joinToString(" · ")
    }

    private fun refreshTiles() {
        val u = ui ?: return
        val hub = hub ?: return
        val name = Settings.deviceName(u.c)
        for ((protocol, tile) in tiles) {
            val st = runCatching { hub.receiver(protocol).status() }.getOrDefault(Status.OFF)
            tile.status.text = st.text
            (tile.dot.background as? GradientDrawable)?.setColor(stateColor(u, st.state))
            tile.address.text = st.address.orEmpty()
            tile.address.visibility = if (st.address.isNullOrEmpty()) View.GONE else View.VISIBLE
            tile.hint.text = when {
                st.state == State.OFF -> "Turned off · tap to change"
                protocol == Settings.MIRACAST && st.state == State.NEEDS_SETUP && hub.access.blocked() -> "Use AirPlay or DLNA instead · tap for details"
                protocol == Settings.MIRACAST && st.state == State.NEEDS_SETUP -> "Needs one-time setup · tap to open"
                protocol == Settings.AIRPLAY -> "On iPhone: Control Centre → Screen Mirroring → “$name”"
                protocol == Settings.MIRACAST -> "On the phone: Cast / Smart View / Screen Cast → “$name”"
                else -> "In a video app, tap the cast / TV icon → “$name”"
            }
        }
    }

    private fun stateColor(u: Ui, s: State): Int = when (s) {
        State.LISTENING -> 0xFF3DBE6E.toInt()
        State.CONNECTED -> u.h.accentColor()
        State.STARTING, State.NEEDS_SETUP -> 0xFFE0A030.toInt()
        State.ERROR -> 0xFFE05050.toInt()
        State.OFF -> u.h.textSecondaryColor()
    }

    // ------------------------------------------------------------------ settings

    private fun buildSettings() {
        val u = ui ?: return
        val hub = hub ?: return
        val c = u.c
        u.forgetSwitches()
        setupInputs.clear()
        val col = u.vertical(16, 0)

        col.addView(u.sectionTitle("Name"))
        col.addView(
            u.field("Name shown on phones", Settings.deviceName(c)) { v ->
                val old = Settings.deviceName(c)
                Settings.setDeviceName(c, v)
                if (Settings.deviceName(c) != old) { hub.rename(); refreshHeader() }
            },
            LinearLayout.LayoutParams(-1, u.px(48)).apply { topMargin = u.px(4) },
        )
        col.addView(u.note("Shown on iPhones, Android phones and apps when they look for a screen. Leave empty for “${Settings.defaultName(c)}”.").apply { setPadding(0, u.px(6), 0, 0) })

        col.addView(u.sectionTitle("Receivers"))
        col.addView(u.switchRow("AirPlay", "iPhone, iPad and Mac screen mirroring and videos", Settings.enabled(c, Settings.AIRPLAY)) { hub.setEnabled(Settings.AIRPLAY, it) })
        col.addView(u.switchRow("Cast Screen (Miracast)", "Android phones (Cast, Smart View, Screen Cast) and Windows (Win + K)", Settings.enabled(c, Settings.MIRACAST)) { hub.setEnabled(Settings.MIRACAST, it) })
        col.addView(u.switchRow("DLNA", "Videos sent from apps (YouTube, browsers, media servers)", Settings.enabled(c, Settings.DLNA)) { hub.setEnabled(Settings.DLNA, it) })

        // Only while the Video plugin is installed: otherwise links always use the built-in player.
        if (runCatching { u.h.hasVideoPlayer() }.getOrDefault(false)) {
            col.addView(u.sectionTitle("Player for videos"))
            col.addView(u.choiceRow(listOf("VLC (Video plugin)", "Built-in player"), if (Settings.player(c) == Settings.PLAYER_EXO) 1 else 0) {
                Settings.setPlayer(c, if (it == 1) Settings.PLAYER_EXO else Settings.PLAYER_VLC)
            })
            col.addView(u.note("For videos sent by DLNA and AirPlay. Screen mirroring always uses the fastest built-in decoder.").apply { setPadding(0, u.px(8), 0, 0) })
        }

        buildSetup(u, col, hub.access)
        col.addView(View(c), LinearLayout.LayoutParams(-1, u.px(28)))
        settingsScroll?.removeAllViews()
        settingsScroll?.addView(col)
        refreshSetup()
        hub.access.checkPaired()
    }

    private fun buildSetup(u: Ui, col: LinearLayout, access: MiracastAccess) {
        val c = u.c
        col.addView(u.sectionTitle("Cast Screen (Miracast) setup"))

        // Status card: live.
        val card = u.vertical(18, 14).apply { background = u.card(16f) }
        val head = u.horizontal()
        setupDot = u.dot(0)
        head.addView(setupDot, LinearLayout.LayoutParams(u.px(12), u.px(12)).apply { marginEnd = u.px(10) })
        setupTitle = u.title("", 17f)
        head.addView(setupTitle, LinearLayout.LayoutParams(0, -2, 1f))
        card.addView(head)
        setupDetail = u.note("").apply { setPadding(u.px(22), u.px(4), 0, 0) }
        card.addView(setupDetail)
        col.addView(card, LinearLayout.LayoutParams(-1, -2).apply { topMargin = u.px(6) })
        col.addView(u.note("Android lets only built-in apps show up as a Miracast screen. If this unit doesn't, allow Cast Screen once with any one option below. It lasts until the unit restarts.").apply { setPadding(0, u.px(10), 0, 0) })

        setupResult = TextView(c).apply { textSize = 14f; typeface = Typeface.DEFAULT_BOLD; setPadding(0, u.px(10), 0, 0); visibility = View.GONE }
        col.addView(setupResult)

        // 1. Network ADB (this unit's own ADB over TCP).
        col.addView(u.title("Network ADB").apply { setPadding(0, u.px(18), 0, 0) })
        col.addView(u.note("If ADB over network (TCP) is on, enter its port and tap Connect. This unit's address is filled in for you, and a port that works is remembered."))
        val adbRow = u.horizontal().apply { setPadding(0, u.px(8), 0, 0) }
        val portField = u.field("Port", Settings.adbPort(c).toString(), numeric = true)
        adbRow.addView(portField, LinearLayout.LayoutParams(u.px(150), u.px(46)))
        val connectBtn = u.button("Connect") {
            val port = portField.text.toString().trim().toIntOrNull()
            if (port == null || port !in 1..65535) { showResult(false, "Enter the ADB port (usually 5555)"); return@button }
            run("Connecting to port $port…") { done -> access.connectAdb("127.0.0.1", port, done) }
        }
        adbRow.addView(connectBtn, LinearLayout.LayoutParams(-2, u.px(46)).apply { marginStart = u.px(8) })
        col.addView(adbRow)
        setupInputs += listOf(portField, connectBtn)

        // 2. Wireless debugging pairing (Android 11+).
        if (Build.VERSION.SDK_INT >= 30) {
            col.addView(u.title("Wireless debugging (Android 11+)").apply { setPadding(0, u.px(18), 0, 0) })
            val form = u.vertical()
            form.addView(u.note("On this unit: Developer options → Wireless debugging → Pair device with pairing code. Enter the port and the 6-digit code it shows (the unit can stay on any Wi-Fi)."))
            val pairRow = u.horizontal().apply { setPadding(0, u.px(8), 0, 0) }
            val pairPort = u.field("Pairing port", "", numeric = true)
            val code = u.field("Pairing code", "", numeric = true)
            pairRow.addView(pairPort, LinearLayout.LayoutParams(u.px(150), u.px(46)))
            pairRow.addView(code, LinearLayout.LayoutParams(0, u.px(46), 1f).apply { marginStart = u.px(8) })
            val pairBtn = u.button("Pair & allow") {
                val p = pairPort.text.toString().toIntOrNull()
                val k = code.text.toString().trim()
                if (p == null || p !in 1..65535 || k.length < 6) { showResult(false, "Enter the pairing port and the 6-digit code"); return@button }
                run("Pairing…") { done -> access.pairAdb("127.0.0.1", p, k, done) }
            }
            pairRow.addView(pairBtn, LinearLayout.LayoutParams(-2, u.px(46)).apply { marginStart = u.px(8) })
            form.addView(pairRow)
            val devBtn = u.chip("Open Developer options") { openDeveloperOptions(c) }
            u.styleChip(devBtn, false)
            form.addView(devBtn, LinearLayout.LayoutParams(-2, u.px(40)).apply { topMargin = u.px(8) })
            col.addView(form)
            // Already paired: no port or code needed, just Allow.
            val paired = u.vertical()
            paired.addView(u.note("This device is already paired. Tap Allow to turn on Cast Screen (Wireless debugging must be on)."))
            val allowBtn = u.button("Allow") { run("Connecting to Wireless debugging…") { done -> access.allowPaired(done) } }
            paired.addView(allowBtn, LinearLayout.LayoutParams(-2, u.px(46)).apply { topMargin = u.px(8) })
            col.addView(paired)
            pairForm = form
            pairedBox = paired
            setupInputs += allowBtn
            setupInputs += listOf(pairPort, code, pairBtn, devBtn)
        }

        // 3. Root.
        col.addView(u.title("Root").apply { setPadding(0, u.px(18), 0, 0) })
        col.addView(u.note("For rooted units (Magisk / KernelSU / su): asks for root once."))
        rootBtn = u.button("Allow with root") { run("Asking for root…") { done -> access.useRoot(done) } }
        col.addView(rootBtn, LinearLayout.LayoutParams(-2, u.px(46)).apply { topMargin = u.px(8) })
        setupInputs += rootBtn!!

        // 4. Shizuku.
        col.addView(u.title("Shizuku").apply { setPadding(0, u.px(18), 0, 0) })
        col.addView(u.note("If the Shizuku app is installed and running: asks Shizuku for permission once."))
        shizukuBtn = u.button("Allow with Shizuku") { run("Asking Shizuku…") { done -> access.useShizuku(done) } }
        col.addView(shizukuBtn, LinearLayout.LayoutParams(-2, u.px(46)).apply { topMargin = u.px(8) })
        setupInputs += shizukuBtn!!

        // 5. From a computer.
        col.addView(u.title("From a computer").apply { setPadding(0, u.px(18), 0, 0) })
        col.addView(u.note("Connect this unit to a computer with ADB (USB or network) and run:"))
        val cmd = TextView(c).apply {
            text = access.manualCommand()
            textSize = 13f
            typeface = Typeface.MONOSPACE
            setTextIsSelectable(true)
            setTextColor(u.h.textPrimaryColor())
            setPadding(u.px(14), u.px(10), u.px(14), u.px(10))
            background = u.card(12f)
        }
        col.addView(cmd, LinearLayout.LayoutParams(-1, -2).apply { topMargin = u.px(8) })
    }

    /** Runs one setup action: everything stays disabled until it reports back. */
    private fun run(progress: String, action: (done: (Boolean, String) -> Unit) -> Unit) {
        if (busy) return
        busy = true
        setupResult?.apply { visibility = View.VISIBLE; text = progress; setTextColor(ui?.h?.textSecondaryColor() ?: 0) }
        refreshSetup()
        val done: (Boolean, String) -> Unit = { ok, msg ->
            rootView?.post {
                busy = false
                showResult(ok, msg)
                refreshSetup()
            }
        }
        runCatching { action(done) }.onFailure { done(false, it.message ?: it.javaClass.simpleName) }
    }

    private fun showResult(ok: Boolean, msg: String) {
        setupResult?.apply {
            visibility = View.VISIBLE
            text = msg
            setTextColor(if (ok) 0xFF3DBE6E.toInt() else 0xFFE05050.toInt())
        }
    }

    /** Live: called on every access change, and every few seconds while open. */
    private fun refreshSetup() {
        val u = ui ?: return
        val access = hub?.access ?: return
        if (page != Page.SETTINGS) return
        val mode = runCatching { access.mode() }.getOrDefault(MiracastAccess.Mode.NONE)
        val allowed = mode == MiracastAccess.Mode.FIRMWARE || mode == MiracastAccess.Mode.HELPER
        setupTitle?.text = when (mode) {
            MiracastAccess.Mode.CHECKING -> "Checking…"
            MiracastAccess.Mode.FIRMWARE -> "Built-in Miracast screen found: no setup needed"
            MiracastAccess.Mode.HELPER -> "Cast permission is allowed"
            MiracastAccess.Mode.NONE -> if (runCatching { access.blocked() }.getOrDefault(false)) "Not supported by this unit's Android" else "Not allowed yet"
        }
        setupDetail?.text = runCatching { access.detail() }.getOrDefault("")
        (setupDot?.background as? GradientDrawable)?.setColor(
            when (mode) {
                MiracastAccess.Mode.FIRMWARE, MiracastAccess.Mode.HELPER -> 0xFF3DBE6E.toInt()
                MiracastAccess.Mode.CHECKING -> u.h.textSecondaryColor()
                MiracastAccess.Mode.NONE -> 0xFFE0A030.toInt()
            },
        )
        val isPaired = runCatching { access.isPaired() }.getOrDefault(false)
        pairForm?.visibility = if (isPaired) View.GONE else View.VISIBLE
        pairedBox?.visibility = if (isPaired) View.VISIBLE else View.GONE
        val canAct = !allowed && !busy
        for (v in setupInputs) u.setEnabledLook(v, canAct)
        rootBtn?.let { u.setEnabledLook(it, canAct && runCatching { access.rootAvailable() }.getOrDefault(false)) }
        shizukuBtn?.let { u.setEnabledLook(it, canAct && runCatching { access.shizukuAvailable() }.getOrDefault(false)) }
        if (allowed && !busy) setupResult?.visibility = View.GONE
    }

    private fun openDeveloperOptions(c: Context) {
        val intents = listOf(
            Intent(android.provider.Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS),
            Intent(android.provider.Settings.ACTION_DEVICE_INFO_SETTINGS),
        )
        for (i in intents) {
            if (runCatching { c.startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }.isSuccess) return
        }
        showResult(false, "Couldn't open Developer options on this unit")
    }

    // ------------------------------------------------------------------ colours

    override fun onColorsChanged() {
        when (page) {
            Page.HOME -> buildHome()
            Page.SETTINGS -> buildSettings()
        }
        applyColors()
    }

    override fun onDriveUpdate(speedKmh: Float?, bearing: Float?) = Unit

    private fun applyColors() {
        val u = ui ?: return
        val h = u.h
        titleView?.setTextColor(h.textPrimaryColor())
        backBtn?.imageTintList = ColorStateList.valueOf(h.textPrimaryColor())
        settingsBtn?.imageTintList = ColorStateList.valueOf(h.textSecondaryColor())
        for (t in tiles.values) {
            t.icon.imageTintList = ColorStateList.valueOf(h.accentColor())
            t.icon.background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(u.soft()) }
        }
        u.applySwitchColors()
    }

    /** Side by side when there's room, else stacked. */
    private class AdaptiveRow(c: Context, private val minWidth: Int, private val gap: Int) : LinearLayout(c) {
        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val wide = MeasureSpec.getSize(widthMeasureSpec) >= minWidth
            orientation = if (wide) HORIZONTAL else VERTICAL
            for (i in 0 until childCount) {
                val lp = getChildAt(i).layoutParams as LayoutParams
                if (wide) {
                    lp.width = 0; lp.height = LayoutParams.MATCH_PARENT; lp.weight = 1f
                    lp.setMargins(if (i == 0) 0 else gap, 0, 0, 0)
                } else {
                    lp.width = LayoutParams.MATCH_PARENT; lp.height = LayoutParams.WRAP_CONTENT; lp.weight = 0f
                    lp.setMargins(0, if (i == 0) 0 else gap, 0, 0)
                }
            }
            super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        }
    }
}
