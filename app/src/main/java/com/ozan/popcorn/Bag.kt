package com.ozan.popcorn

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.media.AudioAttributes
import android.media.SoundPool
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.random.Random

/** The same bag as on the phone: real paper that was simulated and drawn frame by frame. It swells in the microwave while a source is looked for, and is torn when the film is there. */
class Bag(private val c: Context, private val sounds: Boolean) {
    companion object {
        const val SWELLING = 78; const val TEARING = 31
        /** The part of the drawn picture that the files hold, and where the full bag itself lies in the whole picture. In shares of it. */
        val CROP = RectF(0.10741f, 0.14048f, 0.85741f, 0.83095f)
        val BAG = RectF(0.146f, 0.263f, 0.844f, 0.739f); const val RATIO = 840f / 1080
        const val STRAIN = 0.14f; const val LATE = 0.4f
        val chosen get() = Prefs.text("popcornShow", "bag") == "bag"
        private val work = Executors.newSingleThreadExecutor { r -> Thread(r, "bag").apply { priority = Thread.NORM_PRIORITY } }
    }
    private class Pop(val at: Long, val strong: Float, val x: Float)
    private class Bit(val after: Float, val x: Float, val y: Float, val vx: Float, val vy: Float, val near: Float, val turn: Float, val spin: Float, val flip: Float, val phase: Float, val size: Float, val kind: Int, val front: Boolean)

    private val ready = ConcurrentHashMap<Int, Bitmap>(); private val asked = HashSet<Int>(); private var shown: Bitmap? = null; @Volatile private var closed = false
    private val corn = arrayOfNulls<Bitmap>(16)
    private val pops = ArrayList<Pop>(); private var bits = emptyList<Bit>(); private var level = 0f; private var last = 0L; private var next = 0L; private var atEnd = -1f
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG); private val m = Matrix(); private val r = RectF()
    private val under = Paint(Paint.DITHER_FLAG).apply { shader = RadialGradient(0f, 0f, 1f, intArrayOf(0xD0000000.toInt(), 0x90000000.toInt(), 0), floatArrayOf(0f, 0.55f, 1f), Shader.TileMode.CLAMP) }
    private val flash = Paint(Paint.DITHER_FLAG).apply { shader = RadialGradient(0f, 0f, 1f, 0xFFFFDB99.toInt(), 0x00FFDB99, Shader.TileMode.CLAMP) }
    private var pool: SoundPool? = null; private var pop = IntArray(0); private var burst = 0; private var torn = false

    init {
        work.execute { for (i in 0 until 16) if (!closed) corn[i] = open("k%02d".format(java.util.Locale.US, i + 1)) }
        if (sounds && Prefs.flag("popSound", true)) pool = SoundPool.Builder().setMaxStreams(6).setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build()).build().also { p ->
            fun load(n: String) = runCatching { c.assets.openFd("bag/$n.wav").use { p.load(it, 1) } }.getOrDefault(0)
            pop = IntArray(8) { load("pop-${it + 1}") }; burst = load("burst")
        }
    }
    fun close() { closed = true; ready.clear(); shown = null; pool?.release(); pool = null }
    fun reset() { pops.clear(); bits = emptyList(); level = 0f; last = 0; next = 0; atEnd = -1f; torn = false }

    private fun open(n: String): Bitmap? = runCatching { c.assets.open("bag/$n.webp").use { BitmapFactory.decodeStream(it) } }.getOrNull()
    private fun want(i: Int) {
        if (closed || !asked.add(i)) return
        work.execute { if (!closed) open(if (i < SWELLING) "c%02d".format(java.util.Locale.US, i) else "o%02d".format(java.util.Locale.US, i - SWELLING))?.let { ready[i] = it } }
    }
    private fun prepare() { for (i in SWELLING - 1 until SWELLING + TEARING) want(i) }
    /** The frame, or the one before it when it isn't open yet. */
    private fun frame(at: Int): Bitmap? {
        val n = at.coerceIn(0, SWELLING + TEARING - 1)
        for (i in n..min(SWELLING + TEARING - 1, n + 4)) want(i)
        for (i in ready.keys) if (i < SWELLING && (i < n - 3 || i > n + 7)) { ready.remove(i); asked.remove(i) }
        ready[n]?.let { shown = it }
        return shown ?: ready.minByOrNull { abs(it.key - n) }?.value
    }

    private fun scatter() {
        fun f(a: Float, b: Float) = a + Random.nextFloat() * (b - a)
        bits = List(80) { i ->
            val front = i % 9 == 0; val way = if (front) (i / 9 * 0.618f) % 1 - 0.5f else 0f
            val angle = if (i % 2 == 0) f(-1.35f, 1.35f) else f(-0.7f, 0.7f); val speed = f(420f, 1900f) * (1 - 0.18f * abs(angle))
            Bit(STRAIN + 0.04f + (if (i < 60) -ln(f(0.02f, 1f)) * 0.11f else f(0.1f, 0.5f)), if (front) way * 190 else f(-130f, 130f), f(-18f, 22f), if (front) way * 1500 + f(-70f, 70f) else sin(angle) * speed * 0.66f,
                if (front) -f(650f, 1900f) else -cos(angle) * speed, if (front) f(1.5f, 2.6f) else f(0.1f, 1f), f(0f, 360f), f(86f, 515f) * (if (Random.nextBoolean()) 1 else -1), f(2f, 13f), f(0f, 6.28f), f(36f, 66f), Random.nextInt(16), front)
        }.sortedBy { it.near }
    }

    /** How full it is, and every kernel that hits the paper from within. `e`: seconds since the film is there, or less than zero. */
    fun advance(now: Long, hot: Boolean, e: Float) {
        val dt = if (last == 0L) 0f else min(0.1f, (now - last) / 1000f); last = now
        if (e >= 0) {
            if (atEnd < 0) { atEnd = level; prepare(); scatter() }
            if (!torn) { torn = true; pool?.play(burst, 0.5f, 0.5f, 2, 0, 1f) }
            level = min(1f, atEnd + (1 - atEnd) * e / (STRAIN * 0.75f)); return
        }
        level += ((if (hot) 0.94f else 0.62f) - level) * (1 - exp(-dt * (if (hot) 0.95f else 0.24f)))
        if (hot) prepare()
        pops.removeAll { now - it.at > 500 }
        if (next == 0L) next = now + 350
        if (now < next) return
        next = now + ((0.62f - 0.5f * level) * (if (hot) 0.75f else 1f) * (0.4f + 1.2f * Random.nextFloat()) * 1000).toLong()
        val p = Pop(now, (0.35f + 0.65f * Random.nextFloat()) * (0.55f + 0.45f * level), Random.nextFloat() * 2 - 1); pops += p
        val v = 0.06f + 0.3f * p.strong; if (pop.isNotEmpty()) pool?.play(pop.random(), v * (1 - max(0f, p.x) * 0.5f), v * (1 + min(0f, p.x) * 0.5f), 1, 0, 1f)
    }

    /** `room`: where the full bag itself stands. */
    fun draw(k: Canvas, room: RectF, now: Long, e: Float) {
        val gone = ((e - 0.62f) / 0.24f).coerceIn(0f, 1f); if (gone >= 1) return
        under.alpha = (255 * (1 - gone)).toInt(); k.save(); k.translate(room.centerX() + 4, room.bottom - room.height() * 0.08f); k.scale(room.width() * 0.58f, room.height() * 0.24f); k.drawCircle(0f, 0f, 1f, under); k.restore()
        var kick = 0f; var turn = 0f; var lift = 0f; val press = if (e > 0 && e < STRAIN) e / STRAIN else 0f
        val b: Bitmap? = if (e >= STRAIN) frame(SWELLING + min(TEARING - 1, ((e - STRAIN) * 34.5f).toInt())) else {
            for (p in pops) { val d = (now - p.at) / 1000f; if (d < 0 || d > 0.4f) continue
                kick += p.strong * exp(-d * 11) * sin(d * 42); turn += p.strong * (if (p.x < 0) -1 else 1) * exp(-d * 17) * cos(d * 46) * 0.9f; lift += p.strong * exp(-d * 14) * abs(sin(d * 24)) * 5 }
            frame(Math.round(level * (SWELLING - 1) + kick * 2.6f))
        }
        if (b != null) {
            val w = room.width() / BAG.width(); val h = w * RATIO; val x0 = room.left - BAG.left * w; val y0 = room.bottom - BAG.bottom * h
            k.save(); k.rotate(turn + press * 0.9f * sin((now % 100_000) / 1000f * 88), room.centerX(), room.bottom - room.height() * 0.2f); k.scale(1 + 0.025f * press, 1 + 0.06f * press, room.centerX(), room.bottom - room.height() * 0.1f)
            r.set(x0 + CROP.left * w, y0 + CROP.top * h - lift, x0 + CROP.right * w, y0 + CROP.bottom * h - lift); paint.alpha = (255 * (1 - gone)).toInt(); k.drawBitmap(b, null, r, paint); k.restore()
        }
        if (e >= STRAIN) { flash.alpha = (115 * exp(-(e - STRAIN) * 13)).toInt(); k.save(); k.translate(room.centerX(), room.centerY()); k.scale(room.width() * 0.75f, room.width() * 0.75f); k.drawCircle(0f, 0f, 1f, flash); k.restore() }
    }

    /** Every kernel flies in an arc of its own, turns at its own pace, and turns over. */
    fun corn(k: Canvas, room: RectF, high: Float, e: Float, front: Boolean) {
        if (e <= STRAIN || e > 1.5f) return
        val u = room.width() / 510; val fade = 1 - (if (front) (e - 0.86f) / 0.24f else (e - 0.66f) / 0.3f).coerceIn(0f, 1f); if (fade <= 0) return
        for (b in bits) {
            val s = e - b.after; if (b.front != front || s <= 0) continue
            val art = corn[b.kind] ?: continue
            val x = room.centerX() + (b.x + b.vx * s * (if (front) 0.8f else 1f)) * u; val y = room.top + room.height() * 0.28f + (b.y + b.vy * s * (if (front) 1.05f else 0.9f) + 1550 * s * s * (if (front) 0.5f else 0.62f)) * u
            val side = b.size * (if (front) 1 + b.near * s * 1.9f else 0.75f + 0.35f * b.near) * u; if (y > high + side || side > 420) continue
            val z = side / art.width; m.setTranslate(-art.width / 2f, -art.height / 2f); m.postScale(z, z * (0.62f + 0.38f * abs(cos(b.phase + b.flip * s)))); m.postRotate(b.turn + b.spin * s); m.postTranslate(x, y)
            paint.alpha = (255 * fade).toInt(); k.drawBitmap(art, m, paint)
        }
    }
}
