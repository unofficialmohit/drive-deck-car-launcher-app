// Adapted from MiracastReceiver's EthernetMdnsAdvertiser (MIT, (c) 2026 weekdayjast). See NOTICE.md.
// Rewritten with plain threads, and also covering this unit's own hotspot.
package com.drivedeck.plugin.castscreen.airplay

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.SystemClock
import android.util.Log
import java.net.DatagramPacket
import java.net.Inet4Address
import java.net.InetSocketAddress
import java.net.MulticastSocket
import java.net.NetworkInterface
import java.net.SocketTimeoutException
import java.util.concurrent.ConcurrentHashMap

/**
 * Older Android mdnsd builds lose announcements on Ethernet (when Wi-Fi is on) and
 * sometimes on the unit's own hotspot. NSD still owns the names; this repeats its
 * registered records on those links, and only while the system's own answers aren't
 * seen there. Not used on Android 14+, whose mDNS stack covers every interface.
 */
internal class SupplementalMdns(
    context: Context,
    private val services: List<AirPlayMdnsPacket.Service>,
    private val hostId: String,
) {
    private val connectivity = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
    private val group = InetSocketAddress("224.0.0.251", 5353)
    @Volatile private var running = false
    private var supervisor: Thread? = null
    private val workers = HashMap<Inet4Address, Worker>()

    @Synchronized fun start() {
        if (running) return
        running = true
        supervisor = Thread({
            while (running) {
                val addresses = links()
                synchronized(workers) {
                    workers.keys.toList().forEach { ip ->
                        if (ip !in addresses || workers[ip]?.alive != true) workers.remove(ip)?.stop()
                    }
                    if (running) addresses.forEach { ip -> if (ip !in workers) workers[ip] = Worker(ip).also { it.start() } }
                }
                try { Thread.sleep(5_000) } catch (_: InterruptedException) { break }
            }
        }, "AirPlayMdnsSupervisor").apply { isDaemon = true; start() }
    }

    @Synchronized fun stop() {
        running = false
        supervisor?.interrupt()
        supervisor = null
        synchronized(workers) {
            workers.values.forEach { it.stop() }
            workers.clear()
        }
    }

    /** Ethernet links, plus this unit's hotspot / tethering interfaces. */
    private fun links(): Set<Inet4Address> {
        val out = HashSet<Inet4Address>()
        runCatching {
            val cm = connectivity ?: return@runCatching
            @Suppress("DEPRECATION")
            for (network in cm.allNetworks) {
                val caps = cm.getNetworkCapabilities(network)
                if (caps?.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) != true) continue
                cm.getLinkProperties(network)?.linkAddresses.orEmpty()
                    .mapNotNull { it.address as? Inet4Address }
                    .filterTo(out) { !it.isLoopbackAddress && !it.isLinkLocalAddress }
            }
        }
        runCatching {
            for (ni in NetworkInterface.getNetworkInterfaces()?.toList().orEmpty()) {
                if (!ni.isUp || ni.isLoopback || !ni.supportsMulticast()) continue
                val n = ni.name
                if (!(n.startsWith("ap") || n.startsWith("swlan") || n.startsWith("softap") || n.startsWith("eth"))) continue
                ni.inetAddresses.toList().filterIsInstance<Inet4Address>()
                    .filterTo(out) { !it.isLoopbackAddress && !it.isLinkLocalAddress }
            }
        }
        return out
    }

    private inner class Worker(private val ip: Inet4Address) {
        @Volatile var alive = true
            private set
        private var bound: MulticastSocket? = null
        private var multicast: MulticastSocket? = null
        private val threads = ArrayList<Thread>()
        private val systemSeen = ConcurrentHashMap<String, Long>()
        @Volatile private var advertised = false
        private var records: AirPlayMdnsPacket? = null

        private fun now() = SystemClock.elapsedRealtime()
        private var readyAt = 0L
        private fun systemHealthy() = services.all { now() - (systemSeen[it.type] ?: (Long.MIN_VALUE / 2)) < 15_000 }

        fun start() {
            try {
                val network = requireNotNull(NetworkInterface.getByInetAddress(ip))
                records = AirPlayMdnsPacket(services, ip.hostAddress!!, hostId)
                // Binding the concrete IP also receives unicast queries that mdnsd
                // would otherwise consume on its wildcard :5353 socket.
                bound = MulticastSocket(null).also { configure(it, InetSocketAddress(ip, 5353), network) }
                multicast = MulticastSocket(null).also {
                    configure(it, InetSocketAddress(5353), network)
                    it.joinGroup(group, network)
                }
                readyAt = now() + 1_000
                threads += Thread({ announceLoop() }, "AirPlayMdnsAnnounce")
                threads += Thread({ receive(multicast!!) }, "AirPlayMdnsRecvM")
                threads += Thread({ receive(bound!!) }, "AirPlayMdnsRecvU")
                threads.forEach { it.isDaemon = true; it.start() }
            } catch (e: Exception) {
                Log.w(TAG, "supplemental mDNS failed on ${ip.hostAddress}", e)
                stop() // the supervisor retries
            }
        }

        fun stop() {
            if (!alive) return
            alive = false
            if (advertised && !systemHealthy()) runCatching { announce(0) }
            threads.forEach { it.interrupt() }
            runCatching { bound?.close() }
            runCatching { multicast?.close() }
        }

        private fun announce(ttl: Int = 120) {
            val data = records?.response(ttl) ?: return
            bound?.send(DatagramPacket(data, data.size, group))
        }

        private fun announceLoop() {
            var lastAnnouncement = 0L
            try {
                while (alive) {
                    val probe = records?.discoveryQuery() ?: return
                    bound?.send(DatagramPacket(probe, probe.size, group))
                    Thread.sleep(1_000)
                    if (systemHealthy()) {
                        advertised = false
                    } else if (!advertised || now() - lastAnnouncement >= 30_000) {
                        announce()
                        if (!advertised) Log.i(TAG, "supplemental mDNS on ${ip.hostAddress}")
                        advertised = true
                        lastAnnouncement = now()
                    }
                    Thread.sleep(4_000)
                }
            } catch (_: InterruptedException) {
            } catch (e: Exception) {
                if (alive) { Log.w(TAG, "mDNS announce failed", e); alive = false }
            }
        }

        private fun receive(socket: MulticastSocket) {
            val buffer = ByteArray(9000)
            while (alive) {
                val request = DatagramPacket(buffer, buffer.size)
                try { socket.receive(request) } catch (_: SocketTimeoutException) { continue } catch (e: Exception) {
                    if (alive) { Log.w(TAG, "mDNS receive failed", e); alive = false }
                    return
                }
                val r = records ?: return
                val packet = buffer.copyOf(request.length)
                if (request.address == ip) r.systemServices(packet).forEach { systemSeen[it] = now() }
                val query = r.query(packet, request.port) ?: continue
                if (now() < readyAt || systemHealthy()) continue
                val data = r.response(query = query)
                runCatching { bound?.send(DatagramPacket(data, data.size, if (query.unicast) request.socketAddress else group)) }
            }
        }

        private fun configure(socket: MulticastSocket, address: InetSocketAddress, network: NetworkInterface) {
            socket.reuseAddress = true
            socket.bind(address)
            socket.networkInterface = network
            socket.timeToLive = 255
            socket.soTimeout = 1_000
        }
    }

    private companion object { const val TAG = "AirPlayMdns" }
}
