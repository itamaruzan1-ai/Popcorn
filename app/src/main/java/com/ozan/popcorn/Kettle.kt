package com.ozan.popcorn

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapShader
import android.graphics.Camera
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.drawable.BitmapDrawable
import android.os.SystemClock
import android.view.View
import coil.imageLoader
import coil.request.ImageRequest
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.cos
import kotlin.math.sqrt
import kotlin.random.Random

/** The same small physics as on the phone: kernels leave the pot, fall, bump into each other, roll and come to rest on the floor. */
class Corns {
    class Kernel(var x: Float, var y: Float, var vx: Float, var vy: Float, val radius: Float, val scale: Float, var angle: Float, var spin: Float, val kind: Int) {
        var px = x; var py = y; var asleep = false; var still = 0f; var out = false; var eaten = false; var leap = -1f
        fun wake() { asleep = false; still = 0f }
    }
    val kernels = ArrayList<Kernel>(MOST)
    var popping = true
    /** Only getting warm: now and then one jumps out and stays on the floor. */
    var simmering = true
    private var width = 0f; private var height = 0f; private val pot = RectF()
    private var clock = 0f; private var nextBurst = 0.35f; private var surge = 0; private var last = 0L

    private companion object {
        const val MOST = 170; const val STEP = 1f / 120; const val CELL = 32f; const val COLUMNS = 36; const val ROWS = 30; const val PER = 8; const val LEFT = 0.37f       // the crank is only on the right
    }
    private val grid = ShortArray(COLUMNS * ROWS * PER); private val filled = ByteArray(COLUMNS * ROWS)
    private fun r(a: Float, b: Float) = a + Random.nextFloat() * (b - a)
    private fun side() = if (Random.nextBoolean()) 1f else -1f

    fun reset() { kernels.clear(); clock = 0f; nextBurst = 0.35f; surge = 0; last = 0; popping = true }

    /** After a hiccup it slows down instead of jumping. */
    fun advance(now: Long, w: Float, h: Float, p: RectF) {
        if (w < 50 || h < 50) return
        width = w; height = h; pot.set(p)
        var passed = min(0.034f, if (last == 0L) 0f else (now - last) / 1000f); last = now
        while (passed >= STEP * 0.5f) {
            clock += STEP; burst(); tick(STEP)
            var i = kernels.size - 1; while (i >= 0) { if (kernels[i].eaten) kernels.removeAt(i); i-- }
            passed -= STEP
        }
    }

    private fun burst() {
        if (!popping) return
        if (simmering) { if (clock > nextBurst) { jumpOut(); nextBurst = clock + r(1.1f, 2.8f) }; return }
        while (clock > nextBurst) {
            repeat(Random.nextInt(1, 5)) { pop() }
            surge = max(0, surge - 1)
            nextBurst += if (surge > 0) 0.05f else if (clock < 5) 0.12f + r(0f, 0.24f) else 0.18f + r(0f, 0.4f)
        }
    }
    /** All that lay on the floor flies up, first what is near the pot, and from now on they pop without a stop. */
    fun boil() {
        if (!simmering) return
        simmering = false; surge = 9; nextBurst = clock + 0.12f
        for (k in kernels) k.leap = clock + abs(k.x - pot.centerX()) / 1500 + r(0f, 0.08f)
    }

    private fun jumpOut() {
        if (kernels.size > 40) return
        val g = 1.5f * height; val wide = pot.width(); val s = side(); val scale = r(0.85f, 1.2f); val x = pot.centerX() + s * wide * r(0.05f, 0.2f)
        val up = sqrt(2 * g * r(0.2f, 0.32f) * wide)
        kernels += Kernel(x, pot.top + pot.height() * 0.16f, s * (wide * 0.56f - abs(x - pot.centerX())) / (2 * up / g) * r(1.02f, 1.4f), -up, 11.5f * scale, scale, r(0f, 6.28f), s * r(3f, 9f), Random.nextInt(16))
    }
    private fun pop() {
        if (kernels.size >= MOST) return
        val g = 1.5f * height; val wide = pot.width(); val scale = r(0.8f, 1.2f); val up = sqrt(2 * g * (60 + r(0f, 330f))); val air = 2 * up / g
        // Most go over the edge; one in seven falls back in.
        val far = if (Random.nextFloat() < 0.14f) r(0f, 0.2f) * wide else wide * 0.58f + Random.nextFloat() * max(20f, width * 0.6f - wide * 0.58f)
        kernels += Kernel(pot.centerX() + r(-45f, 45f), pot.centerY() - 60 + r(0f, 60f), side() * far / air, -up, 11.5f * scale, scale, r(0f, 6.28f), r(-8f, 8f), kernels.size % 16)
    }

    private fun tick(h: Float) {
        val g = 1.5f * height; val k = kernels
        for (a in k) {
            a.px = a.x; a.py = a.y
            if (a.leap >= 0 && a.leap <= clock) {
                a.leap = -1f; a.out = true; a.wake()
                a.vy = -sqrt(2 * g * height * r(0.12f, 0.42f))
                // Under the pot only as high as its bottom, beside it as high as they like.
                val room = height - pot.bottom - 24
                if (abs(a.x - pot.centerX()) < pot.width() * 0.62f && room > 30) a.vy = -sqrt(2 * g * room * r(0.4f, 0.85f))
                a.vx = r(-70f, 70f); a.spin = r(-10f, 10f)
            }
            if (a.asleep) continue
            a.vy += g * h; a.x += a.vx * h; a.y += a.vy * h; a.angle += a.spin * h
        }
        for (pass in 0 until 3) { bump(pass == 0); walls(); potWalls() }
        for (a in k) if (!a.asleep) {
            // At rest the speed is what really moved, so a heap doesn't tremble.
            val mx = (a.x - a.px) / h; val my = (a.y - a.py) / h; val moved = sqrt(mx * mx + my * my)
            if (moved < sqrt(a.vx * a.vx + a.vy * a.vy)) { a.vx = (mx + a.vx) / 2; a.vy = (my + a.vy) / 2 }
            a.still = if (moved < 14) a.still + h else 0f
            if (a.still > 0.3f) { a.asleep = true; a.vx = 0f; a.vy = 0f; a.spin = 0f }
        }
    }

    private fun cell(x: Float, y: Float): Int {
        if (x <= -60 || y <= -300) return -1
        val c = ((x + 60) / CELL).toInt(); val r = ((y + 300) / CELL).toInt()
        return if (c < COLUMNS && r < ROWS) r * COLUMNS + c else -1
    }
    private fun bump(first: Boolean) {
        filled.fill(0); val k = kernels
        for (i in k.indices) { val at = cell(k[i].x, k[i].y); if (at >= 0 && filled[at] < PER) { grid[at * PER + filled[at]] = i.toShort(); filled[at]++ } }
        for (i in k.indices) {
            if (k[i].asleep) continue           // two that rest have nothing to say to each other; the other one asks
            val at = cell(k[i].x, k[i].y); if (at < 0) continue
            val c = at % COLUMNS; val r = at / COLUMNS
            for (rr in max(0, r - 1)..min(ROWS - 1, r + 1)) for (cc in max(0, c - 1)..min(COLUMNS - 1, c + 1)) {
                val o = rr * COLUMNS + cc
                for (n in 0 until filled[o]) { val j = grid[o * PER + n].toInt(); if (j != i && (k[j].asleep || j > i)) pair(k[i], k[j], first) }
            }
        }
    }
    private fun pair(a: Kernel, b: Kernel, first: Boolean) {
        if ((a.vy < 0 || b.vy < 0) && a.y < pot.bottom + 20) return         // on the way up they pass each other
        var dx = b.x - a.x; var dy = b.y - a.y; val reach = a.radius + b.radius; val d2 = dx * dx + dy * dy
        if (d2 >= reach * reach || d2 < 1e-6f) return
        val d = sqrt(d2); val over = reach - d; dx /= d; dy /= d
        val rx = b.vx - a.vx; val ry = b.vy - a.vy
        if (sqrt(rx * rx + ry * ry) > 140 || over > 4) { if (a.asleep) a.wake(); if (b.asleep) b.wake() }
        val wa = if (a.asleep) 0f else 1f; val wb = if (b.asleep) 0f else 1f; val sum = wa + wb
        if (sum == 0f) return
        val push = over * 0.9f / sum
        a.x -= dx * push * wa; a.y -= dy * push * wa; b.x += dx * push * wb; b.y += dy * push * wb
        if (!first) return
        val along = rx * dx + ry * dy; val tx = -dy; val ty = dx; val slip = rx * tx + ry * ty
        if (along < 0) { val hit = -1.18f * along / sum; a.vx -= hit * dx * wa; a.vy -= hit * dy * wa; b.vx += hit * dx * wb; b.vy += hit * dy * wb }
        val rub = -0.35f * slip / sum
        a.vx -= rub * tx * wa; a.vy -= rub * ty * wa; b.vx += rub * tx * wb; b.vy += rub * ty * wb
        if (wa > 0) a.spin += (-slip / a.radius - a.spin) * 0.2f
        if (wb > 0) b.spin += (-slip / b.radius - b.spin) * 0.2f
    }
    private fun walls() {
        for (a in kernels) if (!a.asleep) {
            val r = a.radius
            if (a.y > height - r) { a.y = height - r; if (a.vy > 0) a.vy = if (a.vy > 90) -a.vy * 0.28f else 0f; a.vx *= 0.9f; a.spin += (a.vx / r - a.spin) * 0.3f }
            if (a.x < r - 6) { a.x = r - 6; if (a.vx < 0) a.vx *= -0.3f }
            if (a.x > width + 6 - r) { a.x = width + 6 - r; if (a.vx > 0) a.vx *= -0.3f }
        }
    }
    /** The mouth takes what falls into it; the edge and the sides throw off what comes from outside. */
    private fun potWalls() {
        val middle = pot.centerX(); val wide = pot.width(); val rim = pot.top + pot.height() * 0.085f
        for (a in kernels) {
            if (a.asleep || a.eaten) continue
            val r = a.radius; val dx = a.x - middle
            if (!a.out) {
                if (!(a.vy > 0 && a.y > rim - r * 0.3f && a.py <= a.y)) continue
                if (abs(dx) < wide * 0.33f) { if (a.y > rim + r) a.eaten = true; continue }
                a.out = true
            }
            val half = wide * (if (dx < 0) LEFT else 0.5f) + r * 0.8f; val up = rim - r * 0.5f; val down = pot.bottom + r * 0.8f
            if (abs(dx) >= half || a.y <= up || a.y >= down) continue
            val toSide = half - abs(dx); val toTop = a.y - up; val toFloor = down - a.y; val way = if (dx < 0) -1f else 1f
            if (toTop < toSide && toTop < toFloor) { a.y = up; if (a.vy > 0) a.vy *= -0.35f; a.vx = way * max(130f, abs(a.vx)) }
            else if (toFloor < toSide) { a.y = down; if (a.vy < 0) a.vy *= -0.2f }
            else { a.x = middle + way * half; if (a.vx * way < 0) a.vx *= -0.3f }
        }
    }
}

/**
 * Corn is thrown into a kettle that gets warm; now and then one pops out and stays on the floor. When there is something to show the kettle jumps, what lay on the
 * floor flies up and the rest pops after it. With a film, its poster stands beside the kettle, and at the end it grows toward you and the film opens from it.
 */
class KettleView(c: Context, private val film: Boolean = false) : View(c) {
    private val back: Bitmap by lazy { BitmapFactory.decodeResource(resources, R.drawable.pot) }; private val front: Bitmap by lazy { BitmapFactory.decodeResource(resources, R.drawable.pot_front) }
    /** The corn of the illustrator, sixteen of them. */
    private val near by lazy { List(16) { i -> context.assets.open("bag/k%02d.webp".format(java.util.Locale.US, i + 1)).use { BitmapFactory.decodeStream(it) } } }
    private val grains get() = small
    private val small by lazy { near.map { Bitmap.createScaledBitmap(it, dp(46), dp(46), true) } }
    /** The other look of the same wait, when it was chosen in the settings. */
    private var bag: Bag? = null
    /** Also without a film the bag is heard: when somebody wants to get to know it. */
    var aloud = false; set(v) { if (field != v) { field = v; rest() } }
    override fun onDetachedFromWindow() { super.onDetachedFromWindow(); rest() }
    /** Its pictures aren't needed while the film plays. */
    fun rest() { bag?.close(); bag = null }
    private val world = Corns()
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG); private val at = Matrix(); private val box = RectF(); private val pot = RectF(); private val card = RectF()
    private val warm = Paint(Paint.DITHER_FLAG).apply { shader = RadialGradient(0f, 0f, 1f, intArrayOf(0xCCFF731A.toInt(), 0x33FF520D, 0x00FF520D), floatArrayOf(0f, 0.5f, 1f), Shader.TileMode.CLAMP) }
    private val light = Paint(Paint.DITHER_FLAG).apply { shader = RadialGradient(0f, 0f, 1f, intArrayOf(0xB39933FF.toInt(), 0x409933FF, 0x009933FF), floatArrayOf(0f, 0.6f, 1f), Shader.TileMode.CLAMP) }
    private val picture = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG); private var art: Bitmap? = null; private var artUrl: String? = null; private var artAt = 0L; private val camera = Camera()
    private var begun = 0L; private var start = 0L; private var finale = 0L; private var luck = Random.nextInt(5000)

    /** Trouble: the poster alone. */
    var cold = false; set(v) { if (field != v) { field = v; invalidate() } }
    var hot = false; private set
    fun boil(on: Boolean) {
        if (on == hot) return
        hot = on; if (on) { start = SystemClock.uptimeMillis(); world.boil() } else world.simmering = true
        invalidate()
    }
    val bare get() = art == null
    fun poster(path: String?) {
        val url = Tmdb.image(path, "w500"); if (url == artUrl) return
        artUrl = url; art = null; picture.shader = null
        if (url != null) context.imageLoader.enqueue(ImageRequest.Builder(context).data(url).allowHardware(false).target { d ->
            if (artUrl == url) (d as? BitmapDrawable)?.bitmap?.let { art = it; artAt = SystemClock.uptimeMillis(); picture.shader = BitmapShader(it, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP); invalidate() }
        }.build())
    }
    fun again() { if ((bag != null) != Bag.chosen) { bag?.close(); bag = if (Bag.chosen) Bag(context, film || aloud) else null } else bag?.reset(); world.reset(); world.simmering = true; hot = false; begun = 0; finale = 0; cold = false; luck = Random.nextInt(5000); invalidate() }
    /** The poster grows once. How long it takes. */
    fun open(): Long { if (finale == 0L) { finale = SystemClock.uptimeMillis(); world.popping = false }; invalidate(); return if (bag == null) 720 else 1060 }

    private fun chance(i: Int, salt: Double): Float { val v = sin(i * 12.9898 + salt * 78.233) * 43758.5453; return (v - floor(v)).toFloat() }
    private fun clamp(x: Float) = min(1f, max(0f, x))

    private fun place(w: Float, h: Float) {
        val pw = h * (if (film) 0.57f else 0.62f) * (if (bag == null) 1f else 1.14f); val ph = pw * (if (bag == null) 443f / 1100 else 0.522f)
        if (film) {
            val high = h * 0.7f; val wide = high / 1.5f; val top = h * 0.035f
            card.set(w / 2 - wide - 26, top, w / 2 - 26, top + high); val gap = if (bag == null) 26 else 40; pot.set(w / 2 + gap, card.bottom - ph, w / 2 + gap + pw, card.bottom)
        } else { val b = h * 0.6f; pot.set((w - pw) / 2 + pw * 0.06f, b - ph, (w + pw) / 2 + pw * 0.06f, b) }
    }
    private fun stamp(c: Canvas, b: Bitmap, x: Float, y: Float, turn: Float, size: Float, alpha: Float = 1f) {
        val k = size / b.width
        at.setTranslate(-b.width / 2f, -b.height / 2f); at.postRotate(turn * 57.29578f); at.postScale(k, k); at.postTranslate(x, y)
        paint.alpha = (255 * clamp(alpha)).toInt(); c.drawBitmap(b, at, paint)
    }
    private fun kettle(c: Canvas, b: Bitmap, t: Float, since: Float, alpha: Float) {
        val shake = if (hot && finale == 0L) 1f else 0f; val jump = if (hot && since < 0.34f) 16 * sin(since / 0.34f * PI.toFloat()) else 0f
        c.save(); c.translate(shake * 0.8f * sin(t * 61), -jump); c.rotate(shake * 0.7f * sin(t * 47), pot.centerX(), pot.centerY())
        paint.alpha = (255 * clamp(alpha)).toInt(); c.drawBitmap(b, null, pot, paint); c.restore()
    }

    override fun onDraw(c: Canvas) {
        val now = SystemClock.uptimeMillis(); if (begun == 0L) begun = now
        val d = resources.displayMetrics.density; val w = width / d; val h = height / d
        c.save(); c.scale(d, d); place(w, h)
        val t = (now - begun) / 1000f; val since = if (hot) (now - start) / 1000f else 0f; val e = if (finale > 0) (now - finale) / 1000f else -1f; val stay = 1 - clamp(e / 0.3f)
        val sack = bag
        if (!cold && sack != null) {
            sack.advance(now, hot, e); val p = 0.5f + 0.5f * sin(t * (if (hot) 5f else 2.1f)); val left = 1 - clamp((e - Bag.LATE) / 0.3f)
            c.save(); c.translate(pot.centerX(), pot.bottom - pot.height() * 0.15f); c.scale(pot.width() * 0.8f, pot.height() * 0.6f); warm.alpha = (255 * clamp((0.5f + 0.25f * p) * left)).toInt(); c.drawRect(-1f, -1f, 1f, 1f, warm); c.restore()
            sack.draw(c, pot, now, e); sack.corn(c, pot, h, e, false)
        } else if (!cold) {
            world.advance(now, w, h, pot)
            // The heat under it, breathing; a flash when it boils over.
            val flash = if (hot) 1.4f * exp(-since * 3.2f) else 0f; val p = 0.5f + 0.5f * sin(t * (if (hot) 5f else 2.1f)) + flash
            c.save(); c.translate(pot.centerX(), pot.bottom); c.scale(pot.width() * 0.8f * (1 + 0.5f * flash), pot.height() * 0.65f * (1 + 0.5f * flash)); warm.alpha = (255 * clamp((0.55f + 0.3f * p) * stay)).toInt(); c.drawRect(-1f, -1f, 1f, 1f, warm); c.restore()
            kettle(c, back, t, since, stay)
            if (stay > 0) corn(c, w, t, since, stay)
            val go = 1 - clamp((e - 0.15f) / 0.45f)
            for (k in world.kernels) stamp(c, small[k.kind], k.x, k.y, k.angle, 40 * k.scale, go)
            kettle(c, front, t, since, stay)
            if (hot) atGlass(c, w, h, since, go)
        }
        if (film) poster(c, w, h, now, if (sack == null) e else e - Bag.LATE)
        if (!cold) sack?.corn(c, pot, h, e, true)
        c.restore()
        if (isShown && !(cold && art == null)) postInvalidateOnAnimation()
    }

    private fun poster(c: Canvas, w: Float, h: Float, now: Long, e: Float) {
        val b = art ?: return
        val grow = if (e > 0) 1 - (1 - clamp(e / 0.72f)).pow(3) else 0f; val middle = if (cold) w / 2 else card.centerX()
        val wide = card.width() + (h * 0.95f / 1.5f - card.width()) * grow; val high = wide * 1.5f
        c.save(); c.translate(middle + (w / 2 - middle) * grow, card.centerY() + (h / 2 - card.centerY()) * grow)
        c.save(); c.scale(wide * 0.95f, high * 0.72f); light.alpha = (200 * (1 - grow)).toInt(); c.drawRect(-1f, -1f, 1f, 1f, light); c.restore()
        if (e > 0) { camera.save(); camera.rotateY(16 * sin(clamp(e / 0.72f) * PI.toFloat())); camera.getMatrix(at); camera.restore(); c.concat(at) }
        val k = max(wide / b.width, high / b.height); at.setScale(k, k); at.postTranslate(-b.width * k / 2, -b.height * k / 2); picture.shader.setLocalMatrix(at)
        picture.alpha = (255 * clamp((now - artAt) / 250f)).toInt()
        box.set(-wide / 2, -high / 2, wide / 2, high / 2); c.drawRoundRect(box, 14f, 14f, picture); c.restore()
    }

    /** Handfuls are thrown in from the sides. What lies in the kettle hops as it gets warm. */
    private fun corn(c: Canvas, w: Float, t: Float, since: Float, alpha: Float) {
        val stop = if (hot) t - since else Float.MAX_VALUE
        val side = pot.width() * 0.075f; val rim = pot.top + pot.height() * 0.085f; val half = pot.width() * 0.29f; val middle = pot.centerX()
        // There is corn from the first moment. It rises as more comes, and gets lower as it pops.
        val full = (0.55f + 0.45f * clamp(min(t, stop) / 4)) * (if (hot) 1 - 0.7f * clamp(since / 5) else 1f)
        for (i in 0 until 51) {
            val place = (i % 17) / 8f - 1; val row = (i / 17).toFloat(); val depth = (1 - full) * side * 2 + place * place * side * 0.5f - (2 - row) * side * 0.4f
            val beat = 1.5f + 2.2f * chance(i, 8.0); val own = (t + 9 * chance(i, 9.0)) / beat; val u = (own - floor(own)) * beat / 0.42f
            val hop = if (t > 0.8f && u < 1) 4 * u * (1 - u) * side * (0.5f + 1.1f * chance(i + own.toInt() * 51, 10.0)) else 0f
            stamp(c, grains[i % 16], middle + place * half + (chance(i, 3.0) - 0.5f) * side * 0.5f, rim + side * 0.45f + depth + (chance(i, 4.0) - 0.5f) * side * 0.3f - hop, 6.28f * chance(i, 5.0) + (if (hop > 0) 1.4f * u else 0f), side, alpha)
        }
        val high = pot.top - pot.width() * 0.62f
        for (n in 0 until 60) {
            val u = n + luck; val from0 = 0.1f + n * (if (n < 5) 0.62f else 1.25f) - (if (n < 5) 0f else 3.15f) + (if (n == 0) 0f else 0.35f * chance(u, 11.0))
            if (from0 - 0.35f > t || from0 > stop) break
            val right = film || u % 2 == 1; val many = 4 + (7 * chance(u, 12.0)).toInt(); val throwing = 0.74f + 0.16f * chance(u, 13.0); val aim = 30 * (chance(u, 14.0) - 0.5f)
            if (t > from0 + 1.6f) continue
            for (k in 0 until many) {
                val i = u * 11 + k; val s = (t - from0 - 0.03f * k - 0.07f * chance(i, 1.0)) / throwing
                if (s <= 0 || s >= 1) continue
                val from = if (right) w + 24 else -24f; val to = middle + (if (right) 1 else -1) * half * (0.5f + 0.45f * chance(i, 2.0))
                val y0 = high + aim + 46 * (chance(i, 6.0) - 0.5f); val y1 = rim + side * 0.6f
                stamp(c, grains[i % 16], from + (to - from) * s, y0 - 34 * s + (y1 - y0 + 34) * s * s, 6.28f * chance(i, 7.0) + (if (right) -5 else 5) * s, side, alpha)
            }
        }
    }

    /** Now and then one flies toward you, larger and larger, and is gone. */
    private fun atGlass(c: Canvas, w: Float, h: Float, since: Float, alpha: Float) {
        val t = since - 0.35f; if (t <= 0) return
        val newest = (t / 1.35f).toInt()
        for (k in max(0, newest - 2)..newest) {
            val i = k + luck; val p = (t - (0.45f + k * 1.35f + 0.95f * chance(i, 24.0))) / (0.8f + 0.55f * chance(i, 25.0))
            if (p <= 0 || p >= 1) continue
            val close = 1 / (1 - (0.72f + 0.1f * chance(i, 26.0)) * p); val angle = k * 2.4f + 6.28f * chance(luck, 20.0) + 1.5f * chance(i, 21.0); val far = (0.85f + 0.5f * chance(i, 22.0)) * (close - 1)
            stamp(c, near[k % 16], w * (0.5f + 0.13f * cos(angle) * far), pot.centerY() + h * 0.08f * sin(angle) * far - 34 * sin(p * PI.toFloat()), (chance(i, 23.0) - 0.5f) * 10.5f * p, 40 * (0.45f + 0.3f * chance(i, 27.0)) * close, alpha * min(1f, p / 0.12f) * min(1f, (1 - p) / 0.1f))
        }
    }
}
