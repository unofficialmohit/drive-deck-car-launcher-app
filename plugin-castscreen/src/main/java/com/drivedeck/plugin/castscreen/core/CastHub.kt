package com.drivedeck.plugin.castscreen.core

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import com.drivedeck.plugin.castscreen.Settings
import com.drivedeck.plugin.castscreen.airplay.AirPlayReceiver
import com.drivedeck.plugin.castscreen.dlna.DlnaReceiver
import com.drivedeck.plugin.castscreen.miracast.MiracastReceiver
import com.drivedeck.plugin.castscreen.setup.AccessManager

/**
 * Runs the receivers while Cast Screen is open: [start] from createView, [stop] from
 * onDestroy. Main thread only.
 */
class CastHub(val env: CastEnv) {
    val access: MiracastAccess = AccessManager(env)
    val receivers: List<Receiver> = listOf(
        AirPlayReceiver(env),
        MiracastReceiver(env, access),
        DlnaReceiver(env),
    )
    private val running = HashSet<String>()
    private var netCallback: ConnectivityManager.NetworkCallback? = null
    private var lastIps: List<String> = emptyList()
    private val netChanged = Runnable { applyNetworkChange() }

    fun receiver(protocol: String): Receiver = receivers.first { it.protocol == protocol }

    fun start() {
        lastIps = Net.allIps()
        runCatching { access.setDeviceName(env.deviceName()) }
        runCatching { access.start() }
        for (r in receivers) if (Settings.enabled(env.ctx, r.protocol)) startOne(r)
        watchNetwork()
    }

    fun stop() {
        unwatchNetwork()
        for (r in receivers) stopOne(r)
        runCatching { access.stop() }
        env.shutdown()
    }

    fun setEnabled(protocol: String, on: Boolean) {
        Settings.setEnabled(env.ctx, protocol, on)
        val r = receiver(protocol)
        if (on) startOne(r) else stopOne(r)
    }

    /** The name changed: re-announce everywhere. */
    fun rename() {
        runCatching { access.setDeviceName(env.deviceName()) }
        for (r in receivers) if (r.protocol in running) { stopOne(r); startOne(r) }
    }

    private fun startOne(r: Receiver) {
        if (!running.add(r.protocol)) return
        runCatching { r.start() }.onFailure { env.statusChanged() }
    }

    private fun stopOne(r: Receiver) {
        running.remove(r.protocol)
        runCatching { r.stop() }
        env.statusChanged()
    }

    // ------------------------------------------------------------------ network changes

    private fun watchNetwork() {
        val cm = Net.app(env.ctx).getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return
        val cb = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) = schedule()
            override fun onLost(network: Network) = schedule()
            override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) = schedule()
        }
        runCatching { cm.registerDefaultNetworkCallback(cb) ; netCallback = cb }
    }

    private fun unwatchNetwork() {
        val cb = netCallback ?: return
        netCallback = null
        env.main.removeCallbacks(netChanged)
        runCatching { (Net.app(env.ctx).getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager).unregisterNetworkCallback(cb) }
    }

    private fun schedule() {
        env.main.removeCallbacks(netChanged)
        env.main.postDelayed(netChanged, 2500)
    }

    /** Polled by the UI too: a hotspot turning on / off doesn't change the default network. */
    fun checkNetwork() = applyNetworkChange()

    /** Only when the addresses really changed (hotspot / Wi-Fi), not on every signal change. */
    private fun applyNetworkChange() {
        if (env.closed) return
        val ips = Net.allIps()
        if (ips == lastIps) return
        lastIps = ips
        for (r in receivers) if (r.protocol in running) runCatching { r.onNetworkChanged() }
        env.statusChanged()
    }
}
