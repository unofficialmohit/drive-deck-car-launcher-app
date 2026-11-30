package com.drivedeck.launcher.ui

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.util.AttributeSet
import android.view.View
import androidx.core.content.ContextCompat
import androidx.core.graphics.ColorUtils
import com.drivedeck.launcher.R

/** Custom-drawn on/off switch: hairline pill that fills with the accent. */
class ToggleView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : View(context, attrs) {

    private val density = resources.displayMetrics.density
    private val trackW = 52f * density
    private val trackH = 30f * density
    private val knobR = 11f * density

    private val colorOffTrack = ContextCompat.getColor(context, R.color.raised)
    private val colorHairline = ContextCompat.getColor(context, R.color.hairline)
    private val colorOffKnob = ContextCompat.getColor(context, R.color.text_secondary)
    private val colorOnKnob = ContextCompat.getColor(context, R.color.background)

    private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = density
    }
    private val knobPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val track = RectF()

    private var progress = 0f
    private var animator: ValueAnimator? = null

    var accent: Int = ContextCompat.getColor(context, R.color.accent_copper)
        set(value) {
            field = value
            invalidate()
        }

    var isChecked: Boolean = false
        private set

    var onCheckedChange: ((Boolean) -> Unit)? = null

    init {
        isClickable = true
        isFocusable = true
        isSoundEffectsEnabled = false
        setOnClickListener { setChecked(!isChecked, animate = true, fromUser = true) }
    }

    fun setChecked(checked: Boolean, animate: Boolean, fromUser: Boolean = false) {
        if (checked == isChecked && animator?.isRunning != true) {
            if (!animate) setProgress(if (checked) 1f else 0f)
            return
        }
        isChecked = checked
        isSelected = checked
        animator?.cancel()
        val target = if (checked) 1f else 0f
        if (animate && isLaidOut) {
            animator = ValueAnimator.ofFloat(progress, target).apply {
                duration = Motion.SHORT
                interpolator = Motion.easeOut
                addUpdateListener { setProgress(it.animatedValue as Float) }
                start()
            }
        } else {
            setProgress(target)
        }
        if (fromUser) onCheckedChange?.invoke(checked)
    }

    private fun setProgress(p: Float) {
        progress = p
        invalidate()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        // Visual is 52×30dp; the view itself is a ≥ 64dp touch target.
        val w = (trackW + 12f * density).toInt()
        val h = (64f * density).toInt()
        setMeasuredDimension(resolveSize(w, widthMeasureSpec), resolveSize(h, heightMeasureSpec))
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        val left = w - trackW
        val top = (h - trackH) / 2f
        track.set(left, top, left + trackW, top + trackH)
    }

    override fun onDraw(canvas: Canvas) {
        val r = trackH / 2f
        trackPaint.color = ColorUtils.blendARGB(colorOffTrack, accent, progress)
        canvas.drawRoundRect(track, r, r, trackPaint)
        strokePaint.color = ColorUtils.setAlphaComponent(colorHairline, ((1f - progress) * 255).toInt())
        canvas.drawRoundRect(track, r, r, strokePaint)

        val pad = trackH / 2f // knob centre inset from the track ends
        val x = track.left + pad + (track.width() - 2 * pad) * progress
        knobPaint.color = ColorUtils.blendARGB(colorOffKnob, colorOnKnob, progress)
        canvas.drawCircle(x, track.centerY(), knobR, knobPaint)
    }

    override fun onDetachedFromWindow() {
        animator?.cancel()
        super.onDetachedFromWindow()
    }
}
