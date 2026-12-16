package com.drivedeck.plugin.castscreen.setup

import android.content.Context
import com.drivedeck.plugin.castscreen.Settings
import com.drivedeck.plugin.castscreen.helper.HelperMain
import java.security.SecureRandom

/**
 * How the helper is started. Its classes are in the plugin APK's dex, so app_process loads
 * them straight from the installed APK (the scrcpy trick). The name isn't on the command
 * line: Cast Screen sends it over the control socket, so the command needs no quoting and
 * works the same typed in bash, zsh, PowerShell or Windows cmd.
 */
internal object HelperCommand {
    private const val KEY_TOKEN = "helper_token"
    const val PACKAGE = "com.drivedeck.plugin.castscreen"

    /** The secret every control command must carry; made once, kept in the plugin's settings. */
    fun token(c: Context): String {
        val prefs = Settings.prefs(c)
        prefs.getString(KEY_TOKEN, null)?.takeIf { it.length >= 32 }?.let { return it }
        val bytes = ByteArray(16).also { SecureRandom().nextBytes(it) }
        val t = bytes.joinToString("") { "%02x".format(it) }
        prefs.edit().putString(KEY_TOKEN, t).apply()
        return t
    }

    /** The installed plugin APK (holds the helper's code). */
    fun apkPath(c: Context): String = c.applicationInfo?.sourceDir ?: c.packageCodePath

    /** Shell command (for sh -c) that starts the helper detached from the caller. */
    fun shell(c: Context): String =
        "CLASSPATH=${apkPath(c)} setsid /system/bin/app_process / ${HelperMain.CLASS_NAME} --token ${token(c)}" +
            " </dev/null >/dev/null 2>&1 & sleep 1"

    /** For our own launchers: also works where the shell has no setsid (falls back to nohup). */
    fun shellRobust(c: Context): String = shellRobust(apkPath(c), token(c))

    /**
     * When this shell exits, adbd closes its terminal, and the hang-up kills the helper if it
     * hasn't detached yet. So hang-ups are ignored (inherited by the helper) and the shell
     * stays a moment.
     */
    fun shellRobust(apk: String, token: String): String =
        "trap '' HUP; S=setsid; command -v setsid >/dev/null 2>&1 || S=nohup; " +
            "CLASSPATH=$apk \$S /system/bin/app_process / ${HelperMain.CLASS_NAME} --token $token" +
            " </dev/null >/dev/null 2>&1 & sleep 1"

    /** Tokens are ours (hex): anything else is refused before it reaches a shell. */
    fun validToken(t: String?): Boolean = t != null && t.length in 32..64 && t.all { it in '0'..'9' || it in 'a'..'f' }

    /** The same, for a computer: `adb shell "<command>"`. */
    fun forComputer(c: Context): String = "adb shell \"${shell(c)}\""
}
