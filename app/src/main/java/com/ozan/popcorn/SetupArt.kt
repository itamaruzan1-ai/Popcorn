package com.ozan.popcorn

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.graphics.PorterDuffColorFilter
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.os.SystemClock
import android.view.View
import androidx.core.graphics.ColorUtils
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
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

private fun art(c: Context, n: String): Bitmap? = runCatching { c.assets.open("room/$n.webp").use { BitmapFactory.decodeStream(it) } }.getOrNull()

/** The room, with the TV in it and the light around, as it will be while a film plays. It was drawn twice, once by the white lamp and once by the light that
 *  colours it, and here the two are laid over each other as light is: each as strong as it is now, and the second in its colour. */
class RoomView(c: Context) : View(c) {
    private val p = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG); private val box = RectF(); private val tv = RectF(); private val m = Matrix()
    private val add = android.graphics.PorterDuffXfermode(android.graphics.PorterDuff.Mode.ADD)
    private val white = art(c, "white"); private val strip = art(c, "strip"); private val above = art(c, "ring")
    /** What is chosen now. */
    var on = false; var scene = false; var soft = false; var ring = false
    private class Shot(val picture: Bitmap, val tint: Int, val light: Float)
    private var shots = emptyList<Shot>(); private val film = 0xFFFFB66E.toInt()
    private var lamp = 1f; private var glow = 0f; private var up = 0f; private var tint = film; private var last = 0L; private val born = SystemClock.uptimeMillis()

    /** Scenes out of films that stand on the home page. The light of each is worked out as it is in a film that plays. */
    fun films(scope: CoroutineScope, paths: List<String>) = scope.launch {
        for (path in paths.shuffled().take(9)) {
            val b = (coil.Coil.imageLoader(context).execute(coil.request.ImageRequest.Builder(context).data(Tmdb.image(path, "w780")).allowHardware(false).build()).drawable as? android.graphics.drawable.BitmapDrawable)?.bitmap ?: continue
            val h = withContext(Dispatchers.Default) { val s = Bitmap.createScaledBitmap(b, 48, 27, true); val px = IntArray(48 * 27); s.getPixels(px, 0, 48, 0, 0, 48, 27); Ambience.colour(px, 48, 27, false) } ?: continue
            // One that is all grey, or like the one before it, tells nothing here.
            if (h.sat < 45 || shots.lastOrNull()?.let { l -> val a = FloatArray(3); Color.colorToHSV(l.tint, a); kotlin.math.abs(a[0] - h.hue).let { min(it, 360 - it) } < 35 } == true) continue
            shots = shots + Shot(b, 0xFF000000.toInt() or h.rgb, h.strip / 55f); if (shots.size >= 5) break
        }
    }
    private fun lay(c: Canvas, b: Bitmap?, color: Int, k: Float) {
        if (b == null || k <= 0.004f) return
        fun part(s: Int) = ((color shr s and 255) * min(1f, k)).toInt()
        p.xfermode = add; p.alpha = 255; p.colorFilter = PorterDuffColorFilter(Color.rgb(part(16), part(8), part(0)), android.graphics.PorterDuff.Mode.MULTIPLY); c.drawBitmap(b, null, box, p); p.colorFilter = null; p.xfermode = null
    }
    private fun picture(c: Canvas, b: Bitmap, a: Float) { val k = max(tv.width() / b.width, tv.height() / b.height); m.setScale(k, k); m.postTranslate(tv.centerX() - b.width * k / 2, tv.centerY() - b.height * k / 2); p.alpha = (255 * a).toInt(); c.drawBitmap(b, m, p); p.alpha = 255 }
    override fun onDraw(c: Canvas) {
        val now = SystemClock.uptimeMillis(); val step = if (last == 0L) 1f else min(1f, (now - last) / 650f); last = now; val t = (now - born) / 4500f; val n = t.toInt(); val k = ((t - n - 0.78f) / 0.22f).coerceIn(0f, 1f)
        val a = shots.getOrNull(n % max(1, shots.size)); val b = shots.getOrNull((n + 1) % max(1, shots.size))
        val want = if (scene && a != null && b != null) ColorUtils.blendARGB(a.tint, b.tint, k) else film; val light = if (scene && a != null && b != null) 0.62f + 0.38f * (a.light + (b.light - a.light) * k) else 0.8f
        lamp += ((if (on) 0f else 1f) - lamp) * step; glow += ((if (!on) 0f else light * (if (soft) 0.45f else 1f)) - glow) * step; tint = ColorUtils.blendARGB(tint, want, step)
        up += ((if (ring) glow else 0f) - up) * step
        val w = width.toFloat(); val h = height.toFloat(); val long = max(w, h * 1600 / 512); val high = long * 512 / 1600; box.set((w - long) / 2, (h - high) / 2, (w + long) / 2, (h + high) / 2)
        c.drawColor(Color.BLACK); lay(c, white, 0xFFFFFFFF.toInt(), 0.06f + 0.94f * lamp); val pale = ColorUtils.blendARGB(tint, Color.WHITE, 0.6f); lay(c, strip, tint, glow); lay(c, strip, pale, glow * 0.16f); lay(c, above, tint, up); lay(c, above, pale, up * 0.16f)
        tv.set(box.left + long * 0.35478f, box.top + high * 0.17991f, box.left + long * 0.64522f, box.top + high * 0.69044f)
        c.save(); c.clipRect(tv); if (a != null) { picture(c, a.picture, 1f); if (b != null && k > 0) picture(c, b.picture, k) }; c.restore()
        if (isShown) postInvalidateOnAnimation()
    }
}

/** A phone and a TV, and what goes between them when they know each other. */
class PairView(c: Context) : View(c) {
    var met = false
    private val p = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG); private val box = RectF(); private val picture by lazy { art(c, if (met) "pair-on" else "pair-off") }
    private val green = 0xFF34C759.toInt(); private val halo = Paint(Paint.DITHER_FLAG).apply { shader = RadialGradient(0f, 0f, 1f, intArrayOf(0xB034C759.toInt(), 0x3034C759, 0x0034C759), floatArrayOf(0f, 0.4f, 1f), Shader.TileMode.CLAMP) }
    override fun onDraw(c: Canvas) {
        val w = width.toFloat(); val h = height.toFloat(); val high = w * 440 / 1600; box.set(0f, (h - high) / 2, w, (h + high) / 2); picture?.let { c.drawBitmap(it, null, box, p) }
        // From the phone to the TV, in a low arc.
        val from = w * FROM; val to = w * TO; val y = box.top + high * 0.47f; val t = SystemClock.uptimeMillis() / 2600f
        fun at(u: Float) = floatArrayOf(from + (to - from) * u, y - high * 0.13f * sin(u * PI.toFloat()))
        for (i in 0..26) { val u = i / 26f; val q = at(u); p.color = if (met) green else 0xFFFFFFFF.toInt(); p.alpha = ((if (met) 70 else 34) * sin((0.12f + 0.76f * u) * PI.toFloat())).toInt(); c.drawCircle(q[0], q[1], high * 0.006f, p) }
        if (met) for (i in 0 until 3) {
            val u = (t + i / 3f) % 1f; val fade = sin(u * PI.toFloat()).coerceIn(0f, 1f)
            for (j in 0 until 7) { val q = at((u - j * 0.014f).coerceAtLeast(0f)); val k = fade * (1 - j / 7f); if (j == 0) { c.save(); c.translate(q[0], q[1]); val s = high * 0.085f; c.scale(s, s); halo.alpha = (255 * fade).toInt(); c.drawRect(-1f, -1f, 1f, 1f, halo); c.restore() }; p.color = ColorUtils.blendARGB(green, Color.WHITE, if (j == 0) 0.75f else 0.2f); p.alpha = (255 * k * (if (j == 0) 1f else 0.5f)).toInt(); c.drawCircle(q[0], q[1], high * 0.0135f * (1 - j * 0.09f), p) }
        }
        p.alpha = 255; if (isShown && met) postInvalidateOnAnimation()
    }
    private companion object { const val FROM = 0.705f; const val TO = 0.45f }
}
