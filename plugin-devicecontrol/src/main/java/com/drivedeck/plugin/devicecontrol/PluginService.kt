package com.drivedeck.plugin.devicecontrol

import android.app.Service
import android.content.Intent
import android.os.IBinder

/** Discovery marker only: DriveDeck finds plugins by this service's intent filter. */
class PluginService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null
}
