package com.drivedeck.plugin.devicecontrol

import android.app.Activity
import android.graphics.Color
import android.os.Bundle
import android.view.Gravity
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.View
import android.widget.FrameLayout
import android.widget.TextView
import com.drivedeck.devicecontrol.protocol.AspectFrame

/**
 * Full screen: shows the phone's mirrored screen on this unit while it's
 * being shared. One-way display only (no control back from the unit into
 * the phone) — [DeviceControlService] feeds decoded frames in via [onSurfaceReady].
 */
class DisplayActivity : Activity() {
    private var surfaceView: SurfaceView? = null
    private var aspect: AspectFrame? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.decorView.systemUiVisibility = (
            View.SYSTEM_UI_FLAG_FULLSCREEN or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
        )
        // Locking this in the manifest (android:screenOrientation) triggers some OEMs'
        // fixed-orientation letterbox/compat-mode path, shrinking this whole activity into
        // a tiny centered window instead of actually fixing the orientation. Setting it
        // here at runtime instead gets the same landscape lock without that regression —
        // this unit is meant to stay landscape-mounted, never rotate to portrait.
        requestedOrientation = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE

        val root = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
        val aspectFrame = AspectFrame(this)
        val sv = SurfaceView(this)
        aspectFrame.addView(sv, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        root.addView(aspectFrame, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT, Gravity.CENTER))
        aspect = aspectFrame
        surfaceView = sv

        val close = TextView(this).apply {
            text = "✕  Close"
            setTextColor(Color.WHITE)
            setBackgroundColor(0x99000000.toInt())
            setPadding(36, 18, 36, 18)
            setOnClickListener { finish() }
        }
        root.addView(
            close,
            FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.END)
                .apply { topMargin = 24; rightMargin = 24 },
        )
        setContentView(root)

        sv.holder.addCallback(object : SurfaceHolder.Callback {
            override fun surfaceCreated(holder: SurfaceHolder) {
                DeviceControlService.instance?.onDisplaySurfaceReady(holder.surface)
            }
            override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) = Unit
            override fun surfaceDestroyed(holder: SurfaceHolder) {
                DeviceControlService.instance?.onDisplaySurfaceGone()
            }
        })
    }

    override fun onDestroy() {
        if (current === this) current = null
        DeviceControlService.instance?.onDisplayClosed()
        super.onDestroy()
    }

    override fun onResume() {
        super.onResume()
        current = this
    }

    fun setAspect(ratio: Float) {
        aspect?.ratio = ratio
    }

    companion object {
        @Volatile var current: DisplayActivity? = null
            private set
    }
}
