package com.drivedeck.plugin.castscreen.core

import android.annotation.SuppressLint
import android.content.Context
import android.net.wifi.WifiManager
import java.net.Inet4Address
import java.net.NetworkInterface

/** Network helpers shared by the receivers. */
object Net {

    /**
     * DriveDeck's real application context. Plugin code gets a context for the plugin's
     * package; system services that check permissions (Wi-Fi, NSD, Wi-Fi Direct) must be
     * asked through DriveDeck's own, since DriveDeck holds the permissions.
     */
    @SuppressLint("PrivateApi", "DiscouragedPrivateApi")
    fun app(c: Context): Context = runCatching {
        Class.forName("android.app.ActivityThread").getMethod("currentApplication").invoke(null) as Context?
    }.getOrNull() ?: c

    fun wifi(c: Context): WifiManager? = app(c).applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager

    /** One LAN address phones can reach, preferring Wi-Fi / hotspot / Ethernet over others. */
    fun localIp(): String? = addresses().firstOrNull()?.second

    /** (interface, IPv4) pairs that are up, not loopback, best first. */
    fun addresses(): List<Pair<String, String>> {
        val out = ArrayList<Pair<String, String>>()
        runCatching {
            for (ni in NetworkInterface.getNetworkInterfaces()?.toList().orEmpty()) {
                if (!ni.isUp || ni.isLoopback) continue
                for (a in ni.inetAddresses.toList()) {
                    if (a is Inet4Address && !a.isLoopbackAddress && !a.isLinkLocalAddress) {
                        out += ni.name to a.hostAddress.orEmpty()
                    }
                }
            }
        }
        return out.sortedBy { rank(it.first) }
    }

    /** All addresses phones can reach, for display: "192.168.1.20, 192.168.43.1". */
    fun allIps(): List<String> = addresses().map { it.second }.distinct()

    private fun rank(iface: String): Int = when {
        iface.startsWith("wlan") -> 0
        iface.startsWith("ap") || iface.startsWith("swlan") || iface.startsWith("softap") -> 1
        iface.startsWith("eth") -> 2
        iface.startsWith("p2p") -> 4 // a Wi-Fi Direct group: only Miracast peers reach it
        iface.startsWith("rmnet") || iface.startsWith("ccmni") || iface.startsWith("tun") -> 6
        else -> 3
    }

    /**
     * Lets multicast (mDNS for AirPlay, SSDP for DLNA) through the Wi-Fi driver's filter.
     * Reference counted: each receiver acquires and releases its own.
     */
    class MulticastLock(c: Context, tag: String) {
        private val lock = runCatching { wifi(c)?.createMulticastLock("DriveDeck:$tag")?.apply { setReferenceCounted(false) } }.getOrNull()
        fun acquire() { runCatching { lock?.acquire() } }
        fun release() { runCatching { if (lock?.isHeld == true) lock.release() } }
    }
}
