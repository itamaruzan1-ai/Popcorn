package com.ozan.popcorn

import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RadialGradient
import android.graphics.Shader
import android.graphics.drawable.Drawable

/** The violet light in two corners. Drawn, not a picture: smooth on a large screen and no memory at all. */
class Glow(private val base: Int?, private val strength: Float = 1f) : Drawable() {
    private val light = List(2) { Paint(Paint.DITHER_FLAG) }
    private var reach = 0f
    override fun onBoundsChange(b: android.graphics.Rect) {
        reach = b.width() * 0.46f
        listOf(b.right.toFloat() to b.top.toFloat(), b.left.toFloat() to b.bottom.toFloat()).forEachIndexed { i, (x, y) ->
            fun c(a: Int) = ((a * strength).toInt() shl 24) or 0x8A1FB8
            light[i].shader = RadialGradient(x, y, reach, intArrayOf(c(200), c(120), c(48), c(12), c(0)), floatArrayOf(0f, 0.25f, 0.55f, 0.8f, 1f), Shader.TileMode.CLAMP)
        }
    }
    override fun draw(c: Canvas) {
        base?.let(c::drawColor)
        val b = bounds
        c.drawRect(b.right - reach, b.top.toFloat(), b.right.toFloat(), b.top + reach, light[0])
        c.drawRect(b.left.toFloat(), b.bottom - reach, b.left + reach, b.bottom.toFloat(), light[1])
    }
    override fun setAlpha(a: Int) {}
    override fun setColorFilter(f: ColorFilter?) {}
    @Deprecated("Deprecated in Java") override fun getOpacity() = if (base == null) PixelFormat.TRANSLUCENT else PixelFormat.OPAQUE
}
