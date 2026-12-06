package com.drivedeck.launcher.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import androidx.core.content.ContextCompat
import com.drivedeck.launcher.R

/**
 * Simple bar chart for trip distance (no chart library: keeps the APK small).
 * Bars without data are drawn as a short stub and can't be tapped; the
 * selected bar is drawn in the accent colour with its value above it.
 */
class BarChartView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : View(context, attrs) {

    private val density = resources.displayMetrics.density
    private val labelArea = 22f * density
    private val valueArea = 20f * density
    private val stubH = 3f * density

    private val barPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Palette.color(R.color.raised)
    }
    private val stubPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Palette.color(R.color.hairline)
    }
    private val selPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Palette.color(R.color.text_muted)
        textSize = 11f * density
        textAlign = Paint.Align.CENTER
        typeface = Fonts.semiBold(context)
    }
    private val valuePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Palette.color(R.color.text_primary)
        textSize = 12f * density
        textAlign = Paint.Align.CENTER
        typeface = Fonts.semiBold(context)
    }
    private val rect = RectF()

    private var values = FloatArray(0)
    private var labels: Array<String?> = emptyArray()
    private var valueText: (Float) -> String = { it.toString() }

    var selected = -1
        set(v) { field = v; invalidate() }

    var accent: Int = Palette.color(R.color.accent_copper)
        set(v) { field = v; invalidate() }

    /** Tap on a bar that has data. */
    var onBarTap: ((Int) -> Unit)? = null

    /**
     * @param labels one per bar; null = no label under that bar (keeps dense charts readable).
     * @param format text for the value shown above the selected bar.
     */
    fun setData(values: FloatArray, labels: Array<String?>, selected: Int, format: (Float) -> String) {
        this.values = values
        this.labels = labels
        this.selected = selected
        this.valueText = format
        contentDescription = null
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        // Theme colours can change at any time (time-based theme).
        barPaint.color = Palette.color(R.color.raised)
        stubPaint.color = Palette.color(R.color.hairline)
        labelPaint.color = Palette.color(R.color.text_muted)
        valuePaint.color = Palette.color(R.color.text_primary)
        val n = values.size
        if (n == 0) return
        val max = values.maxOrNull()?.takeIf { it > 0f } ?: 1f
        val slot = width.toFloat() / n
        val barW = (slot * 0.62f).coerceAtMost(36f * density)
        val bottom = height - labelArea
        val chartH = bottom - valueArea
        val r = (barW / 2f).coerceAtMost(6f * density)
        selPaint.color = accent
        var selX = -1f
        var selTop = 0f
        for (i in 0 until n) {
            val cx = slot * i + slot / 2f
            val v = values[i]
            if (v <= 0f) {
                rect.set(cx - barW / 2f, bottom - stubH, cx + barW / 2f, bottom)
                canvas.drawRoundRect(rect, stubH / 2, stubH / 2, stubPaint)
            } else {
                val h = (v / max * chartH).coerceAtLeast(stubH * 2)
                rect.set(cx - barW / 2f, bottom - h, cx + barW / 2f, bottom)
                canvas.drawRoundRect(rect, r, r, if (i == selected) selPaint else barPaint)
                if (i == selected) {
                    selX = cx
                    selTop = bottom - h
                }
            }
            labels.getOrNull(i)?.let {
                labelPaint.color = Palette.color(if (i == selected) R.color.text_primary else R.color.text_muted)
                canvas.drawText(it, cx, height - 6f * density, labelPaint)
            }
        }
        // Value above the selected bar, drawn last so neighbouring bars can't cover
        // it, and kept inside the view at the edges.
        if (selX >= 0f) {
            val text = valueText(values[selected])
            val half = valuePaint.measureText(text) / 2f
            val x = selX.coerceIn(half, width - half)
            val y = (selTop - 6f * density).coerceAtLeast(valuePaint.textSize)
            canvas.drawText(text, x, y, valuePaint)
        }
    }

    private val touchSlop = android.view.ViewConfiguration.get(context).scaledTouchSlop
    private var downX = 0f
    private var downY = 0f
    private var moved = false

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (values.isEmpty()) return false
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = event.x
                downY = event.y
                moved = false
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                // A drag is a scroll of the page, never a tap on a bar.
                if (Math.abs(event.y - downY) > touchSlop || Math.abs(event.x - downX) > touchSlop) moved = true
                return true
            }
            MotionEvent.ACTION_CANCEL -> {
                moved = true
                return true
            }
            MotionEvent.ACTION_UP -> {
                if (moved) return true
                val i = (event.x / (width.toFloat() / values.size)).toInt().coerceIn(0, values.size - 1)
                if (values[i] > 0f) {
                    performClick()
                    onBarTap?.invoke(i)
                }
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    override fun performClick(): Boolean = super.performClick()
}
