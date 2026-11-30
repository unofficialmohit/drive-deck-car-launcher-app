package com.drivedeck.launcher.ui

import android.view.animation.DecelerateInterpolator
import android.view.animation.Interpolator

/** Motion tokens: calm ease-out, never bounce. */
object Motion {
    const val SHORT = 250L
    const val MEDIUM = 320L
    const val ACCENT = 600L

    val easeOut: Interpolator = DecelerateInterpolator(1.6f)
}
