package com.drivedeck.launcher.apps

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ResolveInfo
import android.os.Build

/** A launchable app. Only strings: icons live in [IconCache]. */
data class AppEntry(val label: String, val packageName: String, val activityName: String) {
    val key: String get() = "$packageName/$activityName"
    val component: ComponentName get() = ComponentName(packageName, activityName)
}

/**
 * Launchable apps via the manifest's <queries> MAIN/LAUNCHER block
 * (no QUERY_ALL_PACKAGES). Call off the main thread.
 */
object AppList {
    fun load(context: Context): List<AppEntry> {
        val pm = context.packageManager
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val infos: List<ResolveInfo> = if (Build.VERSION.SDK_INT >= 33) {
            pm.queryIntentActivities(intent, PackageManager.ResolveInfoFlags.of(0))
        } else {
            @Suppress("DEPRECATION")
            pm.queryIntentActivities(intent, 0)
        }
        val own = context.packageName
        return infos
            .asSequence()
            .filter { it.activityInfo.packageName != own }
            .map {
                AppEntry(
                    label = it.loadLabel(pm)?.toString()?.trim().orEmpty().ifEmpty { it.activityInfo.packageName },
                    packageName = it.activityInfo.packageName,
                    activityName = it.activityInfo.name,
                )
            }
            .distinctBy { it.key }
            .sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.label })
            .toList()
    }

    /** Favourite keys → installed apps, same order. Uninstalled/disabled apps are skipped. */
    fun resolve(context: Context, keys: List<String>): List<AppEntry> {
        val pm = context.packageManager
        return keys.mapNotNull { key ->
            val pkg = key.substringBefore('/')
            val cls = key.substringAfter('/', "")
            if (pkg.isEmpty() || cls.isEmpty()) return@mapNotNull null
            try {
                @Suppress("DEPRECATION")
                val info = pm.getActivityInfo(ComponentName(pkg, cls), 0)
                if (!info.isEnabled) null
                else AppEntry(info.loadLabel(pm)?.toString()?.trim().orEmpty().ifEmpty { pkg }, pkg, cls)
            } catch (e: Exception) {
                null
            }
        }
    }
}
