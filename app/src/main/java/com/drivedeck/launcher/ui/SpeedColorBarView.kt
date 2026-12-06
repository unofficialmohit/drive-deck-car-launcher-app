package com.drivedeck.launcher.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.util.AttributeSet
import android.view.View
import androidx.core.content.ContextCompat
import com.drivedeck.launcher.R
import com.drivedeck.launcher.accent.AccentEngine

/**
 * Live preview of the speed colour bands: a thin bar with the same blend
 * zones the accent engine uses, plus the threshold values underneath.
 */
class SpeedColorBarView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : View(context, attrs) {

    private val density = resources.displayMetrics.density
    private val barH = 8f * density

    private val palette = intArrayOf(
        Palette.color(R.color.speed_jade),
        Palette.color(R.color.speed_glacier),
        Palette.color(R.color.speed_ember),
        Palette.color(R.color.speed_signal),
    )
    private val copper: Int get() = Palette.color(R.color.accent_copper)

    private val barPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Fonts.semiBold(context)
        textSize = resources.getDimension(R.dimen.text_label)
        letterSpacing = 0.08f
        textAlign = Paint.Align.CENTER
        fontFeatureSettings = "tnum"
        color = Palette.color(R.color.text_muted)
    }
    private val bar = RectF()

    private var t = intArrayOf(30, 60, 90)
    private var labels = arrayOf("30", "60", "90")
    private var enabledColors = true

    fun set(t1: Int, t2: Int, t3: Int, enabled: Boolean, mph: Boolean) {
        t = intArrayOf(t1, t2, t3)
        labels = Array(3) { com.drivedeck.launcher.settings.Units.display(t[it], mph).toString() }
        enabledColors = enabled
        rebuild()
        invalidate()
    }

    private fun scaleMax(): Float = maxOf(150f, t[2] + 40f)

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val h = (barH + labelPaint.textSize * 2.4f).toInt()
        setMeasuredDimension(getDefaultSize(suggestedMinimumWidth, widthMeasureSpec), resolveSize(h, heightMeasureSpec))
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        bar.set(0f, 0f, w.toFloat(), barH)
        rebuild()
    }

    private fun rebuild() {
        if (width == 0) return
        if (!enabledColors) {
            barPaint.shader = null
            barPaint.color = copper
            return
        }
        val max = scaleMax()
        val b = AccentEngine.BLEND_KMH
        val stops = floatArrayOf(
            0f,
            (t[0] - b) / max, (t[0] + b) / max,
            (t[1] - b) / max, (t[1] + b) / max,
            (t[2] - b) / max, (t[2] + b) / max,
            1f,
        ).map { it.coerceIn(0f, 1f) }.toFloatArray()
        // Keep stops non-decreasing even with very close thresholds.
        for (i in 1 until stops.size) if (stops[i] < stops[i - 1]) stops[i] = stops[i - 1]
        val colors = intArrayOf(
            palette[0], palette[0], palette[1], palette[1], palette[2], palette[2], palette[3], palette[3],
        )
        barPaint.shader = LinearGradient(0f, 0f, width.toFloat(), 0f, colors, stops, Shader.TileMode.CLAMP)
    }

    override fun onDraw(canvas: Canvas) {
        // Theme colours can change at any time (time-based theme).
        labelPaint.color = Palette.color(R.color.text_muted)
        canvas.drawRoundRect(bar, barH / 2f, barH / 2f, barPaint)
        if (!enabledColors) return
        val max = scaleMax()
        val y = barH + labelPaint.textSize * 1.9f
        for (i in 0 until 3) {
            canvas.drawText(labels[i], width * (t[i] / max), y, labelPaint)
        }
    }
}
