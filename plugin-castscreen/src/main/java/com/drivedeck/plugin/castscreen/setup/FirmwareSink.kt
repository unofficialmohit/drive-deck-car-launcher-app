package com.drivedeck.plugin.castscreen.setup

import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.NetworkInfo
import android.net.wifi.p2p.WifiP2pDevice
import android.net.wifi.p2p.WifiP2pGroup
import android.net.wifi.p2p.WifiP2pInfo
import android.net.wifi.p2p.WifiP2pManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import com.drivedeck.plugin.castscreen.core.Net
import java.net.Inet4Address
import java.net.NetworkInterface
import java.util.concurrent.Executors

/**
 * The firmware's own Miracast display, through public APIs only (inside DriveDeck):
 *  - [check]: does this unit already advertise itself as a Wi-Fi Display sink?
 *  - [watch]: when a phone joins through Android's own Wi-Fi Direct, find its address.
 * Main thread.
 */
@SuppressLint("MissingPermission")
internal class FirmwareSink(private val c: Context, private val onJoin: (sourceIp: String, port: Int, localIp: String, peer: String?) -> Unit, private val onLeave: () -> Unit) {
    enum class Result { SINK, NOT_SINK, WIFI_OFF, UNKNOWN }

    private val app = Net.app(c)
    private val main = Handler(Looper.getMainLooper())
    private val manager: WifiP2pManager? = app.getSystemService(Context.WIFI_P2P_SERVICE) as? WifiP2pManager
    private var channel: WifiP2pManager.Channel? = null
    private var receiver: BroadcastReceiver? = null
    private val io = Executors.newSingleThreadExecutor { r -> Thread(r, "fw-sink").apply { isDaemon = true } }
    private var joinedIp: String? = null
    private var lookupGen = 0

    private fun channel(): WifiP2pManager.Channel? {
        channel?.let { return it }
        val m = manager ?: return null
        return runCatching { m.initialize(app, Looper.getMainLooper()) { channel = null } }.getOrNull().also { channel = it }
    }

    /** Asks Android for this unit's own Wi-Fi Direct device and its WFD info. */
    fun check(done: (Result) -> Unit) {
        val m = manager ?: return done(Result.UNKNOWN)
        val ch = channel() ?: return done(Result.WIFI_OFF)
        if (Build.VERSION.SDK_INT >= 29) {
            val ok = runCatching {
                m.requestDeviceInfo(ch) { d -> done(classify(d)) }
            }.isSuccess
            if (!ok) done(Result.UNKNOWN) // no permission (Nearby devices / location)
        } else {
            // Before Android 10 THIS_DEVICE_CHANGED is sticky: the last one says it all.
            val sticky = runCatching { app.registerReceiver(null, IntentFilter(WifiP2pManager.WIFI_P2P_THIS_DEVICE_CHANGED_ACTION)) }.getOrNull()
            @Suppress("DEPRECATION")
            val d = sticky?.getParcelableExtra<WifiP2pDevice>(WifiP2pManager.EXTRA_WIFI_P2P_DEVICE)
            done(if (sticky == null) Result.UNKNOWN else classify(d))
        }
    }

    private fun classify(d: WifiP2pDevice?): Result {
        if (d == null) return Result.WIFI_OFF
        val info = Wfd.of(d) ?: return Result.NOT_SINK
        if (!Wfd.isEnabled(info)) return Result.NOT_SINK
        return when (Wfd.deviceType(info)) {
            1, 2, 3 -> Result.SINK // primary sink, secondary sink, source-or-primary-sink
            else -> Result.NOT_SINK
        }
    }

    /** Start / stop picking up phones that join through the firmware's display. */
    fun watch(on: Boolean) {
        if (on == (receiver != null)) return
        if (on) {
            val r = object : BroadcastReceiver() {
                override fun onReceive(context: Context, intent: Intent) = onConnectionChanged(intent)
            }
            receiver = r
            val filter = IntentFilter(WifiP2pManager.WIFI_P2P_CONNECTION_CHANGED_ACTION)
            runCatching {
                if (Build.VERSION.SDK_INT >= 33) app.registerReceiver(r, filter, Context.RECEIVER_NOT_EXPORTED) else app.registerReceiver(r, filter)
            }
        } else {
            receiver?.let { r -> runCatching { app.unregisterReceiver(r) } }
            receiver = null
            lookupGen++
            if (joinedIp != null) { joinedIp = null; onLeave() }
        }
    }

    private fun onConnectionChanged(intent: Intent) {
        @Suppress("DEPRECATION")
        val net = intent.getParcelableExtra<NetworkInfo>(WifiP2pManager.EXTRA_NETWORK_INFO)
        @Suppress("DEPRECATION")
        val info = intent.getParcelableExtra<WifiP2pInfo>(WifiP2pManager.EXTRA_WIFI_P2P_INFO)
        @Suppress("DEPRECATION")
        val connected = info?.groupFormed == true || net?.isConnected == true
        if (!connected) {
            lookupGen++
            if (joinedIp != null) { joinedIp = null; onLeave() }
            return
        }
        val m = manager ?: return
        val ch = channel() ?: return
        val gen = ++lookupGen
        runCatching {
            m.requestConnectionInfo(ch) { ci ->
                if (ci == null || !ci.groupFormed) return@requestConnectionInfo
                runCatching { m.requestGroupInfo(ch) { g -> resolve(gen, ci, g) } }.onFailure { resolve(gen, ci, null) }
            }
        }
    }

    /**
     * Group client: the phone is the owner, so its address is known. Group owner: apps can't
     * read the ARP table (Android 10+), so report no address and the Miracast receiver finds
     * the phone by its RTSP port. (Never probe here: a phone takes exactly one RTSP
     * connection, and a probe that connects and closes again ends its cast.)
     */
    private fun resolve(gen: Int, ci: WifiP2pInfo, g: WifiP2pGroup?) {
        val peer: WifiP2pDevice? = if (ci.isGroupOwner) g?.clientList?.firstOrNull() else g?.owner
        val port = Wfd.of(peer)?.let { Wfd.controlPort(it) }?.takeIf { it in 1..65535 } ?: 7236
        val iface = g?.`interface`
        val peerName = peer?.deviceName
        io.execute {
            val local = localIpv4(iface) ?: ""
            val source = if (!ci.isGroupOwner) ci.groupOwnerAddress?.hostAddress else ""
            main.post {
                if (gen != lookupGen || receiver == null || source == null) return@post
                // One report per group (the broadcast repeats); joinedIp is reset when it ends.
                if (joinedIp != null) return@post
                joinedIp = source
                onJoin(source, port, local, peerName)
            }
        }
    }

    private fun localIpv4(iface: String?): String? = runCatching {
        val ni = (if (iface != null) NetworkInterface.getByName(iface) else null)
            ?: NetworkInterface.getNetworkInterfaces().toList().firstOrNull { it.name.startsWith("p2p") && it.isUp }
        ni?.inetAddresses?.toList()?.firstOrNull { it is Inet4Address }?.hostAddress
    }.getOrNull()

    /** Leave the group (the phone's connection ends). */
    fun disconnect() {
        val m = manager ?: return
        val ch = channel() ?: return
        runCatching { m.removeGroup(ch, null) }
    }

    fun release() {
        watch(false)
        io.shutdownNow()
        if (Build.VERSION.SDK_INT >= 27) runCatching { channel?.close() }
        channel = null
    }

    /** WifiP2pWfdInfo is public from Android 11; hidden (other method names) before. */
    private object Wfd {
        fun of(d: WifiP2pDevice?): Any? {
            if (d == null) return null
            if (Build.VERSION.SDK_INT >= 30) return d.wfdInfo
            return runCatching { WifiP2pDevice::class.java.getField("wfdInfo").get(d) }.getOrNull()
        }

        fun isEnabled(i: Any): Boolean = call(i, "isEnabled", "isWfdEnabled") as? Boolean ?: false
        fun deviceType(i: Any): Int = call(i, "getDeviceType") as? Int ?: -1
        fun controlPort(i: Any): Int = call(i, "getControlPort") as? Int ?: -1

        private fun call(i: Any, vararg names: String): Any? {
            for (n in names) runCatching { return i.javaClass.getMethod(n).invoke(i) }
            return null
        }
    }
}
