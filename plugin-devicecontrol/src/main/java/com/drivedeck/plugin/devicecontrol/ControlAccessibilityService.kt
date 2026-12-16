package com.drivedeck.plugin.devicecontrol

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.graphics.PointF
import android.os.Handler
import android.os.Looper
import android.view.accessibility.AccessibilityEvent
import com.drivedeck.devicecontrol.protocol.Protocol

/**
 * Turns a live down/move/up touch stream from the phone into gestures on this
 * device. [AccessibilityService.dispatchGesture] wants a whole stroke up
 * front, not incremental points, so a stroke is buffered from DOWN to UP and
 * dispatched once the finger lifts.
 *
 * The user must turn this on once in Settings → Accessibility; after that it
 * runs with no further prompts.
 */
class ControlAccessibilityService : AccessibilityService() {
    private val main = Handler(Looper.getMainLooper())
    private var path: Path? = null
    private var pointCount = 0
    private var downAtMs = 0L
    private var lastPoint: PointF? = null

    override fun onServiceConnected() {
        instance = this
    }

    override fun onDestroy() {
        if (instance === this) instance = null
        super.onDestroy()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) = Unit
    override fun onInterrupt() = Unit

    /** [xNorm]/[yNorm] are 0..1 against the resolution the capture was sent at. Call from any thread. */
    fun onTouch(action: Byte, xNorm: Float, yNorm: Float) {
        val (w, h) = captureSize ?: resources.displayMetrics.let { it.widthPixels to it.heightPixels }
        val x = (xNorm * w).coerceIn(0f, w - 1f)
        val y = (yNorm * h).coerceIn(0f, h - 1f)
        if (action == Protocol.TouchAction.DOWN || action == Protocol.TouchAction.UP) {
            android.util.Log.d("ControlAccessibilityService", "onTouch action=$action norm=($xNorm,$yNorm) captureSize=($w,$h) px=($x,$y)")
        }
        main.post { handleTouch(action, x, y) }
    }

    private fun handleTouch(action: Byte, x: Float, y: Float) {
        when (action) {
            Protocol.TouchAction.DOWN -> {
                path = Path().apply { moveTo(x, y) }
                pointCount = 1
                downAtMs = System.currentTimeMillis()
                lastPoint = PointF(x, y)
            }
            Protocol.TouchAction.MOVE -> {
                val p = path ?: return
                p.lineTo(x, y)
                pointCount++
                lastPoint = PointF(x, y)
            }
            Protocol.TouchAction.UP -> {
                val p = path ?: return
                if (pointCount == 1) p.lineTo(x, y) // a tap: give the stroke non-zero length
                dispatch(p)
                path = null
            }
            Protocol.TouchAction.CANCEL -> path = null
        }
    }

    private fun dispatch(path: Path) {
        val duration = (System.currentTimeMillis() - downAtMs).coerceIn(1L, 10_000L)
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, duration))
            .build()
        runCatching { dispatchGesture(gesture, null, null) }
    }

    fun onGlobalKey(key: Byte) {
        main.post {
            when (key) {
                Protocol.GlobalKey.BACK -> performGlobalAction(GLOBAL_ACTION_BACK)
                Protocol.GlobalKey.HOME -> performGlobalAction(GLOBAL_ACTION_HOME)
            }
        }
    }

    companion object {
        @Volatile var instance: ControlAccessibilityService? = null
            private set

        @Volatile var captureSize: Pair<Int, Int>? = null

        fun componentName(context: android.content.Context): String =
            android.content.ComponentName(context, ControlAccessibilityService::class.java).flattenToString()

        fun isEnabled(context: android.content.Context): Boolean {
            val target = componentName(context)
            val enabled = android.provider.Settings.Secure.getString(
                context.contentResolver, android.provider.Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
            ) ?: return false
            return enabled.split(':').any { it.equals(target, ignoreCase = true) }
        }
    }
}
