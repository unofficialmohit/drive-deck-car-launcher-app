package com.drivedeck.launcher.ui

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.util.AttributeSet
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import androidx.core.graphics.ColorUtils
import androidx.recyclerview.widget.RecyclerView
import com.drivedeck.launcher.R

/**
 * Makes XML layouts follow [Palette] without restarting the activity.
 *
 * Installed as the activity's LayoutInflater factory: every inflated view is
 * created here, and the colour roles it was given in XML (text colour, icon
 * tint, background colour or one of our background drawables) are recorded in
 * a view tag. [recolor] later re-applies those roles from the current palette.
 * A colour that code has changed since (e.g. the playing track in the accent
 * colour) is left alone, because it no longer matches what we last applied.
 */
object ThemeInflater : LayoutInflater.Factory2 {

    private const val ANDROID = "http://schemas.android.com/apk/res/android"
    private val PREFIXES = arrayOf("android.widget.", "android.view.", "android.webkit.")
    private val ctorCache = HashMap<String, java.lang.reflect.Constructor<out View>?>()
    private val SIG = arrayOf(Context::class.java, AttributeSet::class.java)

    // Neutral roles, matched against the default (XML) colours.
    private const val NONE = -1
    private val ROLE_IDS = intArrayOf(
        R.color.background, R.color.surface, R.color.raised, R.color.hairline,
        R.color.text_primary, R.color.text_secondary, R.color.text_muted, R.color.accent_copper,
    )
    private val DEFAULT_VALUES: IntArray = Palette.DEFAULT.let {
        intArrayOf(it.background, it.surface, it.raised, it.hairline, it.textPrimary, it.textSecondary, it.textMuted, it.accent)
    }

    private val THEMED_BACKGROUNDS = setOf(
        R.drawable.bg_tile, R.drawable.bg_tile_pressed_only, R.drawable.bg_row, R.drawable.bg_icon_button,
        R.drawable.bg_art, R.drawable.bg_map_button, R.drawable.bg_map_pill, R.drawable.bg_input,
        R.drawable.bg_pill_ghost, R.drawable.bg_chip, R.drawable.bg_pill_primary, R.drawable.bg_icon_chip,
    )

    private class Roles {
        var text = NONE
        var textApplied = 0
        var tint = NONE
        var tintApplied = 0
        var bgRole = NONE
        var bgDrawable = 0
        var bgApplied: Drawable? = null
        var paletteVersion: Palette.Colors = Palette.DEFAULT
    }

    fun install(inflater: LayoutInflater) {
        if (inflater.factory2 == null && inflater.factory == null) inflater.factory2 = this
    }

    override fun onCreateView(parent: View?, name: String, context: Context, attrs: AttributeSet): View? {
        val view = create(name, context, attrs) ?: return null
        register(view, attrs)
        return view
    }

    override fun onCreateView(name: String, context: Context, attrs: AttributeSet): View? =
        onCreateView(null, name, context, attrs)

    private fun create(name: String, context: Context, attrs: AttributeSet): View? {
        if (name.contains('.')) return construct(name, context, attrs)
        for (p in PREFIXES) construct(p + name, context, attrs)?.let { return it }
        return null
    }

    private fun construct(cls: String, context: Context, attrs: AttributeSet): View? {
        val ctor = ctorCache.getOrPut(cls) {
            try {
                Class.forName(cls, false, ThemeInflater::class.java.classLoader).asSubclass(View::class.java)
                    .getConstructor(*SIG).apply { isAccessible = true }
            } catch (e: Throwable) {
                null
            }
        } ?: return null
        return try {
            ctor.newInstance(context, attrs)
        } catch (e: Throwable) {
            null // let the framework inflate it (and report a real error if any)
        }
    }

    private fun roleOf(color: Int): Int {
        for (i in DEFAULT_VALUES.indices) if (DEFAULT_VALUES[i] == color) return i
        return NONE
    }

    private val BG_ATTR = intArrayOf(android.R.attr.background)

    private fun roleColor(role: Int) = Palette.color(ROLE_IDS[role])

    private fun register(view: View, attrs: AttributeSet) {
        val r = Roles()
        if (view is TextView) {
            r.text = roleOf(view.currentTextColor)
            r.textApplied = view.currentTextColor
        }
        if (view is ImageView) {
            view.imageTintList?.defaultColor?.let {
                r.tint = roleOf(it)
                r.tintApplied = it
            }
        }
        // Background set in the tag, or else through a style (e.g. Deck.MapButton).
        val bgRes = attrs.getAttributeResourceValue(ANDROID, "background", 0).takeIf { it != 0 }
            ?: if (attrs.styleAttribute != 0) {
                view.context.obtainStyledAttributes(attrs, BG_ATTR).run { getResourceId(0, 0).also { recycle() } }
            } else 0
        if (bgRes != 0) {
            if (bgRes in THEMED_BACKGROUNDS) {
                r.bgDrawable = bgRes
            } else {
                val bg = view.background
                if (bg is ColorDrawable) r.bgRole = roleOf(bg.color)
            }
            r.bgApplied = view.background
        }
        if (r.text == NONE && r.tint == NONE && r.bgRole == NONE && r.bgDrawable == 0) return
        view.setTag(R.id.theme_roles, r)
        if (Palette.current != Palette.DEFAULT) apply(view, r)
    }

    private fun apply(view: View, r: Roles) {
        val pal = Palette.current
        if (r.paletteVersion == pal) return
        r.paletteVersion = pal
        if (r.text != NONE && view is TextView && view.currentTextColor == r.textApplied) {
            val c = roleColor(r.text)
            view.setTextColor(c)
            r.textApplied = c
        }
        if (r.tint != NONE && view is ImageView && view.imageTintList?.defaultColor == r.tintApplied) {
            val c = roleColor(r.tint)
            view.imageTintList = ColorStateList.valueOf(c)
            r.tintApplied = c
        }
        if ((r.bgDrawable != 0 || r.bgRole != NONE) && view.background === r.bgApplied) {
            val d = if (r.bgDrawable != 0) ThemedDrawables.build(view.context, r.bgDrawable) else ColorDrawable(roleColor(r.bgRole))
            if (d != null) {
                view.background = d
                r.bgApplied = d
            }
        }
    }

    /** Sets one of the themed background drawables from code and keeps it themed. */
    fun setBackground(view: View, drawableId: Int) {
        val d = ThemedDrawables.build(view.context, drawableId) ?: return view.setBackgroundResource(drawableId)
        view.background = d
        val r = (view.getTag(R.id.theme_roles) as? Roles) ?: Roles().also { view.setTag(R.id.theme_roles, it) }
        r.bgDrawable = drawableId
        r.bgApplied = d
        r.paletteVersion = Palette.current
    }

    /** Re-applies the current palette to a whole view tree (cheap: tags only). */
    fun recolor(root: View) {
        (root.getTag(R.id.theme_roles) as? Roles)?.let { apply(root, it) }
        if (root is RecyclerView) {
            // Detached rows (cache, pool) would come back in old colours: drop them.
            val size = 2
            root.setItemViewCacheSize(0)
            root.setItemViewCacheSize(size)
            root.recycledViewPool.clear()
        }
        if (root is ViewGroup) for (i in 0 until root.childCount) recolor(root.getChildAt(i))
        root.invalidate()
    }
}

/** Code versions of the themed background drawables, built from the current palette. */
object ThemedDrawables {

    fun build(context: Context, id: Int): Drawable? {
        val d = context.resources.displayMetrics.density
        val p = Palette.current
        val hair = (1 * d).coerceAtLeast(1f).toInt()
        val panel = context.resources.getDimension(R.dimen.corner_panel)
        val pill = 999 * d
        fun shape(fill: Int, radius: Float = 0f, stroke: Int? = null, oval: Boolean = false) = GradientDrawable().apply {
            shape = if (oval) GradientDrawable.OVAL else GradientDrawable.RECTANGLE
            if (!oval) cornerRadius = radius
            setColor(fill)
            if (stroke != null) setStroke(hair, stroke)
        }
        fun states(pressed: Drawable, normal: Drawable, state: Int = android.R.attr.state_pressed) = StateListDrawable().apply {
            setEnterFadeDuration(60)
            setExitFadeDuration(250)
            addState(intArrayOf(state), pressed)
            addState(intArrayOf(), normal)
        }
        val clear = Color.TRANSPARENT
        val glass = ColorUtils.setAlphaComponent(p.surface, 0xE6)
        return when (id) {
            R.drawable.bg_tile -> states(
                shape(p.raised, panel, p.hairline),
                // Top-lit card: a touch lighter at the top, settling into the surface.
                GradientDrawable(
                    GradientDrawable.Orientation.TOP_BOTTOM,
                    intArrayOf(
                        ColorUtils.blendARGB(p.surface, p.textPrimary, 0.035f),
                        ColorUtils.blendARGB(p.surface, p.background, 0.35f),
                    ),
                ).apply { cornerRadius = panel; setStroke(hair, p.hairline) },
            )
            R.drawable.bg_icon_chip -> shape(ColorUtils.setAlphaComponent(p.accent, 0x26), 14 * d)
            R.drawable.bg_tile_pressed_only -> states(shape(p.surface, panel, p.hairline), ColorDrawable(clear))
            R.drawable.bg_row -> states(shape(p.surface, 10 * d), ColorDrawable(clear))
            R.drawable.bg_icon_button -> states(shape(p.raised, oval = true), ColorDrawable(clear))
            R.drawable.bg_art -> shape(p.raised, panel)
            R.drawable.bg_map_button -> states(shape(p.raised, stroke = p.textMuted, oval = true), shape(glass, stroke = p.hairline, oval = true))
            R.drawable.bg_map_pill -> shape(glass, pill, p.hairline)
            R.drawable.bg_input -> states(shape(p.surface, 12 * d, p.textMuted), shape(p.surface, 12 * d, p.hairline), android.R.attr.state_focused)
            R.drawable.bg_pill_ghost -> states(shape(p.raised, pill, p.hairline), shape(clear, pill, p.hairline))
            R.drawable.bg_chip -> StateListDrawable().apply {
                setEnterFadeDuration(60)
                setExitFadeDuration(200)
                addState(intArrayOf(android.R.attr.state_selected), shape(p.raised, pill, p.textMuted))
                addState(intArrayOf(android.R.attr.state_pressed), shape(p.surface, pill, p.hairline))
                addState(intArrayOf(), shape(clear, pill, p.hairline))
            }
            R.drawable.bg_pill_primary -> states(shape(ColorUtils.blendARGB(p.accent, Color.BLACK, 0.12f), pill), shape(p.accent, pill))
            else -> null
        }
    }
}
