package com.drivedeck.launcher.ui

import android.annotation.SuppressLint
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration

/**
 * Tap = [onTap] (skip track). Hold = seek by [stepMs] right away, then again
 * every [REPEAT_MS] until released. A hold never also skips the track.
 */
object HoldSeek {
    const val STEP_MS = 5_000L
    private const val REPEAT_MS = 500L

    @SuppressLint("ClickableViewAccessibility")
    fun attach(view: View, stepMs: Long, onTap: () -> Unit, onSeek: (Long) -> Unit) {
        var held = false
        val repeat = object : Runnable {
            override fun run() {
                held = true
                onSeek(stepMs)
                view.postDelayed(this, REPEAT_MS)
            }
        }
        view.setOnClickListener { onTap() }
        view.setOnTouchListener { v, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    held = false
                    v.postDelayed(repeat, ViewConfiguration.getLongPressTimeout().toLong())
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    v.removeCallbacks(repeat)
                    if (held) {
                        // Swallow the click that would otherwise skip the song.
                        v.isPressed = false
                        held = false
                        return@setOnTouchListener true
                    }
                }
            }
            false
        }
    }
}
