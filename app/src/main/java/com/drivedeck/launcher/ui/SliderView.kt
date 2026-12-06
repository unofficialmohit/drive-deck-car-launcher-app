package com.drivedeck.launcher.ui

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import androidx.core.content.ContextCompat
import com.drivedeck.launcher.R
import kotlin.math.roundToInt

/**
 * Custom-drawn slider: 2dp hairline track, accent-filled active part and a
 * bone thumb that grows while dragged. Integer values on a step grid.
 */
class SliderView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : View(context, attrs) {

    private val density = resources.displayMetrics.density
    private val thumbR = 10f * density
    private val thumbRActive = 13f * density
    private val pad = 14f * density

    private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        strokeWidth = 2f * density
        strokeCap = Paint.Cap.ROUND
        color = Palette.color(R.color.hairline)
    }
    private val activePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        strokeWidth = 3f * density
        strokeCap = Paint.Cap.ROUND
    }
    private val thumbPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Palette.color(R.color.text_primary)
    }
    private val haloPaint = Paint(Paint.ANTI_ALIAS_FLAG)

    var min = 0
        set(v) {
            if (field == v) return
            field = v
            invalidate()
        }
    var max = 100
        set(v) {
            if (field == v) return
            field = v
            invalidate()
        }
    var step = 1

    var value = 0
        private set

    var activeColor: Int = Palette.color(R.color.accent_copper)
        set(v) {
            field = v
            activePaint.color = v
            haloPaint.color = (v and 0x00FFFFFF) or 0x33000000
            invalidate()
        }

    /** Called on every change while dragging. */
    var onChange: ((Int) -> Unit)? = null

    /** Called once when the finger lifts (e.g. seek only on release). */
    var onRelease: ((Int) -> Unit)? = null

    var isDragging = false
        private set

    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop
    private var downX = 0f
    private var downY = 0f
    private var tracking = false

    init {
        activeColor = activeColor
        isClickable = true
        isFocusable = true
    }

    /** Programmatic update; ignored while the user is dragging. */
    fun setValue(v: Int) {
        if (isDragging) return
        val clamped = v.coerceIn(min, max)
        if (clamped == value) return
        value = clamped
        invalidate()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val h = (48f * density).toInt()
        setMeasuredDimension(
            getDefaultSize(suggestedMinimumWidth, widthMeasureSpec),
            resolveSize(h, heightMeasureSpec),
        )
    }

    override fun setEnabled(enabled: Boolean) {
        super.setEnabled(enabled)
        alpha = if (enabled) 1f else 0.35f
    }

    private fun xFor(v: Int): Float {
        val f = if (max == min) 0f else (v - min).toFloat() / (max - min)
        return pad + (width - 2 * pad) * f
    }

    /**
     * Only a clearly horizontal drag (or a tap) moves the thumb. A vertical
     * drag is left to the parent so pages with sliders still scroll, and a
     * finger brushing past never changes a value by accident.
     */
    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (!isEnabled) return false
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = event.x
                downY = event.y
                tracking = true
            }
            MotionEvent.ACTION_MOVE -> {
                if (!tracking) return false
                if (!isDragging) {
                    val dx = kotlin.math.abs(event.x - downX)
                    val dy = kotlin.math.abs(event.y - downY)
                    if (dy > touchSlop && dy > dx) {
                        tracking = false // vertical: let the parent scroll
                        return false
                    }
                    if (dx > touchSlop) {
                        isDragging = true
                        parent?.requestDisallowInterceptTouchEvent(true)
                    }
                }
                if (isDragging) updateFromX(event.x)
            }
            MotionEvent.ACTION_UP -> {
                if (tracking && !isDragging) updateFromX(event.x) // tap = jump there
                val wasActive = tracking
                endTouch()
                if (wasActive) onRelease?.invoke(value)
            }
            MotionEvent.ACTION_CANCEL -> endTouch()
        }
        return true
    }

    private fun endTouch() {
        tracking = false
        isDragging = false
        parent?.requestDisallowInterceptTouchEvent(false)
        invalidate()
    }

    private fun updateFromX(x: Float) {
        val f = ((x - pad) / (width - 2 * pad)).coerceIn(0f, 1f)
        val raw = min + f * (max - min)
        val snapped = (min + ((raw - min) / step).roundToInt() * step).coerceIn(min, max)
        if (snapped != value) {
            value = snapped
            onChange?.invoke(snapped)
        }
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        // Theme colours can change at any time (time-based theme).
        trackPaint.color = Palette.color(R.color.hairline)
        thumbPaint.color = Palette.color(R.color.text_primary)
        val cy = height / 2f
        val x = xFor(value)
        canvas.drawLine(pad, cy, width - pad, cy, trackPaint)
        canvas.drawLine(pad, cy, x, cy, activePaint)
        if (isDragging) canvas.drawCircle(x, cy, thumbRActive * 1.6f, haloPaint)
        canvas.drawCircle(x, cy, if (isDragging) thumbRActive else thumbR, thumbPaint)
    }
}
