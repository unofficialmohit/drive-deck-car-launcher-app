package com.drivedeck.devicecontrol.protocol

import android.content.Context
import android.widget.FrameLayout

/**
 * Constrains its one child to [ratio] (width/height), centered — so the
 * remote device's video isn't stretched, and so touches landing outside the
 * video (in the letterbox bars) never reach the child view at all, which is
 * what keeps touch-coordinate mapping correct with no manual offset math.
 */
class AspectFrame(context: Context) : FrameLayout(context) {
    var ratio: Float = 16f / 9f
        set(value) {
            if (value > 0f && value != field) {
                field = value
                requestLayout()
            }
        }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        val w = MeasureSpec.getSize(widthMeasureSpec)
        val h = MeasureSpec.getSize(heightMeasureSpec)
        if (w <= 0 || h <= 0 || childCount == 0) return
        var childW = w
        var childH = (w / ratio).toInt()
        if (childH > h) {
            childH = h
            childW = (h * ratio).toInt()
        }
        val child = getChildAt(0)
        child.measure(MeasureSpec.makeMeasureSpec(childW, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(childH, MeasureSpec.EXACTLY))
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val child = getChildAt(0) ?: return
        val w = r - l
        val h = b - t
        val cw = child.measuredWidth
        val ch = child.measuredHeight
        val x = (w - cw) / 2
        val y = (h - ch) / 2
        child.layout(x, y, x + cw, y + ch)
    }
}
