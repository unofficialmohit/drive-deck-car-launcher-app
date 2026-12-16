// Adapted from MiracastReceiver (MIT, weekdayjast): dlna/UpnpHttpServer.kt.
package com.drivedeck.plugin.castscreen.dlna

import android.os.SystemClock
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URI
import java.util.TreeMap
import java.util.UUID
import java.util.concurrent.ExecutorService
import java.util.concurrent.SynchronousQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

/** What the renderer looks like to the server: a state snapshot and the transport commands. */
internal interface DlnaRenderer {
    class State(
        val uri: String,
        /** As received (escaped once), for echoing back. */
        val metadata: String,
        /** STOPPED, PLAYING, PAUSED_PLAYBACK, TRANSITIONING, NO_MEDIA_PRESENT. */
        val transport: String,
        val positionMs: Long,
        val durationMs: Long,
        val volume: Int,
        val muted: Boolean,
    )

    fun state(): State
    fun deviceName(): String
    fun onSetUri(uri: String, metadata: String)
    fun onSetNextUri(uri: String, metadata: String)
    fun onPlay()
    fun onPause()
    fun onStop()
    fun onSeek(ms: Long)
    fun onSetVolume(volume: Int)
    fun onSetMute(muted: Boolean)
}

/**
 * UPnP HTTP server: device / service descriptions, SOAP control for AVTransport,
 * RenderingControl and ConnectionManager, and GENA eventing (LastChange).
 */
internal class DlnaServer(private val udn: String, private val localIp: String, private val renderer: DlnaRenderer) {
    @Volatile private var closed = false
    private var server: ServerSocket? = null
    private val pool: ExecutorService = ThreadPoolExecutor(0, 16, 30, TimeUnit.SECONDS, SynchronousQueue()) { r ->
        Thread(r, "DLNA-HTTP").apply { isDaemon = true }
    }

    private class Subscription(val callback: URI, val service: String, var expiresAt: Long) {
        var seq = 0L
    }
    private val subs = HashMap<String, Subscription>()

    val port: Int get() = server?.localPort ?: 0

    /** Binds 8080 (or any free port) and starts accepting. Throws if it can't bind. Not on main. */
    fun start() {
        val s = ServerSocket()
        s.reuseAddress = true
        try {
            s.bind(InetSocketAddress(PREFERRED_PORT), 16)
        } catch (_: Exception) {
            s.bind(InetSocketAddress(0), 16)
        }
        server = s
        Thread({ acceptLoop(s) }, "DLNA-HTTP-accept").apply { isDaemon = true; start() }
    }

    fun close() {
        closed = true
        synchronized(subs) { subs.clear() }
        runCatching { server?.close() }
        pool.shutdownNow()
    }

    private fun acceptLoop(s: ServerSocket) {
        while (!closed) {
            val client = try { s.accept() } catch (_: Exception) { if (closed) return else continue }
            try {
                pool.execute { handle(client) }
            } catch (_: Exception) {
                runCatching { client.close() } // too busy / closing
            }
        }
    }

    // ------------------------------------------------------------------ requests

    private fun handle(client: Socket) = client.use { sock ->
        runCatching {
            sock.soTimeout = 10_000
            val input = sock.getInputStream()
            val requestLine = readLine(input) ?: return@runCatching
            val headers = TreeMap<String, String>(String.CASE_INSENSITIVE_ORDER)
            while (true) {
                val line = readLine(input) ?: break
                if (line.isEmpty()) break
                val i = line.indexOf(':')
                if (i > 0) headers[line.substring(0, i).trim()] = line.substring(i + 1).trim()
            }
            val length = headers["Content-Length"]?.toIntOrNull()?.coerceIn(0, MAX_BODY) ?: 0
            val body = if (length > 0) String(readExactly(input, length), Charsets.UTF_8) else ""
            val parts = requestLine.split(' ')
            if (parts.size < 2) return@runCatching
            val method = parts[0].uppercase()
            val path = parts[1].substringBefore('?')
            val out = sock.getOutputStream()
            when {
                path == "/device.xml" || path == "/" ->
                    xml(out, DlnaXml.deviceDescription(udn, renderer.deviceName(), "http://$localIp:$port"))
                path == "/service/ConnectionManager.xml" -> xml(out, DlnaXml.connectionManagerScpd)
                path == "/service/AVTransport.xml" -> xml(out, DlnaXml.avTransportScpd)
                path == "/service/RenderingControl.xml" -> xml(out, DlnaXml.renderingControlScpd)
                path == "/control/AVTransport" -> avTransport(out, body, headers)
                path == "/control/RenderingControl" -> renderingControl(out, body, headers)
                path == "/control/ConnectionManager" -> connectionManager(out, headers)
                path.startsWith("/event/") && (method == "SUBSCRIBE" || method == "UNSUBSCRIBE") ->
                    subscription(sock, out, method, path.substringAfterLast('/'), headers)
                else -> raw(out, "HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\nConnection: close\r\n\r\n")
            }
        }
    }

    private fun avTransport(out: OutputStream, body: String, headers: Map<String, String>) {
        val action = DlnaXml.soapAction(headers["SOAPAction"])
        val svc = "AVTransport"
        val reply = when (action) {
            "SetAVTransportURI" -> {
                val uri = DlnaXml.unescape(DlnaXml.tag(body, "CurrentURI"))
                if (uri.isBlank()) DlnaXml.soapFault(714, "Illegal MIME-type")
                else { renderer.onSetUri(uri, DlnaXml.tag(body, "CurrentURIMetaData")); ok(action, svc) }
            }
            "SetNextAVTransportURI" -> {
                renderer.onSetNextUri(DlnaXml.unescape(DlnaXml.tag(body, "NextURI")), DlnaXml.tag(body, "NextURIMetaData"))
                ok(action, svc)
            }
            "Play" -> { renderer.onPlay(); ok(action, svc) }
            "Pause" -> { renderer.onPause(); ok(action, svc) }
            "Stop" -> { renderer.onStop(); ok(action, svc) }
            "Seek" -> {
                val unit = DlnaXml.tag(body, "Unit").uppercase()
                val ms = DlnaXml.parseTime(DlnaXml.tag(body, "Target"))
                when {
                    unit != "REL_TIME" && unit != "ABS_TIME" && unit.isNotEmpty() -> DlnaXml.soapFault(710, "Seek mode not supported")
                    ms == null -> DlnaXml.soapFault(711, "Illegal seek target")
                    else -> { renderer.onSeek(ms); ok(action, svc) }
                }
            }
            "GetTransportInfo" -> {
                val s = renderer.state()
                DlnaXml.soapResponse(
                    action,
                    "<CurrentTransportState>${s.transport}</CurrentTransportState>" +
                        "<CurrentTransportStatus>OK</CurrentTransportStatus><CurrentSpeed>1</CurrentSpeed>",
                    svc,
                )
            }
            "GetPositionInfo" -> {
                val s = renderer.state()
                val t = DlnaXml.formatTime(s.positionMs)
                DlnaXml.soapResponse(
                    action,
                    "<Track>${if (s.uri.isBlank()) 0 else 1}</Track>" +
                        "<TrackDuration>${DlnaXml.formatTime(s.durationMs)}</TrackDuration>" +
                        "<TrackMetaData>${s.metadata}</TrackMetaData>" +
                        "<TrackURI>${DlnaXml.escape(s.uri)}</TrackURI>" +
                        "<RelTime>$t</RelTime><AbsTime>$t</AbsTime>" +
                        "<RelCount>2147483647</RelCount><AbsCount>2147483647</AbsCount>",
                    svc,
                )
            }
            "GetMediaInfo" -> {
                val s = renderer.state()
                DlnaXml.soapResponse(
                    action,
                    "<NrTracks>${if (s.uri.isBlank()) 0 else 1}</NrTracks>" +
                        "<MediaDuration>${DlnaXml.formatTime(s.durationMs)}</MediaDuration>" +
                        "<CurrentURI>${DlnaXml.escape(s.uri)}</CurrentURI>" +
                        "<CurrentURIMetaData>${s.metadata}</CurrentURIMetaData>" +
                        "<NextURI></NextURI><NextURIMetaData></NextURIMetaData>" +
                        "<PlayMedium>NETWORK</PlayMedium><RecordMedium>NOT_IMPLEMENTED</RecordMedium>" +
                        "<WriteStatus>NOT_IMPLEMENTED</WriteStatus>",
                    svc,
                )
            }
            "GetCurrentTransportActions" ->
                DlnaXml.soapResponse(action, "<Actions>${actions(renderer.state())}</Actions>", svc)
            "GetTransportSettings" ->
                DlnaXml.soapResponse(action, "<PlayMode>NORMAL</PlayMode><RecQualityMode>NOT_IMPLEMENTED</RecQualityMode>", svc)
            else -> DlnaXml.soapFault(401, "Invalid Action")
        }
        soap(out, reply)
    }

    private fun renderingControl(out: OutputStream, body: String, headers: Map<String, String>) {
        val action = DlnaXml.soapAction(headers["SOAPAction"])
        val svc = "RenderingControl"
        val reply = when (action) {
            "GetVolume" -> DlnaXml.soapResponse(action, "<CurrentVolume>${renderer.state().volume}</CurrentVolume>", svc)
            "SetVolume" -> {
                val v = DlnaXml.tag(body, "DesiredVolume").toIntOrNull()
                if (v == null) DlnaXml.soapFault(402, "Invalid Args") else { renderer.onSetVolume(v.coerceIn(0, 100)); ok(action, svc) }
            }
            "GetMute" -> DlnaXml.soapResponse(action, "<CurrentMute>${if (renderer.state().muted) 1 else 0}</CurrentMute>", svc)
            "SetMute" -> {
                val v = DlnaXml.tag(body, "DesiredMute").trim()
                renderer.onSetMute(v == "1" || v.equals("true", true))
                ok(action, svc)
            }
            else -> DlnaXml.soapFault(401, "Invalid Action")
        }
        soap(out, reply)
    }

    private fun connectionManager(out: OutputStream, headers: Map<String, String>) {
        val action = DlnaXml.soapAction(headers["SOAPAction"])
        val svc = "ConnectionManager"
        val reply = when (action) {
            "GetProtocolInfo" -> DlnaXml.soapResponse(action, "<Source></Source><Sink>${DlnaXml.SINK_PROTOCOLS}</Sink>", svc)
            "GetCurrentConnectionIDs" -> DlnaXml.soapResponse(action, "<ConnectionIDs>0</ConnectionIDs>", svc)
            "GetCurrentConnectionInfo" -> DlnaXml.soapResponse(
                action,
                "<RcsID>0</RcsID><AVTransportID>0</AVTransportID><ProtocolInfo></ProtocolInfo>" +
                    "<PeerConnectionManager></PeerConnectionManager><PeerConnectionID>-1</PeerConnectionID>" +
                    "<Direction>Input</Direction><Status>OK</Status>",
                svc,
            )
            else -> DlnaXml.soapFault(401, "Invalid Action")
        }
        soap(out, reply)
    }

    private fun ok(action: String, service: String) = DlnaXml.soapResponse(action, "", service)

    private fun actions(s: DlnaRenderer.State) = if (s.uri.isBlank()) "" else "Play,Pause,Stop,Seek"

    // ------------------------------------------------------------------ GENA

    private fun subscription(sock: Socket, out: OutputStream, method: String, service: String, headers: Map<String, String>) {
        if (service != "AVTransport" && service != "RenderingControl") {
            // ConnectionManager: nothing changes; accept so strict controllers carry on.
            raw(out, "HTTP/1.1 200 OK\r\nSID: uuid:${UUID.randomUUID()}\r\nTIMEOUT: Second-1800\r\nContent-Length: 0\r\nConnection: close\r\n\r\n")
            return
        }
        val peer = sock.inetAddress.hostAddress
        val sid = headers["SID"]
        val callback = headers["CALLBACK"]?.let { v ->
            Regex("<([^>]+)>").findAll(v).mapNotNull { runCatching { URI(it.groupValues[1]) }.getOrNull() }
                .firstOrNull { it.scheme == "http" && it.host == peer && it.userInfo == null }
        }
        val timeout = headers["TIMEOUT"]?.substringAfter('-')?.toLongOrNull()?.coerceIn(60, 1800) ?: 1800L
        val now = SystemClock.elapsedRealtime()
        var fresh = false
        val active = synchronized(subs) {
            subs.entries.removeAll { it.value.expiresAt <= now }
            val existing = sid?.let { subs[it] }?.takeIf { it.callback.host == peer && it.service == service }
            when {
                method == "UNSUBSCRIBE" && existing != null -> sid.also { subs.remove(it) }
                method == "SUBSCRIBE" && existing != null -> sid.also { existing.expiresAt = now + timeout * 1000 }
                method == "SUBSCRIBE" && sid == null && callback != null && subs.size < 64 -> {
                    fresh = true
                    "uuid:${UUID.randomUUID()}".also { subs[it] = Subscription(callback, service, now + timeout * 1000) }
                }
                else -> null
            }
        }
        val status = when {
            active == null -> "HTTP/1.1 412 Precondition Failed\r\n"
            method == "UNSUBSCRIBE" -> "HTTP/1.1 200 OK\r\n"
            else -> "HTTP/1.1 200 OK\r\nSID: $active\r\nTIMEOUT: Second-$timeout\r\nSERVER: Android UPnP/1.0 DriveDeck/1.0\r\n"
        }
        raw(out, "${status}Content-Length: 0\r\nConnection: close\r\n\r\n")
        // The initial event (SEQ 0) follows the SUBSCRIBE response.
        if (fresh && active != null) {
            val s = synchronized(subs) { subs[active] } ?: return
            runCatching { pool.execute { synchronized(s) { sendEvent(active, s) } } }
        }
    }

    /** Any thread: tell subscribers of [service] the current state. */
    fun notifyChanged(service: String) {
        if (closed) return
        val now = SystemClock.elapsedRealtime()
        val active = synchronized(subs) { subs.filter { it.value.service == service && it.value.expiresAt > now } }
        for ((sid, s) in active) {
            runCatching { pool.execute { synchronized(s) { sendEvent(sid, s) } } }
        }
    }

    private fun sendEvent(sid: String, s: Subscription) {
        if (closed) return
        val seq = s.seq
        s.seq = if (seq == 0xFFFF_FFFFL) 1L else seq + 1
        val st = renderer.state()
        // LastChange is an XML document carried as text: its attribute values are escaped
        // once for the inner document and once more for the outer one.
        fun q(v: String) = DlnaXml.escape(DlnaXml.escape(v))
        val (ns, props) = if (s.service == "AVTransport") {
            val uri = q(st.uri)
            val meta = q(DlnaXml.unescape(st.metadata))
            val n = if (st.uri.isBlank()) 0 else 1
            "AVT" to ("&lt;TransportState val=&quot;${st.transport}&quot;/&gt;" +
                "&lt;TransportStatus val=&quot;OK&quot;/&gt;" +
                "&lt;TransportPlaySpeed val=&quot;1&quot;/&gt;" +
                "&lt;AVTransportURI val=&quot;$uri&quot;/&gt;" +
                "&lt;AVTransportURIMetaData val=&quot;$meta&quot;/&gt;" +
                "&lt;CurrentTrackURI val=&quot;$uri&quot;/&gt;" +
                "&lt;CurrentTrackMetaData val=&quot;$meta&quot;/&gt;" +
                "&lt;NumberOfTracks val=&quot;$n&quot;/&gt;" +
                "&lt;CurrentTrack val=&quot;$n&quot;/&gt;" +
                "&lt;CurrentTrackDuration val=&quot;${DlnaXml.formatTime(st.durationMs)}&quot;/&gt;" +
                "&lt;CurrentMediaDuration val=&quot;${DlnaXml.formatTime(st.durationMs)}&quot;/&gt;" +
                "&lt;CurrentTransportActions val=&quot;${actions(st)}&quot;/&gt;")
        } else {
            "RCS" to ("&lt;Volume channel=&quot;Master&quot; val=&quot;${st.volume}&quot;/&gt;" +
                "&lt;Mute channel=&quot;Master&quot; val=&quot;${if (st.muted) 1 else 0}&quot;/&gt;")
        }
        val lastChange = "&lt;Event xmlns=&quot;urn:schemas-upnp-org:metadata-1-0/$ns/&quot;&gt;" +
            "&lt;InstanceID val=&quot;0&quot;&gt;$props&lt;/InstanceID&gt;&lt;/Event&gt;"
        val body = ("<?xml version=\"1.0\" encoding=\"utf-8\"?>" +
            "<e:propertyset xmlns:e=\"urn:schemas-upnp-org:event-1-0\">" +
            "<e:property><LastChange>$lastChange</LastChange></e:property></e:propertyset>").toByteArray(Charsets.UTF_8)
        val cb = s.callback
        val path = cb.rawPath.orEmpty().ifEmpty { "/" } + (cb.rawQuery?.let { "?$it" } ?: "")
        val port = if (cb.port == -1) 80 else cb.port
        val head = "NOTIFY $path HTTP/1.1\r\nHOST: ${cb.host}:$port\r\n" +
            "CONTENT-TYPE: text/xml; charset=\"utf-8\"\r\nNT: upnp:event\r\nNTS: upnp:propchange\r\n" +
            "SID: $sid\r\nSEQ: $seq\r\nCONTENT-LENGTH: ${body.size}\r\nConnection: close\r\n\r\n"
        runCatching {
            Socket().use { so ->
                so.connect(InetSocketAddress(cb.host, port), 2000)
                so.soTimeout = 2000
                so.getOutputStream().apply { write(head.toByteArray(Charsets.UTF_8)); write(body); flush() }
                readLine(so.getInputStream())
            }
        }
    }

    // ------------------------------------------------------------------ I/O

    private fun xml(out: OutputStream, xml: String) = send(out, xml, extra = "")
    private fun soap(out: OutputStream, xml: String) = send(out, xml, extra = "EXT:\r\n")

    private fun send(out: OutputStream, xml: String, extra: String) {
        val data = xml.toByteArray(Charsets.UTF_8)
        val status = if (xml.contains("<s:Fault>")) "500 Internal Server Error" else "200 OK"
        out.write(
            ("HTTP/1.1 $status\r\nContent-Type: text/xml; charset=\"utf-8\"\r\n$extra" +
                "SERVER: Android UPnP/1.0 DriveDeck/1.0\r\nContent-Length: ${data.size}\r\nConnection: close\r\n\r\n").toByteArray(Charsets.UTF_8),
        )
        out.write(data)
        out.flush()
    }

    private fun raw(out: OutputStream, text: String) {
        out.write(text.toByteArray(Charsets.UTF_8))
        out.flush()
    }

    /** One CRLF/LF-terminated header line (ISO-8859-1), or null at end of stream. */
    private fun readLine(input: InputStream): String? {
        val buf = ByteArrayOutputStream(128)
        while (true) {
            val b = input.read()
            if (b == -1) return if (buf.size() == 0) null else buf.toString("ISO-8859-1")
            if (b == '\n'.code) break
            if (b != '\r'.code) buf.write(b)
            if (buf.size() > 8192) break
        }
        return buf.toString("ISO-8859-1")
    }

    private fun readExactly(input: InputStream, n: Int): ByteArray {
        val out = ByteArray(n)
        var off = 0
        while (off < n) {
            val r = input.read(out, off, n - off)
            if (r <= 0) break
            off += r
        }
        return if (off == n) out else out.copyOf(off)
    }

    companion object {
        private const val PREFERRED_PORT = 8080
        private const val MAX_BODY = 256 * 1024
    }
}
