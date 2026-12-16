package com.drivedeck.plugin.castscreen.setup

import android.app.Service
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Binder
import android.os.Build
import android.os.IBinder
import android.os.Parcel
import android.os.Process
import rikka.shizuku.Shizuku
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Runs in the plugin's OWN process (not DriveDeck's): Shizuku hands its binder only to the
 * ShizukuProvider of the package whose process starts, and Cast Screen's receivers live in
 * DriveDeck. DriveDeck binds here and sends one transaction with the helper's token; this asks
 * Shizuku for permission (once) and starts the helper as the shell user.
 *
 * Exported (DriveDeck is another app), but only callers signed with our key are served:
 * Binder.getCallingUid() is checked against our own signature.
 */
class ShizukuStarterService : Service() {
    private val binder = object : Binder() {
        override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
            if (code != CODE_START) return super.onTransact(code, data, reply, flags)
            val caller = Binder.getCallingUid()
            val (status, message) = if (packageManager.checkSignatures(caller, Process.myUid()) != PackageManager.SIGNATURE_MATCH) {
                STATUS_ERROR to "Not allowed"
            } else {
                val token = data.readString()
                if (!HelperCommand.validToken(token)) STATUS_ERROR to "Bad request" else start(token!!)
            }
            reply?.writeInt(status)
            reply?.writeString(message)
            return true
        }
    }

    override fun onBind(intent: Intent?): IBinder = binder

    private fun start(token: String): Pair<Int, String> {
        if (Build.VERSION.SDK_INT < 24) return STATUS_UNAVAILABLE to "Shizuku needs Android 7 or later"
        if (!awaitBinder()) return STATUS_UNAVAILABLE to "Shizuku isn't running: open the Shizuku app and start it"
        if (runCatching { Shizuku.isPreV11() }.getOrDefault(true)) return STATUS_UNAVAILABLE to "Please update Shizuku"
        val granted = runCatching { Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED }.getOrDefault(false)
        if (granted) return launch(token)
        if (runCatching { Shizuku.shouldShowRequestPermissionRationale() }.getOrDefault(false)) {
            return STATUS_DENIED to "Shizuku permission was denied: allow Cast Screen in the Shizuku app"
        }
        val listener = object : Shizuku.OnRequestPermissionResultListener {
            override fun onRequestPermissionResult(requestCode: Int, grantResult: Int) {
                if (requestCode != REQUEST) return
                Shizuku.removeRequestPermissionResultListener(this)
                if (grantResult == PackageManager.PERMISSION_GRANTED) launch(token)
            }
        }
        return runCatching {
            Shizuku.addRequestPermissionResultListener(listener)
            Shizuku.requestPermission(REQUEST)
            STATUS_REQUESTED to "Allow Cast Screen in the Shizuku prompt"
        }.getOrElse { STATUS_ERROR to "Shizuku: ${it.message ?: it.javaClass.simpleName}" }
    }

    /** The binder arrives shortly after this process starts. */
    private fun awaitBinder(): Boolean {
        if (runCatching { Shizuku.pingBinder() }.getOrDefault(false)) return true
        val latch = CountDownLatch(1)
        val l = Shizuku.OnBinderReceivedListener { latch.countDown() }
        runCatching { Shizuku.addBinderReceivedListenerSticky(l) }
        latch.await(4, TimeUnit.SECONDS)
        runCatching { Shizuku.removeBinderReceivedListener(l) }
        return runCatching { Shizuku.pingBinder() }.getOrDefault(false)
    }

    private fun launch(token: String): Pair<Int, String> = try {
        val cmd = HelperCommand.shellRobust(HelperCommand.apkPath(this), token)
        // Shizuku.newProcess is hidden in API 13 but still the simplest way to run a command.
        val m = Shizuku::class.java.getDeclaredMethod("newProcess", Array<String>::class.java, Array<String>::class.java, String::class.java)
        m.isAccessible = true
        val p = m.invoke(null, arrayOf("sh", "-c", cmd), null, null) as java.lang.Process
        p.waitFor()
        STATUS_STARTED to "Started through Shizuku"
    } catch (t: Throwable) {
        STATUS_ERROR to "Shizuku couldn't start it: ${(t.cause ?: t).message ?: t.javaClass.simpleName}"
    }

    companion object {
        const val CODE_START = IBinder.FIRST_CALL_TRANSACTION + 1
        const val STATUS_STARTED = 0
        const val STATUS_REQUESTED = 1
        const val STATUS_UNAVAILABLE = 2
        const val STATUS_DENIED = 3
        const val STATUS_ERROR = 4
        private const val REQUEST = 7236
        const val CLASS_NAME = "com.drivedeck.plugin.castscreen.setup.ShizukuStarterService"
    }
}
