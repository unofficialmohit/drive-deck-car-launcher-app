package com.drivedeck.launcher.map

import android.graphics.Paint
import android.graphics.Path
import org.mapsforge.core.graphics.Canvas
import org.mapsforge.core.model.BoundingBox
import org.mapsforge.core.model.LatLong
import org.mapsforge.core.model.Point
import org.mapsforge.core.model.Rotation
import org.mapsforge.core.util.MercatorProjection
import org.mapsforge.map.android.graphics.AndroidGraphicFactory
import org.mapsforge.map.layer.Layer

/**
 * The car: an arrow rotated to the GPS bearing, tinted with the live accent,
 * on a soft halo. Drawn on Mapsforge's render thread, so state is volatile
 * and nothing is allocated in [draw].
 */
class PositionLayer(density: Float) : Layer() {

    @Volatile private var position: LatLong? = null
    @Volatile private var bearing: Float? = null
    @Volatile private var accent: Int = 0xFFE0A96D.toInt()
    @Volatile private var outlineColor: Int = OUTLINE_DARK
    @Volatile private var stale = false

    private val size = 13f * density
    private val haloRadius = 26f * density

    private val arrow = Path().apply {
        moveTo(0f, -size)
        lineTo(size * 0.72f, size * 0.85f)
        lineTo(0f, size * 0.42f)
        lineTo(-size * 0.72f, size * 0.85f)
        close()
    }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val outline = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2f * density
        strokeJoin = Paint.Join.ROUND
        color = OUTLINE_DARK
    }
    private val halo = Paint(Paint.ANTI_ALIAS_FLAG)
    private val dotRadius = 7f * density

    fun update(lat: Double?, lon: Double?, bearingDeg: Float?, isStale: Boolean) {
        position = if (lat != null && lon != null) LatLong(lat, lon) else null
        bearing = bearingDeg
        stale = isStale
        requestRedraw()
    }

    fun setAccent(color: Int) {
        if (color == accent) return
        accent = color
        requestRedraw()
    }

    fun setLight(light: Boolean) {
        val c = if (light) OUTLINE_LIGHT else OUTLINE_DARK
        if (c == outlineColor) return
        outlineColor = c
        requestRedraw()
    }

    override fun draw(boundingBox: BoundingBox, zoomLevel: Byte, canvas: Canvas, topLeftPoint: Point, rotation: Rotation) {
        val pos = position ?: return
        val mapSize = MercatorProjection.getMapSize(zoomLevel, displayModel.tileSize)
        val pixel = MercatorProjection.getPixel(pos, mapSize)
        val x = (pixel.x - topLeftPoint.x).toFloat()
        val y = (pixel.y - topLeftPoint.y).toFloat()

        val c = AndroidGraphicFactory.getCanvas(canvas)
        val color = if (stale) 0xFF565F6B.toInt() else accent
        halo.color = (color and 0x00FFFFFF) or 0x38000000
        c.drawCircle(x, y, haloRadius, halo)
        fill.color = color
        outline.color = outlineColor

        val b = bearing
        if (b == null) {
            // Parked / heading unknown: a dot instead of an arrow.
            c.drawCircle(x, y, dotRadius, fill)
            c.drawCircle(x, y, dotRadius, outline)
            return
        }
        c.save()
        c.translate(x, y)
        c.rotate(b)
        c.drawPath(arrow, fill)
        c.drawPath(arrow, outline)
        c.restore()
    }

    companion object {
        private const val OUTLINE_DARK = 0xFFEDE8E0.toInt()
        private const val OUTLINE_LIGHT = 0xFFFFFFFF.toInt()
    }
}
