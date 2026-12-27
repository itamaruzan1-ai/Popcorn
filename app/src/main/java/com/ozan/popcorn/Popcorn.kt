package com.ozan.popcorn

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RadialGradient
import android.graphics.Shader
import android.graphics.drawable.Drawable
import android.os.SystemClock
import android.view.View
import kotlin.math.PI
import kotlin.math.sin
import kotlin.random.Random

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

/** Popcorn jumps out of the bucket while something loads. Moves only while it is on the screen. */
class PopcornView(c: Context) : View(c) {
    private class Kernel(val art: Int) { var born = 0L; var side = 0f; var up = 0f; var spin = 0f; var size = 1f; var life = 1f }

    private val bucket = BitmapFactory.decodeResource(resources, R.drawable.bucket)
    private val art: List<Bitmap> = listOf(R.drawable.kernel1, R.drawable.kernel2, R.drawable.kernel3, R.drawable.kernel4).map { BitmapFactory.decodeResource(resources, it) }
    private val kernels = List(9) { Kernel(it % 4) }
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
    private val at = Matrix()
    private var began = 0L

    override fun onMeasure(w: Int, h: Int) = setMeasuredDimension(dp(300), dp(236))

    private fun launch(k: Kernel, now: Long) {
        k.born = now; k.side = Random.nextFloat() * 2 - 1; k.up = 0.75f + Random.nextFloat() * 0.35f
        k.spin = (Random.nextFloat() - 0.5f) * 620; k.size = 0.55f + Random.nextFloat() * 0.3f; k.life = 1.05f + Random.nextFloat() * 0.35f
    }

    override fun onDraw(c: Canvas) {
        val now = SystemClock.uptimeMillis()
        if (began == 0L) { began = now; kernels.forEachIndexed { i, k -> launch(k, now + i * 150L) } }
        val t = (now - began) / 1000f
        val wide = dp(104).toFloat(); val tall = wide * bucket.height / bucket.width
        val left = (width - wide) / 2; val top = height - tall - dp(4); val mouth = top + tall * 0.24f
        for (k in kernels) {
            val s = (now - k.born) / 1000f
            if (s < 0) continue
            if (s > k.life) { launch(k, now + Random.nextLong(60, 420)); continue }
            val p = s / k.life
            val x = width / 2f + k.side * (dp(18) + dp(112) * p)
            val y = mouth - 4 * dp(112) * k.up * p * (1 - p) + dp(70) * p * p
            val b = art[k.art]; val size = dp(52) * k.size / b.width
            at.reset(); at.postTranslate(-b.width / 2f, -b.height / 2f); at.postRotate(k.spin * p); at.postScale(size, size); at.postTranslate(x, y)
            paint.alpha = (255 * minOf(1f, p / 0.08f, (1 - p) / 0.25f)).toInt().coerceIn(0, 255)
            c.drawBitmap(b, at, paint)
        }
        // The bucket trembles a little with the popping.
        val beat = sin(t * 2 * PI.toFloat() * 3.1f) * 0.5f + sin(t * 2 * PI.toFloat() * 4.7f) * 0.5f
        val k = wide / bucket.width
        paint.alpha = 255
        c.save(); c.translate(left + wide / 2, top + tall); c.rotate(beat * 0.9f); c.scale(k * (1 + 0.008f * beat), k * (1 - 0.012f * beat))
        c.drawBitmap(bucket, -bucket.width / 2f, -bucket.height.toFloat(), paint); c.restore()
        if (isShown) postInvalidateOnAnimation()
    }
}
