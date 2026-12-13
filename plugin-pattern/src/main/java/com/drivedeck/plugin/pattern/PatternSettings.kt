package com.drivedeck.plugin.pattern

import android.content.Context
import android.content.SharedPreferences

/**
 * Pattern choices, stored with DriveDeck's preferences (DriveDeck redirects
 * plugin preferences). The background view listens to these, so a change in
 * the settings page shows at once.
 */
internal object PatternSettings {

    /** Icon sets: outline vector icons, tinted to the pattern colour. */
    class IconSet(val key: String, val name: String, val drawables: IntArray)

    val SETS = listOf(
        IconSet(
            "drive", "Driving",
            intArrayOf(R.drawable.pi_car, R.drawable.pi_gauge, R.drawable.pi_map, R.drawable.pi_trips, R.drawable.po_fuel, R.drawable.po_traffic, R.drawable.po_road, R.drawable.po_wheel, R.drawable.po_compass, R.drawable.po_pin, R.drawable.po_bike, R.drawable.po_plane, R.drawable.po_key, R.drawable.po_signpost, R.drawable.po_parking, R.drawable.po_bus, R.drawable.po_flag, R.drawable.po_route),
        ),
        IconSet(
            "music", "Music",
            intArrayOf(R.drawable.pi_music, R.drawable.po_notes, R.drawable.po_note, R.drawable.po_headphones, R.drawable.po_mic, R.drawable.po_speaker, R.drawable.po_radio, R.drawable.po_vinyl, R.drawable.po_drum, R.drawable.po_piano, R.drawable.po_equalizer, R.drawable.po_play, R.drawable.po_cassette, R.drawable.po_volume),
        ),
        IconSet(
            "nature", "Nature",
            intArrayOf(R.drawable.po_pine, R.drawable.po_tree, R.drawable.po_leaf, R.drawable.po_tulip, R.drawable.po_flower, R.drawable.po_mountain, R.drawable.po_waves, R.drawable.po_cactus, R.drawable.po_mushroom, R.drawable.po_butterfly, R.drawable.po_bird, R.drawable.po_fish, R.drawable.po_paw, R.drawable.po_sprout, R.drawable.po_fire, R.drawable.po_palm),
        ),
        IconSet(
            "sky", "Sky & weather",
            intArrayOf(R.drawable.pi_sun, R.drawable.pi_moon, R.drawable.pi_star, R.drawable.po_sun2, R.drawable.po_cloud, R.drawable.po_rain, R.drawable.po_snow, R.drawable.po_bolt, R.drawable.po_drop, R.drawable.po_rainbow, R.drawable.po_sunset, R.drawable.po_umbrella, R.drawable.po_wind),
        ),
        IconSet(
            "fun", "Fun",
            intArrayOf(R.drawable.pi_smile, R.drawable.pi_heart, R.drawable.po_coffee, R.drawable.po_balloon, R.drawable.po_gift, R.drawable.po_camera, R.drawable.po_bulb, R.drawable.po_gamepad, R.drawable.po_trophy, R.drawable.po_crown, R.drawable.po_thumb, R.drawable.po_sparkle, R.drawable.po_icecream, R.drawable.po_pizza, R.drawable.po_paperplane, R.drawable.po_rocket, R.drawable.po_shades, R.drawable.po_home, R.drawable.po_globe, R.drawable.po_clock, R.drawable.po_anchor, R.drawable.po_smile2, R.drawable.po_wink),
        ),
    )

    val ICON_COUNT get() = SETS.sumOf { it.drawables.size }

    val DENSITY = arrayOf("Light", "Medium", "Busy")
    val SIZE = arrayOf("Small", "Medium", "Large")
    val VISIBILITY = arrayOf("Faint", "Normal", "Strong")

    fun prefs(ctx: Context): SharedPreferences = ctx.getSharedPreferences("pattern", Context.MODE_PRIVATE)

    fun enabled(ctx: Context) = prefs(ctx).getBoolean("enabled", true)
    fun setEnabled(ctx: Context, on: Boolean) = prefs(ctx).edit().putBoolean("enabled", on).apply()

    fun setOn(ctx: Context, key: String) = prefs(ctx).getBoolean("set_$key", true)

    /** @return false (nothing changed) when [key] is the last set left on. */
    fun setSet(ctx: Context, key: String, on: Boolean): Boolean {
        if (!on && SETS.none { it.key != key && setOn(ctx, it.key) }) return false
        prefs(ctx).edit().putBoolean("set_$key", on).apply()
        return true
    }

    fun density(ctx: Context) = prefs(ctx).getInt("density", 1).coerceIn(0, 2)
    fun setDensity(ctx: Context, v: Int) = prefs(ctx).edit().putInt("density", v).apply()

    fun size(ctx: Context) = prefs(ctx).getInt("size", 1).coerceIn(0, 2)
    fun setSize(ctx: Context, v: Int) = prefs(ctx).edit().putInt("size", v).apply()

    /** Mix small and large icons (on) or keep them all the same size (off). */
    fun randomSize(ctx: Context) = prefs(ctx).getBoolean("random_size", true)
    fun setRandomSize(ctx: Context, on: Boolean) = prefs(ctx).edit().putBoolean("random_size", on).apply()

    fun visibility(ctx: Context) = prefs(ctx).getInt("visibility", 1).coerceIn(0, 2)
    fun setVisibility(ctx: Context, v: Int) = prefs(ctx).edit().putInt("visibility", v).apply()

    fun animate(ctx: Context) = prefs(ctx).getBoolean("animate", true)
    fun setAnimate(ctx: Context, on: Boolean) = prefs(ctx).edit().putBoolean("animate", on).apply()

    fun animateSpeed(ctx: Context) = prefs(ctx).getBoolean("animate_speed", false)
    fun setAnimateSpeed(ctx: Context, on: Boolean) = prefs(ctx).edit().putBoolean("animate_speed", on).apply()

    /** Layout seed: "Shuffle" picks a new random arrangement. */
    fun seed(ctx: Context) = prefs(ctx).getInt("seed", 7)
    fun shuffle(ctx: Context) = prefs(ctx).edit().putInt("seed", (System.nanoTime() and 0x7fffffff).toInt()).apply()
}
