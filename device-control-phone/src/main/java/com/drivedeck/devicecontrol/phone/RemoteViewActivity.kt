package com.drivedeck.devicecontrol.phone

import android.app.Activity
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.MotionEvent
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import com.drivedeck.devicecontrol.protocol.AspectFrame
import com.drivedeck.devicecontrol.protocol.FrameReaderThread
import com.drivedeck.devicecontrol.protocol.Protocol
import com.drivedeck.devicecontrol.protocol.ScreenDecoder
import java.net.Socket
import java.util.concurrent.Executors

/** Connects to a unit, shows its screen, and forwards touches to it. */
class RemoteViewActivity : Activity() {
    private val main = Handler(Looper.getMainLooper())
    private val worker = Executors.newCachedThreadPool { r -> Thread(r, "device-control-remote").apply { isDaemon = true } }

    private var socket: Socket? = null
    private var reader: FrameReaderThread? = null
    private var decoder: ScreenDecoder? = null
    private var surface: android.view.Surface? = null
    private var videoConfig: Protocol.VideoConfig? = null

    private var aspect: AspectFrame? = null
    private var statusText: TextView? = null
    private var surfaceView: SurfaceView? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.decorView.systemUiVisibility = (
            View.SYSTEM_UI_FLAG_FULLSCREEN or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
        )
        // Keep this phone's screen on for the duration of the control session — nothing
        // about receiving video/sending touches counts as user activity otherwise.
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        val dp = resources.displayMetrics.density
        fun px(v: Int) = (v * dp).toInt()

        // Vertical stack, not an overlay — the control bar gets its own reserved strip
        // below the video so it never sits on top of (and steals taps meant for) the
        // mirrored screen.
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(Color.BLACK) }

        val videoArea = FrameLayout(this)
        val aspectFrame = AspectFrame(this)
        val sv = SurfaceView(this)
        aspectFrame.addView(sv, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        videoArea.addView(aspectFrame, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT, Gravity.CENTER))
        aspect = aspectFrame
        surfaceView = sv

        val status = TextView(this).apply {
            text = getString(R.string.dc_connecting)
            setTextColor(Color.WHITE)
            textSize = 16f
        }
        videoArea.addView(status, FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.CENTER))
        statusText = status
        root.addView(videoArea, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))

        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setBackgroundColor(Color.parseColor("#14171C"))
            setPadding(px(10), px(10), px(10), px(10))
        }
        fun barBtn(iconRes: Int, tint: Int, onClick: () -> Unit) = ImageView(this).apply {
            setImageResource(iconRes)
            setColorFilter(tint)
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(0x33FFFFFF) }
            setPadding(px(14), px(14), px(14), px(14))
            isClickable = true
            isFocusable = true
            setOnClickListener { onClick() }
        }
        val white = Color.WHITE
        val danger = Color.parseColor("#FF5C5C")
        bar.addView(barBtn(R.drawable.ic_back, white) { sendKey(Protocol.GlobalKey.BACK) }, LinearLayout.LayoutParams(px(52), px(52)).apply { rightMargin = px(28) })
        bar.addView(barBtn(R.drawable.ic_home, white) { sendKey(Protocol.GlobalKey.HOME) }, LinearLayout.LayoutParams(px(52), px(52)).apply { rightMargin = px(28) })
        bar.addView(barBtn(R.drawable.ic_disconnect, danger) { finish() }, LinearLayout.LayoutParams(px(52), px(52)))
        root.addView(bar, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))

        setContentView(root)

        sv.setOnTouchListener { v, event -> handleTouch(v, event); true }
        sv.holder.addCallback(object : SurfaceHolder.Callback {
            override fun surfaceCreated(holder: SurfaceHolder) {
                surface = holder.surface
                tryStartDecoder()
            }
            override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) = Unit
            override fun surfaceDestroyed(holder: SurfaceHolder) {
                decoder?.stop(); decoder = null; surface = null
            }
        })

        connect()
    }

    private fun connect() {
        val host = intent.getStringExtra(EXTRA_HOST) ?: return finish()
        val port = intent.getIntExtra(EXTRA_PORT, -1)
        if (port <= 0) return finish()
        worker.execute {
            try {
                val s = Socket(host, port)
                socket = s
                val name = android.os.Build.MODEL ?: "Phone"
                Protocol.writeFrame(s.getOutputStream(), Protocol.Type.HELLO, Protocol.hello(name, Protocol.Role.VIEW_PEER))

                val input = Protocol.input(s.getInputStream())
                val ackFrame = Protocol.readFrame(input)
                android.util.Log.d("RemoteViewActivity", "ack frame type=${ackFrame.type}")
                if (ackFrame.type != Protocol.Type.HELLO_ACK) { showDeclined("Unexpected reply"); return@execute }
                val ack = Protocol.parseHelloAck(ackFrame.payload)
                if (!ack.ok) { showDeclined(ack.message); return@execute }
                main.post { statusText?.visibility = View.GONE }

                reader = FrameReaderThread(
                    s,
                    input = input,
                    onFrame = { frame ->
                        android.util.Log.d("RemoteViewActivity", "frame type=${frame.type} size=${frame.payload.size}")
                        when (frame.type) {
                            Protocol.Type.VIDEO_CONFIG -> {
                                val cfg = Protocol.parseVideoConfig(frame.payload)
                                videoConfig = cfg
                                android.util.Log.d("RemoteViewActivity", "videoConfig ${cfg.width}x${cfg.height}")
                                main.post {
                                    aspect?.ratio = cfg.width.toFloat() / cfg.height.toFloat()
                                    // Rotate this phone to match the unit's own orientation (it's
                                    // fixed, never rotated to match us) so touches land 1:1 on a
                                    // full-screen video instead of a small letterboxed one.
                                    requestedOrientation = if (cfg.width >= cfg.height) {
                                        android.content.pm.ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
                                    } else {
                                        android.content.pm.ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
                                    }
                                }
                                tryStartDecoder()
                            }
                            Protocol.Type.VIDEO_FRAME -> {
                                val f = Protocol.parseVideoFrame(frame.payload)
                                if (decoder == null) android.util.Log.w("RemoteViewActivity", "video frame dropped, decoder not started yet (surface=$surface cfg=$videoConfig)")
                                decoder?.feed(f.presentationTimeUs, f.data)
                            }
                            Protocol.Type.BYE -> main.post { finish() }
                        }
                    },
                    onClosed = { android.util.Log.w("RemoteViewActivity", "reader closed"); main.post { showDeclined("Disconnected"); main.postDelayed({ finish() }, 1500) } },
                ).also { it.start() }
            } catch (e: Exception) {
                android.util.Log.e("RemoteViewActivity", "connect() failed", e)
                showDeclined(e.message ?: "Couldn't connect")
                main.postDelayed({ finish() }, 1500)
            }
        }
    }

    private fun showDeclined(message: String) {
        main.post { statusText?.apply { visibility = View.VISIBLE; text = message } }
    }

    private fun tryStartDecoder() {
        val s = surface ?: run { android.util.Log.d("RemoteViewActivity", "tryStartDecoder: no surface yet"); return }
        val cfg = videoConfig ?: run { android.util.Log.d("RemoteViewActivity", "tryStartDecoder: no videoConfig yet"); return }
        if (decoder != null) return
        android.util.Log.d("RemoteViewActivity", "starting decoder ${cfg.width}x${cfg.height}")
        decoder = ScreenDecoder(s, cfg.width, cfg.height).also { it.start() }
    }

    private fun handleTouch(v: View, event: MotionEvent) {
        val socket = socket ?: return
        val x = (event.x / v.width).coerceIn(0f, 1f)
        val y = (event.y / v.height).coerceIn(0f, 1f)
        val action = when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> Protocol.TouchAction.DOWN
            MotionEvent.ACTION_MOVE -> Protocol.TouchAction.MOVE
            MotionEvent.ACTION_UP -> Protocol.TouchAction.UP
            else -> Protocol.TouchAction.CANCEL
        }
        if (action == Protocol.TouchAction.DOWN || action == Protocol.TouchAction.UP) {
            android.util.Log.d("RemoteViewActivity", "touch action=$action raw=(${event.x},${event.y}) viewSize=(${v.width},${v.height}) norm=($x,$y)")
        }
        worker.execute { runCatching { Protocol.writeFrame(socket.getOutputStream(), Protocol.Type.TOUCH, Protocol.touch(action, x, y)) } }
    }

    private fun sendKey(key: Byte) {
        val socket = socket ?: return
        worker.execute { runCatching { Protocol.writeFrame(socket.getOutputStream(), Protocol.Type.GLOBAL_KEY, Protocol.globalKey(key)) } }
    }

    override fun onDestroy() {
        runCatching { reader?.stopReading() }
        runCatching { decoder?.stop() }
        val s = socket
        worker.execute {
            runCatching { s?.getOutputStream()?.let { Protocol.writeFrame(it, Protocol.Type.BYE, ByteArray(0)) } }
            runCatching { s?.close() }
        }
        worker.shutdown()
        super.onDestroy()
    }

    companion object {
        const val EXTRA_HOST = "host"
        const val EXTRA_PORT = "port"
        const val EXTRA_NAME = "name"
    }
}
