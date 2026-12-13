package com.drivedeck.devicecontrol.phone

import android.accessibilityservice.AccessibilityService
import android.graphics.Rect
import android.view.accessibility.AccessibilityEvent

/**
 * Some OEM builds/Android versions run full-screen video with
 * mFixedToUserRotation set, which keeps the system Display's own rotation
 * fixed even while an app visually rotates to landscape (a compat/letterbox
 * transform applied only to that app's window). [ShareService]'s rotation
 * polling reads the Display, so it never sees that change.
 *
 * The active window's bounds DO reflect the real on-screen shape regardless
 * of that compat transform, so this service exposes those bounds as the
 * source of truth for "is the foreground content landscape or portrait"
 * when available, with [ShareService] falling back to Display metrics if
 * this service isn't enabled.
 */
class RotationAccessibilityService : AccessibilityService() {

    override fun onServiceConnected() {
        serviceInfo = serviceInfo?.apply {
            flags = flags or android.accessibilityservice.AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS
        }
        instance = this
    }

    override fun onDestroy() {
        if (instance === this) instance = null
        super.onDestroy()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) = Unit
    override fun onInterrupt() = Unit

    /** Bounds of the current foreground window, in screen pixels, or null if unavailable. */
    fun foregroundWindowBounds(): Rect? {
        val win = windows.firstOrNull { it.isActive } ?: windows.firstOrNull { it.isFocused } ?: return null
        val rect = Rect()
        win.getBoundsInScreen(rect)
        if (rect.width() <= 0 || rect.height() <= 0) return null
        return rect
    }

    companion object {
        @Volatile var instance: RotationAccessibilityService? = null
            private set
    }
}
