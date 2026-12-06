package com.drivedeck.launcher.ui

import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.Shader
import android.graphics.drawable.Drawable
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sign
import kotlin.math.sin

/**
 * A bitmap (album cover) drawn in a squircle: a superellipse |x|^n + |y|^n = 1,
 * the smooth "continuous corner" rounded square. The shape depends only on the
 * view's size, never on the image's resolution, so every cover looks the same.
 * Centre-cropped, anti-aliased.
 */
class SquircleDrawable(private val bitmap: Bitmap) : Drawable() {

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
        shader = BitmapShader(bitmap, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
    }
    private val path = Path()
    private val matrix = Matrix()

    override fun onBoundsChange(b: Rect) {
        // Centre-crop the bitmap to fill the bounds.
        val scale = maxOf(b.width() / bitmap.width.toFloat(), b.height() / bitmap.height.toFloat())
        matrix.setScale(scale, scale)
        matrix.postTranslate(
            b.left + (b.width() - bitmap.width * scale) / 2f,
            b.top + (b.height() - bitmap.height * scale) / 2f,
        )
        paint.shader.setLocalMatrix(matrix)
        // Superellipse outline, n = 5 (close to the iOS icon shape).
        path.reset()
        val cx = b.exactCenterX()
        val cy = b.exactCenterY()
        val rx = b.width() / 2f
        val ry = b.height() / 2f
        val steps = 96
        for (i in 0..steps) {
            val t = 2 * Math.PI * i / steps
            val c = cos(t)
            val s = sin(t)
            val x = cx + rx * (sign(c) * abs(c).pow(2.0 / N)).toFloat()
            val y = cy + ry * (sign(s) * abs(s).pow(2.0 / N)).toFloat()
            if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }
        path.close()
    }

    override fun draw(canvas: Canvas) = canvas.drawPath(path, paint)
    override fun setAlpha(alpha: Int) { paint.alpha = alpha }
    override fun setColorFilter(colorFilter: ColorFilter?) { paint.colorFilter = colorFilter }
    @Deprecated("Deprecated in Java")
    override fun getOpacity() = PixelFormat.TRANSLUCENT
    override fun getIntrinsicWidth() = -1
    override fun getIntrinsicHeight() = -1

    private companion object {
        const val N = 5.0
    }
}
