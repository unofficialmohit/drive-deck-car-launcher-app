package com.drivedeck.plugin.compass

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Typeface
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import com.drivedeck.plugin.api.DriveDeckPlugin
import com.drivedeck.plugin.api.PluginHost
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * A compass card that turns with the car's GPS heading (square, on the left) and
 * a left-aligned column of readouts: heading in degrees, direction, speed.
 */
class CompassPlugin : DriveDeckPlugin, PluginHost.Listener {

    private var host: PluginHost? = null
    private var dial: DialView? = null
    private var degrees: TextView? = null
    private var direction: TextView? = null
    private var speed: TextView? = null
    private val labels = ArrayList<TextView>()

    override fun createView(context: Context, host: PluginHost): View {
        this.host = host
        val dp = context.resources.displayMetrics.density
        labels.clear()

        fun label(text: String) = TextView(context).apply {
            this.text = text
            textSize = 12f
            typeface = Typeface.DEFAULT_BOLD
            letterSpacing = 0.12f
            labels += this
        }

        fun value(size: Float, bold: Boolean) = TextView(context).apply {
            textSize = size
            if (bold) typeface = Typeface.DEFAULT_BOLD
            fontFeatureSettings = "tnum"
            includeFontPadding = false
            maxLines = 1
        }

        val dial = DialView(context, dp).also { dial = it }
        val degrees = value(64f, true).also { degrees = it }
        val direction = value(20f, false).also { direction = it }
        val speed = value(30f, true).also { speed = it }

        val info = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.START or Gravity.CENTER_VERTICAL
            val wrap = ViewGroup.LayoutParams.WRAP_CONTENT
            addView(label("HEADING"))
            addView(degrees, LinearLayout.LayoutParams(wrap, wrap).apply { topMargin = (6 * dp).toInt() })
            addView(direction, LinearLayout.LayoutParams(wrap, wrap).apply { topMargin = (4 * dp).toInt() })
            addView(label("SPEED"), LinearLayout.LayoutParams(wrap, wrap).apply { topMargin = (32 * dp).toInt() })
            addView(speed, LinearLayout.LayoutParams(wrap, wrap).apply { topMargin = (6 * dp).toInt() })
        }

        val root = object : LinearLayout(context) {
            // The dial is a square as tall as the screen allows; the readouts take the rest.
            override fun onMeasure(widthSpec: Int, heightSpec: Int) {
                val w = MeasureSpec.getSize(widthSpec)
                val h = MeasureSpec.getSize(heightSpec)
                val side = min(h - paddingTop - paddingBottom, (w - paddingLeft - paddingRight) * 55 / 100).coerceAtLeast(0)
                (dial.layoutParams as LayoutParams).width = side
                super.onMeasure(widthSpec, heightSpec)
            }
        }.apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            val pad = (16 * dp).toInt()
            setPadding(pad, pad, pad, pad)
            addView(dial, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT))
            addView(info, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginStart = (48 * dp).toInt()
            })
        }
        onColorsChanged()
        onDriveUpdate(host.speedKmh(), host.bearing())
        return root
    }

    override fun onResume() {
        host?.addListener(this)
        host?.let { onDriveUpdate(it.speedKmh(), it.bearing()) }
    }

    override fun onPause() {
        host?.removeListener(this)
    }

    override fun onDestroy() {
        host?.removeListener(this)
        host = null
        dial = null
        degrees = null
        direction = null
        speed = null
        labels.clear()
    }

    override fun onDriveUpdate(speedKmh: Float?, bearing: Float?) {
        val host = host ?: return
        dial?.setBearing(bearing)
        if (bearing == null) {
            degrees?.text = "--°"
            direction?.text = "Waiting for GPS"
        } else {
            val b = ((bearing.roundToInt() % 360) + 360) % 360
            degrees?.text = "$b°"
            direction?.text = cardinalName(bearing)
        }
        speed?.text = when {
            speedKmh == null -> if (host.useMph()) "-- mph" else "-- km/h"
            host.useMph() -> "${(speedKmh * 0.621371f).roundToInt()} mph"
            else -> "${speedKmh.roundToInt()} km/h"
        }
    }

    override fun onColorsChanged() {
        val host = host ?: return
        degrees?.setTextColor(host.textPrimaryColor())
        speed?.setTextColor(host.textPrimaryColor())
        direction?.setTextColor(host.textSecondaryColor())
        labels.forEach { it.setTextColor(host.textSecondaryColor()) }
        dial?.setColors(host.surfaceColor(), host.textPrimaryColor(), host.textSecondaryColor(), host.accentColor())
    }

    private fun cardinalName(b: Float): String = arrayOf(
        "North", "North-east", "East", "South-east", "South", "South-west", "West", "North-west",
    )[(((b % 360f) + 360f) % 360f / 45f).roundToInt() % 8]

    /**
     * Compass card: rotates so N points to true north. Letters stay upright. The
     * fixed mark at the top and the arrow in the middle show the direction of travel.
     */
    private class DialView(context: Context, private val dp: Float) : View(context) {
        private val face = Paint(Paint.ANTI_ALIAS_FLAG)
        private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
        private val tick = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeCap = Paint.Cap.ROUND }
        private val letter = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textAlign = Paint.Align.CENTER
            typeface = Typeface.DEFAULT_BOLD
        }
        private val needle = Paint(Paint.ANTI_ALIAS_FLAG)
        private val path = Path()
        private var shown = 0f
        private var target = 0f
        private var primary = 0
        private var secondary = 0
        private var accent = 0
        private var hasFix = false

        fun setColors(surface: Int, primary: Int, secondary: Int, accent: Int) {
            face.color = surface
            this.primary = primary
            this.secondary = secondary
            this.accent = accent
            invalidate()
        }

        fun setBearing(b: Float?) {
            hasFix = b != null
            if (b != null) target = b
            invalidate()
        }

        override fun onDraw(canvas: Canvas) {
            // Ease along the shortest way round.
            var d = target - shown
            while (d > 180f) d -= 360f
            while (d < -180f) d += 360f
            shown += d * 0.2f
            if (abs(d) > 0.3f) postInvalidateOnAnimation() else shown = target

            val cx = width / 2f
            val cy = height / 2f
            val r = min(cx, cy) - 14 * dp // room for the fixed mark above the card
            if (r <= 0) return
            canvas.drawCircle(cx, cy, r, face)
            ring.color = secondary
            ring.alpha = 70
            ring.strokeWidth = 1.5f * dp
            canvas.drawCircle(cx, cy, r, ring)

            // Ticks every 5°, longer every 30°, longest at N/E/S/W.
            canvas.save()
            canvas.rotate(-shown, cx, cy)
            val outer = r - 8 * dp
            for (i in 0 until 72) {
                val deg = i * 5
                val len: Float
                when {
                    deg % 90 == 0 -> { len = 16 * dp; tick.strokeWidth = 3f * dp; tick.color = if (deg == 0) accent else primary; tick.alpha = 255 }
                    deg % 30 == 0 -> { len = 11 * dp; tick.strokeWidth = 2f * dp; tick.color = primary; tick.alpha = 200 }
                    else -> { len = 6 * dp; tick.strokeWidth = 1.3f * dp; tick.color = secondary; tick.alpha = 140 }
                }
                canvas.drawLine(cx, cy - outer, cx, cy - outer + len, tick)
                canvas.rotate(5f, cx, cy)
            }
            canvas.restore()

            // N / E / S / W, upright, centred on their spot inside the ticks.
            letter.textSize = r * 0.17f
            val fm = letter.fontMetrics
            val centreShift = -(fm.ascent + fm.descent) / 2f
            val at = r * 0.64f
            val names = arrayOf("N", "E", "S", "W")
            for (i in 0 until 4) {
                val a = Math.toRadians((i * 90f - shown).toDouble())
                val x = cx + at * sin(a).toFloat()
                val y = cy - at * cos(a).toFloat()
                letter.color = if (i == 0) accent else primary
                canvas.drawText(names[i], x, y + centreShift, letter)
            }

            // Fixed mark at the top, just outside the card: the way the car is heading.
            needle.color = accent
            needle.alpha = if (hasFix) 255 else 90
            path.reset()
            path.moveTo(cx, cy - r + 2 * dp)
            path.lineTo(cx - 8 * dp, cy - r - 11 * dp)
            path.lineTo(cx + 8 * dp, cy - r - 11 * dp)
            path.close()
            canvas.drawPath(path, needle)

            // Travel arrow in the middle.
            path.reset()
            path.moveTo(cx, cy - r * 0.36f)
            path.lineTo(cx + r * 0.13f, cy + r * 0.16f)
            path.lineTo(cx, cy + r * 0.06f)
            path.lineTo(cx - r * 0.13f, cy + r * 0.16f)
            path.close()
            canvas.drawPath(path, needle)
        }
    }
}
