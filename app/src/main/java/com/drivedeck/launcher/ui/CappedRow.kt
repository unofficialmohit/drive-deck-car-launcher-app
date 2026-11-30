package com.drivedeck.launcher.ui

import android.content.Context
import android.util.AttributeSet
import android.view.View
import android.widget.LinearLayout

/**
 * Horizontal row whose height is android:maxHeight, but shrinks to whatever
 * space its parent has left. Lets Home tiles be tall on 720p screens without
 * overflowing on short ones.
 */
class CappedRow @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : LinearLayout(context, attrs) {

    private val maxRowHeight: Int

    init {
        val a = context.obtainStyledAttributes(attrs, intArrayOf(android.R.attr.maxHeight))
        maxRowHeight = a.getDimensionPixelSize(0, Int.MAX_VALUE)
        a.recycle()
        orientation = HORIZONTAL
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val mode = View.MeasureSpec.getMode(heightMeasureSpec)
        val available = View.MeasureSpec.getSize(heightMeasureSpec)
        val height = if (mode == View.MeasureSpec.UNSPECIFIED) maxRowHeight else minOf(available, maxRowHeight)
        super.onMeasure(widthMeasureSpec, View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY))
    }
}
