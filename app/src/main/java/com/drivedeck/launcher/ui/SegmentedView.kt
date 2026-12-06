package com.drivedeck.launcher.ui

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import androidx.core.content.ContextCompat
import androidx.core.graphics.ColorUtils
import com.drivedeck.launcher.R

/** Custom two-or-more option picker: hairline pill with a sliding raised segment. */
class SegmentedView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : View(context, attrs) {

    private val density = resources.displayMetrics.density
    private val segMinW = 76f * density
    private val segPadX = 20f * density
    private val heightPx = 44f * density

    private val outline = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = density
        color = Palette.color(R.color.hairline)
    }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Palette.color(R.color.raised)
    }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Fonts.semiBold(context)
        textSize = resources.getDimension(R.dimen.text_label)
        letterSpacing = 0.12f
        textAlign = Paint.Align.CENTER
    }
    private val colorOn: Int get() = Palette.color(R.color.text_primary)
    private val colorOff: Int get() = Palette.color(R.color.text_muted)

    private val outer = RectF()
    private val pill = RectF()
    private var options: Array<String> = emptyArray()
    private var segW = 0f
    private var position = 0f // animated selected index
    private var animator: ValueAnimator? = null

    var selected = 0
        private set

    var onSelected: ((Int) -> Unit)? = null

    init {
        isClickable = true
        isFocusable = true
        isSoundEffectsEnabled = false
    }

    fun setOptions(labels: Array<String>) {
        options = Array(labels.size) { labels[it].uppercase() }
        requestLayout()
        invalidate()
    }

    fun select(index: Int, animate: Boolean) {
        if (index == selected && animator?.isRunning != true) {
            if (!animate) {
                position = index.toFloat()
                invalidate()
            }
            return
        }
        selected = index
        animator?.cancel()
        if (animate && isLaidOut) {
            animator = ValueAnimator.ofFloat(position, index.toFloat()).apply {
                duration = Motion.SHORT
                interpolator = Motion.easeOut
                addUpdateListener {
                    position = it.animatedValue as Float
                    invalidate()
                }
                start()
            }
        } else {
            position = index.toFloat()
            invalidate()
        }
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        var widest = 0f
        for (o in options) widest = maxOf(widest, textPaint.measureText(o))
        segW = maxOf(segMinW, widest + 2 * segPadX)
        val w = (segW * options.size + 2 * density).toInt()
        setMeasuredDimension(resolveSize(w, widthMeasureSpec), resolveSize(heightPx.toInt(), heightMeasureSpec))
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        val top = (h - heightPx) / 2f
        outer.set(density / 2f, top + density / 2f, w - density / 2f, top + heightPx - density / 2f)
        segW = if (options.isEmpty()) 0f else (outer.width()) / options.size
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (!isEnabled) return false
        if (event.actionMasked == MotionEvent.ACTION_UP && options.isNotEmpty()) {
            val i = ((event.x - outer.left) / segW).toInt().coerceIn(0, options.size - 1)
            if (i != selected) {
                select(i, animate = true)
                onSelected?.invoke(i)
            }
        }
        super.onTouchEvent(event)
        return true
    }

    override fun onDraw(canvas: Canvas) {
        // Theme colours can change at any time (time-based theme).
        outline.color = Palette.color(R.color.hairline)
        fill.color = Palette.color(R.color.raised)
        val r = outer.height() / 2f
        canvas.drawRoundRect(outer, r, r, outline)
        val inset = 3f * density
        val left = outer.left + segW * position
        pill.set(left + inset, outer.top + inset, left + segW - inset, outer.bottom - inset)
        val pr = pill.height() / 2f
        canvas.drawRoundRect(pill, pr, pr, fill)

        val baseline = outer.centerY() - (textPaint.descent() + textPaint.ascent()) / 2f
        for (i in options.indices) {
            val closeness = (1f - kotlin.math.abs(position - i)).coerceIn(0f, 1f)
            textPaint.color = ColorUtils.blendARGB(colorOff, colorOn, closeness)
            canvas.drawText(options[i], outer.left + segW * i + segW / 2f, baseline, textPaint)
        }
    }

    override fun onDetachedFromWindow() {
        animator?.cancel()
        super.onDetachedFromWindow()
    }
}
