package com.drivedeck.launcher.ui

import android.content.Context
import android.graphics.Typeface
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.core.content.res.ResourcesCompat
import com.drivedeck.launcher.R

/**
 * The single bundled font family (Barlow Semi Condensed, OFL).
 *
 * Bundled fonts in XML (android:fontFamily="@font/…") only work natively on
 * API 26+, and we deliberately don't ship AppCompat. So typefaces are loaded
 * once here and applied in code: any TextView whose style says
 * textStyle="bold" gets the real SemiBold cut, everything else Regular.
 */
object Fonts {
    @Volatile private var regular: Typeface? = null
    @Volatile private var semiBold: Typeface? = null

    fun regular(context: Context): Typeface =
        regular ?: load(context, R.font.barlow_regular).also { regular = it }

    fun semiBold(context: Context): Typeface =
        semiBold ?: load(context, R.font.barlow_semibold).also { semiBold = it }

    private fun load(context: Context, res: Int): Typeface =
        ResourcesCompat.getFont(context.applicationContext, res) ?: Typeface.DEFAULT

    /** Walks [root] once (at inflate time) and assigns the bundled typefaces. */
    fun applyTo(root: View) {
        when (root) {
            is TextView -> {
                val bold = root.typeface?.isBold == true
                // Set without a style so Android never fakes a bold.
                root.typeface = if (bold) semiBold(root.context) else regular(root.context)
            }
            is ViewGroup -> for (i in 0 until root.childCount) applyTo(root.getChildAt(i))
        }
    }
}
