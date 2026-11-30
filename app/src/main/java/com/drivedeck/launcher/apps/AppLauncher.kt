package com.drivedeck.launcher.apps

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings

/** Opening apps and their "App info" page; shared by the Apps drawer and Home favourites. */
object AppLauncher {
    /** @return false if the app could not be started (removed or disabled meanwhile). */
    fun open(context: Context, app: AppEntry): Boolean = try {
        context.startActivity(
            Intent(Intent.ACTION_MAIN)
                .addCategory(Intent.CATEGORY_LAUNCHER)
                .setComponent(app.component)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED),
        )
        true
    } catch (e: Exception) {
        false
    }

    fun showInfo(context: Context, app: AppEntry) {
        try {
            context.startActivity(
                Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", app.packageName, null))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
        } catch (e: Exception) {
            // Some head-unit firmwares strip the Settings app.
        }
    }
}
