package com.drivedeck.plugin.lyrics

import android.content.Context
import com.drivedeck.plugin.api.PluginContract
import com.drivedeck.plugin.api.PluginTrack
import java.io.File
import java.security.MessageDigest

/**
 * Settings and downloaded lyrics. Preferences are stored by DriveDeck (it
 * redirects plugin preferences); files go to the folder DriveDeck gives the
 * plugin (context.filesDir), so saved lyrics work offline.
 */
internal object LyricsStore {

    // ------------------------------------------------------------------ settings

    private fun host(ctx: Context) = ctx.getSharedPreferences(PluginContract.SHARED_PREFS, Context.MODE_PRIVATE)
    private fun prefs(ctx: Context) = ctx.getSharedPreferences("lyrics", Context.MODE_PRIVATE)

    /** DriveDeck reads this to show the lyrics button on the local player. */
    fun enabled(ctx: Context) = host(ctx).getBoolean(PluginContract.PREF_LYRICS_ENABLED, true)

    fun setEnabled(ctx: Context, on: Boolean) = host(ctx).edit().putBoolean(PluginContract.PREF_LYRICS_ENABLED, on).apply()

    /** "Check online for lyrics". Off by default: song names only leave the unit when asked. */
    fun online(ctx: Context) = prefs(ctx).getBoolean("online", false)

    /** Turning online on with no provider selected selects the first one (at least one is required). */
    fun setOnline(ctx: Context, on: Boolean) {
        val e = prefs(ctx).edit().putBoolean("online", on)
        if (on && Provider.entries.none { providerOn(ctx, it) }) e.putBoolean("p_" + Provider.entries.first().key, true)
        e.apply()
    }

    fun providerOn(ctx: Context, p: Provider) = prefs(ctx).getBoolean("p_" + p.key, true)

    /** @return false (and changes nothing) when [p] is the last provider left on. */
    fun setProvider(ctx: Context, p: Provider, on: Boolean): Boolean {
        if (!on && Provider.entries.none { it != p && providerOn(ctx, it) }) return false
        prefs(ctx).edit().putBoolean("p_" + p.key, on).apply()
        return true
    }

    /** Providers to search: empty while online is off. */
    fun activeProviders(ctx: Context): List<Provider> =
        if (!online(ctx)) emptyList() else Provider.entries.filter { providerOn(ctx, it) }

    // ------------------------------------------------------------------ saved lyrics

    private fun dir(ctx: Context) = File(ctx.filesDir, "lyrics").apply { mkdirs() }

    /** Same song, same file: keyed by normalised title + artist (MediaStore ids change on rescans). */
    private fun file(ctx: Context, t: PluginTrack): File {
        val key = Search.norm(t.title) + "|" + Search.norm(t.artist)
        val hash = MessageDigest.getInstance("SHA-1").digest(key.toByteArray()).joinToString("") { "%02x".format(it) }
        return File(dir(ctx), "$hash.lrc")
    }

    class Saved(val lyrics: Lyrics, val provider: String?)

    fun load(ctx: Context, t: PluginTrack): Saved? = runCatching {
        val f = file(ctx, t)
        if (!f.isFile) return null
        val text = f.readText()
        val provider = PROVIDER_TAG.find(text)?.groupValues?.get(1)
        LyricsReader.parseLrc(text).takeIf { it.lines.isNotEmpty() }?.let { Saved(it, provider) }
    }.getOrNull()

    /** Saves LRC or plain text; the provider goes in an LRC tag the parser skips. */
    fun save(ctx: Context, t: PluginTrack, text: String, provider: String): Boolean = runCatching {
        file(ctx, t).writeText("[re:DriveDeck $provider]\n[ti:${t.title}]\n[ar:${t.artist}]\n$text")
        true
    }.getOrDefault(false)

    fun delete(ctx: Context, t: PluginTrack) = file(ctx, t).delete()

    fun savedCount(ctx: Context) = dir(ctx).listFiles()?.count { it.name.endsWith(".lrc") } ?: 0

    fun deleteAll(ctx: Context) = dir(ctx).listFiles()?.forEach { it.delete() }

    private val PROVIDER_TAG = Regex("""\[re:DriveDeck ([^\]]+)]""")
}
