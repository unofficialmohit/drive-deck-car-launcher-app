package com.drivedeck.plugin.castscreen.play

import android.annotation.SuppressLint
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.MotionEvent
import android.view.Surface
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.ProgressBar
import android.widget.TextView
import com.drivedeck.plugin.castscreen.R
import com.drivedeck.plugin.castscreen.core.CastEnv

/**
 * Full screen for a mirrored phone screen (AirPlay, Miracast): a [SurfaceView] for the
 * receiver's own low-latency decoder, fitted to the video's aspect, plus a status line
 * and a close button (shown on tap). Made with [CastEnv.openMirror].
 *
 * The surface comes and goes (DriveDeck in the background, screen off): decoders must
 * follow [setSurfaceListener] — stop rendering on null, reconfigure on a new one.
 */
class MirrorScreen internal constructor(
    private val env: CastEnv,
    title: String,
    private val onUserClose: () -> Unit,
) : CastEnv.Session {
    private val ctx = env.ctx
    private val dp = ctx.resources.displayMetrics.density
    private fun px(v: Int) = (v * dp).toInt()

    @Volatile var isOpen = true
        private set
    @Volatile var surface: Surface? = null
        private set
    private var surfaceListener: ((Surface?) -> Unit)? = null
    private var touchListener: ((MotionEvent, Float, Float) -> Unit)? = null

    private val root = FrameLayout(ctx)
    private val frame = AspectFrame(ctx)
    private val surfaceView = SurfaceView(ctx)
    private val message = TextView(ctx)
    private val spinner = ProgressBar(ctx)
    private val closeBtn = ImageView(ctx)
    private val titleView = TextView(ctx)
    private val hideControls = Runnable { closeBtn.visibility = View.GONE; titleView.visibility = View.GONE }

    init {
        root.setBackgroundColor(Color.BLACK)
        frame.addView(surfaceView, FrameLayout.LayoutParams(-1, -1))
        root.addView(frame, FrameLayout.LayoutParams(-1, -1, Gravity.CENTER))

        spinner.indeterminateTintList = ColorStateList.valueOf(env.host.accentColor())
        root.addView(spinner, FrameLayout.LayoutParams(px(56), px(56), Gravity.CENTER))
        message.apply {
            textSize = 18f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            setPadding(px(40), px(100), px(40), 0)
            text = "Connecting…"
        }
        root.addView(message, FrameLayout.LayoutParams(-1, -2, Gravity.CENTER))

        titleView.apply {
            text = title
            textSize = 16f
            setTextColor(Color.WHITE)
            setShadowLayer(4f, 0f, 0f, Color.BLACK)
            gravity = Gravity.CENTER_VERTICAL
        }
        root.addView(titleView, FrameLayout.LayoutParams(-2, px(56), Gravity.TOP or Gravity.START).apply { marginStart = px(84) ; topMargin = px(14) })
        closeBtn.apply {
            setImageResource(R.drawable.ic_close)
            imageTintList = ColorStateList.valueOf(Color.WHITE)
            scaleType = ImageView.ScaleType.CENTER
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(0x99000000.toInt()) }
            contentDescription = "Stop casting"
            setOnClickListener { userClose() }
        }
        root.addView(closeBtn, FrameLayout.LayoutParams(px(56), px(56), Gravity.TOP or Gravity.START).apply { setMargins(px(16), px(14), 0, 0) })

        surfaceView.holder.addCallback(object : SurfaceHolder.Callback {
            override fun surfaceCreated(holder: SurfaceHolder) = setSurface(holder.surface)
            override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) = Unit
            override fun surfaceDestroyed(holder: SurfaceHolder) = setSurface(null)
        })
        @SuppressLint("ClickableViewAccessibility")
        root.setOnTouchListener { _, e ->
            if (e.actionMasked == MotionEvent.ACTION_DOWN) showControls()
            touchListener?.let { l ->
                val x = (e.x - frame.left) / frame.width.coerceAtLeast(1)
                val y = (e.y - frame.top) / frame.height.coerceAtLeast(1)
                if (x in 0f..1f && y in 0f..1f) l(e, x, y)
            }
            true
        }

        env.claim(this)
        env.host.showFullScreen(root, Runnable { userClose() })
        showControls()
    }

    private fun setSurface(s: Surface?) {
        surface = s
        surfaceListener?.let { runCatching { it(s) } }
    }

    /** Main thread. Called at once with the current surface (if any), then on every change. */
    fun setSurfaceListener(l: ((Surface?) -> Unit)?) {
        surfaceListener = l
        surface?.let { s -> l?.let { runCatching { it(s) } } }
    }

    /** Touches on the picture, as 0..1 of the video's width and height (for UIBC). */
    fun setTouchListener(l: ((MotionEvent, Float, Float) -> Unit)?) { touchListener = l }

    /** Any thread: the stream's picture size (fits the surface to its aspect). */
    fun setVideoSize(width: Int, height: Int) {
        if (width <= 0 || height <= 0) return
        env.post { frame.ratio = width.toFloat() / height }
    }

    /** Any thread: a line over the picture ("Waiting for the picture…"); null hides it. */
    fun setMessage(text: String?, busy: Boolean = false) = env.post {
        message.text = text.orEmpty()
        message.visibility = if (text == null) View.GONE else View.VISIBLE
        spinner.visibility = if (busy) View.VISIBLE else View.GONE
    }

    /** Any thread: the first frame is up; hides the status line. */
    fun onFirstFrame() = setMessage(null)

    private fun showControls() {
        closeBtn.visibility = View.VISIBLE
        titleView.visibility = View.VISIBLE
        root.removeCallbacks(hideControls)
        root.postDelayed(hideControls, 3500)
    }

    private fun userClose() {
        if (!isOpen) return
        close()
        runCatching { onUserClose() }
    }

    /** Any thread: the receiver ended the session (phone stopped). */
    fun close() {
        if (!isOpen) return
        isOpen = false
        env.main.post {
            root.removeCallbacks(hideControls)
            surfaceListener?.let { runCatching { it(null) } }
            surfaceListener = null
            touchListener = null
            env.release(this)
        }
    }

    override fun takenOver() {
        if (!isOpen) return
        isOpen = false
        root.removeCallbacks(hideControls)
        surfaceListener?.let { runCatching { it(null) } }
        surfaceListener = null
        touchListener = null
        runCatching { onUserClose() }
    }
}
