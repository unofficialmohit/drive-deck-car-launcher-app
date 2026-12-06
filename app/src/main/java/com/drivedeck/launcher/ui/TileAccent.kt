package com.drivedeck.launcher.ui

import android.content.res.ColorStateList
import android.graphics.drawable.GradientDrawable
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import androidx.core.graphics.ColorUtils
import com.drivedeck.launcher.R

/**
 * Tile icons (and their soft square behind) follow the live accent, which is
 * the speed colour when Speed colours is on. Icons are collected once per
 * screen; each update is just a tint + a colour set (cheap enough per frame).
 */
object TileAccent {

    fun collect(root: View): List<ImageView> {
        val out = ArrayList<ImageView>()
        fun walk(v: View) {
            if (v.id == R.id.tile_icon && v is ImageView) {
                val d = v.resources.displayMetrics.density
                v.background = GradientDrawable().apply { cornerRadius = 14 * d } // own copy to recolour
                out += v
            }
            if (v is ViewGroup) for (i in 0 until v.childCount) walk(v.getChildAt(i))
        }
        walk(root)
        return out
    }

    fun apply(icons: List<ImageView>, color: Int) {
        val tint = ColorStateList.valueOf(color)
        val chip = ColorUtils.setAlphaComponent(color, 0x26)
        for (v in icons) {
            v.imageTintList = tint
            (v.background as? GradientDrawable)?.setColor(chip)
        }
    }
}
