package com.drivedeck.launcher.maps

import android.app.DownloadManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/**
 * Finishes a map download even when DriveDeck isn't open: checks the file
 * header and renames "<name>.map.part" → "<name>.map".
 */
class MapDownloadReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != DownloadManager.ACTION_DOWNLOAD_COMPLETE) return
        val id = intent.getLongExtra(DownloadManager.EXTRA_DOWNLOAD_ID, -1L)
        if (id < 0) return
        val pending = goAsync()
        Thread {
            try {
                MapDownloads.finalize(context.applicationContext, id)
            } finally {
                pending.finish()
            }
        }.start()
    }
}
