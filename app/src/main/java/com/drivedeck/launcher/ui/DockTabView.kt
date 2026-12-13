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
 * One dock tab: a line icon; when active it turns accent over a soft accent pill.
 * Icon emphasis is done with alpha only (no per-frame color filters), and the
 * pill grows/fades over 250 ms ease-out.
 */
class DockTabView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : View(context, attrs) {

    private var icon: Drawable?
    private val iconSize = resources.getDimensionPixelSize(R.dimen.dock_icon)

    private val pillPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val pillHalfW = 26f * resources.displayMetrics.density
    private val pillHalfH = 16f * resources.displayMetrics.density

    private val underlinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Palette.color(R.color.accent_copper)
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

    /** Swap the tab's icon (the Map tab becomes Plugins when plugins are installed). */
    fun setIcon(res: Int) {
        if (iconRes == res) return
        iconRes = res
        icon = androidx.core.content.ContextCompat.getDrawable(context, res)?.mutate()?.also {
            it.setTint(tintedWith)
            it.alpha = (140 + (115 * progress)).toInt()
        }
        invalidate()
    }
    private var iconRes = 0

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
        // Active tab: icon blends into the accent as the pill appears.
        val iconColor = androidx.core.graphics.ColorUtils.blendARGB(Palette.color(R.color.text_primary), underlinePaint.color, progress)
        if (iconColor != tintedWith) {
            tintedWith = iconColor
            icon?.setTint(iconColor)
        }
        val cx = width / 2f
        val cy = height / 2f


        // Soft accent pill behind the active icon (grows in with the selection).
        if (progress > 0.01f) {
            pillPaint.color = underlinePaint.color
            pillPaint.alpha = (0x2E * progress).toInt()
            val hw = pillHalfW * (0.6f + 0.4f * progress)
            canvas.drawRoundRect(cx - hw, cy - pillHalfH, cx + hw, cy + pillHalfH, pillHalfH, pillHalfH, pillPaint)
        }

        icon?.let {
            val half = iconSize / 2
            it.setBounds(cx.toInt() - half, cy.toInt() - half, cx.toInt() + half, cy.toInt() + half)
            it.draw(canvas)
        }
    }

    override fun onDetachedFromWindow() {
        animator?.cancel()
        animator = null
        super.onDetachedFromWindow()
    }
}
