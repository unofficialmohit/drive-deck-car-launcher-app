// Adapted from MiracastReceiver (MIT, weekdayjast): dlna/SsdpServer.kt.
package com.drivedeck.plugin.castscreen.dlna

import java.net.DatagramPacket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.MulticastSocket
import java.net.NetworkInterface
import java.net.SocketAddress

/**
 * SSDP for the media renderer: answers M-SEARCH on 239.255.255.250:1900 and announces
 * (NOTIFY alive) at start and periodically, byebye on [close]. Bound to the interface
 * that holds [localIp], so it works on Wi-Fi and on the unit's own hotspot alike.
 * The caller holds a Wi-Fi multicast lock while this runs.
 */
internal class Ssdp(private val udn: String, private val localIp: String, private val httpPort: Int) {
    private val group: InetAddress = InetAddress.getByName(ADDRESS)
    private val groupAddr = InetSocketAddress(group, PORT)
    private val iface: NetworkInterface? = runCatching { NetworkInterface.getByInetAddress(InetAddress.getByName(localIp)) }.getOrNull()
    private val targets = listOf("upnp:rootdevice", "uuid:$udn", DEVICE, AV, RC, CM)
    private val location get() = "http://$localIp:$httpPort/device.xml"

    @Volatile private var closed = false
    private var listen: MulticastSocket? = null
    private var send: MulticastSocket? = null
    private var listenThread: Thread? = null
    private var notifyThread: Thread? = null

    /** Opens the sockets (throws if it can't) and starts the threads. Any thread but main. */
    fun start() {
        send = MulticastSocket(InetSocketAddress(InetAddress.getByName(localIp), 0)).apply {
            timeToLive = 4
            iface?.let { runCatching { networkInterface = it } }
        }
        listen = MulticastSocket(null as SocketAddress?).apply {
            reuseAddress = true
            bind(InetSocketAddress(PORT))
            soTimeout = 0
            joinGroup(groupAddr, iface)
        }
        listenThread = Thread({ listenLoop() }, "DLNA-SSDP").apply { isDaemon = true; start() }
        notifyThread = Thread({ notifyLoop() }, "DLNA-SSDP-notify").apply { isDaemon = true; start() }
    }

    /** Byebye and close. Blocks briefly: any thread but main. */
    fun close() {
        if (closed) return
        closed = true
        runCatching { announce(alive = false) }
        notifyThread?.interrupt()
        runCatching { listen?.leaveGroup(groupAddr, iface) }
        runCatching { listen?.close() }
        runCatching { send?.close() }
    }

    private fun listenLoop() {
        val buf = ByteArray(2048)
        while (!closed) {
            val p = DatagramPacket(buf, buf.size)
            try {
                listen?.receive(p) ?: return
            } catch (_: Exception) {
                if (closed) return else continue
            }
            val msg = String(p.data, 0, p.length, Charsets.UTF_8)
            if (!msg.startsWith("M-SEARCH", ignoreCase = true)) continue
            // Only answer phones on our network (not other interfaces' traffic).
            if (p.address !is Inet4Address) continue
            val st = msg.lineSequence().firstOrNull { it.startsWith("ST:", ignoreCase = true) }?.substring(3)?.trim() ?: continue
            val answer = when {
                st.equals("ssdp:all", true) -> targets
                st.equals("upnp:rootdevice", true) || st == "uuid:$udn" -> listOf(st)
                st.contains("MediaRenderer", true) || st.contains("AVTransport", true) ||
                    st.contains("RenderingControl", true) || st.contains("ConnectionManager", true) -> listOf(st)
                else -> emptyList()
            }
            for (t in answer) respond(p.address, p.port, t)
        }
    }

    private fun respond(to: InetAddress, port: Int, st: String) {
        val msg = "HTTP/1.1 200 OK\r\n" +
            "CACHE-CONTROL: max-age=1800\r\n" +
            "EXT:\r\n" +
            "LOCATION: $location\r\n" +
            "SERVER: $SERVER\r\n" +
            "ST: $st\r\n" +
            "USN: ${usn(st)}\r\n" +
            "Content-Length: 0\r\n\r\n"
        sendTo(msg, InetSocketAddress(to, port))
    }

    private fun notifyLoop() {
        try {
            // A few quick announcements (UDP gets lost), then every two minutes.
            for (wait in longArrayOf(0, 1000, 3000)) {
                Thread.sleep(wait)
                if (closed) return
                announce(alive = true)
            }
            while (!closed) {
                Thread.sleep(120_000)
                if (!closed) announce(alive = true)
            }
        } catch (_: InterruptedException) {
        }
    }

    private fun announce(alive: Boolean) {
        for (nt in targets) {
            val msg = buildString {
                append("NOTIFY * HTTP/1.1\r\n")
                append("HOST: $ADDRESS:$PORT\r\n")
                if (alive) {
                    append("CACHE-CONTROL: max-age=1800\r\n")
                    append("LOCATION: $location\r\n")
                    append("SERVER: $SERVER\r\n")
                }
                append("NT: $nt\r\n")
                append("NTS: ${if (alive) "ssdp:alive" else "ssdp:byebye"}\r\n")
                append("USN: ${usn(nt)}\r\n\r\n")
            }
            sendTo(msg, groupAddr)
        }
    }

    private fun usn(target: String) = if (target == "uuid:$udn") target else "uuid:$udn::$target"

    private fun sendTo(msg: String, to: InetSocketAddress) {
        val data = msg.toByteArray(Charsets.UTF_8)
        runCatching { send?.send(DatagramPacket(data, data.size, to)) }
    }

    companion object {
        private const val ADDRESS = "239.255.255.250"
        private const val PORT = 1900
        private const val SERVER = "Android/1.0 UPnP/1.0 DriveDeck-CastScreen/1.0"
        private const val DEVICE = "urn:schemas-upnp-org:device:MediaRenderer:1"
        private const val AV = "urn:schemas-upnp-org:service:AVTransport:1"
        private const val RC = "urn:schemas-upnp-org:service:RenderingControl:1"
        private const val CM = "urn:schemas-upnp-org:service:ConnectionManager:1"
    }
}
