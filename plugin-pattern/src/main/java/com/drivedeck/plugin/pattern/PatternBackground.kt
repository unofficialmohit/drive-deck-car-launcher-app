package com.drivedeck.plugin.pattern

import android.annotation.SuppressLint
import android.content.Context
import android.content.SharedPreferences
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffColorFilter
import android.graphics.Shader
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.View
import com.drivedeck.plugin.api.DriveDeckPlugin
import com.drivedeck.plugin.api.PluginHost
import kotlin.random.Random

/**
 * Drawn behind all of DriveDeck's screens (API 4): a faint, scattered pattern
 * of icons. The icons are drawn once into a tile that repeats (BitmapShader),
 * so each frame costs no more than a fill; drifting only moves the shader.
 */
class PatternBackground : DriveDeckPlugin, PluginHost.Listener, SharedPreferences.OnSharedPreferenceChangeListener {

    private var host: PluginHost? = null
    private var ctx: Context? = null
    private var view: PatternView? = null
    private var resumed = false
    private var bgColor = 0
    private var inkColor = 0

    override fun createView(context: Context, host: PluginHost): View {
        this.host = host
        ctx = context
        host.addListener(this)
        PatternSettings.prefs(context).registerOnSharedPreferenceChangeListener(this)
        return PatternView(context).also {
            view = it
            rebuild()
        }
    }

    private fun rebuild() {
        val c = ctx ?: return
        val h = host ?: return
        bgColor = h.backgroundColor()
        inkColor = h.textPrimaryColor()
        view?.build(c, isLight(bgColor), inkColor)
        updateMotion()
    }

    private fun updateMotion() {
        val c = ctx ?: return
        view?.animating = resumed && PatternSettings.enabled(c) && PatternSettings.animate(c)
    }

    override fun onSharedPreferenceChanged(prefs: SharedPreferences?, key: String?) {
        if (key == "animate" || key == "animate_speed") updateMotion() else rebuild()
    }

    /** Called for theme changes and for every accent change: only redraw when the theme moved. */
    override fun onColorsChanged() {
        val h = host ?: return
        if (h.backgroundColor() != bgColor || h.textPrimaryColor() != inkColor) rebuild()
    }

    override fun onDriveUpdate(speedKmh: Float?, bearing: Float?) {
        val c = ctx ?: return
        view?.carKmh = if (PatternSettings.animateSpeed(c)) speedKmh ?: 0f else 0f
    }

    override fun onResume() {
        resumed = true
        updateMotion()
    }

    override fun onPause() {
        resumed = false
        updateMotion()
    }

    override fun onDestroy() {
        onPause()
        ctx?.let { PatternSettings.prefs(it).unregisterOnSharedPreferenceChangeListener(this) }
        host?.removeListener(this)
        view?.release()
        view = null
        host = null
        ctx = null
    }

    private fun isLight(c: Int) =
        (0.299 * Color.red(c) + 0.587 * Color.green(c) + 0.114 * Color.blue(c)) / 255.0 > 0.5
}

/** Repeating icon tile with an optional diagonal drift. Transparent between icons. */
@SuppressLint("ViewConstructor")
internal class PatternView(context: Context) : View(context) {

    private val d = context.resources.displayMetrics.density
    private val tilePx = (360 * d).toInt()
    private val driftPxPerSec = 9f * d
    private val paint = Paint()
    private val shift = Matrix()
    private var tile: Bitmap? = null
    private var offsetX = 0f
    private var offsetY = 0f
    private var lastFrameMs = 0L
    private var frameMs = FRAME_MS
    private val main = Handler(Looper.getMainLooper())

    /** Car speed for "Animate with speed" (0 = base speed only). */
    var carKmh = 0f

    var animating = false
        set(v) {
            if (field == v) return
            field = v
            main.removeCallbacks(tick)
            if (v) {
                lastFrameMs = 0L
                main.post(tick)
            }
        }

    private val tick = object : Runnable {
        override fun run() {
            val now = SystemClock.uptimeMillis()
            val dt = if (lastFrameMs == 0L) 0f else (now - lastFrameMs).coerceAtMost(200L) / 1000f
            lastFrameMs = now
            // Base drift, up to 6× faster with the car's speed. Each axis wraps on
            // its own at a whole tile, so the wrap is invisible.
            val boost = 1f + (carKmh / 25f).coerceIn(0f, 5f)
            val step = driftPxPerSec * boost * dt
            offsetX = (offsetX + step) % tilePx
            offsetY = (offsetY + step * 0.6f) % tilePx
            shift.setTranslate(offsetX, offsetY)
            paint.shader?.setLocalMatrix(shift)
            invalidate()
            // ~15 fps when slow, up to ~40 fps when fast: at most ~5 px per frame.
            frameMs = (1000f * MAX_STEP_PX / (driftPxPerSec * boost)).toLong().coerceIn(MIN_FRAME_MS, FRAME_MS)
            if (animating) main.postDelayed(this, frameMs)
        }
    }

    fun build(c: Context, light: Boolean, textColor: Int) {
        tile?.recycle()
        tile = null
        paint.shader = null
        if (!PatternSettings.enabled(c)) {
            invalidate()
            return
        }
        val alpha = when (PatternSettings.visibility(c)) {
            0 -> if (light) 0x0A else 0x08
            2 -> if (light) 0x1C else 0x18
            else -> if (light) 0x10 else 0x0D
        }
        val ink = (textColor and 0x00FFFFFF) or (alpha shl 24)
        val bmp = Bitmap.createBitmap(tilePx, tilePx, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)

        val sets = PatternSettings.SETS.filter { PatternSettings.setOn(c, it.key) }.ifEmpty { PatternSettings.SETS }
        val icons: List<Any> = sets.flatMap { s -> s.drawables.toList() }
        val glyphPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            // Any emoji becomes a flat silhouette in the pattern colour.
            colorFilter = PorterDuffColorFilter(ink, PorterDuff.Mode.SRC_IN)
            textAlign = Paint.Align.CENTER
        }

        val density = PatternSettings.density(c)
        val base = floatArrayOf(18f, 24f, 32f)[PatternSettings.size(c)]
        val random = PatternSettings.randomSize(c)
        val rnd = Random(PatternSettings.seed(c))
        // A loose grid with jitter, so icons scatter without clumping. Larger
        // icons need bigger cells, so fewer of them fit.
        val sizeScale = base / 24f
        val cells = (intArrayOf(5, 7, 9)[density] / sizeScale.coerceAtLeast(0.75f)).toInt().coerceIn(3, 12)
        val gap = floatArrayOf(0.5f, 0.35f, 0.2f)[density]
        val cell = tilePx / cells.toFloat()
        for (row in 0 until cells) for (col in 0 until cells) {
            if (rnd.nextFloat() < gap) continue // gaps keep it airy
            val icon = icons[rnd.nextInt(icons.size)]
            // Random: 0.55× – 1.6× of the chosen size; off: all the same (light jitter only).
            val f = if (random) 0.55f + rnd.nextFloat() * 1.05f else 0.92f + rnd.nextFloat() * 0.16f
            val size = (base * f * d).coerceAtMost(cell * 0.9f)
            val cx = col * cell + cell / 2 + (rnd.nextFloat() - 0.5f) * (cell - size) * 0.8f
            val cy = row * cell + cell / 2 + (rnd.nextFloat() - 0.5f) * (cell - size) * 0.8f
            val angle = rnd.nextFloat() * 50f - 25f
            // Tiles repeat: an icon crossing an edge is drawn again one tile over, so the seam doesn't cut it.
            val t = tilePx.toFloat()
            val dxs = listOf(0f, if (cx - size < 0) t else if (cx + size > t) -t else 0f).distinct()
            val dys = listOf(0f, if (cy - size < 0) t else if (cy + size > t) -t else 0f).distinct()
            for (dx in dxs) for (dy in dys) drawIcon(canvas, c, icon, cx + dx, cy + dy, size, angle, ink, glyphPaint)
        }
        tile = bmp
        paint.shader = BitmapShader(bmp, Shader.TileMode.REPEAT, Shader.TileMode.REPEAT).apply {
            shift.setTranslate(offsetX, offsetY)
            setLocalMatrix(shift)
        }
        invalidate()
    }

    private fun drawIcon(canvas: Canvas, c: Context, icon: Any, x: Float, y: Float, size: Float, angle: Float, ink: Int, glyph: Paint) {
        canvas.save()
        canvas.rotate(angle, x, y)
        when (icon) {
            is Int -> c.getDrawable(icon)?.mutate()?.let { dr ->
                dr.setTint(ink)
                dr.setBounds((x - size / 2).toInt(), (y - size / 2).toInt(), (x + size / 2).toInt(), (y + size / 2).toInt())
                dr.draw(canvas)
            }
            is String -> {
                glyph.textSize = size
                val fm = glyph.fontMetrics // centre the glyph box on y
                canvas.drawText(icon, x, y - (fm.ascent + fm.descent) / 2, glyph)
            }
        }
        canvas.restore()
    }

    override fun onDraw(canvas: Canvas) {
        if (paint.shader != null) canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), paint)
    }

    fun release() {
        animating = false
        tile?.recycle()
        tile = null
        paint.shader = null
    }

    private companion object {
        const val MIN_FRAME_MS = 25L
        const val MAX_STEP_PX = 5f
        const val FRAME_MS = 66L
    }
}
