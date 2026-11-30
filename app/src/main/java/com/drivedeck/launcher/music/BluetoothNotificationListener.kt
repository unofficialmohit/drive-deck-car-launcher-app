package com.drivedeck.launcher.music

import android.content.ComponentName
import android.content.Context
import android.service.notification.NotificationListenerService

/**
 * Enables MediaSessionManager.getActiveSessions() when the user grants
 * Notification Access, letting DriveDeck read and control Bluetooth AVRCP
 * (and other external) media sessions.
 */
class BluetoothNotificationListener : NotificationListenerService() {

    override fun onListenerConnected() {
        super.onListenerConnected()
        listenerConnected = true
        onStateChanged?.invoke()
    }

    override fun onListenerDisconnected() {
        listenerConnected = false
        onStateChanged?.invoke()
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
