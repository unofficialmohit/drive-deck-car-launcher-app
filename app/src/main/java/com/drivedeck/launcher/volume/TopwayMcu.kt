package com.drivedeck.launcher.volume

import android.os.Handler
import android.os.Looper
import android.os.Message

/**
 * Topway head units keep the real volume (0–40) in the MCU, reached through
 * the firmware's android.tw.john.TWUtil on /dev/tw (used here by reflection;
 * the class only exists on those units). Learned from the unit's own
 * com.tw.service / com.tw.service.xt:
 *
 *   write(0x203, 0xff, 0)    ask for the volume → message 0x203, arg1 = volume
 *                            (bit 31 = muted)
 *   write(0x203, 1, value)   set the volume to [value]
 *   write(0x201, 1, 1 / 2)   press volume up / down (one step, shows the bar)
 *
 * All calls on the main thread.
 */
object TopwayMcu {
    private const val KEY = 0x201
    private const val VOLUME = 0x203

    private var util: Any? = null
    private var write3: java.lang.reflect.Method? = null
    private var tried = false

    /** Last volume the MCU reported, or null if unknown yet. */
    var volume: Int? = null
        private set
    var muted = false
        private set

    private val listeners = ArrayList<(Int) -> Unit>()

    private val handler = object : Handler(Looper.getMainLooper()) {
        override fun handleMessage(msg: Message) {
            if (msg.what != VOLUME) return
            val v = msg.arg1 and 0x7fffffff
            if (v > MAX) return
            volume = v
            muted = msg.arg1 < 0
            listeners.toList().forEach { it(v) }
        }
    }

    val available: Boolean get() = open()

    private fun open(): Boolean {
        if (tried) return util != null
        tried = true
        try {
            val cls = Class.forName("android.tw.john.TWUtil")
            val u = cls.getConstructor().newInstance()
            val rc = cls.getMethod("open", ShortArray::class.java).invoke(u, shortArrayOf(VOLUME.toShort())) as Int
            if (rc != 0) return false
            cls.getMethod("start").invoke(u)
            cls.getMethod("addHandler", String::class.java, Handler::class.java).invoke(u, "drivedeck", handler)
            write3 = cls.getMethod("write", Int::class.java, Int::class.java, Int::class.java)
            util = u
            requestVolume()
        } catch (e: Throwable) {
            util = null
        }
        return util != null
    }

    private fun write(a: Int, b: Int, c: Int): Boolean = try {
        open() && (write3!!.invoke(util, a, b, c) as? Int ?: -1) >= 0
    } catch (e: Throwable) {
        false
    }

    fun requestVolume() = write(VOLUME, 0xff, 0)

    /** Sets the volume directly (no key press). */
    fun setVolume(value: Int): Boolean {
        val v = value.coerceIn(0, MAX)
        if (!write(VOLUME, 1, v)) return false
        volume = v
        return true
    }

    /** One volume-key press (fallback when the level isn't known). */
    fun pressVolume(up: Boolean): Boolean = write(KEY, 1, if (up) 1 else 2)

    fun addListener(l: (Int) -> Unit) { listeners += l }
    fun removeListener(l: (Int) -> Unit) { listeners -= l }

    const val MAX = 40
}
