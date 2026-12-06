package com.grant.routecollector.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import com.google.android.gms.maps.model.BitmapDescriptor
import com.google.android.gms.maps.model.BitmapDescriptorFactory
import kotlin.math.roundToInt

/** Shared, high-contrast pins; no emoji font or network image dependency. */
internal class RoadMarkerIcons(private val density: Float) {
    private val cache = mutableMapOf<String, BitmapDescriptor>()

    fun icon(kind: String, fallbackHue: Float): BitmapDescriptor {
        val symbol = when (kind) {
            "deer_zone_enter" -> "deer"
            "passing_zone_start", "passing_zone_end" -> "passing"
            else -> return BitmapDescriptorFactory.defaultMarker(fallbackHue)
        }
        return cache.getOrPut(symbol) { draw(symbol) }
    }

    private fun draw(symbol: String): BitmapDescriptor {
        val width = (44 * density).roundToInt().coerceAtLeast(1)
        val height = (54 * density).roundToInt().coerceAtLeast(1)
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.scale(width / 44f, height / 54f)
        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
        val pin = Path().apply {
            moveTo(22f, 52f)
            cubicTo(17f, 44f, 2f, 33f, 2f, 21f)
            cubicTo(2f, -4f, 42f, -4f, 42f, 21f)
            cubicTo(42f, 33f, 27f, 44f, 22f, 52f)
            close()
        }
        p.color = if (symbol == "deer") Color.rgb(255, 166, 45) else Color.rgb(32, 54, 49)
        canvas.drawPath(pin, p)
        p.color = Color.WHITE
        p.style = Paint.Style.STROKE
        p.strokeWidth = 2f
        canvas.drawPath(pin, p)
        p.style = Paint.Style.FILL
        if (symbol == "passing") {
            // Two opposite traffic directions, distinct from the blue vehicle pin.
            p.color = Color.WHITE
            p.strokeWidth = 3f
            p.style = Paint.Style.STROKE
            canvas.drawLine(15f, 31f, 15f, 10f, p)
            canvas.drawLine(15f, 10f, 9f, 16f, p)
            canvas.drawLine(15f, 10f, 21f, 16f, p)
            canvas.drawLine(29f, 10f, 29f, 31f, p)
            canvas.drawLine(29f, 31f, 23f, 25f, p)
            canvas.drawLine(29f, 31f, 35f, 25f, p)
        } else {
            // A dark deer silhouette: body, neck, head, legs and branching antlers.
            p.color = Color.rgb(48, 35, 22)
            canvas.drawOval(8f, 19f, 27f, 28f, p)
            canvas.drawPath(Path().apply {
                moveTo(23f, 24f); lineTo(24f, 14f); lineTo(30f, 12f)
                lineTo(30f, 20f); lineTo(26f, 27f); close()
            }, p)
            canvas.drawOval(26f, 11f, 35f, 17f, p)
            canvas.drawPath(Path().apply {
                moveTo(10f, 23f); lineTo(6f, 17f); lineTo(13f, 20f); close()
            }, p)
            p.style = Paint.Style.STROKE
            p.strokeWidth = 1.9f
            canvas.drawLine(12f, 25f, 10f, 34f, p)
            canvas.drawLine(16f, 26f, 18f, 34f, p)
            canvas.drawLine(23f, 25f, 22f, 34f, p)
            canvas.drawLine(26f, 24f, 28f, 33f, p)
            canvas.drawLine(29f, 12f, 26f, 5f, p)
            canvas.drawLine(27f, 8f, 23f, 6f, p)
            canvas.drawLine(31f, 12f, 34f, 5f, p)
            canvas.drawLine(33f, 8f, 37f, 7f, p)
        }
        return BitmapDescriptorFactory.fromBitmap(bitmap)
    }
}
