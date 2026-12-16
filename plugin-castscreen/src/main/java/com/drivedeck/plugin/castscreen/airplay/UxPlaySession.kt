// Adapted from MiracastReceiver's UxPlayReceiver (MIT, (c) 2026 weekdayjast), which drives
// the GPL-3.0 UxPlay / android-airplay-server engine. See NOTICE.md.
package com.drivedeck.plugin.castscreen.airplay

import android.content.Context
import android.graphics.Point
import android.media.AudioManager
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Build
import android.util.Log
import android.view.Surface
import android.view.WindowManager
import com.drivedeck.plugin.castscreen.core.CastEnv
import com.drivedeck.plugin.castscreen.core.Net
import com.drivedeck.plugin.castscreen.core.State
import com.drivedeck.plugin.castscreen.core.Status
import com.drivedeck.plugin.castscreen.play.LinkPlayer
import com.drivedeck.plugin.castscreen.play.MirrorScreen
import io.github.jqssun.airplay.bridge.NativeBridge
import io.github.jqssun.airplay.bridge.RaopCallbackHandler
import io.github.jqssun.airplay.bridge.RaopCallbackRelay
import io.github.jqssun.airplay.renderer.VideoRenderer
import java.security.SecureRandom
import java.util.concurrent.Executors
import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * One run of the AirPlay server (start → stop; a new one each time AirPlay starts).
 * Screen mirroring decodes into [MirrorScreen]; videos (URL / HLS) go to a [LinkPlayer]
 * (VLC or ExoPlayer); audio-only streams play through the engine's own output.
 * Everything that touches state runs on the main thread, except the native frame path.
 */
internal class UxPlaySession(
    private val env: CastEnv,
    private val name: String,
    private val onStatus: (Status) -> Unit,
) : RaopCallbackHandler {
    private val ctx: Context = env.ctx
    private val main = env.main
    private val nativeWorker = Executors.newSingleThreadExecutor()
    private val nsd = Net.app(ctx).getSystemService(Context.NSD_SERVICE) as? NsdManager
    private val registrations = mutableListOf<NsdManager.RegistrationListener>()
    private val registeredServices = linkedMapOf<String, AirPlayMdnsPacket.Service>()
    private var supplemental: SupplementalMdns? = null
    private var discoveryGeneration = 0
    private var listeningPort = 0
    private var airplayTxtRecords: Map<String, String> = emptyMap()
    private var raopTxtRecords: Map<String, String> = emptyMap()
    private var raopServicePrefix = ""
    private val multicastLock = Net.MulticastLock(ctx, "airplay")
    private var handle = 0L
    @Volatile private var stopped = false
    private var error: String? = null

    // ---- mirroring
    private val mirror = VideoRenderer(ctx)
    private val mirrorFrames = MirrorFrameGate()
    @Volatile private var screen: MirrorScreen? = null
    private var mirrorSurface: Surface? = null
    private var mirrorRunning = false
    private var mirrorAudio = false
    private var firstFrameShown = false
    @Volatile private var videoW = 0
    @Volatile private var videoH = 0

    // ---- video links
    private var link: LinkPlayer? = null
    @Volatile private var videoActive = false
    private var linkStarted = false
    private var linkEnded = false
    private var linkFailed = false

    // ---- audio only (music)
    private var audioOnly = false
    private var audioTitle: String? = null
    private var holdsPluginAudio = false
    @Volatile private var clientVolumeDb = 0f

    private val reportTick = object : Runnable {
        override fun run() {
            if (stopped) return
            reportPlayback()
            val s = screen
            if (s != null && !firstFrameShown && mirror.frameCount > 0) {
                firstFrameShown = true
                s.onFirstFrame()
            }
            main.postDelayed(this, 250L)
        }
    }

    // ------------------------------------------------------------------ start / stop

    fun start() {
        if (stopped) return
        publish()
        multicastLock.acquire()
        val (width, height) = displaySize()
        nativeWorker.execute {
            var created = 0L
            runCatching {
                // iOS may send HEVC even when only AVC was advertised: offer it only with a usable decoder.
                val hevc = runCatching { mirror.selectDecoders(width, height, FPS, null) }.getOrDefault(false)
                val audio = ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager
                NativeBridge.nativeSetDefaultStreamValues(
                    audio.getProperty(AudioManager.PROPERTY_OUTPUT_SAMPLE_RATE)?.toIntOrNull() ?: 0,
                    audio.getProperty(AudioManager.PROPERTY_OUTPUT_FRAMES_PER_BUFFER)?.toIntOrNull() ?: 0,
                )
                created = NativeBridge.nativeInit(
                    RaopCallbackRelay(this) { Log.d(TAG, "native: $it") },
                    deviceId(), name, ctx.filesDir.resolve("uxplay.pem").absolutePath,
                    false, false,
                )
                check(created != 0L) { "init" }
                NativeBridge.nativeSetHlsEnabled(created, true)
                NativeBridge.nativeSetFeature(created, NativeBridge.FT_MIRROR, true)
                NativeBridge.nativeSetFeature(created, NativeBridge.FT_AUDIO, true)
                NativeBridge.nativeSetH265Enabled(created, hevc)
                NativeBridge.nativeSetCodecs(created, true, true)
                NativeBridge.nativeSetDisplaySize(created, width, height, FPS)
                var port = NativeBridge.nativeStart(created, PORT)
                if (port <= 0) port = NativeBridge.nativeStart(created, PORT_FALLBACK)
                check(port > 0) { "port" }
                val nativeHandle = created
                val airplayTxt = NativeBridge.nativeGetAirplayTxtRecords(created).orEmpty()
                val raopTxt = NativeBridge.nativeGetRaopTxtRecords(created).orEmpty()
                val raopName = NativeBridge.nativeGetRaopServiceName(created) ?: name
                Log.i(TAG, "AirPlay on port $port, ${width}x$height, HEVC=$hevc")
                main.post {
                    if (stopped) { destroyNative(nativeHandle); return@post }
                    handle = nativeHandle
                    NativeBridge.nativeServerAudioConfigure(handle, 0, 95, 0, false, false, true, true, false)
                    listeningPort = port
                    airplayTxtRecords = airplayTxt
                    raopTxtRecords = raopTxt
                    raopServicePrefix = raopName.substringBefore('@') + "@"
                    publishDiscovery()
                    main.post(reportTick)
                    publish()
                }
            }.onFailure { e ->
                Log.e(TAG, "AirPlay start failed", e)
                if (created != 0L) runCatching {
                    NativeBridge.nativeStop(created)
                    NativeBridge.nativeDestroy(created)
                }
                main.post {
                    if (stopped) return@post
                    releaseDiscovery()
                    fail(if (e.message == "port") "Port $PORT is in use" else "Couldn't start AirPlay")
                }
                nativeWorker.shutdown()
            }
        }
    }

    fun stop() {
        if (stopped) return
        stopped = true
        main.removeCallbacks(reportTick)
        videoActive = false
        link?.stop()
        link = null
        closeMirrorScreen()
        synchronized(mirror) { mirror.release() }
        setAudioOnly(false)
        releaseDiscovery()
        val old = handle
        handle = 0L
        if (old != 0L) destroyNative(old) else nativeWorker.shutdown()
    }

    private fun destroyNative(old: Long) {
        nativeWorker.execute {
            runCatching { NativeBridge.nativeStop(old) }
            runCatching { NativeBridge.nativeDestroy(old) }
        }
        nativeWorker.shutdown()
    }

    /** End the phone's session (user closed the mirror): restart the server on the same handle. */
    private fun disconnectSender() {
        if (stopped || handle == 0L) return
        stopVideo(reopenMirror = false)
        mirrorRunning = false
        mirrorFrames.sessionChanged(false)
        closeMirrorScreen()
        synchronized(mirror) { mirror.release() }
        mirrorAudio = false
        NativeBridge.nativeServerAudioStop(handle)
        setAudioOnly(false)
        publish()
        val current = handle
        val port = listeningPort
        nativeWorker.execute {
            runCatching { NativeBridge.nativeStop(current) }
            val p = runCatching { NativeBridge.nativeStart(current, port) }.getOrDefault(-1)
            main.post { if (!stopped && p <= 0) fail("Couldn't restart AirPlay") }
        }
    }

    // ------------------------------------------------------------------ status

    private fun fail(reason: String) {
        error = reason
        publish()
    }

    private fun publish() {
        if (stopped) return
        val address = Net.localIp()?.takeIf { listeningPort > 0 }?.let { "$it:$listeningPort" }
        val st = when {
            error != null -> Status(State.ERROR, error!!)
            link != null -> Status(State.CONNECTED, if (linkFailed) "Video failed" else "Playing video", address)
            mirrorRunning -> Status(State.CONNECTED, "Mirroring an Apple device", address)
            audioOnly -> Status(State.CONNECTED, audioTitle?.let { "Playing $it" } ?: "Playing audio", address)
            listeningPort > 0 && address == null -> Status(State.ERROR, "No network")
            listeningPort > 0 -> Status(State.LISTENING, "Listening", address)
            else -> Status.STARTING
        }
        onStatus(st)
    }

    // ------------------------------------------------------------------ discovery (mDNS)

    private fun register(service: String, type: String, portNumber: Int, txt: Map<String, String>) {
        val nsd = nsd ?: return fail("Network discovery unavailable")
        val generation = discoveryGeneration
        val listener = object : NsdManager.RegistrationListener {
            override fun onServiceRegistered(info: NsdServiceInfo) {
                main.post {
                    if (stopped || generation != discoveryGeneration) return@post
                    Log.i(TAG, "registered $type as ${info.serviceName}")
                    registeredServices[type] = AirPlayMdnsPacket.Service(
                        info.serviceName, type, portNumber, txt.mapValues { it.value.toByteArray(Charsets.UTF_8) },
                    )
                    if (registeredServices.size == 2 && Build.VERSION.SDK_INT < 34 && supplemental == null) {
                        supplemental = SupplementalMdns(Net.app(ctx), registeredServices.values.toList(), hostId())
                            .also { it.start() }
                    }
                }
            }
            override fun onRegistrationFailed(info: NsdServiceInfo, errorCode: Int) {
                Log.w(TAG, "registration failed: $type error=$errorCode")
                main.post { if (!stopped && generation == discoveryGeneration) fail("Couldn't announce on the network") }
            }
            override fun onServiceUnregistered(info: NsdServiceInfo) = Unit
            override fun onUnregistrationFailed(info: NsdServiceInfo, errorCode: Int) = Unit
        }
        registrations += listener
        runCatching {
            nsd.registerService(NsdServiceInfo().apply {
                serviceName = service
                serviceType = type
                port = portNumber
                txt.forEach { (key, value) -> setAttribute(key, value) }
            }, NsdManager.PROTOCOL_DNS_SD, listener)
        }.onFailure { Log.w(TAG, "registerService", it); fail("Couldn't announce on the network") }
    }

    private fun publishDiscovery() {
        register(name, "_airplay._tcp", listeningPort, airplayTxtRecords)
        register(raopServicePrefix + name, "_raop._tcp", listeningPort, raopTxtRecords)
    }

    private fun releaseDiscovery() {
        discoveryGeneration++
        supplemental?.stop()
        supplemental = null
        registeredServices.clear()
        listeningPort = 0
        registrations.forEach { l -> runCatching { nsd?.unregisterService(l) } }
        registrations.clear()
        multicastLock.release()
    }

    // ------------------------------------------------------------------ mirror screen

    private fun openMirrorScreen() {
        if (stopped || screen != null) return
        firstFrameShown = false
        lateinit var s: MirrorScreen
        s = env.openMirror("AirPlay") { main.post { if (screen === s) onMirrorClosedByUser() } }
        screen = s
        if (videoW > 0 && videoH > 0) s.setVideoSize(videoW, videoH)
        s.setMessage("Waiting for the picture…", busy = true)
        s.setSurfaceListener { surface -> if (screen === s) attachSurface(surface) }
    }

    private fun attachSurface(surface: Surface?) {
        val valid = surface?.takeIf { it.isValid }
        if (valid == null) {
            // The decoder keeps rendering into its own texture (iOS sends keyframes rarely),
            // so a returning surface shows the picture at once.
            mirrorSurface?.let { mirror.clearSurface(it) }
            mirrorSurface = null
            return
        }
        mirrorFrames.outputAttached()
        if (mirrorSurface !== valid) {
            mirrorSurface?.let { mirror.clearSurface(it) }
            mirrorSurface = valid
            mirror.setSurface(valid)
        }
    }

    private fun closeMirrorScreen() {
        val s = screen ?: return
        screen = null
        mirrorSurface?.let { mirror.clearSurface(it) }
        mirrorSurface = null
        s.close()
    }

    /** Back / ✕ on the mirror, or another phone took the screen. */
    private fun onMirrorClosedByUser() {
        screen = null
        mirrorSurface?.let { mirror.clearSurface(it) }
        mirrorSurface = null
        disconnectSender()
    }

    // ------------------------------------------------------------------ video links

    private val linkListener = object : LinkPlayer.Listener {
        override fun onPlayingChanged(playing: Boolean) {
            if (playing) { linkStarted = true; linkEnded = false; linkFailed = false }
            publish()
        }
        override fun onEnded() { linkEnded = true }
        override fun onError(message: String) {
            Log.w(TAG, "video failed: $message")
            linkFailed = true
            reportStopped()
            publish()
        }
        override fun onClosed() {
            // User closed the player (or another session took the screen): tell the phone.
            link = null
            videoActive = false
            reportStopped()
            if (mirrorRunning) resumeMirror()
            publish()
        }
    }

    override fun onVideoPlay(location: String, startPositionSeconds: Float) {
        main.post {
            if (stopped) return@post
            Log.i(TAG, "video play at ${startPositionSeconds}s")
            videoActive = true
            linkStarted = false
            linkEnded = false
            linkFailed = false
            // The mirror steps aside for the video (its session stays; it comes back after).
            closeMirrorScreen()
            if (handle != 0L) NativeBridge.nativeServerAudioStop(handle)
            setAudioOnly(false)
            val player = link?.takeIf { it.isOpen } ?: env.openLink(linkListener).also { link = it }
            player.play(location, "AirPlay video", (startPositionSeconds * 1000).toLong().coerceAtLeast(0))
            applyVolume()
            publish()
        }
    }

    override fun onVideoScrub(positionSeconds: Float) {
        main.post { link?.seekTo((positionSeconds * 1000).toLong()) }
    }

    override fun onVideoRate(rate: Float) {
        main.post { link?.let { if (rate > 0f) it.resume() else it.pause() } }
    }

    override fun onVideoStop() {
        main.post { if (!stopped) stopVideo(reopenMirror = true) }
    }

    override fun onVideoSubtitle(language: String?, name: String?, enabled: Boolean) = Unit
    override fun onVideoSessionPoll() = Unit

    private fun stopVideo(reopenMirror: Boolean) {
        val had = link != null
        link?.stop()
        link = null
        videoActive = false
        if (had) reportStopped()
        if (reopenMirror && mirrorRunning && !stopped) resumeMirror()
        publish()
    }

    private fun resumeMirror() {
        openMirrorScreen()
        if (mirrorAudio && handle != 0L) NativeBridge.nativeServerAudioStart(handle)
    }

    /** Position / duration / rate for the phone's scrubber (polled by the engine). */
    private fun reportPlayback() {
        val p = link ?: return
        if (handle == 0L || linkFailed) return
        val dur = p.durationMs() / 1000f
        val pos = if (linkEnded) dur else p.positionMs() / 1000f
        val rate = if (!linkEnded && p.isPlaying()) 1f else 0f
        NativeBridge.nativeUpdatePlaybackInfo(handle, pos, dur, rate, linkStarted || dur > 0f)
    }

    /** -1 duration: the engine's "video finished" sentinel. */
    private fun reportStopped() {
        if (handle != 0L) NativeBridge.nativeUpdatePlaybackInfo(handle, 0f, -1f, 0f, false)
    }

    // ------------------------------------------------------------------ native callbacks: mirroring

    override fun onVideoData(data: ByteArray, ntpTimeNs: Long, isH265: Boolean) {
        synchronized(mirror) {
            if (!stopped && mirrorFrames.acceptsFrames && !videoActive) mirror.feedFrame(data, ntpTimeNs, isH265)
        }
    }

    override fun onVideoSize(srcW: Float, srcH: Float, w: Float, h: Float) {
        synchronized(mirror) {
            if (stopped || w <= 0 || h <= 0) return
            videoW = w.toInt()
            videoH = h.toInt()
            mirror.setResolution(videoW, videoH)
        }
        screen?.setVideoSize(videoW, videoH)
    }

    override fun onMirrorRunning(running: Boolean) {
        mirrorFrames.sessionChanged(running)
        main.post {
            if (stopped) return@post
            mirrorRunning = running
            if (running) {
                mirror.startSession()
                setAudioOnly(false)
                if (!videoActive) openMirrorScreen()
            } else {
                closeMirrorScreen()
                synchronized(mirror) { mirror.release() }
            }
            Log.i(TAG, "mirror running=$running")
            publish()
        }
    }

    // ------------------------------------------------------------------ native callbacks: audio

    override fun onAudioFormat(ct: Int, spf: Int, usingScreen: Boolean) {
        main.post {
            if (stopped || handle == 0L || videoActive) return@post
            mirrorAudio = usingScreen
            NativeBridge.nativeServerAudioStart(handle)
            NativeBridge.nativeServerAudioFormat(handle, ct, spf)
            NativeBridge.nativeServerAudioSetClientGain(handle, gain(clientVolumeDb))
            if (!usingScreen && !mirrorRunning) setAudioOnly(true)
            publish()
        }
    }

    override fun onAudioTeardown() {
        main.post {
            mirrorAudio = false
            if (!stopped && handle != 0L) NativeBridge.nativeServerAudioStop(handle)
            setAudioOnly(false)
            publish()
        }
    }

    /** Music (no screen): DriveDeck pauses its own music while it plays. */
    private fun setAudioOnly(on: Boolean) {
        audioOnly = on
        if (!on) audioTitle = null
        val want = on && !stopped
        if (want == holdsPluginAudio) return
        holdsPluginAudio = want
        env.holdAudio(this, want)
    }

    override fun onClientVolume(db: Float) {
        clientVolumeDb = db
        main.post {
            if (stopped) return@post
            if (handle != 0L) NativeBridge.nativeServerAudioSetClientGain(handle, gain(db))
            applyVolume()
        }
    }

    private fun applyVolume() {
        link?.setVolume((gain(clientVolumeDb) * 100).roundToInt())
    }

    /** AirPlay volume is -30..0 dB (-144 = mute). */
    private fun gain(db: Float): Float = if (db <= -144f) 0f else 10.0.pow(db.coerceAtMost(0f) / 20.0).toFloat()

    override fun onClientVolumeQuery(): Float = clientVolumeDb

    override fun onMetadata(data: ByteArray) {
        val title = dmapString(data, "minm") ?: return
        val artist = dmapString(data, "asar")
        main.post {
            if (stopped) return@post
            audioTitle = if (artist.isNullOrBlank()) title else "$title · $artist"
            if (audioOnly) publish()
        }
    }

    override fun onConnectionInit() = Unit
    override fun onConnectionDestroy() = Unit
    override fun onConnectionReset(reason: Int) = Unit
    override fun onDisplayPin(pin: String) = Unit
    override fun onCoverArt(data: ByteArray) = Unit
    override fun onProgress(start: Long, curr: Long, end: Long) = Unit
    override fun onDacpId(dacpId: String, activeRemote: String) = Unit

    // ------------------------------------------------------------------ helpers

    /** The picture size offered to the phone: this screen (landscape), at most 1080p. */
    private fun displaySize(): Pair<Int, Int> {
        val p = Point()
        runCatching {
            @Suppress("DEPRECATION")
            (Net.app(ctx).getSystemService(Context.WINDOW_SERVICE) as WindowManager).defaultDisplay.getRealSize(p)
        }
        var w = maxOf(p.x, p.y)
        var h = minOf(p.x, p.y)
        if (w <= 0 || h <= 0) return 1920 to 1080
        if (w > 1920 || h > 1080) {
            val scale = minOf(1920f / w, 1080f / h)
            w = (w * scale).toInt()
            h = (h * scale).toInt()
        }
        return (w and 1.inv()) to (h and 1.inv())
    }

    /** A stable, random, locally administered "MAC" for this unit (AirPlay device id). */
    private fun deviceId(): ByteArray {
        val prefs = ctx.getSharedPreferences("airplay", Context.MODE_PRIVATE)
        val saved = prefs.getString("device_id", null)?.split(':')?.mapNotNull { it.toIntOrNull(16)?.toByte() }
        if (saved != null && saved.size == 6) return saved.toByteArray()
        val bytes = ByteArray(6).also { SecureRandom().nextBytes(it) }
        bytes[0] = ((bytes[0].toInt() and 0xfc) or 0x02).toByte() // local, unicast
        prefs.edit().putString("device_id", bytes.joinToString(":") { "%02x".format(it.toInt() and 0xff) }).apply()
        return bytes
    }

    private fun hostId(): String = deviceId().joinToString("") { "%02x".format(it.toInt() and 0xff) }

    /** First DMAP string item with [tag] (metadata is a flat run of tag/len/value inside 'mlit'). */
    private fun dmapString(data: ByteArray, tag: String): String? {
        val t = tag.toByteArray(Charsets.US_ASCII)
        var i = 0
        while (i + 8 <= data.size) {
            if (data[i] == t[0] && data[i + 1] == t[1] && data[i + 2] == t[2] && data[i + 3] == t[3]) {
                val len = ((data[i + 4].toInt() and 0xff) shl 24) or ((data[i + 5].toInt() and 0xff) shl 16) or
                    ((data[i + 6].toInt() and 0xff) shl 8) or (data[i + 7].toInt() and 0xff)
                if (len in 1..1024 && i + 8 + len <= data.size) {
                    return String(data, i + 8, len, Charsets.UTF_8).trim().takeIf { it.isNotEmpty() }
                }
            }
            i++
        }
        return null
    }

    private companion object {
        const val TAG = "CastAirPlay"
        const val PORT = 7000
        const val PORT_FALLBACK = 7100
        const val FPS = 30
    }
}
