package com.drivedeck.plugin.visualizer

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.os.SystemClock
import android.view.View
import com.drivedeck.plugin.api.PluginHost
import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Draws one visualizer style from [AudioCapture]'s data. Redraws itself at up
 * to 30 fps while [running]; no allocations per frame.
 */
internal class VisualizerView(context: Context, private val host: PluginHost) : View(context) {

    var style = 0
        set(value) { field = value; peaks.fill(0f); invalidate() }
    var params = VizSettings.defaults(0)
        set(value) { field = value; invalidate() }

    /** Message drawn instead of the visualizer (no permission, unavailable…). */
    var message: String? = null
        set(value) { field = value; invalidate() }

    var running = false
        set(value) {
            if (field == value) return
            field = value
            if (value) invalidate()
        }

    private val dp = resources.displayMetrics.density
    private val levels = FloatArray(VizSettings.MAX_DENSITY)
    private val peaks = FloatArray(VizSettings.MAX_DENSITY)
    private val colors = IntArray(VizSettings.MAX_DENSITY)
    private val waveSmooth = FloatArray(AudioCapture.WAVE)
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER }
    private val rect = RectF()
    private val path = Path()
    private var frame = 0L
    private var energy = 0f

    // Gradient shader cache (Mountain fill / Wave line), rebuilt only when inputs change.
    private val shaders = arrayOfNulls<Shader>(2) // [0] across, [1] vertical fade
    private val shaderKeys = LongArray(2)

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0 || h <= 0) return
        message?.let {
            text.color = host.textSecondaryColor()
            text.textSize = 16 * dp * resources.configuration.fontScale
            canvas.drawText(it, w / 2, h / 2, text)
            return
        }
        frame++
        val n = bandCount()
        update(n)
        fillColors(n)
        when (style) { // stable style ids (see VizSettings.STYLES)
            1 -> bars(canvas, w, h, n, mirror = true)
            2 -> wave(canvas, w, h)
            3 -> radial(canvas, w, h, n)
            5 -> led(canvas, w, h, n)
            6 -> mountain(canvas, w, h, n)
            7 -> dots(canvas, w, h, n)
            8 -> blob(canvas, w, h, n)
            9 -> ribbons(canvas, w, h)
            10 -> waterfall(canvas, w, h, n)
            11 -> halo(canvas, w, h)
            18 -> trace(canvas, w, h)
            19 -> kaleido(canvas, w, h)
            20 -> cave(canvas, w, h, n)
            21 -> space(canvas, w, h, n)
            else -> bars(canvas, w, h, n, mirror = false)
        }
        if (running) postInvalidateDelayed(FRAME_MS)
    }

    // ------------------------------------------------------------------ data

    private fun bandCount(): Int = when (style) {
        5 -> min(params.density, 32)  // LED columns
        10 -> min(params.density, 48) // waterfall columns
        7 -> min(params.density, 40)  // dot columns
        else -> params.density
    }.coerceIn(VizSettings.MIN_DENSITY, VizSettings.MAX_DENSITY)

    /** Resample 64 bands → n, apply sensitivity and attack/decay smoothing. */
    private fun update(n: Int) {
        val live = AudioCapture.status == AudioCapture.Status.OK &&
            SystemClock.uptimeMillis() - AudioCapture.lastDataAt < 400
        val sens = params.sensitivity / 100f
        val smooth = params.smoothness / 100f
        val up = 0.85f - 0.6f * smooth
        val down = (0.4f - 0.36f * smooth).coerceAtLeast(0.03f)
        val src = AudioCapture.bands
        var sum = 0f
        for (i in 0 until n) {
            var target = 0f
            if (live) {
                val a = i * AudioCapture.BANDS / n
                val b = max(a + 1, (i + 1) * AudioCapture.BANDS / n)
                for (k in a until b) if (src[k] > target) target = src[k]
                target = (target * sens).coerceIn(0f, 1f)
            }
            val cur = levels[i]
            levels[i] = cur + (target - cur) * (if (target > cur) up else down)
            peaks[i] = if (levels[i] > peaks[i]) levels[i] else (peaks[i] - 0.012f).coerceAtLeast(0f)
            sum += levels[i]
        }
        energy = sum / n
        pushHistory(n)
        val wsrc = AudioCapture.wave
        val k = 0.25f + 0.6f * (1f - smooth)
        for (i in waveSmooth.indices) {
            val t = if (live) wsrc[i] * sens else 0f
            waveSmooth[i] += (t - waveSmooth[i]) * k
        }
    }

    private fun fillColors(n: Int) {
        for (i in 0 until n) colors[i] = colorAt(if (n > 1) i / (n - 1f) else 0f)
    }

    private fun colorAt(t: Float): Int = when (params.color) {
        0 -> host.accentColor()
        1 -> host.textPrimaryColor()
        2 -> Color.HSVToColor(hsv.also { it[0] = 330f * t; it[1] = 0.75f; it[2] = 1f })
        3 -> gradient(t, 0xFFFFB347.toInt(), 0xFFFF5E62.toInt(), 0xFFB44CFF.toInt())
        4 -> gradient(t, 0xFF00E5FF.toInt(), 0xFF2979FF.toInt(), 0xFF7C4DFF.toInt())
        else -> gradient(t, 0xFF39FF14.toInt(), 0xFF00E5FF.toInt(), 0xFFFF2BD6.toInt())
    }

    private val hsv = FloatArray(3)

    private fun gradient(t: Float, a: Int, b: Int, c: Int): Int =
        if (t < 0.5f) blend(a, b, t * 2f) else blend(b, c, (t - 0.5f) * 2f)

    private fun blend(a: Int, b: Int, f: Float): Int {
        val g = 1f - f
        return Color.argb(
            255,
            (Color.red(a) * g + Color.red(b) * f).toInt(),
            (Color.green(a) * g + Color.green(b) * f).toInt(),
            (Color.blue(a) * g + Color.blue(b) * f).toInt(),
        )
    }

    private fun withAlpha(c: Int, a: Float) = (c and 0x00FFFFFF) or ((a.coerceIn(0f, 1f) * 255).toInt() shl 24)

    private val thick: Float get() = params.thickness * dp

    // ------------------------------------------------------------------ styles

    private fun bars(c: Canvas, w: Float, h: Float, n: Int, mirror: Boolean) {
        val slot = w / n
        val bw = (slot * (0.22f + params.thickness * 0.065f)).coerceAtMost(slot * 0.9f)
        val r = bw / 2
        val minH = bw
        for (i in 0 until n) {
            paint.color = colors[i]
            val x = i * slot + (slot - bw) / 2
            if (mirror) {
                val half = max(minH / 2, levels[i] * h * 0.46f)
                rect.set(x, h / 2 - half, x + bw, h / 2 + half)
            } else {
                val bh = max(minH, levels[i] * h * 0.92f)
                rect.set(x, h - bh, x + bw, h)
            }
            c.drawRoundRect(rect, r, r, paint)
        }
    }

    private fun wave(c: Canvas, w: Float, h: Float) {
        val pts = (params.density * 4).coerceIn(32, AudioCapture.WAVE)
        val amp = h * 0.42f
        path.reset()
        for (p in 0 until pts) {
            val x = w * p / (pts - 1)
            val s = waveSmooth[p * (AudioCapture.WAVE - 1) / (pts - 1)].coerceIn(-1f, 1f)
            // Pinch the ends so the line always meets the edges at the centre.
            val env = sin(PI * p / (pts - 1)).toFloat()
            val y = h / 2 + s * amp * env
            if (p == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }
        useGradient(stroke, w, 0f, false)
        stroke.strokeWidth = thick * 3f
        stroke.alpha = 60
        c.drawPath(path, stroke)
        stroke.strokeWidth = thick
        stroke.alpha = 255
        c.drawPath(path, stroke)
        stroke.shader = null
    }

    private fun radial(c: Canvas, w: Float, h: Float, n: Int) {
        val cx = w / 2
        val cy = h / 2
        val m = min(w, h)
        val r0 = m * 0.2f * (1f + energy * 0.15f)
        stroke.strokeWidth = (thick * 0.8f).coerceAtLeast(dp)
        val spin = frame * 0.15f
        for (i in 0 until n) {
            // Mirror the spectrum left/right so the ring is symmetric.
            for (side in 0..1) {
                val a = Math.toRadians((if (side == 0) 1 else -1) * (i + 0.5) / n * 180.0 - 90 + spin).toFloat()
                val len = levels[i] * m * 0.28f + 2 * dp
                val ca = cos(a)
                val sa = sin(a)
                stroke.color = colors[i]
                c.drawLine(cx + ca * r0, cy + sa * r0, cx + ca * (r0 + len), cy + sa * (r0 + len), stroke)
            }
        }
        stroke.color = withAlpha(colors[0], 0.35f)
        stroke.strokeWidth = dp * 1.5f
        c.drawCircle(cx, cy, r0 - 6 * dp, stroke)
    }

    private fun led(c: Canvas, w: Float, h: Float, n: Int) {
        val rows = (h / (10 * dp)).toInt().coerceIn(8, 24)
        val slot = w / n
        val gap = (slot * (0.32f - params.thickness * 0.025f)).coerceAtLeast(dp)
        val rowH = h / rows
        val rgap = rowH * 0.28f
        for (i in 0 until n) {
            val lit = (levels[i] * rows).roundToInt()
            val peakRow = (peaks[i] * rows).roundToInt().coerceAtMost(rows - 1)
            val x0 = i * slot + gap / 2
            val x1 = (i + 1) * slot - gap / 2
            for (r in 0 until rows) {
                val on = r < lit
                val isPeak = r == peakRow && peakRow > 0
                // Colour runs up the column (green → … → red feel with gradient schemes).
                val col = colorAt(r / (rows - 1f))
                paint.color = when {
                    on || isPeak -> col
                    else -> withAlpha(col, 0.08f)
                }
                val y1 = h - r * rowH
                rect.set(x0, y1 - rowH + rgap, x1, y1)
                c.drawRoundRect(rect, dp * 1.5f, dp * 1.5f, paint)
            }
        }
    }

    private fun mountain(c: Canvas, w: Float, h: Float, n: Int) {
        path.reset()
        path.moveTo(0f, h)
        var px = 0f
        var py = h - levels[0] * h * 0.88f
        path.lineTo(px, py)
        for (i in 1 until n) {
            val x = w * i / (n - 1)
            val y = h - levels[i] * h * 0.88f
            path.quadTo(px, py, (px + x) / 2, (py + y) / 2)
            px = x
            py = y
        }
        path.lineTo(w, py)
        path.lineTo(w, h)
        path.close()
        useGradient(paint, w, h, true)
        c.drawPath(path, paint)
        paint.shader = null
        stroke.shader = null
        stroke.strokeWidth = thick
        useGradient(stroke, w, 0f, false)
        // Outline only along the top edge.
        path.reset()
        px = 0f
        py = h - levels[0] * h * 0.88f
        path.moveTo(px, py)
        for (i in 1 until n) {
            val x = w * i / (n - 1)
            val y = h - levels[i] * h * 0.88f
            path.quadTo(px, py, (px + x) / 2, (py + y) / 2)
            px = x
            py = y
        }
        path.lineTo(w, py)
        c.drawPath(path, stroke)
        stroke.shader = null
    }

    private fun dots(c: Canvas, w: Float, h: Float, n: Int) {
        val slot = w / n
        val rows = (h / slot).toInt().coerceIn(6, 18)
        val rowH = h / rows
        val radius = min(slot, rowH) * (0.16f + params.thickness * 0.03f)
        for (i in 0 until n) {
            val lit = levels[i] * rows
            val cx = i * slot + slot / 2
            for (r in 0 until rows) {
                val cy = h - r * rowH - rowH / 2
                val f = (lit - r).coerceIn(0f, 1f) // partial top dot fades in
                paint.color = withAlpha(colors[i], 0.07f + 0.93f * f)
                c.drawCircle(cx, cy, radius * (0.6f + 0.4f * f), paint)
            }
        }
    }

    private fun blob(c: Canvas, w: Float, h: Float, n: Int) {
        val cx = w / 2
        val cy = h / 2
        val m = min(w, h) / 2
        val r0 = m * 0.45f
        val spin = frame * 0.006f
        val pts = n * 2
        path.reset()
        var fx = 0f
        var fy = 0f
        var px = 0f
        var py = 0f
        for (p in 0..pts) {
            val idx = p % pts
            // Mirror the spectrum around the circle so the shape closes smoothly.
            val band = if (idx < n) idx else pts - 1 - idx
            val r = r0 * (0.8f + 0.85f * levels[band])
            val a = (2 * PI * idx / pts).toFloat() + spin
            val x = cx + cos(a) * r
            val y = cy + sin(a) * r
            when (p) {
                0 -> { fx = x; fy = y; path.moveTo((x + x) / 2, (y + y) / 2) }
                else -> path.quadTo(px, py, (px + x) / 2, (py + y) / 2)
            }
            px = x
            py = y
        }
        path.quadTo(px, py, (px + fx) / 2, (py + fy) / 2)
        path.close()
        paint.color = withAlpha(colors[n / 2], 0.22f + energy * 0.4f)
        c.drawPath(path, paint)
        stroke.strokeWidth = thick
        stroke.color = colors[0]
        useGradient(stroke, w, 0f, false)
        c.drawPath(path, stroke)
        stroke.shader = null
    }

    private fun ribbons(c: Canvas, w: Float, h: Float) {
        val n = bandCount()
        val third = max(1, n / 3)
        val segs = 80
        stroke.strokeWidth = thick
        for (k in 0 until 3) {
            var v = 0f
            for (i in k * third until min(n, (k + 1) * third)) v = max(v, levels[i])
            val amp = h * (0.06f + 0.36f * v)
            val freq = 1.5f + k * 0.9f
            val phase = frame * (0.06f + k * 0.025f) * (if (k == 1) -1 else 1)
            path.reset()
            for (s in 0..segs) {
                val t = s / segs.toFloat()
                val env = sin(PI * t).toFloat()
                val y = h / 2 + sin(2 * PI * freq * t + phase).toFloat() * amp * env
                if (s == 0) path.moveTo(0f, y) else path.lineTo(w * t, y)
            }
            stroke.color = withAlpha(colorAt(k / 2f), 0.55f + 0.45f * v)
            c.drawPath(path, stroke)
        }
    }

    /**
     * Gradient across the view for multi-colour schemes; solid colour for
     * Accent/Theme. [vertical] fades the fill from colour to transparent.
     */
    private fun useGradient(p: Paint, w: Float, h: Float, vertical: Boolean) {
        val solid = params.color <= 1
        if (solid && !vertical) {
            p.shader = null
            p.color = colorAt(0f)
            return
        }
        val c0 = colorAt(0f)
        val c1 = colorAt(0.5f)
        val c2 = colorAt(1f)
        val slot = if (vertical) 1 else 0
        val key = (c0.toLong() * 31 + c1) * 31 + c2 + w.toLong() * 7 + h.toLong() * 13
        if (shaders[slot] == null || key != shaderKeys[slot]) {
            shaderKeys[slot] = key
            shaders[slot] = if (vertical) {
                LinearGradient(0f, 0f, 0f, h, intArrayOf(withAlpha(c1, 0.55f), withAlpha(c1, 0.04f)), null, Shader.TileMode.CLAMP)
            } else {
                LinearGradient(0f, 0f, w, 0f, intArrayOf(c0, c1, c2), null, Shader.TileMode.CLAMP)
            }
        }
        p.color = Color.WHITE
        p.shader = shaders[slot]
    }


    // ------------------------------------------------------------------ history (Waterfall, Trace, beats)

    private val fall = Array(FALL_ROWS) { FloatArray(VizSettings.MAX_DENSITY) }
    private var fallHead = 0
    private val traceHist = FloatArray(TRACE)
    private var traceHead = 0
    private var bassAvg = 0f
    private var beat = false
    private var lastBeat = 0L

    private fun pushHistory(n: Int) {
        // Bass energy + simple beat detection (bass well above its recent average).
        val bn = max(1, n / 8)
        var bass = 0f
        for (i in 0 until bn) bass += levels[i]
        bass /= bn
        beat = bass > 0.35f && bass > bassAvg * 1.3f && frame - lastBeat > 6
        if (beat) lastBeat = frame
        bassAvg = bassAvg * 0.94f + bass * 0.06f
        traceHead = (traceHead + 1) % TRACE
        traceHist[traceHead] = (bass * 0.6f + energy * 0.6f).coerceAtMost(1f)
        if (frame % 2 == 0L) {
            if (style == 10) {
                fallHead = (fallHead + 1) % FALL_ROWS
                System.arraycopy(levels, 0, fall[fallHead], 0, n)
            }
        }
    }

    private fun waterfall(c: Canvas, w: Float, h: Float, n: Int) {
        // Newest spectrum at the top, older rows scroll down and fade.
        val cw = w / n
        val ch = h / FALL_ROWS
        val gap = (cw * (0.3f - params.thickness * 0.025f)).coerceAtLeast(0f)
        for (r in 0 until FALL_ROWS) {
            val row = fall[(fallHead - r + FALL_ROWS) % FALL_ROWS]
            val fade = 1f - r / FALL_ROWS.toFloat()
            val y = r * ch
            for (i in 0 until n) {
                val v = row[i]
                if (v < 0.05f) continue
                paint.color = withAlpha(colors[i], v * fade)
                rect.set(i * cw + gap / 2, y, (i + 1) * cw - gap / 2, y + ch * 0.86f)
                c.drawRect(rect, paint)
            }
        }
    }

    private fun halo(c: Canvas, w: Float, h: Float) {
        val cx = w / 2
        val cy = h / 2
        val m = min(w, h) / 2
        val r0 = m * (0.55f + energy * 0.08f)
        val pts = (params.density * 4).coerceIn(48, AudioCapture.WAVE)
        path.reset()
        for (p in 0 until pts) {
            val a = (2 * PI * p / pts).toFloat() - (PI / 2).toFloat()
            // Blend the ends so the ring closes without a jump.
            val s0 = waveSmooth[p * (AudioCapture.WAVE - 1) / pts]
            val blendIn = min(1f, p / (pts * 0.08f))
            val s = s0 * blendIn + waveSmooth[0] * (1 - blendIn)
            val r = r0 + s.coerceIn(-1f, 1f) * m * 0.3f
            val x = cx + cos(a) * r
            val y = cy + sin(a) * r
            if (p == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }
        path.close()
        paint.color = withAlpha(colorAt(0.5f), 0.08f + energy * 0.25f)
        c.drawCircle(cx, cy, r0 * 0.9f, paint)
        useGradient(stroke, w, 0f, false)
        stroke.strokeWidth = thick * 3f
        stroke.alpha = 50
        c.drawPath(path, stroke)
        stroke.strokeWidth = thick
        stroke.alpha = 255
        c.drawPath(path, stroke)
        stroke.shader = null
    }

    // ------------------------------------------------------------------ Cave: endless flight down a rocky ASCII tunnel

    private val rnd = java.util.Random()
    private val mono = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Typeface.MONOSPACE }
    private var caveGrid = ByteArray(0)
    private var caveRow = CharArray(0)
    private var caveCam = 0f
    private var caveSpeed = 0.03f

    // The tunnel winds: where its far end sits drifts smoothly over time.
    private fun caveX(z: Float) = sin(z * 0.23f) * 0.55f + sin(z * 0.071f + 1f) * 0.45f
    private fun caveY(z: Float) = sin(z * 0.17f + 2f) * 0.6f + cos(z * 0.053f) * 0.4f

    private fun hash(x: Int, y: Int): Float {
        var h = x * 374761393 + y * 668265263
        h = (h xor (h ushr 13)) * 1274126177
        return ((h xor (h ushr 16)) and 0xFFFF) / 65535f
    }

    /** Smooth value noise; x wraps every [wrap] cells so the tunnel has no seam. */
    private fun noise(x: Float, y: Float, wrap: Int): Float {
        val xf = floor(x)
        val yf = floor(y)
        val xi = ((xf.toInt() % wrap) + wrap) % wrap
        val x1 = (xi + 1) % wrap
        val yi = yf.toInt()
        val fx = x - xf
        val fy = y - yf
        val sx = fx * fx * (3 - 2 * fx)
        val sy = fy * fy * (3 - 2 * fy)
        val top = hash(xi, yi) + (hash(x1, yi) - hash(xi, yi)) * sx
        val bot = hash(xi, yi + 1) + (hash(x1, yi + 1) - hash(xi, yi + 1)) * sx
        return top + (bot - top) * sy
    }

    private fun cave(c: Canvas, w: Float, h: Float, n: Int) {
        // Cruise when quiet, rush with the music, surge on beats.
        val target = 0.03f + energy * 0.12f + (if (beat) 0.1f else 0f)
        caveSpeed += (target - caveSpeed) * 0.07f
        caveCam += caveSpeed

        // Character cell: Density makes the glyphs smaller.
        mono.textSize = (24f - params.density / 4f).coerceAtLeast(7f) * dp / 0.6f
        val cell = mono.measureText("@")
        val rowH = mono.textSize * 1.02f
        val cols = (w / cell).toInt() + 1
        val rows = (h / rowH).toInt() + 1
        if (caveGrid.size < cols * rows) caveGrid = ByteArray(cols * rows)
        if (caveRow.size < cols) caveRow = CharArray(cols)

        val ccx = w / 2 + caveX(caveCam * 0.35f) * w * 0.14f
        val ccy = h / 2 + caveY(caveCam * 0.35f) * h * 0.14f
        val m = min(w, h) * 0.5f
        val twist = caveCam * 0.04f
        val half = n / 2f
        val top = RAMP.size - 1
        for (r in 0 until rows) {
            val py = (r * rowH + rowH / 2 - ccy) / m
            for (col in 0 until cols) {
                val px = (col * cell + cell / 2 - ccx) / m
                val d = sqrt(px * px + py * py).coerceAtLeast(0.001f)
                val a = atan2(py, px) / (2 * PI.toFloat()) + 0.5f // 0..1 round the wall
                val u = a * 16f
                // Rocky cross-section that changes as we fly: bulges and pinches.
                val bulge = noise(u * 0.5f + twist, (CAVE_K / d + caveCam) * 0.45f, 8)
                val depth = CAVE_K / (d * (0.72f + 0.56f * bulge))
                var level = 0
                if (depth < CAVE_FAR) {
                    val v = depth + caveCam
                    val rock = noise(u * 1.5f + twist * 3, v * 1.6f, 24) * 0.65f +
                        noise(u * 4f + twist * 8, v * 4.5f, 64) * 0.35f
                    val ribs = 0.5f + 0.5f * cos(v * 2.2f) // ledges sliding past
                    val fog = (1f - depth / CAVE_FAR).pow(1.3f) // walls bright, far end black
                    val fa = if (a < 0.5f) a * 2 else (1 - a) * 2 // mirror left/right
                    val lv = levels[(fa * half * 2).toInt().coerceIn(0, n - 1)]
                    val b = fog * (0.35f + 0.85f * rock * rock) * (0.8f + 0.2f * ribs) + lv * 0.4f * fog
                    level = (b * top).roundToInt().coerceIn(0, top)
                }
                caveGrid[r * cols + col] = level.toByte()
            }
        }
        // One pass per glyph so each brightness gets its own colour.
        for (lvl in 1..top) {
            val t = lvl / top.toFloat()
            mono.color = withAlpha(colorAt(1f - t), 0.3f + 0.7f * t)
            for (r in 0 until rows) {
                var any = false
                for (col in 0 until cols) {
                    val hit = caveGrid[r * cols + col].toInt() == lvl
                    caveRow[col] = if (hit) RAMP[lvl] else ' '
                    any = any || hit
                }
                if (any) c.drawText(caveRow, 0, cols, 0f, r * rowH + rowH * 0.8f, mono)
            }
        }
    }

    // ------------------------------------------------------------------ Deep Space: endless warp through stars

    private val starX = FloatArray(STARS)
    private val starY = FloatArray(STARS)
    private val starZ = FloatArray(STARS)
    private val starBand = IntArray(STARS)
    private var warp = 0.006f
    private var spin = 0f
    private var spaceInit = false

    private fun newStar(k: Int, z: Float) {
        var x: Float
        var y: Float
        do { // keep the very centre clear, or a star would just sit there
            x = rnd.nextFloat() * 2f - 1f
            y = rnd.nextFloat() * 2f - 1f
        } while (x * x + y * y < 0.004f)
        starX[k] = x
        starY[k] = y
        starZ[k] = z
        starBand[k] = rnd.nextInt(VizSettings.MAX_DENSITY)
    }

    private fun space(c: Canvas, w: Float, h: Float, n: Int) {
        val count = (params.density * 4).coerceIn(60, STARS)
        if (!spaceInit) {
            for (k in 0 until STARS) newStar(k, 0.05f + rnd.nextFloat() * 0.95f)
            spaceInit = true
        }
        val target = 0.004f + energy * 0.022f + (if (beat) 0.02f else 0f)
        warp += (target - warp) * 0.08f
        spin += 0.0012f + energy * 0.003f
        val cx = w / 2
        val cy = h / 2
        val scale = max(w, h) * 0.5f

        val cs = cos(spin)
        val sn = sin(spin)
        val tail = 1f + warp * 180f // streaks stretch as the warp speeds up
        for (k in 0 until count) {
            val z0 = starZ[k]
            val z = z0 - warp
            if (z <= 0.02f) { newStar(k, 1f); continue }
            starZ[k] = z
            val rx = starX[k] * cs - starY[k] * sn
            val ry = starX[k] * sn + starY[k] * cs
            val x = cx + rx / z * scale
            val y = cy + ry / z * scale
            if (x < -20 || x > w + 20 || y < -20 || y > h + 20) { newStar(k, 1f); continue }
            val zt = (z + warp * tail).coerceAtMost(1.2f)
            val tx = cx + rx / zt * scale
            val ty = cy + ry / zt * scale
            val band = starBand[k] % n
            val v = levels[band]
            val near = (1f - z).coerceIn(0f, 1f)
            stroke.color = withAlpha(blend(colors[band], Color.WHITE, 0.35f * (1f - v)), near * (0.45f + 0.55f * v) + 0.1f)
            stroke.strokeWidth = (thick * 0.3f * (0.6f + near * 2.2f) * (0.7f + v)).coerceAtLeast(dp * 0.8f)
            c.drawLine(tx, ty, x, y, stroke)
        }
    }

    private fun trace(c: Canvas, w: Float, h: Float) {
        // Heartbeat monitor: loudness history scrolls left, newest at the right.
        val pts = (params.density * 2).coerceIn(32, TRACE)
        path.reset()
        var lx = 0f
        var ly = 0f
        for (k in 0 until pts) {
            val e = traceHist[(traceHead - (pts - 1 - k) + TRACE) % TRACE]
            lx = w * 0.96f * k / (pts - 1)
            ly = h * 0.82f - e * h * 0.68f
            if (k == 0) path.moveTo(lx, ly) else path.lineTo(lx, ly)
        }
        stroke.color = withAlpha(colorAt(0.5f), 0.18f)
        stroke.strokeWidth = dp
        c.drawLine(0f, h * 0.82f, w, h * 0.82f, stroke)
        useGradient(stroke, w, 0f, false)
        stroke.strokeWidth = thick * 3f
        stroke.alpha = 45
        c.drawPath(path, stroke)
        stroke.strokeWidth = thick
        stroke.alpha = 255
        c.drawPath(path, stroke)
        stroke.shader = null
        paint.color = colorAt(1f)
        c.drawCircle(lx, ly, thick * 1.6f, paint)
    }

    private fun kaleido(c: Canvas, w: Float, h: Float) {
        // One waveform arm from the centre, mirrored into a rotating kaleidoscope.
        val cx = w / 2
        val cy = h / 2
        val len = min(w, h) / 2 * 0.95f
        val pts = 48
        path.reset()
        for (p in 0 until pts) {
            val t = p / (pts - 1f)
            val s = waveSmooth[p * (AudioCapture.WAVE - 1) / (pts - 1)].coerceIn(-1f, 1f)
            val y = s * len * 0.22f * sin(PI * t).toFloat()
            if (p == 0) path.moveTo(0f, 0f) else path.lineTo(t * len * (0.6f + energy * 0.4f), y)
        }
        val arms = (params.density / 8).coerceIn(3, 8) * 2
        stroke.strokeWidth = thick
        for (j in 0 until arms) {
            stroke.color = withAlpha(colorAt(j / (arms - 1f)), 0.85f)
            c.save()
            c.translate(cx, cy)
            c.rotate(360f / arms * j + frame * 0.25f)
            if (j % 2 == 1) c.scale(1f, -1f) // mirror every other arm
            c.drawPath(path, stroke)
            c.restore()
        }
    }

    private companion object {
        const val FRAME_MS = 33L
        const val FALL_ROWS = 28
        const val TRACE = 160
        const val CAVE_K = 0.32f   // tunnel radius → depth
        const val CAVE_FAR = 3.4f    // depth fading to black
        val RAMP = " .,:;-=+*#%@".toCharArray()
        const val STARS = 260
    }
}
