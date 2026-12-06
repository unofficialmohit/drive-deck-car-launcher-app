package com.drivedeck.launcher.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Shader
import android.graphics.drawable.Drawable
import androidx.core.content.ContextCompat
import androidx.core.graphics.ColorUtils
import com.drivedeck.launcher.R
import kotlin.random.Random

/**
 * App background: theme colour plus a faint, scattered pattern of driving
 * icons. The icons are drawn once into a small tile that repeats (BitmapShader),
 * so drawing the background costs no more than a plain fill. Fixed seed: the
 * "random" layout is the same on every launch.
 */
/** @param density 0 = light, 1 = medium, 2 = busy. */
class PatternDrawable(context: Context, density: Int = 1) : Drawable() {

    private val bgPaint = Paint()
    private val tilePx: Float
    private val driftPxPerSec: Float
    private val shiftMatrix = android.graphics.Matrix()
    private var offsetX = 0f
    private var offsetY = 0f
    private var lastFrameMs = 0L
    private val handler = android.os.Handler(android.os.Looper.getMainLooper())
    private val tick = object : Runnable {
        override fun run() {
            val now = android.os.SystemClock.uptimeMillis()
            val dt = if (lastFrameMs == 0L) 0f else (now - lastFrameMs).coerceAtMost(200L) / 1000f
            lastFrameMs = now
            // Slide the repeating tile diagonally; wrap so the numbers never grow.
            // Base drift, plus up to 6× faster with the car's speed (if enabled).
            val boost = 1f + (carKmh / 25f).coerceIn(0f, 5f)
            // Each axis wraps on its own at a whole tile, so the wrap is invisible
            // (a shared offset made Y jump by 0.6 tile whenever X wrapped).
            val step = driftPxPerSec * boost * dt
            offsetX = (offsetX + step) % tilePx
            offsetY = (offsetY + step * 0.6f) % tilePx
            if (com.drivedeck.launcher.BuildConfig.DEBUG && now - lastLogMs >= 2_000L) {
                lastLogMs = now
                android.util.Log.d("DriveDeckPattern", "car=${carKmh.toInt()} km/h drift=${(driftPxPerSec * boost).toInt()} px/s (x${"%.1f".format(boost)}) fps=${1000 / frameMs}")
            }
            shiftMatrix.setTranslate(offsetX, offsetY)
            patternPaint.shader?.setLocalMatrix(shiftMatrix)
            invalidateSelf()
            // Frame rate follows the drift speed: ~15 fps when slow, up to ~40 fps
            // when fast, so each frame moves at most ~5 px (smooth, no jumps).
            val pxPerSec = driftPxPerSec * boost
            frameMs = (1000f * MAX_STEP_PX / pxPerSec).toLong().coerceIn(MIN_FRAME_MS, FRAME_MS)
            handler.postDelayed(this, frameMs)
        }
    }

    /** Car speed for "Animate with speed" (0 = base speed only). */
    var carKmh = 0f
    private var frameMs = FRAME_MS
    private var lastLogMs = 0L

    /** Slow drift on/off. Only shifts the tile (no icon redraw), ~15 fps. */
    var animating = false
        set(v) {
            if (field == v) return
            field = v
            handler.removeCallbacks(tick)
            if (v) {
                lastFrameMs = 0L
                handler.post(tick)
            }
        }
    private val patternPaint = Paint()

    init {
        val p = Palette.current
        bgPaint.color = p.background
        val d = context.resources.displayMetrics.density
        val tile = (360 * d).toInt()
        tilePx = tile.toFloat()
        driftPxPerSec = 9f * d
        val bmp = Bitmap.createBitmap(tile, tile, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        val ink = ColorUtils.setAlphaComponent(p.textPrimary, if (p.isLight) 0x10 else 0x0D)
        // 10 icons: driving + a few friendly emoji outlines.
        val icons = intArrayOf(
            R.drawable.ic_car, R.drawable.ic_music, R.drawable.ic_map, R.drawable.ic_trips, R.drawable.ic_gauge,
            R.drawable.pat_smile, R.drawable.pat_heart, R.drawable.pat_star, R.drawable.pat_sun, R.drawable.pat_moon,
        )
        val rnd = Random(7)
        // A loose grid with jitter, so icons scatter without clumping or overlapping.
        val cells = intArrayOf(5, 7, 9)[density.coerceIn(0, 2)]
        val cell = tile / cells.toFloat()
        for (row in 0 until cells) for (col in 0 until cells) {
            if (rnd.nextFloat() < floatArrayOf(0.5f, 0.35f, 0.2f)[density.coerceIn(0, 2)]) continue // gaps keep it airy
            val dr = ContextCompat.getDrawable(context, icons[rnd.nextInt(icons.size)])?.mutate() ?: continue
            dr.setTint(ink)
            val size = ((16 + rnd.nextInt(14)) * d).toInt()
            val cx = col * cell + cell / 2 + (rnd.nextFloat() - 0.5f) * cell * 0.55f
            val cy = row * cell + cell / 2 + (rnd.nextFloat() - 0.5f) * cell * 0.55f
            c.save()
            c.rotate(rnd.nextFloat() * 50f - 25f, cx, cy)
            dr.setBounds((cx - size / 2).toInt(), (cy - size / 2).toInt(), (cx + size / 2).toInt(), (cy + size / 2).toInt())
            dr.draw(c)
            c.restore()
        }
        patternPaint.shader = BitmapShader(bmp, Shader.TileMode.REPEAT, Shader.TileMode.REPEAT)
    }

    override fun draw(canvas: Canvas) {
        canvas.drawRect(bounds, bgPaint)
        canvas.drawRect(bounds, patternPaint)
    }

    companion object {
        private const val MIN_FRAME_MS = 25L // ~40 fps cap at high speed
        private const val MAX_STEP_PX = 5f
        private const val FRAME_MS = 66L // ~15 fps: still smooth at this slow drift, a quarter of the work of 60
    }

    override fun setAlpha(alpha: Int) = Unit
    override fun setColorFilter(colorFilter: ColorFilter?) = Unit
    @Deprecated("Deprecated in Java")
    override fun getOpacity() = PixelFormat.OPAQUE
}
