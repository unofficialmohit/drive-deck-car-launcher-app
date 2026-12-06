package com.drivedeck.launcher.ui

import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.drawable.Drawable

/** Round theme swatch: left half [left], right half [right], hairline ring. */
class SwatchDrawable(private val left: Int, private val right: Int, density: Float) : Drawable() {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.5f * density
    }
    private val oval = RectF()

    override fun draw(canvas: Canvas) {
        val b = bounds
        val inset = ring.strokeWidth / 2f
        oval.set(b.left + inset, b.top + inset, b.right - inset, b.bottom - inset)
        paint.color = left
        canvas.drawArc(oval, 90f, 180f, true, paint)
        paint.color = right
        canvas.drawArc(oval, 270f, 180f, true, paint)
        ring.color = Palette.current.hairline
        canvas.drawOval(oval, ring)
    }

    override fun setAlpha(alpha: Int) = Unit
    override fun setColorFilter(colorFilter: ColorFilter?) = Unit
    @Deprecated("Deprecated in Java")
    override fun getOpacity() = PixelFormat.TRANSLUCENT
}
