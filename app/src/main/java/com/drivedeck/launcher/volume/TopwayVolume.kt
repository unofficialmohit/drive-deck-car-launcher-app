package com.drivedeck.launcher.volume

import android.content.Context
import android.content.Intent

/**
 * Topway head units keep the real (user-visible, 0–40) volume in the MCU and
 * pin Android's STREAM_MUSIC at 14. com.tw.service accepts the voice-assistant
 * broadcast below; each "volumeup"/"volumedown" moves the MCU volume 3 steps
 * and shows the normal volume popup.
 *
 * We remember how many ups we sent (also in prefs, so a crash or reboot while
 * boosted is undone on the next start) and send the same number of downs back.
 */
class TopwayVolume(private val context: Context) {

    private val prefs = context.getSharedPreferences("topway_volume", Context.MODE_PRIVATE)

    /** Volume-up broadcasts currently applied by us. */
    var applied: Int = prefs.getInt(KEY_APPLIED, 0)
        private set

    val available: Boolean = try {
        context.packageManager.getPackageInfo(PKG, 0); true
    } catch (e: Exception) { false }

    /** Move the MCU volume so that exactly [steps] of our ups are applied. */
    fun setBoost(steps: Int) {
        if (!available) return
        val target = steps.coerceAtLeast(0)
        while (applied < target) { send(UP); applied++ }
        while (applied > target) { send(DOWN); applied-- }
        prefs.edit().putInt(KEY_APPLIED, applied).apply()
    }

    private fun send(type: String) {
        context.sendBroadcast(Intent(ACTION).setPackage(PKG).putExtra("type", type))
    }

    companion object {
        private const val PKG = "com.tw.service"
        private const val ACTION = "com.unisound.unicar.broadcast.action"
        private const val UP = "volumeup"
        private const val DOWN = "volumedown"
        private const val KEY_APPLIED = "applied"
    }
}
