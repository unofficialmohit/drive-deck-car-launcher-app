package com.drivedeck.launcher.update

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import androidx.core.content.pm.PackageInfoCompat
import org.json.JSONArray
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/**
 * "Check for updates": finds newer DriveDeck and plugin APKs on the project's
 * GitHub releases, downloads them into the cache and hands them to the system
 * installer. Downloaded APKs are deleted once that version is installed
 * ([cleanup]).
 *
 * Versions are read from the asset names CI publishes:
 *   DriveDeck-<version>-<abi>-release.apk
 *   DriveDeck-Plugin-<Name>-<version>[-<abi>]-release.apk  (package com.drivedeck.plugin.<name>;
 *   plugins with native code, like Video, come per ABI)
 */
object Updater {
    private const val RELEASES = "https://api.github.com/repos/unofficialmohit/drive-deck-car-launcher-app/releases?per_page=100"
    private const val PLUGIN_PACKAGE = "com.drivedeck.plugin."
    private val HOST_ASSET = Regex("""^DriveDeck-(\d+(?:\.\d+)*)-(armeabi-v7a|arm64-v8a|x86_64|x86|universal)-release\.apk$""")
    private val PLUGIN_ASSET = Regex("""^DriveDeck-Plugin-([A-Za-z0-9]+)-(\d+(?:\.\d+)*)(?:-(armeabi-v7a|arm64-v8a|x86_64|x86|universal))?-release\.apk$""")

    /** One downloadable APK. [installed] is null for a plugin that isn't installed yet. */
    data class Update(
        val packageName: String,
        val name: String,
        val installed: String?,
        val latest: String,
        val url: String,
        val size: Long,
        val fileName: String,
    )

    class CheckFailed(message: String) : Exception(message)

    /** Blocking (call off the main thread). Updates first for DriveDeck, then plugins, then new plugins. */
    fun check(ctx: Context): List<Update> {
        val out = latest(ctx).filter { u ->
            val installed = u.installed
            if (u.packageName == ctx.packageName) installed != null && compare(parse(u.latest), parse(installed)) > 0
            else installed == null || compare(parse(u.latest), parse(installed)) > 0
        }.toMutableList()
        out.sortWith(compareBy({ it.packageName != ctx.packageName }, { it.installed == null }, { it.name }))
        return out
    }

    /** Blocking. Every plugin published on GitHub (newest version of each), installed or not, by name. */
    fun catalog(ctx: Context): List<Update> =
        latest(ctx).filter { it.packageName != ctx.packageName }.sortedBy { it.name.lowercase() }

    /** The newest APK of everything published (DriveDeck + plugins), with the installed versions. */
    private fun latest(ctx: Context): List<Update> {
        val json = get(RELEASES)
        val releases = JSONArray(json)
        val hostAbi = hostAbi(ctx)
        @Suppress("DEPRECATION")
        val pluginAbi = if (hostAbi != "universal") hostAbi else Build.SUPPORTED_ABIS.firstOrNull() ?: "armeabi-v7a"
        // Best asset per package: (version, url, size, fileName); host prefers its own ABI, then universal.
        data class Found(val version: List<Int>, val text: String, val url: String, val size: Long, val fileName: String, val rank: Int)
        val best = HashMap<String, Found>()
        val names = HashMap<String, String>()
        fun offer(pkg: String, f: Found) {
            val cur = best[pkg]
            val cmp = cur?.let { compare(f.version, it.version) } ?: 1
            if (cmp > 0 || (cmp == 0 && f.rank > cur!!.rank)) best[pkg] = f
        }
        for (i in 0 until releases.length()) {
            val r = releases.getJSONObject(i)
            if (r.optBoolean("draft") || r.optBoolean("prerelease")) continue
            val assets = r.optJSONArray("assets") ?: continue
            for (j in 0 until assets.length()) {
                val a = assets.getJSONObject(j)
                val file = a.optString("name")
                val url = a.optString("browser_download_url")
                val size = a.optLong("size", -1)
                HOST_ASSET.matchEntire(file)?.let { m ->
                    val abi = m.groupValues[2]
                    val rank = when (abi) { hostAbi -> 2; "universal" -> 1; else -> return@let }
                    offer(ctx.packageName, Found(parse(m.groupValues[1]), m.groupValues[1], url, size, file, rank))
                }
                PLUGIN_ASSET.matchEntire(file)?.let { m ->
                    val pkg = PLUGIN_PACKAGE + m.groupValues[1].lowercase()
                    // Plugins with native code: the APK for this unit's processor (else universal).
                    val rank = when (m.groupValues[3]) { "" -> 1; pluginAbi -> 2; "universal" -> 1; else -> return@let }
                    names[pkg] = m.groupValues[1]
                    offer(pkg, Found(parse(m.groupValues[2]), m.groupValues[2], url, size, file, rank))
                }
            }
        }
        return best.map { (pkg, f) ->
            val name = if (pkg == ctx.packageName) "DriveDeck" else names[pkg] ?: pkg
            Update(pkg, name, installedVersion(ctx, pkg), f.text, f.url, f.size, f.fileName)
        }
    }

    /** True when [u] is newer than what's installed (or nothing is). */
    fun isNewer(ctx: Context, u: Update): Boolean {
        val installed = installedVersion(ctx, u.packageName) ?: return true
        return compare(parse(u.latest), parse(installed)) > 0
    }

    /** Where downloads live; the external cache lets old (pre-7.0) installers read the file. */
    private fun dir(ctx: Context): File =
        File(if (Build.VERSION.SDK_INT >= 24) ctx.cacheDir else ctx.externalCacheDir ?: ctx.cacheDir, "updates")

    /** The finished download for [u], or null. */
    fun downloaded(ctx: Context, u: Update): File? =
        File(dir(ctx), u.fileName).takeIf { it.isFile && (u.size <= 0 || it.length() == u.size) }

    /** Blocking download with progress (0..1, or -1 if the size is unknown). */
    fun download(ctx: Context, u: Update, progress: (Float) -> Unit): File {
        val d = dir(ctx).apply { mkdirs() }
        val part = File(d, u.fileName + ".part")
        val c = open(u.url)
        try {
            if (c.responseCode !in 200..299) throw CheckFailed("HTTP ${c.responseCode}")
            val total = c.contentLength.toLong().takeIf { it > 0 } ?: u.size
            var done = 0L
            var lastReport = 0L
            c.inputStream.use { input ->
                part.outputStream().use { output ->
                    val buf = ByteArray(16 * 1024)
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        output.write(buf, 0, n)
                        done += n
                        val now = System.currentTimeMillis()
                        if (now - lastReport > 150) {
                            lastReport = now
                            progress(if (total > 0) done.toFloat() / total else -1f)
                        }
                    }
                }
            }
            if (total > 0 && done != total) throw CheckFailed("Incomplete download")
        } catch (e: Exception) {
            part.delete()
            throw e
        } finally {
            c.disconnect()
        }
        val file = File(d, u.fileName)
        if (!part.renameTo(file)) {
            part.delete()
            throw CheckFailed("Couldn't save")
        }
        if (Build.VERSION.SDK_INT < 24) file.setReadable(true, false)
        return file
    }

    enum class InstallResult { STARTED, NEEDS_PERMISSION, FAILED }

    /** Opens the system installer for [file]. On 8.0+ asks for "install unknown apps" first. */
    fun install(ctx: Context, file: File): InstallResult {
        if (Build.VERSION.SDK_INT >= 26 && !ctx.packageManager.canRequestPackageInstalls()) {
            return try {
                ctx.startActivity(
                    Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${ctx.packageName}"))
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                )
                InstallResult.NEEDS_PERMISSION
            } catch (e: ActivityNotFoundException) {
                InstallResult.FAILED
            }
        }
        val uri = if (Build.VERSION.SDK_INT >= 24) {
            FileProvider.getUriForFile(ctx, ctx.packageName + ".updates", file)
        } else {
            Uri.fromFile(file)
        }
        @Suppress("DEPRECATION")
        val intent = Intent(Intent.ACTION_INSTALL_PACKAGE)
            .setDataAndType(uri, "application/vnd.android.package-archive")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        return try {
            ctx.startActivity(intent)
            InstallResult.STARTED
        } catch (e: Exception) {
            InstallResult.FAILED
        }
    }

    /**
     * Deletes downloaded APKs whose version (or newer) is now installed, plus
     * unreadable ones. [partials] also drops interrupted downloads (app start only).
     */
    fun cleanup(ctx: Context, partials: Boolean = false) {
        val files = dir(ctx).listFiles() ?: return
        for (f in files) {
            if (f.name.endsWith(".part")) {
                if (partials) f.delete()
                continue
            }
            @Suppress("DEPRECATION")
            val info = ctx.packageManager.getPackageArchiveInfo(f.path, 0)
            if (info == null) {
                f.delete()
                continue
            }
            val installed = installedVersion(ctx, info.packageName) ?: continue
            if (compare(parse(installed), parse(info.versionName ?: "")) >= 0) f.delete()
        }
    }

    /** False once [u]'s version (or newer) is installed. */
    fun stillNeeded(ctx: Context, u: Update): Boolean {
        val installed = installedVersion(ctx, u.packageName) ?: return true
        return compare(parse(u.latest), parse(installed)) > 0
    }

    // ------------------------------------------------------------------ helpers

    fun installedVersion(ctx: Context, pkg: String): String? = try {
        ctx.packageManager.getPackageInfo(pkg, 0).versionName ?: ""
    } catch (e: Exception) {
        null
    }

    /** The installed DriveDeck APK's ABI (versionCode = base * 10 + abi code, see app/build.gradle.kts). */
    private fun hostAbi(ctx: Context): String {
        val code = PackageInfoCompat.getLongVersionCode(ctx.packageManager.getPackageInfo(ctx.packageName, 0))
        return when ((code % 10).toInt()) {
            1 -> "armeabi-v7a"
            2 -> "x86"
            3 -> "arm64-v8a"
            4 -> "x86_64"
            else -> "universal"
        }
    }

    /** "1.0.1-debug" → [1, 0, 1]. */
    internal fun parse(v: String): List<Int> =
        Regex("""^\d+(?:\.\d+)*""").find(v.trim())?.value?.split('.')?.map { it.toIntOrNull() ?: 0 } ?: emptyList()

    internal fun compare(a: List<Int>, b: List<Int>): Int {
        for (i in 0 until maxOf(a.size, b.size)) {
            val c = a.getOrElse(i) { 0 }.compareTo(b.getOrElse(i) { 0 })
            if (c != 0) return c
        }
        return 0
    }

    private fun open(url: String): HttpURLConnection =
        (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 15_000
            readTimeout = 20_000
            instanceFollowRedirects = true
            setRequestProperty("User-Agent", "DriveDeck")
        }

    private fun get(url: String): String {
        val c = open(url)
        c.setRequestProperty("Accept", "application/vnd.github+json")
        try {
            if (c.responseCode !in 200..299) throw CheckFailed("HTTP ${c.responseCode}")
            return c.inputStream.bufferedReader().use { it.readText() }
        } finally {
            c.disconnect()
        }
    }
}
