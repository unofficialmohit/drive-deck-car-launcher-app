package com.drivedeck.plugin.castscreen.setup

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import com.drivedeck.plugin.castscreen.Settings
import com.drivedeck.plugin.castscreen.core.CastEnv
import com.drivedeck.plugin.castscreen.core.MiracastAccess
import com.drivedeck.plugin.castscreen.core.Net
import com.drivedeck.plugin.castscreen.helper.HelperMain
import com.drivedeck.plugin.castscreen.setup.adb.AdbClient
import com.drivedeck.plugin.castscreen.setup.adb.AdbKey
import com.drivedeck.plugin.castscreen.setup.adb.AdbMdns
import com.drivedeck.plugin.castscreen.setup.adb.AdbPairing
import org.json.JSONObject
import java.io.File
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.util.concurrent.Executors

/**
 * Makes this unit visible as a Miracast display (see [MiracastAccess]): finds the firmware's
 * own display, or talks to Cast Screen's helper (started once per boot through network ADB,
 * Wireless debugging, root, Shizuku or a computer). State lives on the main thread.
 */
class AccessManager(private val env: CastEnv) : MiracastAccess() {
    private val ctx = env.ctx
    private val main = env.main
    private val io = Executors.newSingleThreadExecutor { r -> Thread(r, "cast-setup").apply { isDaemon = true } }

    private var started = false
    private var link: HelperLink? = null
    private var helperUp = false
    private var pong: JSONObject? = null
    private var helperError: String? = null
    private var restartAskedFor = -1

    private val firmware = FirmwareSink(ctx, ::onFirmwareJoin, ::onFirmwareLeave)
    private var fwResult: FirmwareSink.Result? = null
    private var linkTried = false

    private var advertising = false
    private var name = ""
    private var hint: String? = null
    private var shizuku: ShizukuLauncher? = null

    private val recheck = object : Runnable {
        override fun run() {
            if (!started) return
            if (!helperUp) checkFirmware()
            main.postDelayed(this, 10_000)
        }
    }

    // ------------------------------------------------------------------ status

    override fun mode(): Mode = when {
        helperUp -> Mode.HELPER
        fwResult == FirmwareSink.Result.SINK -> Mode.FIRMWARE
        !started || fwResult == null || !linkTried -> Mode.CHECKING
        else -> Mode.NONE
    }

    override fun detail(): String {
        hint?.let { return it }
        return when (mode()) {
            Mode.CHECKING -> "Looking for a built-in Miracast display…"
            Mode.FIRMWARE -> "Built-in display · phones connect through Android's own Wi-Fi Direct (accept its prompt if one appears)"
            Mode.HELPER -> helperDetail()
            Mode.NONE -> when {
                fwResult == FirmwareSink.Result.WIFI_OFF -> "Not allowed yet · Wi-Fi is off: turn it on (Wi-Fi Direct needs it)"
                fwResult == FirmwareSink.Result.UNKNOWN && Build.VERSION.SDK_INT >= 33 && !nearbyGranted() ->
                    "Not allowed yet · allow “Nearby devices” for DriveDeck so a built-in display can be detected"
                else -> "Not allowed yet"
            }
        }
    }

    private fun helperDetail(): String {
        val p = pong
        val prefs = Settings.prefs(ctx)
        val how = prefs.getString(KEY_METHOD, null)?.takeIf { p != null && prefs.getInt(KEY_METHOD_PID, -1) == p.optInt("pid", -2) }
            ?: "a computer (ADB)"
        val parts = ArrayList<String>()
        parts += "Allowed through $how" + if (p?.optInt("uid", 2000) == 0) " (as root)" else ""
        val sdk = p?.optInt("sdk", Build.VERSION.SDK_INT) ?: Build.VERSION.SDK_INT
        parts += when {
            p?.optBoolean("approver") == true -> "phones are accepted automatically"
            sdk >= 33 -> "phones may need to be accepted on this screen"
            else -> "accept the connection prompt on this screen when a phone connects"
        }
        if (p != null && !p.optBoolean("advertising")) parts += "idle while Cast Screen (Miracast) is off"
        helperError?.takeIf { it.isNotEmpty() }?.let { parts += "Wi-Fi Direct: $it" }
        parts += "lasts until the unit restarts"
        return parts.joinToString(" · ")
    }

    private fun nearbyGranted(): Boolean = Build.VERSION.SDK_INT < 33 ||
        Net.app(ctx).checkSelfPermission(Manifest.permission.NEARBY_WIFI_DEVICES) == PackageManager.PERMISSION_GRANTED

    private fun notifyChanged() {
        if (Thread.currentThread() === main.looper.thread) changed() else main.post { changed() }
    }

    // ------------------------------------------------------------------ lifecycle

    override fun start() {
        if (started) return
        started = true
        val l = HelperLink(HelperCommand.token(ctx), object : HelperLink.Listener {
            override fun onLinkState(up: Boolean, pong: JSONObject?) { main.post { onLink(up, pong) } }
            override fun onEvent(type: String, data: JSONObject) { main.post { onHelperEvent(type, data) } }
        })
        link = l
        l.start()
        // The link's first attempt takes well under a second.
        main.postDelayed({ if (started) { linkTried = true; changed() } }, 1500)
        checkFirmware()
        main.postDelayed(recheck, 10_000)
        changed()
    }

    override fun stop() {
        if (!started) return
        started = false
        main.removeCallbacks(recheck)
        link?.send("advertise off")
        link?.shutdown()
        link = null
        if (helperUp) {
            helperUp = false
            sessionListener?.onSourceDisconnected()
        }
        firmware.release()
        val s = shizuku
        shizuku = null
        io.execute { s?.release() }
        io.shutdown()
    }

    override fun setAdvertising(on: Boolean) {
        advertising = on
        if (helperUp) link?.send(if (on) "advertise on" else "advertise off")
        updateFirmwareWatch()
    }

    override fun setDeviceName(name: String) {
        val clean = name.replace('\n', ' ').replace('\r', ' ').trim().take(Settings.MAX_NAME)
        this.name = clean
        if (helperUp && clean.isNotEmpty()) link?.send("name $clean")
    }

    override fun disconnect() {
        if (helperUp) link?.send("disconnect")
        else if (fwResult == FirmwareSink.Result.SINK) firmware.disconnect()
    }

    // ------------------------------------------------------------------ helper link

    private fun onLink(up: Boolean, p: JSONObject?) {
        if (!started) return
        val was = helperUp
        val oldPong = pong
        helperUp = up
        pong = if (up) p ?: pong else null
        if (up) linkTried = true
        if (up && !was) {
            helperError = null
            if (name.isNotEmpty()) link?.send("name $name")
            link?.send(if (advertising) "advertise on" else "advertise off")
            updateFirmwareWatch()
        }
        if (up) {
            // A helper from an older Cast Screen (plugin updated): restart it with this code.
            val v = p?.optInt("version", -1) ?: -1
            if (v != -1 && v != HelperMain.VERSION && restartAskedFor != v) {
                restartAskedFor = v
                link?.send("restart ${HelperCommand.apkPath(ctx)}")
            }
            p?.optString("error")?.takeIf { it.isNotEmpty() }?.let { helperError = shortError(it) }
        }
        if (!up && was) {
            sessionListener?.onSourceDisconnected()
            checkFirmware()
            updateFirmwareWatch()
        }
        val changedPong = oldPong?.optBoolean("approver") != pong?.optBoolean("approver") ||
            oldPong?.optBoolean("advertising") != pong?.optBoolean("advertising")
        if (was != up || changedPong) changed()
    }

    private fun onHelperEvent(type: String, data: JSONObject) {
        if (!started) return
        when (type) {
            // An empty sourceIp is normal (we own the group and the phone hasn't sent us a
            // packet yet): the Miracast receiver then finds it by its RTSP port.
            "connected" -> if (advertising) {
                sessionListener?.onSourceConnected(
                    data.optString("sourceIp"), data.optInt("rtspPort", 7236), data.optString("localIp"),
                    data.optString("peer").takeIf { it.isNotEmpty() },
                )
            }
            "disconnected" -> sessionListener?.onSourceDisconnected()
            "error" -> { helperError = shortError(data.optString("msg")); changed() }
            "ok" -> if (helperError != null && data.optString("msg") == "setWfdInfo") { helperError = null; changed() }
            "approver", "advertising" -> link?.send("ping")
        }
    }

    private fun shortError(msg: String): String = when {
        msg.contains("SecurityException") || msg.contains("ermission") -> "this unit refused the helper ($msg)"
        msg.contains("Wi-Fi off", ignoreCase = true) || msg.contains("initialize returned null") -> "Wi-Fi is off"
        else -> msg
    }.take(160)

    // ------------------------------------------------------------------ firmware display

    private fun checkFirmware() {
        firmware.check { r ->
            main.post {
                if (!started) return@post
                val old = fwResult
                fwResult = r
                updateFirmwareWatch()
                if (old != r) changed()
            }
        }
    }

    private fun updateFirmwareWatch() {
        firmware.watch(started && advertising && !helperUp && fwResult == FirmwareSink.Result.SINK)
    }

    private fun onFirmwareJoin(sourceIp: String, port: Int, localIp: String, peer: String?) {
        if (started && advertising && !helperUp) sessionListener?.onSourceConnected(sourceIp, port, localIp, peer)
    }

    private fun onFirmwareLeave() {
        if (!helperUp) sessionListener?.onSourceDisconnected()
    }

    // ------------------------------------------------------------------ setup paths

    private fun setHint(text: String?) = main.post { hint = text; changed() }

    private fun finish(done: (Boolean, String) -> Unit, ok: Boolean, msg: String) = main.post {
        hint = null
        changed()
        done(ok, msg)
    }

    private fun execute(done: (Boolean, String) -> Unit, block: () -> Unit) {
        try {
            io.execute {
                try {
                    block()
                } catch (e: Throwable) {
                    finish(done, false, e.message ?: e.javaClass.simpleName)
                }
            }
        } catch (e: Exception) {
            done(false, "Cast Screen is closing")
        }
    }

    /** After a launch: wait for the helper to answer (the link retries fast meanwhile). */
    private fun verify(method: String, timeoutMs: Long, done: (Boolean, String) -> Unit, failMsg: String) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            val l = link ?: break
            l.hurry()
            if (l.up) {
                val pid = l.lastPong?.optInt("pid", -1) ?: -1
                Settings.prefs(ctx).edit().putString(KEY_METHOD, method).putInt(KEY_METHOD_PID, pid).apply()
                finish(done, true, "Cast permission is allowed ($method)")
                return
            }
            Thread.sleep(250)
        }
        finish(done, false, failMsg)
    }

    override fun connectAdb(host: String, port: Int, done: (Boolean, String) -> Unit) = execute(done) {
        setHint("Connecting to ADB at $host:$port… If this unit asks “Allow debugging?”, tick “Always allow” and tap Allow.")
        val key = AdbKey.load(File(ctx.filesDir, "adb"))
        val client = try {
            AdbClient.connect(host, port, key, onPrompt = {
                setHint("Tap “Allow” on this unit's debugging prompt (tick “Always allow” so it isn't asked again)")
            })
        } catch (e: ConnectException) {
            finish(done, false, "Nothing is listening at $host:$port. Turn on ADB over network (or Wireless debugging) in Developer options, or run “adb tcpip 5555” from a computer.")
            return@execute
        } catch (e: SocketTimeoutException) {
            finish(done, false, "No answer from $host:$port")
            return@execute
        }
        client.use { it.shell(HelperCommand.shellRobust(ctx)) }
        setHint("Starting Cast Screen's helper…")
        verify("network ADB", 8000, done, "ADB worked, but the helper didn't start. Try again, or use the command for a computer.")
    }

    override fun pairAdb(host: String, pairingPort: Int, code: String, done: (Boolean, String) -> Unit) = execute(done) {
        if (Build.VERSION.SDK_INT < 30) {
            finish(done, false, "Wireless debugging needs Android 11 or later")
            return@execute
        }
        setHint("Pairing with Wireless debugging…")
        val key = AdbKey.load(File(ctx.filesDir, "adb"))
        try {
            AdbPairing.pair(host, pairingPort, code, key)
        } catch (e: ConnectException) {
            finish(done, false, "The pairing port $pairingPort isn't open: keep the “Pair device with pairing code” box open and check the port")
            return@execute
        }
        setHint("Paired. Finding the Wireless debugging port…")
        val prefs = Settings.prefs(ctx)
        val port = AdbMdns.findConnectPort(ctx) ?: prefs.getInt(KEY_TLS_PORT, 0).takeIf { it > 0 }
        if (port == null) {
            finish(done, false, "Paired, but the Wireless debugging port wasn't found. Enter the port shown under “IP address & Port” in Network ADB above (IP 127.0.0.1) and tap Connect.")
            return@execute
        }
        prefs.edit().putInt(KEY_TLS_PORT, port).apply()
        setHint("Connecting to Wireless debugging (port $port)…")
        val client = AdbClient.connect(host, port, key)
        client.use { it.shell(HelperCommand.shellRobust(ctx)) }
        setHint("Starting Cast Screen's helper…")
        verify("Wireless debugging", 8000, done, "Wireless debugging worked, but the helper didn't start. Try again.")
    }

    override fun rootAvailable(): Boolean = RootLauncher.available()

    override fun useRoot(done: (Boolean, String) -> Unit) = execute(done) {
        setHint("Asking for root… allow DriveDeck in the root prompt.")
        val cmd = HelperCommand.shellRobust(ctx)
        val code = RootLauncher.run(cmd, asShell = true)
        if (code == null) {
            finish(done, false, "Root wasn't granted (or the prompt timed out)")
            return@execute
        }
        setHint("Starting Cast Screen's helper…")
        val l = link
        val deadline = System.currentTimeMillis() + 5000
        while (System.currentTimeMillis() < deadline && l?.up != true) { l?.hurry(); Thread.sleep(250) }
        if (l?.up != true) {
            // This su can't switch to the shell user: run the helper as root instead.
            if (RootLauncher.run(cmd, asShell = false) == null) {
                finish(done, false, "Root wasn't granted")
                return@execute
            }
        }
        verify("root", 8000, done, "Root worked, but the helper didn't start on this unit.")
    }

    override fun shizukuAvailable(): Boolean = (shizuku ?: ShizukuLauncher(ctx).also { shizuku = it }).installed()

    override fun useShizuku(done: (Boolean, String) -> Unit) = execute(done) {
        val launcher = shizuku ?: ShizukuLauncher(ctx).also { shizuku = it }
        setHint("Asking Shizuku…")
        val (status, msg) = launcher.start(HelperCommand.token(ctx))
        when (status) {
            ShizukuStarterService.STATUS_STARTED -> {
                setHint("Starting Cast Screen's helper…")
                verify("Shizuku", 8000, done, "Shizuku ran the command, but the helper didn't start.")
            }
            ShizukuStarterService.STATUS_REQUESTED -> {
                setHint("$msg (Shizuku app)…")
                verify("Shizuku", 60_000, done, "Shizuku permission wasn't given")
            }
            else -> finish(done, false, msg)
        }
        launcher.release()
    }

    override fun manualCommand(): String = HelperCommand.forComputer(ctx)

    private companion object {
        const val KEY_METHOD = "helper_method"
        const val KEY_METHOD_PID = "helper_method_pid"
        const val KEY_TLS_PORT = "adb_tls_port"
    }
}
