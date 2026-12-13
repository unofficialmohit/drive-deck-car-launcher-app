package com.drivedeck.launcher.music

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Build

/**
 * Connection state for online songs. [start] calls [onBack] (any thread) when a
 * network with internet comes up or gets validated, until [stop].
 */
internal class NetWatch(context: Context, private val onBack: () -> Unit) {
    private val cm = context.applicationContext.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
    private var callback: ConnectivityManager.NetworkCallback? = null

    /** Android reports a connected network (it may still lack real internet). */
    fun connected(): Boolean = runCatching {
        @Suppress("DEPRECATION")
        cm.activeNetworkInfo?.isConnected == true
    }.getOrDefault(true)

    /** Connected, and Android checked that the internet answers (API 23+). */
    fun online(): Boolean {
        if (!connected()) return false
        if (Build.VERSION.SDK_INT < 23) return true
        return runCatching {
            val caps = cm.getNetworkCapabilities(cm.activeNetwork) ?: return@runCatching false
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
        }.getOrDefault(true)
    }

    fun start() {
        if (callback != null) return
        val cb = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) = onBack()
            override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
                if (Build.VERSION.SDK_INT >= 23 && caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)) onBack()
            }
        }
        val request = NetworkRequest.Builder().addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET).build()
        if (runCatching { cm.registerNetworkCallback(request, cb) }.isSuccess) callback = cb
    }

    fun stop() {
        val cb = callback ?: return
        callback = null
        runCatching { cm.unregisterNetworkCallback(cb) }
    }
}
