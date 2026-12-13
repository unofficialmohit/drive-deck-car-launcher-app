package com.drivedeck.plugin.devicecontrol

import android.app.Activity
import android.content.Intent
import android.media.projection.MediaProjectionManager
import android.os.Bundle

/**
 * Exists only to ask the user to approve screen capture (the one Android
 * dialog we can't and don't try to skip) and hand the result to
 * [DeviceControlService]. Transparent; finishes itself right after.
 */
class CaptureRequestActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Manifest-level screenOrientation triggers some OEMs' letterbox/compat-mode
        // path; setting it here at runtime locks landscape without that regression.
        requestedOrientation = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        val mgr = getSystemService(MediaProjectionManager::class.java)
        if (mgr == null) {
            finish()
            return
        }
        @Suppress("DEPRECATION")
        startActivityForResult(mgr.createScreenCaptureIntent(), REQUEST_CODE)
    }

    @Suppress("DEPRECATION")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        if (requestCode == REQUEST_CODE) {
            val intent = Intent(this, DeviceControlService::class.java)
            if (resultCode == RESULT_OK && data != null) {
                intent.action = DeviceControlService.ACTION_PROJECTION_GRANTED
                intent.putExtra(DeviceControlService.EXTRA_RESULT_DATA, data)
            } else {
                intent.action = DeviceControlService.ACTION_PROJECTION_DENIED
            }
            runCatching { startForegroundService(intent) }
        }
        finish()
    }

    companion object {
        private const val REQUEST_CODE = 4821
    }
}
