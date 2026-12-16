package com.drivedeck.plugin.castscreen

import android.app.Service
import android.content.Intent
import android.os.IBinder

/** Only here so DriveDeck can find this plugin (intent action). Never started. */
class PluginService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null
}
