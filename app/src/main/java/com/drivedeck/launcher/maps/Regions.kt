package com.drivedeck.launcher.maps

import android.content.Context
import com.drivedeck.launcher.R
import org.json.JSONObject

data class Region(val group: String, val name: String, val url: String, val size: Long) {
    val fileName: String get() = MapFiles.safeFileName(url.substringAfter("/maps/v5/").replace('/', '-'))
}

/** Bundled list of downloadable regions (res/raw/regions.json). */
object Regions {
    fun load(context: Context): List<Region> = try {
        val text = context.resources.openRawResource(R.raw.regions).bufferedReader().use { it.readText() }
        val arr = JSONObject(text).getJSONArray("regions")
        List(arr.length()) { i ->
            val o = arr.getJSONObject(i)
            Region(o.getString("group"), o.getString("name"), o.getString("url"), o.optLong("size", 0L))
        }
    } catch (e: Exception) {
        emptyList()
    }
}
