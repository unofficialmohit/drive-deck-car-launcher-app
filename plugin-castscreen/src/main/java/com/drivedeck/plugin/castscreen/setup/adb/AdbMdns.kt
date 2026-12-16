package com.drivedeck.plugin.castscreen.setup.adb

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import com.drivedeck.plugin.castscreen.core.Net
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/**
 * Finds this unit's Wireless debugging port: adbd announces "_adb-tls-connect._tcp" over mDNS
 * (the port changes each time Wireless debugging is turned on). Blocking: call off the main thread.
 */
internal object AdbMdns {
    private const val TYPE = "_adb-tls-connect._tcp"

    fun findConnectPort(c: Context, timeoutMs: Long = 8000): Int? {
        val nsd = Net.app(c).getSystemService(Context.NSD_SERVICE) as? NsdManager ?: return null
        val own = (Net.allIps() + "127.0.0.1").toSet()
        val found = LinkedBlockingQueue<NsdServiceInfo>()
        val started = CountDownLatch(1)
        val listener = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(serviceType: String) = started.countDown()
            override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) = started.countDown()
            override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) = Unit
            override fun onDiscoveryStopped(serviceType: String) = Unit
            override fun onServiceFound(info: NsdServiceInfo) { found.offer(info) }
            override fun onServiceLost(info: NsdServiceInfo) = Unit
        }
        try {
            nsd.discoverServices(TYPE, NsdManager.PROTOCOL_DNS_SD, listener)
        } catch (e: Exception) {
            return null
        }
        val deadline = System.currentTimeMillis() + timeoutMs
        var fallback: Int? = null
        try {
            while (System.currentTimeMillis() < deadline) {
                val info = found.poll(deadline - System.currentTimeMillis(), TimeUnit.MILLISECONDS) ?: break
                val resolved = resolve(nsd, info, deadline) ?: continue
                @Suppress("DEPRECATION")
                val host = resolved.host?.hostAddress
                if (host != null && host in own) return resolved.port
                // Our own service, seen through another interface, is still likely the only one.
                if (fallback == null) fallback = resolved.port
            }
        } finally {
            runCatching { nsd.stopServiceDiscovery(listener) }
        }
        return fallback
    }

    /** One at a time: older NsdManager versions refuse concurrent resolves. */
    @Suppress("DEPRECATION")
    private fun resolve(nsd: NsdManager, info: NsdServiceInfo, deadline: Long): NsdServiceInfo? {
        val result = LinkedBlockingQueue<Any>()
        try {
            nsd.resolveService(info, object : NsdManager.ResolveListener {
                override fun onResolveFailed(serviceInfo: NsdServiceInfo, errorCode: Int) { result.offer(errorCode) }
                override fun onServiceResolved(serviceInfo: NsdServiceInfo) { result.offer(serviceInfo) }
            })
        } catch (e: Exception) {
            return null
        }
        val wait = (deadline - System.currentTimeMillis()).coerceAtLeast(500)
        return result.poll(wait, TimeUnit.MILLISECONDS) as? NsdServiceInfo
    }
}
