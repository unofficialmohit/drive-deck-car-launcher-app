package com.drivedeck.plugin.castscreen

import android.content.Context
import android.content.SharedPreferences
import android.os.Build

/** The plugin's settings (stored by DriveDeck, per plugin). */
object Settings {
    private const val FILE = "castscreen"

    const val AIRPLAY = "airplay"
    const val MIRACAST = "miracast"
    const val DLNA = "dlna"

    /** Links (DLNA, AirPlay video): 0 = VLC (Video plugin), 1 = built-in ExoPlayer. */
    const val PLAYER_VLC = 0
    const val PLAYER_EXO = 1

    private const val KEY_NAME = "device_name"
    private const val KEY_PLAYER = "player"
    private const val KEY_ADB_PORT = "adb_port"

    fun prefs(c: Context): SharedPreferences = c.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    /** The name phones show for this head unit (AirPlay, Miracast and DLNA alike). */
    fun deviceName(c: Context): String =
        prefs(c).getString(KEY_NAME, null)?.trim()?.takeIf { it.isNotEmpty() } ?: defaultName(c)

    fun setDeviceName(c: Context, name: String) {
        val v = name.trim().take(MAX_NAME)
        prefs(c).edit().apply { if (v.isEmpty()) remove(KEY_NAME) else putString(KEY_NAME, v) }.apply()
    }

    /** The system's own device name if set (Settings → About), else the model. */
    fun defaultName(c: Context): String {
        val sys = runCatching {
            android.provider.Settings.Global.getString(c.contentResolver, "device_name")
        }.getOrNull()?.trim()
        if (!sys.isNullOrEmpty()) return sys.take(MAX_NAME)
        val model = Build.MODEL?.trim().orEmpty()
        val maker = Build.MANUFACTURER?.trim().orEmpty().replaceFirstChar { it.uppercase() }
        val name = when {
            model.isEmpty() -> "DriveDeck"
            maker.isEmpty() || model.startsWith(maker, ignoreCase = true) -> model
            else -> "$maker $model"
        }
        return name.take(MAX_NAME)
    }

    fun enabled(c: Context, protocol: String): Boolean = prefs(c).getBoolean("on_$protocol", true)
    fun setEnabled(c: Context, protocol: String, on: Boolean) = prefs(c).edit().putBoolean("on_$protocol", on).apply()

    /** VLC is used only while the Video plugin is installed; the choice is kept either way. */
    fun player(c: Context): Int = prefs(c).getInt(KEY_PLAYER, PLAYER_VLC)
    fun setPlayer(c: Context, p: Int) = prefs(c).edit().putInt(KEY_PLAYER, p).apply()

    /** Network ADB port: the last one that worked, else the one Android reports, else the usual 5555. */
    fun adbPort(c: Context): Int = prefs(c).getInt(KEY_ADB_PORT, 0).takeIf { it in 1..65535 } ?: systemAdbPort() ?: 5555
    fun setAdbPort(c: Context, port: Int) = prefs(c).edit().putInt(KEY_ADB_PORT, port).apply()

    @android.annotation.SuppressLint("PrivateApi")
    private fun systemAdbPort(): Int? = runCatching {
        val get = Class.forName("android.os.SystemProperties").getMethod("get", String::class.java)
        listOf("service.adb.tcp.port", "persist.adb.tcp.port").firstNotNullOfOrNull { p ->
            (get.invoke(null, p) as? String)?.trim()?.toIntOrNull()?.takeIf { it in 1..65535 }
        }
    }.getOrNull()

    const val MAX_NAME = 40
}
