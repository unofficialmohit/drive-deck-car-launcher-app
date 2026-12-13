package com.drivedeck.launcher.plugin

import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.drawable.Drawable
import com.drivedeck.plugin.api.DriveDeckPlugin
import com.drivedeck.plugin.api.PluginContract
import dalvik.system.PathClassLoader

/** An installed plugin APK, as shown on the Plugins screen. */
class PluginInfo(
    val packageName: String,
    val name: String,
    val description: String,
    val icon: Drawable?,
    /** One-colour tile icon (the plugin's META_ICON, else DriveDeck's own for its plugins). */
    val tileIcon: Drawable?,
    val entryClass: String,
    val versionName: String,
    /** API 2: optional view for the music screen (e.g. a visualizer). */
    val musicViewClass: String?,
    /** API 3: optional full-screen lyrics view, opened from the music player. */
    val lyricsClass: String?,
    /** API 4: view drawn behind every screen. */
    val backgroundClass: String?,
    /** API 5: the plugin plays songs into DriveDeck's player (gives the music screen its Online tab). */
    val media: Boolean,
    /** API 7: a VideoProvider class other plugins can play videos with. */
    val videoPlayerClass: String? = null,
    internal val apkPath: String,
    internal val nativeDir: String?,
)

/**
 * Finds and loads plugin APKs.
 *
 * Trust: only plugins signed with the same key as DriveDeck are listed, so a
 * random app can't inject code into the launcher.
 *
 * Isolation: each plugin gets its own class loader. Only the plugin API
 * (com.drivedeck.plugin.api) is shared with DriveDeck; everything else the
 * plugin bundles (Kotlin, AndroidX, …) comes from the plugin's own APK, so it
 * can't clash with DriveDeck's minified copies.
 */
object Plugins {

    fun scan(context: Context): List<PluginInfo> {
        val pm = context.packageManager
        val services = try {
            pm.queryIntentServices(Intent(PluginContract.ACTION), PackageManager.GET_META_DATA)
        } catch (e: Exception) {
            emptyList()
        }
        return services.mapNotNull { ri ->
            val si = ri.serviceInfo ?: return@mapNotNull null
            val meta = si.metaData ?: return@mapNotNull null
            val entry = meta.getString(PluginContract.META_ENTRY) ?: return@mapNotNull null
            val api = meta.getInt(PluginContract.META_API, 0)
            if (api < 1 || api > PluginContract.API_VERSION) return@mapNotNull null
            if (pm.checkSignatures(context.packageName, si.packageName) != PackageManager.SIGNATURE_MATCH) return@mapNotNull null
            val app = si.applicationInfo ?: return@mapNotNull null
            val res = runCatching { pm.getResourcesForApplication(app) }.getOrNull()
            val descRes = meta.getInt(PluginContract.META_DESCRIPTION, 0)
            PluginInfo(
                packageName = si.packageName,
                name = si.loadLabel(pm).toString(),
                description = if (descRes != 0 && res != null) runCatching { res.getString(descRes) }.getOrDefault("")
                else meta.getString(PluginContract.META_DESCRIPTION).orEmpty(),
                icon = runCatching { si.loadIcon(pm) }.getOrNull(),
                tileIcon = meta.getInt(PluginContract.META_ICON, 0).takeIf { it != 0 && res != null }
                    ?.let { id -> runCatching { res!!.getDrawable(id, null) }.getOrNull() }
                    ?: BUILT_IN_ICONS[si.packageName]?.let { context.getDrawable(it) },
                entryClass = entry,
                musicViewClass = meta.getString(PluginContract.META_MUSIC_VIEW),
                lyricsClass = meta.getString(PluginContract.META_LYRICS),
                backgroundClass = meta.getString(PluginContract.META_BACKGROUND),
                media = meta.getBoolean(PluginContract.META_MEDIA, false) || meta.getString(PluginContract.META_MEDIA) == "true",
                videoPlayerClass = meta.getString(PluginContract.META_VIDEO_PLAYER),
                versionName = runCatching { pm.getPackageInfo(si.packageName, 0).versionName }.getOrNull().orEmpty(),
                apkPath = app.sourceDir,
                nativeDir = app.nativeLibraryDir,
            )
        }.sortedBy { it.name.lowercase() }
    }

    /** [list] in the user's order (Settings → Display → Plugin order); the rest after, by name. */
    fun ordered(list: List<PluginInfo>, order: List<String>): List<PluginInfo> {
        if (order.isEmpty()) return list
        val pos = order.withIndex().associate { it.value to it.index }
        return list.sortedWith(compareBy<PluginInfo> { pos[it.packageName] ?: Int.MAX_VALUE }.thenBy { it.name.lowercase() })
    }

    /**
     * Context for the plugin's views: the plugin's resources + its class loader.
     * The plugin runs as DriveDeck's user, which can't write to the plugin's own
     * data folder, so preferences are kept in DriveDeck's, one set per plugin.
     */
    class PluginContext(base: Context, private val loader: ClassLoader, private val host: Context) : ContextWrapper(base) {
        override fun getClassLoader(): ClassLoader = loader
        override fun getApplicationContext(): Context = this
        override fun getSharedPreferences(name: String?, mode: Int) =
            host.getSharedPreferences("plugin_${packageName}_$name", Context.MODE_PRIVATE)
        // Same for files: a folder of DriveDeck's own per plugin.
        override fun getFilesDir(): java.io.File = java.io.File(host.filesDir, "plugin_$packageName").apply { mkdirs() }
        override fun getCacheDir(): java.io.File = java.io.File(host.cacheDir, "plugin_$packageName").apply { mkdirs() }
    }

    private val loaders = HashMap<String, ClassLoader>()

    /** Tile icons in DriveDeck's line style for the plugins from this project. */
    private val BUILT_IN_ICONS = mapOf(
        "com.drivedeck.plugin.compass" to com.drivedeck.launcher.R.drawable.ic_compass,
        "com.drivedeck.plugin.lyrics" to com.drivedeck.launcher.R.drawable.ic_lyrics,
        "com.drivedeck.plugin.online" to com.drivedeck.launcher.R.drawable.ic_online,
        "com.drivedeck.plugin.stopwatch" to com.drivedeck.launcher.R.drawable.ic_timer,
        "com.drivedeck.plugin.video" to com.drivedeck.launcher.R.drawable.ic_video,
        "com.drivedeck.plugin.pattern" to com.drivedeck.launcher.R.drawable.ic_pattern,
        "com.drivedeck.plugin.visualizer" to com.drivedeck.launcher.R.drawable.ic_visualizer,
    )

    private fun pluginPrefs(context: Context, info: PluginInfo) =
        context.getSharedPreferences("plugin_${info.packageName}_${PluginContract.SHARED_PREFS}", Context.MODE_PRIVATE)

    /** The plugin's "open the music view when idle" switch (default on). */
    fun autoMusicView(context: Context, info: PluginInfo): Boolean =
        pluginPrefs(context, info).getBoolean(PluginContract.PREF_AUTO_MUSIC_VIEW, true)

    /** The lyrics plugin's "Enable lyrics" switch (default on): shows the lyrics button. */
    /** Music-view plugin: close it when lyrics open (its "Hide during lyrics" setting). */
    fun hideForLyrics(context: Context, info: PluginInfo): Boolean =
        pluginPrefs(context, info).getBoolean(PluginContract.PREF_HIDE_FOR_LYRICS, true)

    fun lyricsEnabled(context: Context, info: PluginInfo): Boolean =
        pluginPrefs(context, info).getBoolean(PluginContract.PREF_LYRICS_ENABLED, true)

    /** How long the music screen must be untouched before that happens. */
    fun autoMusicViewDelayMs(context: Context, info: PluginInfo): Long =
        pluginPrefs(context, info).getInt(PluginContract.PREF_AUTO_MUSIC_VIEW_DELAY, PluginContract.AUTO_DELAY_DEFAULT_S)
            .coerceIn(PluginContract.AUTO_DELAY_MIN_S, PluginContract.AUTO_DELAY_MAX_S) * 1000L

    /** @return the plugin instance and the context its UI must use. Throws if it can't be loaded. */
    fun load(context: Context, info: PluginInfo, entryClass: String = info.entryClass): Pair<DriveDeckPlugin, Context> {
        val (obj, ctx) = loadClass(context, info, entryClass)
        return (obj as DriveDeckPlugin) to ctx
    }

    /** Any class from the plugin's APK (its plugin, video provider…), with the context it must use. */
    fun loadClass(context: Context, info: PluginInfo, entryClass: String): Pair<Any, Context> {
        val pkgContext = context.createPackageContext(info.packageName, Context.CONTEXT_INCLUDE_CODE or Context.CONTEXT_IGNORE_SECURITY)
        // One loader per installed APK: plugin state (static fields) survives leaving
        // and reopening the screen, and the dex is only opened once. An update
        // changes the APK path, so it gets a fresh loader.
        val loader = loaders.getOrPut(info.apkPath) {
            loaders.keys.removeAll { it.contains("/${info.packageName}-") } // old version of this plugin
            IsolatedLoader(info.apkPath, info.nativeDir, Plugins::class.java.classLoader!!)
        }
        val obj = loader.loadClass(entryClass).getDeclaredConstructor().newInstance()
        return obj to PluginContext(pkgContext, loader, context.applicationContext)
    }

    /** True if [obj]'s code comes from a plugin APK that is still installed (same version). */
    fun isLive(obj: Any, installed: List<PluginInfo>): Boolean {
        val loader = obj.javaClass.classLoader ?: return false
        if (loader !is IsolatedLoader) return true // not plugin code
        return installed.any { loaders[it.apkPath] === loader }
    }

    /**
     * Child-first loader: the plugin API comes from DriveDeck, everything else from
     * the plugin's APK, falling back to the Android framework.
     */
    private class IsolatedLoader(apk: String, native: String?, private val host: ClassLoader) :
        PathClassLoader(apk, native, Context::class.java.classLoader) {
        override fun loadClass(name: String, resolve: Boolean): Class<*> =
            if (name.startsWith("com.drivedeck.plugin.api.")) host.loadClass(name)
            else super.loadClass(name, resolve)
    }
}
