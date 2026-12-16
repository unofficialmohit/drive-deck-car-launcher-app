package com.drivedeck.plugin.castscreen.setup

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.IBinder
import android.os.Parcel
import com.drivedeck.plugin.castscreen.core.Net
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/**
 * DriveDeck's side of the Shizuku path: binds the plugin's own [ShizukuStarterService] (in the
 * plugin's process, where Shizuku delivers its binder) and asks it to start the helper.
 * Blocking: call off the main thread.
 */
internal class ShizukuLauncher(private val c: Context) {
    private var conn: ServiceConnection? = null

    fun installed(): Boolean = SHIZUKU_PACKAGES.any { pkg ->
        runCatching { Net.app(c).packageManager.getPackageInfo(pkg, 0); true }.getOrDefault(false)
    }

    /** Returns (status, message); keeps the binding until [release] (the permission prompt may be up). */
    fun start(token: String): Pair<Int, String> {
        val app = Net.app(c)
        val q = LinkedBlockingQueue<IBinder>()
        val sc = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName?, service: IBinder) { q.offer(service) }
            override fun onServiceDisconnected(name: ComponentName?) = Unit
        }
        val intent = Intent().setClassName(HelperCommand.PACKAGE, ShizukuStarterService.CLASS_NAME)
        val bound = runCatching { app.bindService(intent, sc, Context.BIND_AUTO_CREATE) }.getOrDefault(false)
        if (!bound) return ShizukuStarterService.STATUS_ERROR to "Couldn't reach Cast Screen's Shizuku service"
        conn = sc
        val binder = q.poll(8, TimeUnit.SECONDS)
            ?: return ShizukuStarterService.STATUS_ERROR to "Cast Screen's Shizuku service didn't start"
        val data = Parcel.obtain()
        val reply = Parcel.obtain()
        return try {
            data.writeString(token)
            binder.transact(ShizukuStarterService.CODE_START, data, reply, 0)
            reply.readInt() to (reply.readString() ?: "")
        } catch (e: Exception) {
            ShizukuStarterService.STATUS_ERROR to (e.message ?: e.javaClass.simpleName)
        } finally {
            data.recycle()
            reply.recycle()
        }
    }

    fun release() {
        val sc = conn ?: return
        conn = null
        runCatching { Net.app(c).unbindService(sc) }
    }

    companion object {
        private val SHIZUKU_PACKAGES = listOf("moe.shizuku.privileged.api")
    }
}
