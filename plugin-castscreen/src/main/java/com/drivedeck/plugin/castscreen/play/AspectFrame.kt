package com.drivedeck.plugin.castscreen.play

import android.content.Context
import android.widget.FrameLayout

/** Fits its child to [ratio] (width / height) inside the space it's given, centred. */
internal class AspectFrame(c: Context) : FrameLayout(c) {
    var ratio = 16f / 9f
        set(v) {
            if (v > 0f && v != field) { field = v; requestLayout() }
        }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        val h = MeasureSpec.getSize(heightMeasureSpec)
        if (w == 0 || h == 0) return super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        var cw = w
        var ch = (w / ratio).toInt()
        if (ch > h) { ch = h; cw = (h * ratio).toInt() }
        super.onMeasure(MeasureSpec.makeMeasureSpec(cw, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(ch, MeasureSpec.EXACTLY))
    }
}
