package com.drivedeck.launcher.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.os.SystemClock
import android.util.AttributeSet
import android.view.View
import androidx.core.content.ContextCompat
import androidx.core.graphics.ColorUtils
import com.drivedeck.launcher.R
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * The Drive panel hero: soft accent glow, thin 270° arc gauge with ticks,
 * huge tabular speed digits and the unit label.
 *
 * Speed arrives ~1×/s; the view eases from the old to the new value over
 * [ANIM_MS] and redraws at most 30×/s while doing so, then goes idle
 * (zero redraws while the value is steady). No allocations in onDraw.
 */
class SpeedGaugeView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : View(context, attrs) {

    private val density = resources.displayMetrics.density
    /** Upper limit for the digits; the full-screen gauge lifts it so they fill the arc. */
    var maxDigitsPx = resources.getDimension(R.dimen.text_speed)
        set(value) {
            field = value
            if (width > 0) onSizeChanged(width, height, width, height)
            invalidate()
        }
    private val colorPrimary: Int get() = Palette.color(R.color.text_primary)
    private val colorMuted: Int get() = Palette.color(R.color.text_muted)

    private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2f * density
        strokeCap = Paint.Cap.ROUND
        color = Palette.color(R.color.hairline)
    }
    private val valuePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 3f * density
        strokeCap = Paint.Cap.ROUND
    }
    private val tickPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        strokeWidth = 1f * density
        strokeCap = Paint.Cap.ROUND
        color = colorMuted
    }
    private val digitPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Fonts.semiBold(context)
        textAlign = Paint.Align.CENTER
        fontFeatureSettings = "tnum"
        color = colorPrimary
    }
    private val baseUnitPx = resources.getDimension(R.dimen.text_label)
    private val unitPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Fonts.semiBold(context)
        textAlign = Paint.Align.CENTER
        textSize = resources.getDimension(R.dimen.text_label)
        letterSpacing = 0.12f
        color = Palette.color(R.color.text_secondary)
    }

    private val arcRect = RectF()
    private var ticks = FloatArray(0)
    private var cx = 0f
    private var cy = 0f
    private var radius = 0f
    private var digitBaseline = 0f
    private var unitBaseline = 0f

    // Digits as chars → no String allocation per frame.
    private val digitChars = CharArray(3)
    private var digitCount = 0

    // Animation state
    private var fromKmh = 0f
    private var toKmh = 0f
    private var shownKmh = 0f
    private var animStart = 0L
    private var hasSpeed = false

    var maxValue = 180f
        set(value) {
            if (field == value) return
            field = value
            rebuildTicks()
            invalidate()
        }

    var unitLabel: String = context.getString(R.string.unit_kmh).uppercase()
        set(value) {
            val upper = value.uppercase()
            if (field == upper) return
            field = upper
            invalidate()
        }

    var accent: Int = Palette.color(R.color.accent_copper)
        set(value) {
            if (field == value) return
            field = value
            valuePaint.color = value
            rebuildGlow()
            invalidate()
        }

    /** Tunnel: last speed is held, drawn dimmed so it reads as "not live". */
    var held = false
        set(value) {
            if (field == value) return
            field = value
            invalidate()
        }

    init {
        valuePaint.color = accent
    }

    /** Speed in the display unit (km/h or mph), or null for "--". */
    fun setSpeed(value: Float?) {
        if (value == null) {
            if (!hasSpeed) return
            hasSpeed = false
            fromKmh = shownKmh
            toKmh = 0f
        } else {
            if (hasSpeed && value == toKmh) return
            fromKmh = if (hasSpeed) shownKmh else 0f
            toKmh = value
            hasSpeed = true
        }
        animStart = SystemClock.uptimeMillis()
        invalidate()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        val pad = 6f * density
        cx = w / 2f
        radius = min(w / 2f, h / 2f) - pad
        cy = h / 2f
        arcRect.set(cx - radius, cy - radius, cx + radius, cy + radius)

        // Digits: as big as allowed, but "188" must fit inside the arc.
        digitPaint.textSize = 100f
        val widthAt100 = digitPaint.measureText("188")
        val fitPx = radius * 1.45f / widthAt100 * 100f
        digitPaint.textSize = min(maxDigitsPx, fitPx)
        // Full-screen gauge: unit label grows with the digits (never below the normal label size).
        unitPaint.textSize = maxOf(baseUnitPx, digitPaint.textSize * 0.11f)
        val fm = digitPaint.fontMetrics
        val capHeight = -fm.ascent * 0.72f // Barlow cap height ≈ 0.72 em of ascent
        digitBaseline = cy + capHeight / 2f - 4f * density
        unitBaseline = digitBaseline + unitPaint.textSize * 2.2f

        rebuildTicks()
        rebuildGlow()
    }

    private fun rebuildTicks() {
        if (radius <= 0f) return
        val steps = (maxValue / 20f).toInt()
        ticks = FloatArray((steps + 1) * 4)
        val inner = radius - 9f * density
        val outer = radius - 5f * density
        for (i in 0..steps) {
            val angle = Math.toRadians((START_ANGLE + SWEEP * i / steps).toDouble())
            val c = cos(angle).toFloat()
            val s = sin(angle).toFloat()
            ticks[i * 4] = cx + c * inner
            ticks[i * 4 + 1] = cy + s * inner
            ticks[i * 4 + 2] = cx + c * outer
            ticks[i * 4 + 3] = cy + s * outer
        }
    }

    private fun rebuildGlow() {
        if (radius <= 0f) return
        glowPaint.shader = RadialGradient(
            cx, cy, radius * 1.15f,
            intArrayOf(
                ColorUtils.setAlphaComponent(accent, 64),
                ColorUtils.setAlphaComponent(accent, 22),
                ColorUtils.setAlphaComponent(accent, 0),
            ),
            floatArrayOf(0f, 0.55f, 1f),
            Shader.TileMode.CLAMP,
        )
    }

    override fun onDraw(canvas: Canvas) {
        // Theme colours can change at any time (time-based theme).
        trackPaint.color = Palette.color(R.color.hairline)
        unitPaint.color = Palette.color(R.color.text_secondary)
        val animating = advance()

        canvas.drawCircle(cx, cy, radius * 1.15f, glowPaint)
        canvas.drawArc(arcRect, START_ANGLE, SWEEP, false, trackPaint)
        canvas.drawLines(ticks, tickPaint)

        val fraction = (shownKmh / maxValue).coerceIn(0f, 1f)
        if (fraction > 0.002f) {
            valuePaint.alpha = if (held) 90 else 255
            canvas.drawArc(arcRect, START_ANGLE, SWEEP * fraction, false, valuePaint)
            valuePaint.alpha = 255
        }

        if (hasSpeed) {
            fillDigits(shownKmh.roundToInt())
            digitPaint.color = if (held) colorMuted else colorPrimary
            canvas.drawText(digitChars, 0, digitCount, cx, digitBaseline, digitPaint)
        } else {
            digitPaint.color = colorMuted
            canvas.drawText(NO_SPEED, 0, NO_SPEED.size, cx, digitBaseline, digitPaint)
        }
        canvas.drawText(unitLabel, cx, unitBaseline, unitPaint)

        if (animating) postInvalidateDelayed(FRAME_MS)
    }

    /** Updates [shownKmh]; returns true while still animating. */
    private fun advance(): Boolean {
        val t = ((SystemClock.uptimeMillis() - animStart) / ANIM_MS.toFloat()).coerceIn(0f, 1f)
        val eased = 1f - (1f - t) * (1f - t) * (1f - t) // ease-out cubic
        shownKmh = fromKmh + (toKmh - fromKmh) * eased
        return t < 1f
    }

    private fun fillDigits(value: Int) {
        var v = value.coerceIn(0, 999)
        digitCount = when {
            v >= 100 -> 3
            v >= 10 -> 2
            else -> 1
        }
        for (i in digitCount - 1 downTo 0) {
            digitChars[i] = '0' + (v % 10)
            v /= 10
        }
    }

    companion object {
        private const val START_ANGLE = 135f
        private const val SWEEP = 270f
        private const val ANIM_MS = 900L
        private const val FRAME_MS = 33L // 30 fps cap
        private val NO_SPEED = charArrayOf('\u2013', '\u2009', '\u2013') // en dash, thin space, en dash
    }
}
