package com.drivedeck.launcher.stage

import android.view.LayoutInflater
import android.view.View
import android.widget.FrameLayout
import com.drivedeck.launcher.LeakWatch
import com.drivedeck.launcher.ui.Fonts
import com.drivedeck.launcher.ui.Motion

/**
 * Swaps Stage views inside [container]. Only one stage exists at a time;
 * the previous one is torn down before the next is created, which keeps
 * peak memory low on 1 GB head units.
 */
class StageHost(
    private val container: FrameLayout,
    private val factory: (StageId) -> Stage,
) {
    private var current: Stage? = null
    private var currentView: View? = null
    private var visible = false
    private val enterOffset = 10f * container.resources.displayMetrics.density

    val currentId: StageId? get() = current?.id
    val currentStage: Stage? get() = current

    /** Returns false if [id] is already showing. */
    fun show(id: StageId, animate: Boolean): Boolean {
        if (current?.id == id) return false
        tearDown()

        val stage = factory(id)
        val view = stage.createView(LayoutInflater.from(container.context), container)
        Fonts.applyTo(view)
        container.addView(view)
        current = stage
        currentView = view

        if (animate) {
            view.alpha = 0f
            view.translationY = enterOffset
            view.animate()
                .alpha(1f)
                .translationY(0f)
                .setDuration(Motion.MEDIUM)
                .setInterpolator(Motion.easeOut)
                .start()
        }
        if (visible) stage.onVisible()
        return true
    }

    fun onResume() {
        visible = true
        current?.onVisible()
    }

    fun onPause() {
        visible = false
        current?.onHidden()
    }

    fun destroy() {
        tearDown()
    }

    private fun tearDown() {
        val stage = current ?: return
        if (visible) stage.onHidden()
        stage.onDestroyView()
        currentView?.animate()?.cancel()
        container.removeAllViews()
        // Debug builds: both must be collectable now that the screen is gone.
        currentView?.let { LeakWatch.watch(it, "${stage.id} view removed from stage") }
        LeakWatch.watch(stage, "${stage.id} stage torn down")
        current = null
        currentView = null
    }
}
