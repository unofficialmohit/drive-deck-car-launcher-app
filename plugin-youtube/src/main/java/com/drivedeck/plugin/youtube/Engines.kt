package com.drivedeck.plugin.youtube

import android.content.Context
import com.drivedeck.ytengine.NewPipeEngine
import com.drivedeck.ytengine.api.Engine
import dalvik.system.DexClassLoader
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest
import java.util.Locale

/**
 * The NewPipe engine in use: a downloaded engine pack when there is a working one,
 * else the copy built into this plugin. "Update sources" fetches newer packs, so a
 * NewPipeExtractor fix reaches the unit without rebuilding any APK.
 *
 * Packs are published as GitHub releases named yt-engine-v<NewPipe version> by
 * .github/workflows/yt-engine.yml: yt-engine.jar (dex) + yt-engine.json.
 */
internal object Engines {
    /** Where packs are published (GitHub releases API). */
    const val RELEASES = "https://api.github.com/repos/unofficialmohit/drive-deck-car-launcher-app/releases?per_page=40"

    @Volatile private var engine: Engine? = null
    @Volatile var info: String = ""
        private set

    private fun dir(c: Context) = File(c.filesDir, "engine").apply { mkdirs() }
    private fun jar(c: Context) = File(dir(c), "yt-engine.jar")
    private fun meta(c: Context) = File(dir(c), "yt-engine.json")

    /** Background thread. */
    @Synchronized
    fun get(c: Context): Engine {
        engine?.let { return it }
        val e = loadPack(c) ?: NewPipeEngine().also { info = it.version() + " (built in)" }
        runCatching { e.init(Locale.getDefault().language, Locale.getDefault().country) }
        engine = e
        return e
    }

    private fun loadPack(c: Context): Engine? {
        val m = runCatching { JSONObject(meta(c).readText()) }.getOrNull() ?: return null
        val f = jar(c)
        if (m.optInt("api") != Engine.API || !f.isFile) return null
        // Never run a pack older than the engine built into this plugin.
        if (compareVersions(m.optString("newpipe"), builtInNewPipe()) < 0) { discard(c); return null }
        return runCatching {
            val e = instantiate(c, f, m.getString("class"))
            info = e.version() + " (updated, build ${m.optInt("build")})"
            e
        }.getOrElse { discard(c); null }
    }

    private fun instantiate(c: Context, f: File, cls: String): Engine {
        f.setReadOnly() // Android 14+ refuses writable dex files.
        val opt = File(c.codeCacheDir, "engine-opt").apply { mkdirs() }
        val loader = PackLoader(f.path, opt.path, Engines::class.java.classLoader!!)
        return loader.loadClass(cls).getDeclaredConstructor().newInstance() as Engine
    }

    private fun discard(c: Context) {
        jar(c).delete(); meta(c).delete()
    }

    fun builtInNewPipe() = NewPipeEngine().version().substringAfter(' ').trim()

    /** "v0.27.1" vs "v0.28.0": negative when a is older. */
    fun compareVersions(a: String, b: String): Int {
        fun parts(s: String) = s.trimStart('v', 'V').split('.', '-').map { it.toIntOrNull() ?: 0 }
        val x = parts(a); val y = parts(b)
        for (i in 0 until maxOf(x.size, y.size)) {
            val d = x.getOrElse(i) { 0 } - y.getOrElse(i) { 0 }
            if (d != 0) return d
        }
        return 0
    }

    /**
     * Background thread. Looks for a newer engine pack, tests it and switches to it.
     * Returns a line for the user.
     */
    fun update(c: Context): String {
        val releases = JSONArray(Net.get(RELEASES, mapOf("Accept" to "application/vnd.github+json")))
        var best: JSONObject? = null
        var bestKey = ""
        for (i in 0 until releases.length()) {
            val r = releases.getJSONObject(i)
            val tag = r.optString("tag_name")
            if (!tag.startsWith("yt-engine-") || r.optBoolean("draft")) continue
            val v = tag.removePrefix("yt-engine-")
            if (best == null || compareVersions(v, bestKey) > 0) { best = r; bestKey = v }
        }
        best ?: return "No engine updates published yet. Using ${info.ifBlank { "the built-in engine" }}."
        fun asset(name: String) = best.optJSONArray("assets")?.let { a ->
            (0 until a.length()).map { a.getJSONObject(it) }.firstOrNull { it.optString("name") == name }?.optString("browser_download_url")
        }
        val metaUrl = asset("yt-engine.json") ?: return "The latest engine release is incomplete."
        val jarUrl = asset("yt-engine.jar") ?: return "The latest engine release is incomplete."
        val m = JSONObject(Net.get(metaUrl))
        if (m.optInt("api") != Engine.API) return "A newer engine needs a newer YouTube plugin (engine API ${m.optInt("api")})."

        val current = runCatching { JSONObject(meta(c).readText()) }.getOrNull()
        val newVersion = m.optString("newpipe")
        val currentVersion = current?.optString("newpipe") ?: builtInNewPipe()
        val cmp = compareVersions(newVersion, currentVersion)
        val newer = cmp > 0 || (cmp == 0 && current != null && m.optInt("build") > current.optInt("build"))
        if (!newer) return "Up to date: ${info.ifBlank { "NewPipeExtractor $currentVersion" }}."

        val tmp = File(dir(c), "download.jar").apply { delete() }
        if (!Net.fetch(jarUrl, tmp)) return "Couldn't download the engine."
        val sha = MessageDigest.getInstance("SHA-256").digest(tmp.readBytes()).joinToString("") { "%02x".format(it) }
        if (!sha.equals(m.optString("sha256"), ignoreCase = true)) { tmp.delete(); return "The download was damaged; try again." }

        // Test it before switching: a search must work.
        val test = File(dir(c), "test-${System.currentTimeMillis()}.jar")
        tmp.renameTo(test)
        val ok = runCatching {
            val e = instantiate(c, test, m.getString("class"))
            e.init(Locale.getDefault().language, Locale.getDefault().country)
            JSONObject(e.search("music", null)).getJSONArray("items").length() > 0
        }.getOrDefault(false)
        if (!ok) { test.delete(); return "NewPipeExtractor $newVersion didn't work here; keeping ${info.ifBlank { "the current engine" }}." }

        synchronized(this) {
            jar(c).apply { setWritable(true); delete() }
            test.renameTo(jar(c))
            meta(c).writeText(m.toString())
            engine = null
            info = ""
        }
        dir(c).listFiles()?.filter { it.name.startsWith("test-") }?.forEach { it.delete() }
        get(c)
        return "Updated to NewPipeExtractor $newVersion."
    }

    /** Back to the engine built into this plugin. */
    @Synchronized
    fun reset(c: Context) {
        discard(c)
        engine = null
        info = ""
    }

    /**
     * Loads the pack's own classes first (its NewPipe, Rhino, jsoup…), but the Engine
     * interface from this plugin, so the two sides agree on it.
     */
    private class PackLoader(dex: String, opt: String, private val plugin: ClassLoader) :
        DexClassLoader(dex, opt, null, plugin) {
        override fun loadClass(name: String, resolve: Boolean): Class<*> {
            if (name.startsWith("com.drivedeck.ytengine.api.")) return plugin.loadClass(name)
            synchronized(this) {
                findLoadedClass(name)?.let { return it }
                if (!name.startsWith("java.") && !name.startsWith("android.")) {
                    try { return findClass(name) } catch (_: ClassNotFoundException) {}
                }
                return super.loadClass(name, resolve)
            }
        }
    }
}
