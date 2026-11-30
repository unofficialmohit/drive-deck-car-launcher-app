package com.drivedeck.launcher.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import android.os.SystemClock
import android.util.AttributeSet
import android.view.View
import androidx.core.content.ContextCompat
import androidx.core.graphics.ColorUtils
import com.drivedeck.launcher.R

/**
 * Minimal "road strip": two perspective lane lines and centre dashes that
 * flow towards the driver, faster as speed rises.
 *
 * - Redraws at most 30×/s, and only while moving (> 0 km/h).
 * - Stops automatically when hidden (no onDraw → no next frame).
 * - [roadEnabled] = false hides the animation entirely (settings, phase 3).
 */
class RoadStripView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : View(context, attrs) {

    private val density = resources.displayMetrics.density

    private val edgePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.5f * density
        strokeCap = Paint.Cap.ROUND
    }
    private val dashPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        strokeCap = Paint.Cap.BUTT
    }

    private var vanishX = 0f
    private var leftNear = 0f
    private var leftFar = 0f
    private var rightNear = 0f
    private var rightFar = 0f

    private var phase = 0f
    private var lastFrame = 0L
    private var speedKmh = 0f

    var accent: Int = ContextCompat.getColor(context, R.color.accent_copper)
        set(value) {
            if (field == value) return
            field = value
            invalidate()
        }

    var roadEnabled: Boolean = true
        set(value) {
            if (field == value) return
            field = value
            visibility = if (value) VISIBLE else INVISIBLE
        }

    fun setSpeed(kmh: Float?) {
        val v = kmh ?: 0f
        val wasStill = speedKmh < MIN_MOVING_KMH
        speedKmh = v
        if (wasStill && v >= MIN_MOVING_KMH) {
            lastFrame = 0L
            invalidate() // restart the frame loop
        }
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        vanishX = w / 2f
        leftNear = w * 0.08f
        rightNear = w * 0.92f
        leftFar = w * 0.40f
        rightFar = w * 0.60f
        val line = ContextCompat.getColor(context, R.color.text_muted)
        edgePaint.shader = LinearGradient(
            0f, 0f, 0f, h.toFloat(),
            ColorUtils.setAlphaComponent(line, 0),
            ColorUtils.setAlphaComponent(line, 220),
            Shader.TileMode.CLAMP,
        )
    }

    override fun onDraw(canvas: Canvas) {
        if (!roadEnabled) return
        val h = height.toFloat()

        canvas.drawLine(leftNear, h, leftFar, 0f, edgePaint)
        canvas.drawLine(rightNear, h, rightFar, 0f, edgePaint)

        val moving = speedKmh >= MIN_MOVING_KMH
        if (moving) {
            val now = SystemClock.uptimeMillis()
            val dt = if (lastFrame == 0L) 0f else ((now - lastFrame) / 1000f).coerceAtMost(0.1f)
            lastFrame = now
            // ~1 dash cycle per second at 100 km/h.
            phase = (phase + dt * speedKmh / 100f) % 1f
        } else {
            lastFrame = 0L
        }

        // Centre dashes: s = 0 far (top) … 1 near (bottom); y = s² gives perspective.
        for (i in 0 until DASHES) {
            val s0 = ((i.toFloat() / DASHES) + phase) % 1f
            val s1 = (s0 + DASH_LENGTH).coerceAtMost(1f)
            val y0 = s0 * s0 * h
            val y1 = s1 * s1 * h
            dashPaint.strokeWidth = (1f + 3f * s0) * density
            dashPaint.color = ColorUtils.setAlphaComponent(accent, (40 + 200 * s0).toInt())
            canvas.drawLine(vanishX, y0, vanishX, y1, dashPaint)
        }

        if (moving) postInvalidateDelayed(FRAME_MS)
    }

    companion object {
        private const val DASHES = 5
        private const val DASH_LENGTH = 0.09f
        private const val FRAME_MS = 33L // 30 fps cap
        private const val MIN_MOVING_KMH = 0.5f
    }
}
