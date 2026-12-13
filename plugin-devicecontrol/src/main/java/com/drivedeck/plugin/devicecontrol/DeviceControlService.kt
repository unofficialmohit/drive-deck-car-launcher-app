package com.drivedeck.plugin.devicecontrol

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.media.projection.MediaProjectionManager
import android.net.nsd.NsdManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.view.Surface
import android.view.WindowManager
import com.drivedeck.devicecontrol.protocol.AudioPlayer
import com.drivedeck.devicecontrol.protocol.Discovery
import com.drivedeck.devicecontrol.protocol.FrameReaderThread
import com.drivedeck.devicecontrol.protocol.Protocol
import com.drivedeck.devicecontrol.protocol.ScreenDecoder
import com.drivedeck.devicecontrol.protocol.ScreenEncoder
import java.io.DataInputStream
import java.net.ServerSocket
import java.net.Socket

/**
 * Always running while DriveDeck is: advertises this unit over mDNS, accepts
 * one session at a time from the phone app, and brokers both directions:
 *  - the phone views + controls this unit (this unit captures its own screen
 *    via [android.media.projection.MediaProjection] — the one unavoidable
 *    system consent dialog — and injects touches via [ControlAccessibilityService]);
 *  - the phone shares its own screen here (this unit just decodes and shows it,
 *    no consent needed on this end).
 */
class DeviceControlService : Service() {
    enum class State { LISTENING, AWAITING_APPROVAL, CONTROLLED, SHOWING, ERROR }

    private val main = Handler(Looper.getMainLooper())
    private lateinit var prefs: SharedPreferences
    private var serverSocket: ServerSocket? = null
    private var acceptThread: Thread? = null
    @Volatile private var stopped = false
    private var nsd: Pair<NsdManager, NsdManager.RegistrationListener>? = null

    private var currentSocket: Socket? = null
    // Video-frame writes (encoder drain thread) and PONG replies (FrameReaderThread)
    // both hit currentSocket's OutputStream concurrently — without this they can
    // interleave mid-frame and corrupt the protocol framing.
    private val writeLock = Any()
    private var currentReader: FrameReaderThread? = null
    private var pendingSocket: Socket? = null
    private var pendingInput: java.io.DataInputStream? = null
    private var pendingPeerName: String = ""
    private var encoder: ScreenEncoder? = null
    private var decoder: ScreenDecoder? = null
    private var audioPlayer: AudioPlayer? = null
    private var pendingVideoConfig: Protocol.VideoConfig? = null
    private var displaySurface: Surface? = null
    private var wakeLock: PowerManager.WakeLock? = null

    @Volatile var state: State = State.LISTENING
        private set
    @Volatile var peerName: String = ""
        private set

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        instance = this
        prefs = getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        promoteForeground()
        startListening()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_PROJECTION_GRANTED -> {
                val data = intent.getParcelableExtra<Intent>(EXTRA_RESULT_DATA)
                if (data != null) onProjectionGranted(data) else onProjectionDenied()
            }
            ACTION_PROJECTION_DENIED -> onProjectionDenied()
            ACTION_RENAME -> renameTo(intent.getStringExtra(EXTRA_NAME).orEmpty())
            ACTION_STOP_SESSION -> endSession()
        }
        return START_STICKY
    }

    override fun onDestroy() {
        stopped = true
        endSession()
        runCatching { serverSocket?.close() }
        nsd?.let { Discovery.unregister(it.first, it.second) }
        if (instance === this) instance = null
        super.onDestroy()
    }

    // ------------------------------------------------------------------ notification

    private fun buildNotification(text: String): Notification {
        val mgr = getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= 26) {
            mgr?.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, "Device Control", NotificationManager.IMPORTANCE_LOW),
            )
        }
        return Notification.Builder(this, CHANNEL_ID).apply {
            if (Build.VERSION.SDK_INT < 26) @Suppress("DEPRECATION") setPriority(Notification.PRIORITY_LOW)
            setContentTitle("Device Control")
            setContentText(text)
            setSmallIcon(R.drawable.ic_plugin)
            setOngoing(true)
        }.build()
    }

    // On API 34+, the system rejects starting a foreground service typed
    // "mediaProjection" unless this process already holds a granted MediaProjection
    // token at that exact call — so we can't claim that type up front just because
    // we're ready to listen. Start as a generic foreground service instead, and
    // only (re-)declare the mediaProjection type once we actually have one, in
    // onProjectionGranted()/endSession() below. Below 34 this restriction doesn't
    // apply, so declaring the type immediately is fine (and matches the single type
    // declared in the manifest pre-34 devices will see).
    private fun promoteForeground() {
        val notification = buildNotification("Ready for your phone")
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(NOTIF_ID, notification, android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else if (Build.VERSION.SDK_INT >= 29) {
            startForeground(NOTIF_ID, notification, android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
        } else {
            startForeground(NOTIF_ID, notification)
        }
    }

    private fun promoteToMediaProjectionForeground() {
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(NOTIF_ID, buildNotification("Sharing this unit's screen"), android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
        }
    }

    // ------------------------------------------------------------------ listening

    // Public so DeviceControlPlugin's view (which runs under DriveDeck's own UID via
    // the classloader trick, not this app's) can read it without touching this app's
    // private storage directly — cross-UID SharedPreferences access is what crashed here.
    fun deviceName(): String = prefs.getString(KEY_NAME, null) ?: Build.MODEL ?: "DriveDeck Unit"

    private fun startListening() {
        setState(State.LISTENING, "")
        try {
            val socket = ServerSocket(Protocol.PORT)
            serverSocket = socket
            nsd = Discovery.register(this, deviceName(), Protocol.PORT)
            acceptThread = Thread({
                while (!stopped) {
                    val s = runCatching { socket.accept() }.getOrNull() ?: if (stopped) return@Thread else continue
                    Thread({ handleIncoming(s) }, "device-control-hello").apply { isDaemon = true; start() }
                }
            }, "device-control-accept").apply { isDaemon = true; start() }
        } catch (e: Exception) {
            setState(State.ERROR, "")
        }
    }

    private fun renameTo(name: String) {
        if (name.isBlank()) return
        prefs.edit().putString(KEY_NAME, name).apply()
        nsd?.let { Discovery.unregister(it.first, it.second) }
        nsd = Discovery.register(this, name, Protocol.PORT)
    }

    // ------------------------------------------------------------------ handshake

    private fun handleIncoming(socket: Socket) {
        try {
            socket.soTimeout = 10_000
            val input = Protocol.input(socket.getInputStream())
            val frame = Protocol.readFrame(input)
            if (frame.type != Protocol.Type.HELLO) {
                runCatching { socket.close() }
                return
            }
            val hello = Protocol.parseHello(frame.payload)
            if (currentSocket != null || pendingSocket != null) {
                Protocol.writeFrame(socket.getOutputStream(), Protocol.Type.HELLO_ACK, Protocol.helloAck(false, "This unit is already in a session."))
                runCatching { socket.close() }
                return
            }
            socket.soTimeout = 0
            when (hello.role) {
                Protocol.Role.VIEW_PEER -> beginControlledSession(socket, input, hello.deviceName)
                Protocol.Role.SHOW_PEER -> beginShowingSession(socket, input, hello.deviceName)
            }
        } catch (e: Exception) {
            runCatching { socket.close() }
        }
    }

    // ------------------------------------------------------------------ Direction A: be controlled

    private fun beginControlledSession(socket: Socket, input: java.io.DataInputStream, peer: String) {
        if (!ControlAccessibilityService.isEnabled(this)) {
            runCatching {
                Protocol.writeFrame(
                    socket.getOutputStream(), Protocol.Type.HELLO_ACK,
                    Protocol.helloAck(false, "Turn on Device Control in this unit's Accessibility settings first."),
                )
                socket.close()
            }
            return
        }
        pendingSocket = socket
        pendingInput = input
        pendingPeerName = peer
        setState(State.AWAITING_APPROVAL, peer)
        main.post {
            startActivity(
                Intent(this, CaptureRequestActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
        }
    }

    private fun onProjectionGranted(resultData: Intent) {
        val socket = pendingSocket ?: return
        pendingSocket = null
        val input = pendingInput ?: Protocol.input(socket.getInputStream())
        pendingInput = null
        val mgr = getSystemService(MediaProjectionManager::class.java) ?: run { ackAndClose(socket, false, "No projection service"); return }
        // Must promote to the mediaProjection foreground-service type BEFORE calling
        // getMediaProjection() — Android checks that this service is already running
        // as that type at call time; promoting afterwards (the order this had before)
        // throws SecurityException("Media projections require a foreground service of
        // type ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION").
        promoteToMediaProjectionForeground()
        val projectionResult = runCatching { mgr.getMediaProjection(android.app.Activity.RESULT_OK, resultData) }
        projectionResult.exceptionOrNull()?.let { android.util.Log.e(TAG, "getMediaProjection failed", it) }
        val projection = projectionResult.getOrNull()
        if (projection == null) {
            ackAndClose(socket, false, "Couldn't start screen capture")
            promoteForeground()
            return
        }
        currentSocket = socket
        val wm = getSystemService(WindowManager::class.java)
        val metrics = android.util.DisplayMetrics()
        @Suppress("DEPRECATION") wm?.defaultDisplay?.getRealMetrics(metrics)
        val (w, h) = capResolution(metrics.widthPixels.coerceAtLeast(1), metrics.heightPixels.coerceAtLeast(1))
        // ControlAccessibilityService.onTouch() dispatches gestures in real screen pixel
        // coordinates, so it must scale normalized touches against the actual screen
        // resolution — NOT the (possibly downscaled, see capResolution()) encode
        // resolution w/h that VIDEO_CONFIG advertises for the video stream itself. Using
        // the encode resolution here was the bug: touches landed at the literal small
        // pixel numbers instead of being scaled back up to the real screen.
        ControlAccessibilityService.captureSize = metrics.widthPixels to metrics.heightPixels

        // Everything from here on touches the socket (network I/O), which the main
        // thread — this whole method runs from onStartCommand() — isn't allowed to do;
        // that's what threw NetworkOnMainThreadException. Finish the handshake off-thread.
        Thread({
            val helloResult = runCatching {
                synchronized(writeLock) {
                    Protocol.writeFrame(socket.getOutputStream(), Protocol.Type.HELLO_ACK, Protocol.helloAck(true, deviceName()))
                    Protocol.writeFrame(socket.getOutputStream(), Protocol.Type.VIDEO_CONFIG, Protocol.videoConfig(w, h, "video/avc"))
                }
            }
            if (helloResult.isFailure) {
                android.util.Log.e(TAG, "Writing HELLO_ACK/VIDEO_CONFIG failed", helloResult.exceptionOrNull())
                main.post { endSession() }
                return@Thread
            }

            val newEncoder = ScreenEncoder(
                projection, w, h, metrics.densityDpi,
                onFrame = { pts, key, data, off, size ->
                    runCatching { synchronized(writeLock) { Protocol.writeFrame(socket.getOutputStream(), Protocol.Type.VIDEO_FRAME, Protocol.videoFrame(pts, key, data, off, size)) } }
                        .onFailure {
                            android.util.Log.e(TAG, "Writing VIDEO_FRAME failed", it)
                            main.post { endSession() }
                        }
                },
                onStopped = { e -> if (e != null) android.util.Log.e(TAG, "Encoder stopped with error", e) },
            )
            val startResult = runCatching { newEncoder.start() }
            if (startResult.isFailure) {
                android.util.Log.e(TAG, "ScreenEncoder.start() failed", startResult.exceptionOrNull())
                main.post { endSession() }
                return@Thread
            }
            encoder = newEncoder

            currentReader = FrameReaderThread(
                socket,
                input = input,
                onFrame = { frame ->
                    when (frame.type) {
                        Protocol.Type.TOUCH -> { val t = Protocol.parseTouch(frame.payload); ControlAccessibilityService.instance?.onTouch(t.action, t.x, t.y) }
                        Protocol.Type.GLOBAL_KEY -> ControlAccessibilityService.instance?.onGlobalKey(Protocol.parseGlobalKey(frame.payload))
                        Protocol.Type.PING -> runCatching { synchronized(writeLock) { Protocol.writeFrame(socket.getOutputStream(), Protocol.Type.PONG, ByteArray(0)) } }
                        Protocol.Type.BYE -> main.post { endSession() }
                    }
                },
                onClosed = { main.post { endSession() } },
            ).also { it.start() }

            acquireWakeLock()
            setState(State.CONTROLLED, pendingPeerName)
        }, "device-control-handshake").apply { isDaemon = true; start() }
    }

    private fun onProjectionDenied() {
        val socket = pendingSocket ?: return
        pendingSocket = null
        pendingInput = null
        ackAndClose(socket, false, "Declined on this unit")
        setState(State.LISTENING, "")
    }

    // Keeps the unit's screen on for the duration of an active session (either
    // direction) — without it the screen can blank mid-session since nothing else
    // about screen mirroring/casting counts as user activity to the power manager.
    private fun acquireWakeLock() {
        if (wakeLock != null) return
        val pm = getSystemService(PowerManager::class.java) ?: return
        wakeLock = pm.newWakeLock(PowerManager.SCREEN_BRIGHT_WAKE_LOCK or PowerManager.ON_AFTER_RELEASE, "$packageName:device-control-session")
            .apply { setReferenceCounted(false); acquire(30 * 60 * 1000L) }
    }

    private fun releaseWakeLock() {
        runCatching { wakeLock?.release() }
        wakeLock = null
    }

    private fun ackAndClose(socket: Socket, ok: Boolean, message: String) {
        runCatching {
            Protocol.writeFrame(socket.getOutputStream(), Protocol.Type.HELLO_ACK, Protocol.helloAck(ok, message))
            socket.close()
        }
    }

    // ------------------------------------------------------------------ Direction B: show the phone's screen

    private fun beginShowingSession(socket: Socket, input: java.io.DataInputStream, peer: String) {
        currentSocket = socket
        ackAndClose0(socket)
        main.post {
            startActivity(Intent(this, DisplayActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
        currentReader = FrameReaderThread(
            socket,
            input = input,
            onFrame = { frame ->
                when (frame.type) {
                    Protocol.Type.VIDEO_CONFIG -> {
                        val cfg = Protocol.parseVideoConfig(frame.payload)
                        pendingVideoConfig = cfg
                        main.post { DisplayActivity.current?.setAspect(cfg.width.toFloat() / cfg.height.toFloat()) }
                        tryStartDecoder()
                    }
                    Protocol.Type.VIDEO_FRAME -> {
                        val f = Protocol.parseVideoFrame(frame.payload)
                        decoder?.feed(f.presentationTimeUs, f.data)
                    }
                    Protocol.Type.AUDIO_CONFIG -> {
                        val cfg = Protocol.parseAudioConfig(frame.payload)
                        runCatching { audioPlayer?.stop() }
                        audioPlayer = AudioPlayer(cfg.sampleRate, cfg.channelCount).also { it.start() }
                    }
                    Protocol.Type.AUDIO_FRAME -> audioPlayer?.feed(frame.payload)
                    Protocol.Type.PING -> runCatching { Protocol.writeFrame(socket.getOutputStream(), Protocol.Type.PONG, ByteArray(0)) }
                    Protocol.Type.BYE -> main.post { endSession() }
                }
            },
            onClosed = { main.post { endSession() } },
        ).also { it.start() }
        acquireWakeLock()
        setState(State.SHOWING, peer)
    }

    private fun ackAndClose0(socket: Socket) {
        runCatching { Protocol.writeFrame(socket.getOutputStream(), Protocol.Type.HELLO_ACK, Protocol.helloAck(true, deviceName())) }
    }

    fun onDisplaySurfaceReady(surface: Surface) {
        displaySurface = surface
        tryStartDecoder()
    }

    fun onDisplaySurfaceGone() {
        decoder?.stop()
        decoder = null
        displaySurface = null
    }

    fun onDisplayClosed() {
        main.post { endSession() }
    }

    private fun tryStartDecoder() {
        val surface = displaySurface ?: return
        val cfg = pendingVideoConfig ?: return
        // Rebuild on a real resolution change (e.g. the phone rotated mid-session for a
        // fullscreen video) — the decoder is fixed-size for its lifetime, same as the
        // encoder on the sending side.
        val existing = decoder
        if (existing != null && existing.width == cfg.width && existing.height == cfg.height) return
        runCatching { existing?.stop() }
        decoder = ScreenDecoder(surface, cfg.width, cfg.height).also { it.start() }
    }

    // ------------------------------------------------------------------ teardown

    private fun endSession() {
        releaseWakeLock()
        ControlAccessibilityService.captureSize = null
        runCatching { encoder?.stop() }
        encoder = null
        runCatching { decoder?.stop() }
        decoder = null
        runCatching { audioPlayer?.stop() }
        audioPlayer = null
        pendingVideoConfig = null
        displaySurface = null
        runCatching { currentReader?.stopReading() }
        currentReader = null
        runCatching { currentSocket?.close() }
        currentSocket = null
        pendingSocket?.let { runCatching { it.close() } }
        pendingSocket = null
        pendingInput = null
        DisplayActivity.current?.let { act -> main.post { act.finish() } }
        promoteForeground()
        setState(State.LISTENING, "")
    }

    private fun setState(s: State, peer: String) {
        state = s
        peerName = peer
        main.post { sendBroadcast(Intent(ACTION_STATUS).setPackage(packageName).putExtra(EXTRA_STATE, s.name).putExtra(EXTRA_PEER, peer)) }
    }

    private fun capResolution(w: Int, h: Int): Pair<Int, Int> {
        val max = 1280
        if (w <= max && h <= max) return w to h
        val scale = max.toFloat() / maxOf(w, h)
        return ((w * scale).toInt() / 2 * 2) to ((h * scale).toInt() / 2 * 2)
    }

    companion object {
        private const val TAG = "DeviceControlService"

        @Volatile var instance: DeviceControlService? = null
            private set

        const val ACTION_PROJECTION_GRANTED = "com.drivedeck.plugin.devicecontrol.PROJECTION_GRANTED"
        const val ACTION_PROJECTION_DENIED = "com.drivedeck.plugin.devicecontrol.PROJECTION_DENIED"
        const val ACTION_RENAME = "com.drivedeck.plugin.devicecontrol.RENAME"
        const val ACTION_STOP_SESSION = "com.drivedeck.plugin.devicecontrol.STOP_SESSION"
        const val EXTRA_RESULT_DATA = "result_data"
        const val EXTRA_NAME = "name"

        const val ACTION_STATUS = "com.drivedeck.plugin.devicecontrol.STATUS"
        const val EXTRA_STATE = "state"
        const val EXTRA_PEER = "peer"

        private const val PREFS = "device_control"
        private const val KEY_NAME = "device_name"
        private const val CHANNEL_ID = "device_control"
        private const val NOTIF_ID = 8821
    }
}
