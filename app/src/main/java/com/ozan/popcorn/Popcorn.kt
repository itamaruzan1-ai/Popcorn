package com.ozan.popcorn

import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.PixelFormat
import android.graphics.drawable.Drawable

/** Plain black, or nothing at all: the light comes from the pictures. */
class Glow(private val base: Int?, private val strength: Float = 1f) : Drawable() {
    override fun draw(c: Canvas) { base?.let(c::drawColor) }
    override fun setAlpha(a: Int) {}
    override fun setColorFilter(f: ColorFilter?) {}
    @Deprecated("Deprecated in Java") override fun getOpacity() = if (base == null) PixelFormat.TRANSLUCENT else PixelFormat.OPAQUE
}
