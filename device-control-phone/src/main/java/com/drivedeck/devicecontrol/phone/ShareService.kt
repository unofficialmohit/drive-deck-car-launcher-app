package com.drivedeck.devicecontrol.phone

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.media.AudioManager
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.widget.Toast
import com.drivedeck.devicecontrol.protocol.AudioCapture
import com.drivedeck.devicecontrol.protocol.Protocol
import com.drivedeck.devicecontrol.protocol.ScreenEncoder
import java.net.Socket
import java.util.concurrent.Executors

/** Captures this phone's screen (MediaProjection, the one approved dialog) and streams it to a unit. */
class ShareService : Service() {
    private val main = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor { r -> Thread(r, "device-control-share").apply { isDaemon = true } }
    // The rotation poll's own background work (the VIDEO_CONFIG write) must NOT run on
    // [worker] — runSession(), already queued there, spends the whole session blocked in
    // a readFrame() loop, so [worker] never actually gets free to run anything else until
    // the session ends.
    private val resizeWorker = Executors.newSingleThreadExecutor { r -> Thread(r, "device-control-resize").apply { isDaemon = true } }
    private var socket: Socket? = null
    // Video frames (encoder drain thread), audio frames (audio capture thread), and
    // VIDEO_CONFIG resends (main thread, on rotation) all write to the same socket —
    // without this, concurrent writes interleave mid-frame and corrupt the protocol
    // framing, which silently breaks everything after it (seen as the decoder never
    // picking up a resize).
    private val writeLock = Any()
    private var projection: MediaProjection? = null
    private var encoder: ScreenEncoder? = null
    private var encoderWidth = 0
    private var encoderHeight = 0
    private var lastResizeAtMs = 0L
    private var rotationPoll: Runnable? = null
    private var audioCapture: AudioCapture? = null
    private var mutedOriginalVolume: Int? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var targetName: String = ""

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }
        val resultData = intent?.getParcelableExtra<Intent>(EXTRA_RESULT_DATA)
        val host = intent?.getStringExtra(EXTRA_HOST)
        val port = intent?.getIntExtra(EXTRA_PORT, -1) ?: -1
        targetName = intent?.getStringExtra(EXTRA_NAME).orEmpty()
        if (resultData == null || host == null || port <= 0) {
            stopSelf()
            return START_NOT_STICKY
        }
        promoteForeground()
        acquireWakeLock()
        activeTarget = targetName
        sendBroadcast(Intent(ACTION_SHARE_STATUS).setPackage(packageName).putExtra(EXTRA_RUNNING, true).putExtra(EXTRA_NAME, targetName))
        worker.execute { runSession(resultData, host, port) }
        return START_NOT_STICKY
    }

    // Keeps this phone's screen on for the duration of the share — screen mirroring
    // doesn't itself count as user activity, so the phone would otherwise sleep mid-share.
    private fun acquireWakeLock() {
        val pm = getSystemService(PowerManager::class.java) ?: return
        wakeLock = pm.newWakeLock(PowerManager.SCREEN_BRIGHT_WAKE_LOCK or PowerManager.ON_AFTER_RELEASE, "$packageName:device-control-share")
            .apply { setReferenceCounted(false); acquire(30 * 60 * 1000L) }
    }

    private fun promoteForeground() {
        val mgr = getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= 26) {
            mgr?.createNotificationChannel(NotificationChannel(CHANNEL_ID, "Screen sharing", NotificationManager.IMPORTANCE_LOW))
        }
        val stopIntent = PendingIntent.getService(
            this, 0, Intent(this, ShareService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val notification: Notification = Notification.Builder(this, CHANNEL_ID).apply {
            setContentTitle(getString(R.string.dc_sharing, targetName))
            setSmallIcon(R.drawable.ic_launcher)
            setOngoing(true)
            addAction(Notification.Action.Builder(0, getString(R.string.dc_stop_sharing), stopIntent).build())
        }.build()
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(NOTIF_ID, notification, android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
        } else {
            startForeground(NOTIF_ID, notification)
        }
    }

    private fun runSession(resultData: Intent, host: String, port: Int) {
        try {
            val s = Socket(host, port)
            socket = s
            val name = Build.MODEL ?: "Phone"
            synchronized(writeLock) { Protocol.writeFrame(s.getOutputStream(), Protocol.Type.HELLO, Protocol.hello(name, Protocol.Role.SHOW_PEER)) }

            val input = Protocol.input(s.getInputStream())
            val ackFrame = Protocol.readFrame(input)
            if (ackFrame.type != Protocol.Type.HELLO_ACK) { fail("Unexpected reply from the unit"); return }
            val ack = Protocol.parseHelloAck(ackFrame.payload)
            if (!ack.ok) { fail(ack.message); return }

            val mgr = getSystemService(MediaProjectionManager::class.java) ?: run { fail("No projection service"); return }
            val proj = mgr.getMediaProjection(android.app.Activity.RESULT_OK, resultData) ?: run { fail("Couldn't start screen capture"); return }
            projection = proj

            startOrRestartEncoder(s, proj)

            // The virtual display is fixed-size for its lifetime, so a rotation (e.g. the
            // user turning a video fullscreen) leaves it capturing the rotated content
            // squeezed into the old portrait/landscape-shaped buffer. DisplayManager's
            // onDisplayChanged doesn't reliably fire for this (some players rotate their
            // own content without the system Display actually rotating), so just poll the
            // real screen size and rebuild on a genuine change — cheap, and startOrRestart
            // already no-ops when nothing changed.
            rotationPoll = object : Runnable {
                override fun run() {
                    if (socket !== s) return
                    // startOrRestartEncoder does socket I/O (the VIDEO_CONFIG write) and
                    // this Runnable is scheduled via the main Handler — running it directly
                    // here throws NetworkOnMainThreadException, which runCatching further in
                    // swallows silently, so every resize past the first one never actually
                    // reaches the other side even though the local encoder resizes fine.
                    resizeWorker.execute { startOrRestartEncoder(s, proj) }
                    main.postDelayed(this, 1000)
                }
            }
            main.postDelayed(rotationPoll!!, 1000)

            // Best-effort: audio capture needs API 29+ and RECORD_AUDIO; either missing
            // just means the share stays video-only, never blocks the screen share itself.
            val audio = AudioCapture(proj)
            synchronized(writeLock) { Protocol.writeFrame(s.getOutputStream(), Protocol.Type.AUDIO_CONFIG, Protocol.audioConfig(audio.sampleRate, audio.channelCount)) }
            audio.start(
                onChunk = { buf, n -> runCatching { synchronized(writeLock) { Protocol.writeFrame(s.getOutputStream(), Protocol.Type.AUDIO_FRAME, Protocol.audioFrame(buf, 0, n)) } } },
                onFailure = { },
            )
            audioCapture = audio
            muteLocalPlayback()

            // Watch for the unit closing the connection (plugin stopped, session ended there).
            while (true) {
                val frame = Protocol.readFrame(input)
                if (frame.type == Protocol.Type.BYE) break
            }
            main.post { stopSelf() }
        } catch (e: Exception) {
            main.post { stopSelf() }
        }
    }

    // AudioPlaybackCaptureConfiguration takes a copy of the app audio for us to send
    // over — it keeps playing out of this phone's own speaker too unless we silence it
    // ourselves, which is the opposite of what screen-sharing audio to a unit wants.
    private fun muteLocalPlayback() {
        val am = getSystemService(AudioManager::class.java) ?: return
        mutedOriginalVolume = am.getStreamVolume(AudioManager.STREAM_MUSIC)
        runCatching { am.setStreamVolume(AudioManager.STREAM_MUSIC, 0, 0) }
    }

    private fun restoreLocalPlayback() {
        val original = mutedOriginalVolume ?: return
        mutedOriginalVolume = null
        val am = getSystemService(AudioManager::class.java) ?: return
        runCatching { am.setStreamVolume(AudioManager.STREAM_MUSIC, original, 0) }
    }

    /**
     * (Re)sizes the encoder for the current screen size; no-ops if nothing changed.
     * MediaProjection only allows one createVirtualDisplay() call per token, so a
     * rotation/resize reuses the same ScreenEncoder (which resizes its VirtualDisplay
     * in place) rather than building a new one.
     */
    private fun startOrRestartEncoder(s: Socket, proj: MediaProjection) {
        // WindowManager pulled from a plain Service (no window/visual context) can return
        // stale, un-rotated metrics on some OEMs — go through DisplayManager's Display
        // instead, which reflects the live rotation regardless of context type.
        val display = getSystemService(android.hardware.display.DisplayManager::class.java)
            ?.getDisplay(android.view.Display.DEFAULT_DISPLAY)
        val metrics = android.util.DisplayMetrics()
        @Suppress("DEPRECATION") display?.getRealMetrics(metrics)

        // On builds with mFixedToUserRotation set, the system Display never actually
        // rotates when an app goes fullscreen-landscape (it's a visual compat transform
        // on just that app's window), so the metrics above never change. The foreground
        // window's own bounds DO reflect the real on-screen shape in that case — prefer
        // them whenever they disagree with the Display about which way is "wide".
        val winBounds = RotationAccessibilityService.instance?.foregroundWindowBounds()
        val (rawW, rawH) = if (winBounds != null && (winBounds.width() > winBounds.height()) != (metrics.widthPixels > metrics.heightPixels)) {
            winBounds.width() to winBounds.height()
        } else {
            metrics.widthPixels.coerceAtLeast(1) to metrics.heightPixels.coerceAtLeast(1)
        }
        val (w, h) = capResolution(rawW, rawH)
        if (w == encoderWidth && h == encoderHeight) return

        val existing = encoder
        if (existing != null) {
            // The hardware encoder can only tear down and spin up a new instance so
            // fast — resizing repeatedly within a couple of seconds (e.g. several quick
            // rotations) exhausts the device's limited hardware codec sessions and the
            // OS silently kills the whole MediaProjection. Throttle actual resizes; a
            // skipped tick just gets picked up again once the cooldown has passed, since
            // encoderWidth/encoderHeight are only updated once a resize actually applies.
            val now = android.os.SystemClock.elapsedRealtime()
            if (now - lastResizeAtMs < RESIZE_COOLDOWN_MS) return
            lastResizeAtMs = now
        }

        encoderWidth = w
        encoderHeight = h

        runCatching { synchronized(writeLock) { Protocol.writeFrame(s.getOutputStream(), Protocol.Type.VIDEO_CONFIG, Protocol.videoConfig(w, h, "video/avc")) } }

        if (existing != null) {
            existing.resize(w, h)
            return
        }
        encoder = ScreenEncoder(
            proj, w, h, metrics.densityDpi,
            onFrame = { pts, key, data, off, size ->
                runCatching { synchronized(writeLock) { Protocol.writeFrame(s.getOutputStream(), Protocol.Type.VIDEO_FRAME, Protocol.videoFrame(pts, key, data, off, size)) } }
                    .onFailure { main.post { stopSelf() } }
            },
            onStopped = { },
        ).also { it.start() }
    }

    private fun capResolution(w: Int, h: Int): Pair<Int, Int> {
        val max = 1280
        if (w <= max && h <= max) return w to h
        val scale = max.toFloat() / maxOf(w, h)
        return ((w * scale).toInt() / 2 * 2) to ((h * scale).toInt() / 2 * 2)
    }

    private fun fail(message: String) {
        main.post {
            Toast.makeText(this, getString(R.string.dc_declined, targetName, message), Toast.LENGTH_LONG).show()
            stopSelf()
        }
    }

    override fun onDestroy() {
        runCatching { wakeLock?.release() }
        wakeLock = null
        restoreLocalPlayback()
        rotationPoll?.let { main.removeCallbacks(it) }
        rotationPoll = null
        runCatching { audioCapture?.stop() }
        runCatching { encoder?.stop() }
        runCatching { projection?.stop() }
        projection = null
        runCatching { socket?.getOutputStream()?.let { out -> synchronized(writeLock) { Protocol.writeFrame(out, Protocol.Type.BYE, ByteArray(0)) } } }
        runCatching { socket?.close() }
        worker.shutdownNow()
        resizeWorker.shutdownNow()
        activeTarget = null
        sendBroadcast(Intent(ACTION_SHARE_STATUS).setPackage(packageName).putExtra(EXTRA_RUNNING, false))
        super.onDestroy()
    }

    companion object {
        const val EXTRA_RESULT_DATA = "result_data"
        const val EXTRA_HOST = "host"
        const val EXTRA_PORT = "port"
        const val EXTRA_NAME = "name"
        const val ACTION_STOP = "com.drivedeck.devicecontrol.phone.STOP"
        const val ACTION_SHARE_STATUS = "com.drivedeck.devicecontrol.phone.SHARE_STATUS"
        const val EXTRA_RUNNING = "running"
        private const val CHANNEL_ID = "share"
        private const val NOTIF_ID = 5521
        private const val RESIZE_COOLDOWN_MS = 2500L

        /** Lets MainActivity show an up-to-date "Sharing — Stop" bar right after (re)creation. */
        @Volatile var activeTarget: String? = null
            private set
    }
}
