package com.ozan.popcorn

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.drawable.Animatable
import android.graphics.drawable.Drawable
import android.os.SystemClock
import java.io.DataInputStream
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** Signs that really do something: the flame burns, the face laughs, the bomb goes off. Every one is drawn picture after picture ahead of time
 *  (assets/alive.bin), starts and ends as the quiet sign, and here it is only played. */
object Alive {
    private class Layer(val closed: Boolean, val fill: Boolean, val width: Float, val count: Int, val points: Array<FloatArray>, val alpha: ByteArray, val clips: FloatArray?)
    private class Scene(val fps: Int, val frames: Int, val layers: List<Layer>)
    private var all: Map<String, Scene>? = null

    private fun read(c: Context): Map<String, Scene> = all ?: runCatching {
        DataInputStream(c.assets.open("alive.bin").buffered(65536)).use { d ->
            List(d.readUnsignedShort()) {
                val name = ByteArray(d.readUnsignedByte()).also(d::readFully).decodeToString()
                val fps = d.readUnsignedByte(); val frames = d.readUnsignedShort()
                name to Scene(fps, frames, List(d.readUnsignedByte()) {
                    val f = d.readUnsignedByte(); val w = d.readUnsignedByte() / 50f; val n = d.readUnsignedShort()
                    fun row(size: Int) = ByteArray(size * 2).also(d::readFully).let { b -> FloatArray(size) { i -> ((b[2 * i].toInt() shl 8) or (b[2 * i + 1].toInt() and 255)) / 100f } }
                    val points = Array(if (f and 4 != 0) frames else 1) { row(n * 2) }
                    val alpha = ByteArray(if (f and 8 != 0) frames else 1).also(d::readFully)
                    Layer(f and 1 != 0, f and 2 != 0, w, n, points, alpha, if (f and 16 != 0) row(frames * 4) else null)
                })
            }.toMap()
        }
    }.getOrDefault(emptyMap()).also { all = it }

    /** How long it lasts in thousandths of a second; 0 when this sign only stands. */
    fun length(c: Context, name: String): Long = read(c)[name]?.let { (it.frames - 1) * 1000L / it.fps } ?: 0

    private val path = Path()
    /** Draws the sign at a moment, in a square of this side whose corner is at 0. */
    fun draw(c: Context, k: Canvas, name: String, at: Long, side: Float, ink: Paint) {
        val s = read(c)[name] ?: return
        val now = min(s.frames - 1f, max(0f, at * s.fps / 1000f)); val a = now.toInt(); val b = min(s.frames - 1, a + 1); val t = now - a; val whole = ink.alpha
        k.save(); k.scale(side / 24, side / 24); ink.strokeCap = Paint.Cap.ROUND; ink.strokeJoin = Paint.Join.ROUND
        for (l in s.layers) {
            val aa = l.alpha[if (l.alpha.size > 1) a else 0].toInt() and 255; val ab = l.alpha[if (l.alpha.size > 1) b else 0].toInt() and 255
            val p = l.points[if (l.points.size > 1) a else 0]; val q = l.points[if (l.points.size > 1) b else 0]
            // Something that starts over from another place doesn't fly there.
            val u = if (abs(p[0] - q[0]) + abs(p[1] - q[1]) > 7) 0f else t
            val al = aa + (ab - aa) * (if (u == t) t else 0f); if (al < 4) continue
            path.rewind(); var i = 0
            while (i < l.count) { val x = p[2 * i] + (q[2 * i] - p[2 * i]) * u; val y = p[2 * i + 1] + (q[2 * i + 1] - p[2 * i + 1]) * u; if (i == 0) path.moveTo(x, y) else path.lineTo(x, y); i++ }
            if (l.closed) path.close()
            val w = l.clips; k.save()
            if (w != null) { fun e(j: Int) = w[a * 4 + j] + (w[b * 4 + j] - w[a * 4 + j]) * t; if (e(2) <= e(0) || e(3) <= e(1)) { k.restore(); continue }; k.clipRect(e(0), e(1), e(2), e(3)) }
            ink.alpha = (whole * al / 255).toInt(); ink.strokeWidth = l.width
            ink.style = if (l.fill && l.width > 0) Paint.Style.FILL_AND_STROKE else if (l.fill) Paint.Style.FILL else Paint.Style.STROKE
            k.drawPath(path, ink); k.restore()
        }
        k.restore(); ink.alpha = whole; ink.style = Paint.Style.FILL
    }
}

/** A sign beside a word. It stands still until it is told to start, plays once and is still again. */
class AliveSign(private val c: Context, private val name: String) : Drawable(), Animatable {
    private val ink = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
    private var colors: ColorStateList? = null
    private var from = 0L
    private val length = Alive.length(c, name)
    private val next = Runnable { invalidateSelf() }
    override fun draw(k: Canvas) {
        val now = SystemClock.uptimeMillis(); val at = if (from == 0L) 0 else max(0, now - from)
        k.save(); k.translate(bounds.left.toFloat(), bounds.top.toFloat()); Alive.draw(c, k, name, if (at > length) 0 else at, bounds.width().toFloat(), ink); k.restore()
        if (from != 0L) { if (at > length) from = 0 else scheduleSelf(next, now + 16) }
    }
    override fun start() { from = SystemClock.uptimeMillis() + 120; invalidateSelf() }
    override fun stop() { from = 0; unscheduleSelf(next); invalidateSelf() }
    override fun isRunning() = from != 0L
    override fun setTintList(t: ColorStateList?) { colors = t; onStateChange(state) }
    override fun isStateful() = colors?.isStateful == true
    override fun onStateChange(s: IntArray): Boolean { val n = colors?.getColorForState(s, colors!!.defaultColor) ?: Color.WHITE; if (n == ink.color) return false; ink.color = n; invalidateSelf(); return true }
    override fun setAlpha(a: Int) {}
    override fun setColorFilter(f: ColorFilter?) {}
    @Deprecated("") override fun getOpacity() = PixelFormat.TRANSLUCENT
}
