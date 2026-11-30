package com.drivedeck.launcher.music

import android.content.ComponentName
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.service.notification.NotificationListenerService

/**
 * Enables MediaSessionManager.getActiveSessions() when the user grants
 * Notification Access, letting DriveDeck read and control Bluetooth AVRCP
 * (and other external) media sessions.
 */
class BluetoothNotificationListener : NotificationListenerService() {

    private val mainHandler = Handler(Looper.getMainLooper())

    override fun onListenerConnected() {
        super.onListenerConnected()
        listenerConnected = true
        mainHandler.post { onStateChanged?.invoke() }
    }

    override fun onListenerDisconnected() {
        listenerConnected = false
        mainHandler.post { onStateChanged?.invoke() }
        super.onListenerDisconnected()
    }

    companion object {
        @Volatile
        var listenerConnected: Boolean = false
            private set

        @Volatile
        var onStateChanged: (() -> Unit)? = null

        fun componentName(context: Context): ComponentName =
            ComponentName(context.applicationContext, BluetoothNotificationListener::class.java)
    }
}
