package com.drivedeck.plugin.castscreen.setup

import java.io.File
import java.util.concurrent.TimeUnit

/**
 * Starts the helper through su (Magisk, KernelSU, APatch, SuperSU). Prefers the shell user
 * (`su 2000`), which is what the framework expects of the helper; falls back to root.
 * Blocking: call off the main thread.
 */
internal object RootLauncher {
    private val PATHS = listOf(
        "/system/bin/su", "/system/xbin/su", "/sbin/su", "/su/bin/su", "/system/sbin/su",
        "/vendor/bin/su", "/debug_ramdisk/su", "/system_ext/bin/su", "/data/local/xbin/su", "/data/local/bin/su",
    )

    fun available(): Boolean = su() != null

    private fun su(): String? {
        PATHS.firstOrNull { File(it).exists() }?.let { return it }
        val path = System.getenv("PATH").orEmpty().split(':').filter { it.isNotEmpty() }
        return path.map { File(it, "su") }.firstOrNull { it.exists() }?.path
    }

    /**
     * Runs [command] with sh through su. [asShell]: as uid 2000 (some su builds don't support
     * that and fail, or ignore it). Returns su's exit code, null if su is missing or hung (the
     * root prompt was never answered).
     */
    fun run(command: String, asShell: Boolean, timeoutSec: Long = 40): Int? {
        val su = su() ?: return null
        val args = if (asShell) listOf(su, "2000", "-c", command) else listOf(su, "-c", command)
        val p = try {
            ProcessBuilder(args).redirectErrorStream(true).start()
        } catch (e: Exception) {
            return null
        }
        // Drain so su never blocks on a full pipe.
        Thread { runCatching { p.inputStream.readBytes() } }.apply { isDaemon = true; start() }
        val deadline = System.currentTimeMillis() + TimeUnit.SECONDS.toMillis(timeoutSec)
        while (true) {
            // Process.waitFor(timeout) is Android 8+.
            val code = try { p.exitValue() } catch (_: IllegalThreadStateException) { null }
            if (code != null) return code
            if (System.currentTimeMillis() > deadline) { p.destroy(); return null }
            try { Thread.sleep(150) } catch (_: InterruptedException) { p.destroy(); return null }
        }
    }
}
