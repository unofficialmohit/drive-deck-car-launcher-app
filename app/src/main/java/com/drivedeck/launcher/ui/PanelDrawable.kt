package com.drivedeck.launcher.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.drawable.Drawable
import androidx.core.content.ContextCompat
import androidx.core.graphics.ColorUtils
import com.drivedeck.launcher.R

/**
 * Background of the Drive panel, drawn entirely in code:
 * surface fill, 14dp corners, 1dp hairline, and the signature 2dp light
 * edge on the side facing the Stage, tinted with the current accent and
 * fading out towards both ends.
 */
class PanelDrawable(context: Context) : Drawable() {

    private val res = context.resources
    private val radius = res.getDimension(R.dimen.corner_panel)
    private val hairline = res.getDimension(R.dimen.hairline)
    private val edgeWidth = res.getDimension(R.dimen.accent_edge)

    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Palette.color(R.color.surface)
    }
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = hairline
        color = Palette.color(R.color.hairline)
    }
    private val edgePaint = Paint(Paint.ANTI_ALIAS_FLAG)

    private val shape = RectF()
    private val edge = RectF()
    private val gradientColors = IntArray(4)
    private val gradientStops = floatArrayOf(0f, 0.3f, 0.7f, 1f)

    var accent: Int = Palette.color(R.color.accent_copper)
        set(value) {
            if (field == value) return
            field = value
            rebuildEdgeShader()
            invalidateSelf()
        }

    override fun onBoundsChange(bounds: Rect) {
        shape.set(bounds)
        shape.inset(hairline / 2f, hairline / 2f)
        val inset = radius * 1.5f
        edge.set(
            bounds.right - hairline - edgeWidth,
            bounds.top + inset,
            bounds.right - hairline,
            bounds.bottom - inset,
        )
        rebuildEdgeShader()
    }

    /** Allocates only when accent or size changes — never inside draw(). */
    private fun rebuildEdgeShader() {
        if (edge.height() <= 0f) return
        gradientColors[0] = ColorUtils.setAlphaComponent(accent, 0)
        gradientColors[1] = accent
        gradientColors[2] = ColorUtils.setAlphaComponent(accent, 160)
        gradientColors[3] = ColorUtils.setAlphaComponent(accent, 0)
        edgePaint.shader = LinearGradient(
            0f, edge.top, 0f, edge.bottom,
            gradientColors, gradientStops, Shader.TileMode.CLAMP,
        )
    }

    override fun draw(canvas: Canvas) {
        // Theme colours can change at any time (time-based theme).
        strokePaint.color = Palette.color(R.color.hairline)
        fillPaint.color = Palette.color(R.color.surface)
        canvas.drawRoundRect(shape, radius, radius, fillPaint)
        canvas.drawRoundRect(shape, radius, radius, strokePaint)
        canvas.drawRoundRect(edge, edgeWidth, edgeWidth, edgePaint)
    }

    override fun setAlpha(alpha: Int) {
        fillPaint.alpha = alpha
        invalidateSelf()
    }

    override fun setColorFilter(colorFilter: ColorFilter?) = Unit

    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
}
