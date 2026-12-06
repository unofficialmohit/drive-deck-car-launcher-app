package com.drivedeck.launcher.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.util.AttributeSet
import android.view.View
import androidx.core.content.ContextCompat
import com.drivedeck.launcher.R

/** Thin download progress line: hairline track + accent fill. */
class ProgressLineView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : View(context, attrs) {

    private val density = resources.displayMetrics.density
    private val track = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        strokeWidth = 2f * density
        strokeCap = Paint.Cap.ROUND
        color = Palette.color(R.color.hairline)
    }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        strokeWidth = 2f * density
        strokeCap = Paint.Cap.ROUND
        color = Palette.color(R.color.accent_copper)
    }

    var fraction = 0f
        set(v) {
            val c = v.coerceIn(0f, 1f)
            if (c == field) return
            field = c
            invalidate()
        }

    var accent: Int
        get() = fill.color
        set(v) {
            fill.color = v
            invalidate()
        }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        setMeasuredDimension(getDefaultSize(suggestedMinimumWidth, widthMeasureSpec), (8 * density).toInt())
    }

    override fun onDraw(canvas: Canvas) {
        // Theme colours can change at any time (time-based theme).
        track.color = Palette.color(R.color.hairline)
        val y = height / 2f
        val r = density
        canvas.drawLine(r, y, width - r, y, track)
        if (fraction > 0f) canvas.drawLine(r, y, r + (width - 2 * r) * fraction, y, fill)
    }
}
