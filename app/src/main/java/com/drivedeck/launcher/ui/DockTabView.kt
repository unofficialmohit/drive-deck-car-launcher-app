package com.drivedeck.launcher.ui

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.drawable.Drawable
import android.util.AttributeSet
import android.view.View
import androidx.core.content.ContextCompat
import com.drivedeck.launcher.R

/**
 * One dock tab: a line icon plus a short accent underline when active.
 * Icon emphasis is done with alpha only (no per-frame color filters), and the
 * underline grows/fades over 250 ms ease-out.
 */
class DockTabView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : View(context, attrs) {

    private val icon: Drawable?
    private val iconSize = resources.getDimensionPixelSize(R.dimen.dock_icon)
    private val underlineWidth = resources.getDimension(R.dimen.dock_underline_width)
    private val underlineHeight = resources.getDimension(R.dimen.dock_underline_height)
    private val underlineOffset = 12f * resources.displayMetrics.density
    private val pressRadius = 26f * resources.displayMetrics.density

    private val underlinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Palette.color(R.color.accent_copper)
    }
    private val pressPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Palette.color(R.color.raised)
    }

    private var progress = 0f
    private var animator: ValueAnimator? = null

    private var tintedWith = 0

    var accent: Int
        get() = underlinePaint.color
        set(value) {
            if (underlinePaint.color == value) return
            underlinePaint.color = value
            if (progress > 0f) invalidate()
        }

    init {
        val a = context.obtainStyledAttributes(attrs, intArrayOf(android.R.attr.src))
        icon = a.getDrawable(0)?.mutate()
        a.recycle()
        icon?.setTint(Palette.color(R.color.text_primary))
        tintedWith = Palette.color(R.color.text_primary)
        isClickable = true
        isFocusable = true
        isSoundEffectsEnabled = false
        applyProgress(0f)
    }

    fun setActive(active: Boolean, animate: Boolean) {
        isSelected = active
        val target = if (active) 1f else 0f
        animator?.cancel()
        if (!animate || !isLaidOut) {
            applyProgress(target)
            return
        }
        animator = ValueAnimator.ofFloat(progress, target).apply {
            duration = Motion.SHORT
            interpolator = Motion.easeOut
            addUpdateListener { applyProgress(it.animatedValue as Float) }
            start()
        }
    }

    private fun applyProgress(p: Float) {
        progress = p
        // Idle icons sit at ~55% so the active one reads clearly.
        icon?.alpha = (140 + (115 * p)).toInt()
        invalidate()
    }

    override fun drawableStateChanged() {
        super.drawableStateChanged()
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        // Theme colours can change at any time (time-based theme).
        pressPaint.color = Palette.color(R.color.raised)
        val iconColor = Palette.color(R.color.text_primary)
        if (iconColor != tintedWith) {
            tintedWith = iconColor
            icon?.setTint(iconColor)
        }
        val cx = width / 2f
        val cy = height / 2f - underlineHeight * 2f

        if (isPressed) canvas.drawCircle(cx, cy, pressRadius, pressPaint)

        icon?.let {
            val half = iconSize / 2
            it.setBounds(cx.toInt() - half, cy.toInt() - half, cx.toInt() + half, cy.toInt() + half)
            it.draw(canvas)
        }

        if (progress > 0.01f) {
            val w = underlineWidth * progress
            val top = height - underlineOffset - underlineHeight
            underlinePaint.alpha = (255 * progress).toInt()
            canvas.drawRoundRect(
                cx - w / 2f, top, cx + w / 2f, top + underlineHeight,
                underlineHeight, underlineHeight, underlinePaint,
            )
            underlinePaint.alpha = 255
        }
    }

    override fun onDetachedFromWindow() {
        animator?.cancel()
        animator = null
        super.onDetachedFromWindow()
    }
}
