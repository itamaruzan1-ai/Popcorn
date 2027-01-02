package com.ozan.popcorn

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.os.SystemClock
import android.view.View
import androidx.core.graphics.ColorUtils
import kotlin.math.PI
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/** A faint light in the colours of the app, far behind the words. */
class Dusk(c: Context) : View(c) {
    private val p = Paint(Paint.DITHER_FLAG)
    private fun spot(c: Canvas, x: Float, y: Float, r: Float, color: Int) {
        p.shader = RadialGradient(x, y, r, intArrayOf(color, ColorUtils.setAlphaComponent(color, Color.alpha(color) * 2 / 5), ColorUtils.setAlphaComponent(color, 0)), floatArrayOf(0f, 0.45f, 1f), Shader.TileMode.CLAMP)
        c.drawRect(x - r, y - r, x + r, y + r, p)
    }
    override fun onDraw(c: Canvas) {
        c.drawColor(0xFF09090B.toInt()); val w = width.toFloat(); val h = height.toFloat()
        spot(c, w * 0.96f, h * 0.02f, w * 0.52f, 0x4AB5262E); spot(c, w * 0.1f, h * 1.02f, w * 0.5f, 0x3A6B3FA8); spot(c, w * 0.46f, h * -0.1f, w * 0.36f, 0x1EFFC64B)
    }
}

/** The room, with the TV in it and the light around, as it will be while a film plays. */
class RoomView(c: Context) : View(c) {
    private val p = Paint(Paint.ANTI_ALIAS_FLAG or Paint.DITHER_FLAG); private val box = RectF(); private val path = Path()
    /** What is chosen now. */
    var on = false; var scene = false; var soft = false
    private val film = 0xFF2A48F0.toInt()
    // A shot of a film and the light it makes: dusk on the sea, a forest, a street at night, a desert.
    private val shots = listOf(intArrayOf(0xFF2B1B4A.toInt(), 0xFFE2683C.toInt(), 0xFFFF7A3A.toInt()), intArrayOf(0xFF0B2A22.toInt(), 0xFF3F9A5C.toInt(), 0xFF35C46B.toInt()), intArrayOf(0xFF120E2E.toInt(), 0xFF8A2EA8.toInt(), 0xFFB13CF0.toInt()), intArrayOf(0xFF5A2A12.toInt(), 0xFFE8B25A.toInt(), 0xFFFFB03A.toInt()))
    private var lamp = 1f; private var glow = 0f; private var tint = film; private var last = 0L; private val born = SystemClock.uptimeMillis()

    private fun halo(c: Canvas, x: Float, y: Float, rx: Float, ry: Float, color: Int, a: Float) {
        if (a <= 0.01f) return
        p.shader = RadialGradient(0f, 0f, 1f, intArrayOf(ColorUtils.setAlphaComponent(color, (255 * a.coerceAtMost(1f)).toInt()), ColorUtils.setAlphaComponent(color, (140 * a.coerceAtMost(1f)).toInt()), ColorUtils.setAlphaComponent(color, 0)), floatArrayOf(0f, 0.5f, 1f), Shader.TileMode.CLAMP)
        c.save(); c.translate(x, y); c.scale(rx, ry); c.drawRect(-1f, -1f, 1f, 1f, p); c.restore(); p.shader = null
    }
    override fun onDraw(c: Canvas) {
        val now = SystemClock.uptimeMillis(); val step = if (last == 0L) 1f else min(1f, (now - last) / 700f); last = now
        val t = (now - born) / 1000f; val n = (t / 4).toInt(); val a = shots[n % shots.size]; val b = shots[(n + 1) % shots.size]; val k = (((t / 4 - n) * 4 - 3.2f) / 0.8f).coerceIn(0f, 1f)
        val want = if (scene) ColorUtils.blendARGB(a[2], b[2], k) else film
        lamp += ((if (on) 0f else 1f) - lamp) * step; glow += ((if (!on) 0f else if (soft) 0.5f else 1f) - glow) * step; tint = ColorUtils.blendARGB(tint, want, step)
        val w = width.toFloat(); val h = height.toFloat(); val floor = h * 0.8f
        // The wall and the floor, darker as the white lamp goes down.
        p.shader = LinearGradient(0f, 0f, 0f, floor, ColorUtils.blendARGB(0xFF101014.toInt(), 0xFF6B6259.toInt(), lamp), ColorUtils.blendARGB(0xFF17171C.toInt(), 0xFF8A7F73.toInt(), lamp), Shader.TileMode.CLAMP); c.drawRect(0f, 0f, w, floor, p)
        p.shader = LinearGradient(0f, floor, 0f, h, ColorUtils.blendARGB(0xFF0C0A0A.toInt(), 0xFF4A382B.toInt(), lamp), ColorUtils.blendARGB(0xFF060505.toInt(), 0xFF2E221A.toInt(), lamp), Shader.TileMode.CLAMP); c.drawRect(0f, floor, w, h, p); p.shader = null
        val tv = RectF(w / 2 - h * 0.5f, h * 0.2f, w / 2 + h * 0.5f, h * 0.2f + h * 0.5625f)
        // The ring of the ceiling, and the strip behind the TV.
        halo(c, w / 2, h * 0.02f, w * 0.62f, h * 0.7f, tint, glow * 0.6f); halo(c, w / 2, h * 0.02f, w * 0.5f, h * 0.7f, 0xFFFFE9C8.toInt(), lamp * 0.75f)
        halo(c, tv.centerX(), tv.centerY(), tv.width() * 1.05f, tv.height() * 1.2f, tint, glow * 0.95f)
        halo(c, w / 2, h * 0.97f, w * 0.42f, h * 0.17f, tint, glow * 0.42f)
        box.set(w / 2 - h * 0.2f, h * 0.015f, w / 2 + h * 0.2f, h * 0.085f); p.style = Paint.Style.STROKE; p.strokeWidth = h * 0.016f; p.color = ColorUtils.blendARGB(ColorUtils.blendARGB(0xFF3A3A40.toInt(), tint, glow), 0xFFFFF4DF.toInt(), lamp * 0.8f); c.drawOval(box, p); p.style = Paint.Style.FILL
        p.color = ColorUtils.blendARGB(0xFF2A2A2E.toInt(), 0xFFFFF7E8.toInt(), lamp); box.inset(h * 0.05f, h * 0.014f); c.drawOval(box, p)
        // The TV, with a film in it.
        p.color = 0xFF050506.toInt(); box.set(tv); box.inset(-h * 0.012f, -h * 0.012f); c.drawRoundRect(box, h * 0.02f, h * 0.02f, p)
        c.save(); c.clipRect(tv)
        val sky = ColorUtils.blendARGB(a[0], b[0], k); val low = ColorUtils.blendARGB(a[1], b[1], k)
        p.shader = LinearGradient(0f, tv.top, 0f, tv.bottom, sky, low, Shader.TileMode.CLAMP); c.drawRect(tv, p); p.shader = null
        halo(c, tv.left + tv.width() * 0.66f, tv.top + tv.height() * 0.62f, tv.height() * 0.5f, tv.height() * 0.5f, 0xFFFFF0D0.toInt(), 0.75f)
        p.color = ColorUtils.blendARGB(sky, Color.BLACK, 0.45f); path.reset(); path.moveTo(tv.left, tv.bottom); path.lineTo(tv.left, tv.top + tv.height() * 0.66f)
        for (i in 0..12) path.lineTo(tv.left + tv.width() * i / 12f, tv.top + tv.height() * (0.7f + 0.07f * sin(i * 1.7f + 1) + 0.04f * sin(i * 3.1f))); path.lineTo(tv.right, tv.bottom); path.close(); c.drawPath(path, p)
        p.color = ColorUtils.blendARGB(sky, Color.BLACK, 0.75f); path.reset(); path.moveTo(tv.left, tv.bottom); for (i in 0..12) path.lineTo(tv.left + tv.width() * i / 12f, tv.top + tv.height() * (0.86f + 0.05f * sin(i * 2.3f))); path.lineTo(tv.right, tv.bottom); path.close(); c.drawPath(path, p)
        c.restore()
        // A low cabinet, and the back of the couch.
        p.color = ColorUtils.blendARGB(0xFF131317.toInt(), 0xFF3B2D23.toInt(), lamp); box.set(w / 2 - h * 0.62f, floor - h * 0.022f, w / 2 + h * 0.62f, floor + h * 0.05f); c.drawRoundRect(box, h * 0.012f, h * 0.012f, p)
        val couch = ColorUtils.blendARGB(ColorUtils.blendARGB(0xFF070708.toInt(), tint, glow * 0.1f), 0xFF2F3540.toInt(), lamp); p.color = couch
        box.set(w / 2 - h * 0.7f, h * 0.905f, w / 2 + h * 0.7f, h * 1.2f); c.drawRoundRect(box, h * 0.06f, h * 0.06f, p)
        p.style = Paint.Style.STROKE; p.strokeWidth = h * 0.006f; p.color = ColorUtils.setAlphaComponent(ColorUtils.blendARGB(tint, 0xFFFFE9C8.toInt(), lamp), (120 * max(glow, lamp * 0.5f)).toInt()); c.drawArc(box.left, box.top, box.left + h * 0.12f, box.top + h * 0.12f, 180f, 90f, false, p); c.drawLine(box.left + h * 0.06f, box.top, box.right - h * 0.06f, box.top, p); c.drawArc(box.right - h * 0.12f, box.top, box.right, box.top + h * 0.12f, 270f, 90f, false, p); p.style = Paint.Style.FILL
        if (isShown) postInvalidateOnAnimation()
    }
}

/** A phone and a TV, and what goes between them when they know each other. */
class PairView(c: Context) : View(c) {
    var met = false
    private val p = Paint(Paint.ANTI_ALIAS_FLAG); private val box = RectF(); private val mark: Bitmap? = runCatching { android.graphics.drawable.BitmapDrawable::class.java.let { (c.packageManager.getApplicationIcon(c.packageName)).let { d -> Bitmap.createBitmap(192, 192, Bitmap.Config.ARGB_8888).also { b -> d.setBounds(0, 0, 192, 192); d.draw(Canvas(b)) } } } }.getOrNull()
    override fun onDraw(c: Canvas) {
        val w = width.toFloat(); val h = height.toFloat(); val m = h * 0.5f; val line = h * 0.016f
        fun body(l: Float, t: Float, r: Float, b: Float, q: Float) { box.set(l, t, r, b); p.style = Paint.Style.FILL; p.shader = LinearGradient(l, t, r, b, 0xFF2C2C33.toInt(), 0xFF141417.toInt(), Shader.TileMode.CLAMP); c.drawRoundRect(box, q, q, p); p.shader = null; p.style = Paint.Style.STROKE; p.strokeWidth = line; p.color = 0xFFD8D8DC.toInt(); c.drawRoundRect(box, q, q, p); p.style = Paint.Style.FILL }
        fun icon(x: Float, y: Float, s: Float) { mark?.let { box.set(x - s / 2, y - s / 2, x + s / 2, y + s / 2); p.alpha = 255; c.drawBitmap(it, null, box, p) } }
        // The phone stands on the right, the TV on the left.
        val px = w * 0.76f; val ph = h * 0.74f; val pw = ph * 0.49f; body(px - pw / 2, m - ph / 2, px + pw / 2, m + ph / 2, pw * 0.2f); p.color = 0xFFD8D8DC.toInt(); box.set(px - pw * 0.16f, m - ph / 2 + ph * 0.05f, px + pw * 0.16f, m - ph / 2 + ph * 0.085f); c.drawRoundRect(box, ph, ph, p); icon(px, m, pw * 0.5f)
        val tx = w * 0.28f; val th = h * 0.6f; val tw = th * 1.7f; body(tx - tw / 2, m - th / 2 - h * 0.04f, tx + tw / 2, m + th / 2 - h * 0.04f, h * 0.035f); p.color = 0xFFD8D8DC.toInt(); c.drawRect(tx - tw * 0.16f, m + th / 2 + h * 0.06f, tx + tw * 0.16f, m + th / 2 + h * 0.06f + line, p); c.drawRect(tx - line / 2, m + th / 2 - h * 0.03f, tx + line / 2, m + th / 2 + h * 0.06f, p); icon(tx, m - h * 0.04f, th * 0.42f)
        val from = px - pw / 2 - h * 0.1f; val to = tx + tw / 2 + h * 0.1f; val t = (SystemClock.uptimeMillis() % 1800) / 1800f
        for (i in 0 until 9) { val u = i / 8f; val x = from + (to - from) * u; val d = kotlin.math.abs(u - t); p.color = if (met) ColorUtils.blendARGB(0xFF2C6B3C.toInt(), 0xFF34C759.toInt(), (1 - d * 3).coerceIn(0f, 1f)) else 0xFF45454C.toInt(); c.drawCircle(x, m, h * 0.018f * (if (met) 1 + 0.5f * (1 - d * 3).coerceIn(0f, 1f) else 1f), p) }
        if (isShown && met) postInvalidateOnAnimation()
    }
}
