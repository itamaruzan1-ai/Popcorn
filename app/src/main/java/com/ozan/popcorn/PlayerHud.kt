package com.ozan.popcorn

import android.annotation.SuppressLint
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.os.SystemClock
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.animation.DecelerateInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** The focus comes and goes as one soft movement: everything that changes follows the same number from 0 to 1, also when it is called back half way. */
private class Glide(private val tell: (Float) -> Unit) {
    private var at = 0f; private var run: android.animation.ValueAnimator? = null
    fun to(on: Boolean) { run?.cancel(); run = android.animation.ValueAnimator.ofFloat(at, if (on) 1f else 0f).apply { duration = Hud.SWIFT; interpolator = android.view.animation.PathInterpolator(0.3f, 0f, 0.15f, 1f); addUpdateListener { at = it.animatedValue as Float; tell(at) }; start() } }
}
private val blend = android.animation.ArgbEvaluator()
private fun between(a: Int, b: Int, t: Float) = blend.evaluate(t, a, b) as Int

/** The line of time. Fills from left to right, as on every player. */
class TimeBar(c: Context) : View(c) {
    var length = 0.0; var time = 0.0; var ready = 0.0; var goal: Double? = null
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    /** 0: thin and quiet, 1: who stands on it can pull it. */
    private var lit = 0f; private val glide = Glide { lit = it; invalidate() }
    init {
        isFocusable = true; layoutDirection = LAYOUT_DIRECTION_LTR; contentDescription = "פס הזמן"
        setOnFocusChangeListener { _, on -> glide.to(on) }
    }
    override fun onDraw(c: Canvas) {
        // The line reaches both ends, so that the times stand equally near on either side. The knob may go over them.
        val d = resources.displayMetrics.density; val h = (2.6f + 1.9f * lit) * d; val y = height / 2f; val w = width.toFloat()
        fun bar(to: Double, color: Int) { p.color = color; if (to > 0) c.drawRoundRect(0f, y - h / 2, (w * to.coerceIn(0.0, 1.0)).toFloat().coerceAtLeast(h), y + h / 2, h / 2, h / 2, p) }
        bar(1.0, 0x6EFFFFFF)
        if (length <= 0) return
        bar(ready / length, 0xB0FFFFFF.toInt()); val at = (goal ?: time) / length
        bar(at, RED)
        // While it is pulled the picture above tells more than the knob.
        if (lit > 0) { p.color = Color.WHITE; c.drawCircle((w * at.coerceIn(0.0, 1.0)).toFloat(), y, (if (goal == null) 6.5f else 5.5f) * d * lit, p) }
    }
}

/** Scenes that glide past over the line of time. The one in the middle is where the film will go on. */
class Reel(c: Context, private val picture: (Int) -> Bitmap?) : View(c) {
    /** How many scenes there are, and what is written in the middle one. */
    var count = 0; var stamp = ""
    private val wide = dp(184).toFloat(); private val high = dp(104).toFloat(); private val step = dp(200).toFloat()
    private var to = 0; private var at = 0f; private var last = 0L; private var still = true
    private val ink = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG); private val plain = Paint(Paint.ANTI_ALIAS_FLAG); private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; textSize = dp(13).toFloat(); typeface = androidx.core.content.res.ResourcesCompat.getFont(c, R.font.rubik_medium); textAlign = Paint.Align.CENTER }
    private val r = RectF(); private val m = Matrix(); private val shaders = HashMap<Bitmap, BitmapShader>()
    init { layoutDirection = LAYOUT_DIRECTION_LTR }

    fun go(place: Int, now: Boolean) {
        if (now) { at = place.toFloat(); last = 0L } else if (abs(place - at) > 3.2f) at = place - 3.2f * Math.signum(place - at)          // from afar only the end of the way is seen
        to = place; still = false; invalidate()
    }
    fun forget() { shaders.clear() }
    override fun onDraw(k: Canvas) {
        val now = SystemClock.uptimeMillis(); val dt = if (last == 0L || still) 16f else min(50f, (now - last).toFloat()); last = now
        at += (to - at) * (1 - exp(-dt / 85f)); if (abs(to - at) < 0.002f) at = to.toFloat()
        val mid = height / 2f; val near = at.roundToInt(); if (shaders.size > 24) shaders.clear()
        for (n in listOf(near - 3, near + 3, near - 2, near + 2, near - 1, near + 1, near)) {
            if (n < 0 || n >= count) continue
            val off = n - at; val side = min(1f, abs(off)); val big = 1 + 0.08f * (1 - side)
            val x = width / 2f + off * step; if (x + wide < 0 || x - wide > width) continue
            r.set(x - wide * big / 2, mid - high * big / 2, x + wide * big / 2, mid + high * big / 2); val round = dp(7).toFloat()
            val b = picture(n)
            if (b == null) { plain.color = 0xFF1B1B1F.toInt(); k.drawRoundRect(r, round, round, plain) } else {
                val s = shaders.getOrPut(b) { BitmapShader(b, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP) }
                val z = max(r.width() / b.width, r.height() / b.height); m.setScale(z, z); m.postTranslate(r.centerX() - b.width * z / 2, r.centerY() - b.height * z / 2); s.setLocalMatrix(m); ink.shader = s
                k.drawRoundRect(r, round, round, ink)
            }
            if (side > 0) { plain.color = Color.argb((side * 120).toInt(), 0, 0, 0); k.drawRoundRect(r, round, round, plain) }
        }
        // The frame stands, and the scenes move under it.
        r.set(width / 2f - wide * 0.54f, mid - high * 0.54f, width / 2f + wide * 0.54f, mid + high * 0.54f); val e = dp(3).toFloat(); val round = dp(9).toFloat()
        line.color = 0x8C000000.toInt(); line.strokeWidth = e + dp(2); k.drawRoundRect(r.left - e / 2, r.top - e / 2, r.right + e / 2, r.bottom + e / 2, round, round, line)
        line.color = Color.WHITE; line.strokeWidth = e; k.drawRoundRect(r.left - e / 2, r.top - e / 2, r.right + e / 2, r.bottom + e / 2, round, round, line)
        if (stamp.isNotEmpty()) { val w = text.measureText(stamp) / 2 + dp(9); val y = r.bottom - dp(17); plain.color = 0xC7000000.toInt(); k.drawRoundRect(width / 2f - w, y - dp(11), width / 2f + w, y + dp(11), dp(11).toFloat(), dp(11).toFloat(), plain); k.drawText(stamp, width / 2f, y - (text.descent() + text.ascent()) / 2, text) }
        still = at == to.toFloat(); if (!still) postInvalidateOnAnimation()
    }
}

/** What lies over the film: who it is on the right, what else can be done on the left, and the time below. The middle stays the film's. */
@SuppressLint("ViewConstructor")
class Hud(c: Context, private val does: Does, picture: (Int) -> Bitmap?) : FrameLayout(c) {
    interface Does { fun leave(); fun restart(); fun next(); fun episodes(); fun sources(); fun more(); fun words(); fun sound(); fun light(mode: Int); fun choosing(); fun toggle() }
    companion object { /** Eight of a hundred of the screen, on both sides of the line. */ const val EDGE = 77; const val DUB = "מדובב"; const val FADE = 220L; const val SWIFT = 230L; /** From here up nothing of the keys is in the way of the words. */ const val CLEAR = 133 }

    /** SHOWN, or nothing at all, or in a long pause only whose film it is. */
    enum class Look { HIDDEN, SHOWN, REST }
    var look = Look.HIDDEN; private set
    val shown get() = look == Look.SHOWN

    private val name = c.label(25f, Color.WHITE, R.font.rubik_bold, 2).apply { soft() }
    private val sub = c.label(14.5f, 0xE6FFFFFF.toInt(), R.font.rubik_medium).apply { soft() }
    private val marks = LinearLayout(c).apply { gravity = Gravity.CENTER_VERTICAL; clipChildren = false; clipToPadding = false }
    private val from = c.label(12f, 0xA6FFFFFF.toInt(), R.font.rubik_medium).apply { soft() }; private val weight = c.label(12f, 0xA6FFFFFF.toInt(), R.font.rubik_medium).apply { soft() }; private val dot = c.label(12f, 0xA6FFFFFF.toInt(), R.font.rubik_medium).apply { soft(); text = "·" }
    private val disk = ImageView(c).apply { setImageResource(R.drawable.ic_disk); imageTintList = ColorStateList.valueOf(0xA6FFFFFF.toInt()) }
    /** All of it in one line, where the file has nothing but its size in lines to tell. */
    private val plain = c.label(14f, 0xD9FFFFFF.toInt(), R.font.rubik_medium).apply { soft(); visibility = GONE }
    private val tech = LinearLayout(c).apply { orientation = LinearLayout.VERTICAL; clipChildren = false; clipToPadding = false }
    private val who = LinearLayout(c).apply { orientation = LinearLayout.VERTICAL; clipChildren = false; clipToPadding = false; alpha = 0f }
    private val shade = Shade(c).apply { alpha = 0f }
    private val rest = FrameLayout(c).apply { clipChildren = false; clipToPadding = false; alpha = 0f; visibility = GONE }

    val bar = TimeBar(c); val reel = Reel(c, picture).apply { alpha = 0f; visibility = GONE }
    // Every digit is equally wide, so nothing trembles while the film runs.
    private fun digits() = context.label(15.7f, Color.WHITE, R.font.rubik_regular).apply { soft(); textDirection = TEXT_DIRECTION_LTR; fontFeatureSettings = "tnum" }
    private val past = digits(); private val ahead = digits()
    private val clock = c.label(13.75f, 0xE6FFFFFF.toInt(), R.font.rubik_medium).apply { soft() }
    private val tip = c.label(13f, Color.WHITE, R.font.rubik_medium).apply { soft(); alpha = 0f }
    private val play = ImageView(c).apply {
        isFocusable = true; isClickable = true; scaleType = ImageView.ScaleType.CENTER_INSIDE; setPadding(dp(12), dp(12), dp(12), dp(12)); outlineProvider = null
        val face = rounded(0x2EFFFFFF, dp(27).toFloat(), dp(1), 0x40FFFFFF); background = face; imageTintList = ColorStateList.valueOf(Color.WHITE)
        val glide = Glide { t -> face.setColor(between(0x2EFFFFFF, Color.WHITE, t)); face.setStroke(dp(1), between(0x40FFFFFF, 0x00FFFFFF, t)); imageTintList = ColorStateList.valueOf(between(Color.WHITE, NIGHT, t)) }
        setOnFocusChangeListener { _, on -> glide.to(on) }; setOnClickListener { does.toggle() }
    }
    private val actions = listOf(action(R.drawable.ic_leave, "חזרה") { does.leave() }, action(R.drawable.ic_replay, "מההתחלה") { does.restart() }, action(R.drawable.ic_skip, "הפרק הבא") { does.next() }, action(R.drawable.ic_episodes, "פרקים") { does.episodes() },
        action(R.drawable.ic_sources, "מקורות") { does.sources() }, action(R.drawable.ic_more, "אפשרויות") { does.more() })
    private val words = Glass(c, R.drawable.ic_words, "כתוביות") { does.words() }; private val sound = Glass(c, R.drawable.ic_sound, "שמע") { does.sound() }; private val lamp = Glass(c, R.drawable.ic_ambient, null) { open() }; private val halo = Halo(c)
    private var above: View = actions[4]; private var below: View = words

    /** In a long pause the film's own logo, where there is one. */
    private val logo = ImageView(c).apply { scaleType = ImageView.ScaleType.FIT_END }; private val besides = c.label(14.5f, 0xE6FFFFFF.toInt(), R.font.rubik_medium).apply { soft() }; private var drawn = false
    private val emblem = LinearLayout(c).apply { orientation = LinearLayout.VERTICAL; layoutDirection = LAYOUT_DIRECTION_RTL; alpha = 0f; visibility = GONE }

    /** Three ways for the light, over its key. */
    private val menu = LinearLayout(c).apply {
        orientation = LinearLayout.VERTICAL; layoutDirection = LAYOUT_DIRECTION_RTL; visibility = GONE; setPadding(dp(7), dp(7), dp(7), dp(7)); elevation = dp(10).toFloat()
        background = android.graphics.drawable.GradientDrawable(android.graphics.drawable.GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(0xEB3A3A42.toInt(), 0xF01E1E23.toInt())).apply { cornerRadius = dp(18).toFloat(); setStroke(dp(1), 0x40FFFFFF) }
    }
    val choosing get() = menu.tag == true
    private fun choice(icon: Int, what: String, n: Int) = LinearLayout(context).apply {
        gravity = Gravity.CENTER_VERTICAL; isFocusable = true; isClickable = true; contentDescription = what; setPadding(dp(12), 0, dp(12), 0)
        background = android.graphics.drawable.StateListDrawable().apply { addState(intArrayOf(android.R.attr.state_focused), rounded(Color.WHITE, dp(12).toFloat())) }
        val sign = ImageView(context).apply { setImageResource(icon); imageTintList = ColorStateList.valueOf(Color.WHITE) }; val name = context.label(14.5f, Color.WHITE, R.font.rubik_medium).apply { text = what }
        val tick = ImageView(context).apply { setImageResource(R.drawable.ic_check); imageTintList = ColorStateList.valueOf(Color.WHITE); visibility = if (Ambience.mode == n) VISIBLE else INVISIBLE }
        addView(sign, LinearLayout.LayoutParams(dp(21), dp(21))); addView(name, LinearLayout.LayoutParams(0, WRAP, 1f).apply { marginStart = dp(11); marginEnd = dp(14) }); addView(tick, LinearLayout.LayoutParams(dp(17), dp(17)))
        setOnFocusChangeListener { _, on -> val t = if (on) NIGHT else Color.WHITE; sign.imageTintList = ColorStateList.valueOf(t); tick.imageTintList = ColorStateList.valueOf(t); name.setTextColor(t) }
        setOnClickListener { does.light(n); close(true) }
    }
    private fun open() {
        menu.removeAllViews(); listOf(Triple(R.drawable.ic_light_off, "כבוי", 0), Triple(R.drawable.ic_light_tv, "טלוויזיה בלבד", 1), Triple(R.drawable.ic_light_all, "טלוויזיה ותקרה", 2)).forEach { (i, t, n) -> menu.addView(choice(i, t, n), LinearLayout.LayoutParams(dp(204), dp(40))) }
        // It grows out of the key itself.
        val p = IntArray(2); val q = IntArray(2); lamp.getLocationInWindow(p); getLocationInWindow(q); val wide = dp(218); val x = p[0] - q[0] + lamp.width / 2f
        menu.translationX = x - wide / 2f; menu.translationY = -(height - (p[1] - q[1]) + dp(9)).toFloat(); menu.pivotX = wide / 2f; menu.pivotY = dp(134).toFloat()
        menu.animate().cancel(); menu.tag = true; menu.visibility = VISIBLE; menu.alpha = 0f; menu.scaleX = 0.5f; menu.scaleY = 0.4f
        menu.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(190).setInterpolator(DecelerateInterpolator(1.8f)).withEndAction(null).start()
        menu.getChildAt(Ambience.mode).requestFocus(); does.choosing()
    }
    fun close(back: Boolean) {
        if (!choosing) return; menu.tag = false; if (back) lamp.requestFocus(); does.choosing()
        menu.animate().cancel(); menu.animate().alpha(0f).scaleX(0.6f).scaleY(0.5f).setDuration(140).withEndAction { if (!choosing) { menu.visibility = GONE } }.start()
    }

    private fun TextView.soft() = setShadowLayer(dp(4).toFloat(), 0f, dp(1).toFloat(), 0xCC000000.toInt())
    private fun action(icon: Int, what: String, click: () -> Unit) = FrameLayout(context).apply {
        isFocusable = true; isClickable = true; contentDescription = what
        // The circle is a little smaller than the place of the key, and comes out of its middle.
        val disc = View(context).apply { background = rounded(Color.WHITE, dp(20).toFloat()); alpha = 0f; scaleX = 0.7f; scaleY = 0.7f }; addView(disc, LayoutParams(dp(40), dp(40), Gravity.CENTER))
        val sign = ImageView(context).apply { setImageResource(icon); imageTintList = ColorStateList.valueOf(Color.WHITE) }; addView(sign, LayoutParams(dp(25), dp(25), Gravity.CENTER))
        setOnClickListener { click() }
        val glide = Glide { t -> disc.alpha = t; disc.scaleX = 0.7f + 0.3f * t; disc.scaleY = disc.scaleX; sign.imageTintList = ColorStateList.valueOf(between(Color.WHITE, NIGHT, t)) }
        setOnFocusChangeListener { v, on ->
            glide.to(on)
            if (on) { above = v; tip.text = what; tip.measure(MeasureSpec.UNSPECIFIED, MeasureSpec.UNSPECIFIED); tip.post { val row = v.parent as View; tip.translationX = row.left + v.left + (v.width - tip.width) / 2f }; tip.animate().cancel(); tip.alpha = 0f; tip.translationY = -dp(4).toFloat(); tip.animate().alpha(1f).translationY(0f).setDuration(180).start() }
            else if (actions().none { it.isFocused }) tip.animate().alpha(0f).setDuration(120).start()
        }
    }
    private fun actions(): List<View> = actions

    /** A small key like glass: what it is, a thin line, and what stands now. */
    private inner class Glass(c: Context, icon: Int, what: String?, click: () -> Unit) : LinearLayout(c) {
        private val sign = ImageView(c).apply { setImageResource(icon); imageTintList = ColorStateList.valueOf(Color.WHITE) }
        private val first = what?.let { c.label(13.5f, Color.WHITE, R.font.rubik_medium).apply { text = it } }
        private val line = View(c).apply { setBackgroundColor(0x4DFFFFFF) }; private val second = c.label(13.5f, 0xBFFFFFFF.toInt(), R.font.rubik_medium)
        init {
            gravity = Gravity.CENTER; isFocusable = true; isClickable = true; contentDescription = what ?: "מצב אווירה"; val h = dp(15).toFloat()
            val face = rounded(0x2EFFFFFF, h, dp(1), 0x38FFFFFF); background = face
            addView(sign, LayoutParams(dp(if (what == null) 18 else 16), dp(if (what == null) 18 else 16)))
            if (first != null) { setPadding(dp(11), 0, dp(11), 0); addView(first, LayoutParams(WRAP, WRAP).apply { marginStart = dp(6) }); addView(line, LayoutParams(dp(1), dp(13)).apply { marginStart = dp(8); marginEnd = dp(8) }); addView(second) }
            setOnClickListener { click() }
            val glide = Glide { t ->
                face.setColor(between(0x2EFFFFFF, Color.WHITE, t)); face.setStroke(dp(1), between(0x38FFFFFF, 0x00FFFFFF, t)); scaleX = 1 + 0.05f * t; scaleY = scaleX; val ink = between(Color.WHITE, NIGHT, t)
                sign.imageTintList = ColorStateList.valueOf(ink); first?.setTextColor(ink); second.setTextColor(between(0xBFFFFFFF.toInt(), 0xFF4A4A50.toInt(), t)); line.setBackgroundColor(between(0x4DFFFFFF, 0x40000000, t))
            }
            setOnFocusChangeListener { v, on -> if (on) below = v; glide.to(on) }
        }
        fun now(s: String?) { val v = if (s == null) GONE else VISIBLE; line.visibility = v; second.visibility = v; if (second.text.toString() != (s ?: "")) second.text = s ?: "" }
    }

    /** The light of the room, small: around the key that rules it. It goes over from scene to scene as the room does. */
    private class Halo(c: Context) : View(c) {
        private val p = Paint(Paint.ANTI_ALIAS_FLAG); private val edge = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = dp(2).toFloat() }
        private var tint = 0xFFFFB66E.toInt(); private var power = 0f; private var run: android.animation.ValueAnimator? = null; private var goal = 0 to 0f
        fun to(color: Int?) {
            val g = (if (color == null) tint else color or (0xFF shl 24)) to (if (color == null) 0f else 1f); if (g == goal) return; goal = g
            val a = tint; val b = power; val mix = android.animation.ArgbEvaluator(); run?.cancel()
            run = android.animation.ValueAnimator.ofFloat(0f, 1f).apply { duration = if (b == 0f || g.second == 0f) 350 else 1400; addUpdateListener { val t = it.animatedValue as Float; tint = mix.evaluate(t, if (b == 0f) g.first else a, g.first) as Int; power = b + (g.second - b) * t; invalidate() }; start() }
        }
        override fun onDraw(k: Canvas) {
            if (power <= 0f) return; val x = width / 2f; val y = height / 2f; val far = width * 0.98f; fun a(f: Float) = (tint and 0xFFFFFF) or ((f * power * 255).toInt() shl 24)
            p.shader = RadialGradient(x, y, far, intArrayOf(a(.75f), a(.62f), a(.24f), a(0f)), floatArrayOf(0f, .48f, .7f, 1f), Shader.TileMode.CLAMP); k.drawCircle(x, y, far, p)
            edge.color = a(.95f); k.drawCircle(x, y, width / 2f, edge)
        }
    }

    /** Dark only where something is written, most of all behind the small words in the corner. */
    private class Shade(c: Context) : View(c) {
        private val p = Paint(); private val q = Paint(); private val o = Paint()
        override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) {
            fun a(x: Float) = Color.argb((x * 255).toInt(), 0, 0, 0)
            val t = dp(175).toFloat(); val b = dp(225).toFloat()
            p.shader = LinearGradient(0f, 0f, 0f, t, intArrayOf(a(.74f), a(.5f), a(.2f), a(0f)), floatArrayOf(0f, .4f, .74f, 1f), Shader.TileMode.CLAMP)
            q.shader = LinearGradient(0f, h - b, 0f, h.toFloat(), intArrayOf(a(0f), a(.22f), a(.55f), a(.86f)), floatArrayOf(0f, .28f, .62f, 1f), Shader.TileMode.CLAMP)
            val m = Matrix().apply { setScale(1f, .46f, w.toFloat(), 0f) }
            o.shader = RadialGradient(w.toFloat(), 0f, dp(520).toFloat(), intArrayOf(a(.62f), a(.5f), a(.2f), a(0f)), floatArrayOf(0f, .42f, .76f, 1f), Shader.TileMode.CLAMP).apply { setLocalMatrix(m) }
        }
        override fun onDraw(k: Canvas) { val w = width.toFloat(); k.drawRect(0f, 0f, w, dp(175).toFloat(), p); k.drawRect(0f, height - dp(225).toFloat(), w, height.toFloat(), q); k.drawRect(w - dp(520), 0f, w, dp(240).toFloat(), o) }
    }

    init {
        layoutDirection = LAYOUT_DIRECTION_RTL; clipChildren = false; clipToPadding = false; isFocusable = false
        addView(shade, LayoutParams(MATCH, MATCH))

        fun sign(res: Int) = ImageView(c).apply { setImageResource(res); imageTintList = ColorStateList.valueOf(0xA6FFFFFF.toInt()) }
        tech.addView(plain, LinearLayout.LayoutParams(WRAP, WRAP).apply { topMargin = dp(8) })
        tech.addView(marks, LinearLayout.LayoutParams(WRAP, dp(20)).apply { topMargin = dp(9) })
        tech.addView(LinearLayout(c).apply {
            gravity = Gravity.CENTER_VERTICAL; clipChildren = false; val gap = { n: Int -> LinearLayout.LayoutParams(WRAP, WRAP).apply { marginStart = dp(n) } }
            addView(sign(R.drawable.ic_sources), LinearLayout.LayoutParams(dp(14), dp(14))); addView(from, gap(6)); addView(dot, gap(7)); addView(disk, LinearLayout.LayoutParams(dp(14), dp(14)).apply { marginStart = dp(7) }); addView(weight, gap(6))
        }, LinearLayout.LayoutParams(WRAP, WRAP).apply { topMargin = dp(8) })
        who.addView(name, LinearLayout.LayoutParams(WRAP, WRAP)); who.addView(sub, LinearLayout.LayoutParams(WRAP, WRAP).apply { topMargin = dp(4) }); who.addView(tech, LinearLayout.LayoutParams(WRAP, WRAP))
        name.maxWidth = dp(470); sub.maxWidth = dp(470)
        addView(who, LayoutParams(WRAP, WRAP, Gravity.TOP or Gravity.RIGHT).apply { rightMargin = dp(48); topMargin = dp(28) })

        rest.addView(LinearLayout(c).apply { layoutDirection = LAYOUT_DIRECTION_RTL; clipChildren = false; actions.forEach { addView(it, LinearLayout.LayoutParams(dp(46), dp(46)).apply { marginStart = dp(8) }) } }, LayoutParams(WRAP, WRAP, Gravity.TOP or Gravity.LEFT).apply { leftMargin = dp(40); topMargin = dp(22) })
        rest.addView(tip, LayoutParams(WRAP, WRAP, Gravity.TOP or Gravity.LEFT).apply { topMargin = dp(69) })
        rest.addView(LinearLayout(c).apply {
            layoutDirection = LAYOUT_DIRECTION_LTR; gravity = Gravity.CENTER_VERTICAL; clipChildren = false
            addView(play, LinearLayout.LayoutParams(dp(53), dp(53))); past.gravity = Gravity.RIGHT; past.textAlignment = TEXT_ALIGNMENT_GRAVITY; ahead.gravity = Gravity.LEFT; ahead.textAlignment = TEXT_ALIGNMENT_GRAVITY
            addView(past, LinearLayout.LayoutParams(WRAP, WRAP).apply { marginStart = dp(22) }); addView(bar, LinearLayout.LayoutParams(0, dp(30), 1f).apply { marginStart = dp(13); marginEnd = dp(13) }); addView(ahead, LinearLayout.LayoutParams(WRAP, WRAP))
        }, LayoutParams(MATCH, dp(53), Gravity.BOTTOM).apply { leftMargin = dp(EDGE); rightMargin = dp(EDGE); bottomMargin = dp(72) })
        rest.addView(LinearLayout(c).apply { clipChildren = false; gravity = Gravity.CENTER; addView(words, LinearLayout.LayoutParams(WRAP, dp(29))); addView(sound, LinearLayout.LayoutParams(WRAP, dp(29)).apply { marginStart = dp(9); marginEnd = dp(9) }); addView(FrameLayout(c).apply { clipChildren = false; clipToPadding = false; addView(halo, LayoutParams(dp(29), dp(29))); addView(lamp, LayoutParams(dp(29), dp(29))) }, LinearLayout.LayoutParams(dp(29), dp(29))) },
            LayoutParams(WRAP, WRAP, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply { bottomMargin = dp(23) })
        rest.addView(clock, LayoutParams(WRAP, WRAP, Gravity.BOTTOM or Gravity.RIGHT).apply { rightMargin = dp(EDGE); bottomMargin = dp(29) })
        rest.addView(reel, LayoutParams(MATCH, dp(126), Gravity.BOTTOM).apply { bottomMargin = dp(127) })
        addView(rest, LayoutParams(MATCH, MATCH))
        addView(menu, LayoutParams(WRAP, WRAP, Gravity.BOTTOM or Gravity.LEFT))
        emblem.addView(logo, LinearLayout.LayoutParams(dp(230), dp(78))); emblem.addView(besides, LinearLayout.LayoutParams(WRAP, WRAP).apply { topMargin = dp(8) })
        addView(emblem, LayoutParams(WRAP, WRAP, Gravity.TOP or Gravity.RIGHT).apply { rightMargin = dp(48); topMargin = dp(28) })
    }

    // MARK: what it says

    fun title(t: String, s: String) { if (name.text.toString() != t) name.text = t; if (sub.text.toString() != s) sub.text = s; sub.visibility = if (s.isEmpty()) GONE else VISIBLE; besides.text = s; besides.visibility = sub.visibility }
    private var marked = emptyList<String>()
    /** Names of marks that we have, and for the others the word itself. */
    fun formats(l: List<String>) {
        if (l == marked) return; marked = l; marks.removeAllViews()
        // Some are lower than others in their own picture, and all should look alike.
        val own = mapOf("Dolby Vision" to (R.drawable.mark_vision to 19), "Atmos" to (R.drawable.mark_atmos to 14), "HDR10+" to (R.drawable.mark_hdr10plus to 15), "IMAX" to (R.drawable.mark_imax to 13), "TrueHD" to (R.drawable.mark_truehd to 16), "DTS" to (R.drawable.mark_dts to 14), "DD+" to (R.drawable.mark_ddplus to 15))
        l.forEachIndexed { i, x ->
            val o = own[x]
            val v = if (o != null) ImageView(context).apply { setImageResource(o.first); scaleType = ImageView.ScaleType.FIT_XY; contentDescription = x } else context.label(15.5f, Color.WHITE, R.font.rubik_bold).apply { text = x; soft(); translationY = -dp(1).toFloat(); if (x == DUB) { text = "דיבוב עברי"; icon(R.drawable.ic_dubbing_he); compoundDrawablePadding = dp(4) } }
            // The picture has a quarter of its height around it, for its shade.
            val p = if (o == null) LinearLayout.LayoutParams(WRAP, WRAP) else { val d = context.getDrawable(o.first)!!; val h = dp(o.second) * 1.5f; LinearLayout.LayoutParams((h * d.intrinsicWidth / d.intrinsicHeight).toInt(), h.toInt()) }
            val edge = if (o == null) 0 else -(dp(o.second) * 0.25f).toInt(); p.marginStart = edge + if (i == 0) 0 else dp(13); p.marginEnd = edge; if (o != null) { p.topMargin = edge; p.bottomMargin = edge }
            marks.addView(v, p)
        }
        single = l.size <= 1 && l.none { it in own || it == DUB }; merge()
    }
    private var single = false
    private fun merge() {
        val l = listOfNotNull(marked.firstOrNull(), from.text.toString().ifEmpty { null }, weight.text.toString().ifEmpty { null })
        val one = single && l.isNotEmpty(); plain.visibility = if (one) VISIBLE else GONE; if (one) { val t = l.joinToString("   ·   ") { ltr(it) }; if (plain.text.toString() != t) plain.text = t }
        marks.visibility = if (one || marked.isEmpty()) GONE else VISIBLE; (from.parent as View).visibility = if (one || from.text.isEmpty()) GONE else VISIBLE
    }
    fun source(addon: String?, size: String?) { from.text = addon?.let(::ltr) ?: ""; weight.text = size?.let(::ltr) ?: ""; val v = if (size == null) GONE else VISIBLE; weight.visibility = v; dot.visibility = v; disk.visibility = v; merge() }
    fun series(next: Boolean, parts: Boolean) { actions[2].visibility = if (next) VISIBLE else GONE; actions[3].visibility = if (parts) VISIBLE else GONE }
    fun paused(on: Boolean) { if (play.tag != on) { play.tag = on; play.setImageResource(if (on) R.drawable.ic_play else R.drawable.ic_pause); play.contentDescription = if (on) "המשך" else "השהיה" } }
    private var form = ""
    /** Room for the longest time of this film, so that the line keeps its length when 10:00 becomes 9:59. */
    fun times(a: String, b: String, length: Double) {
        val f = clock(length).replace(Regex("\\d"), "0")
        if (f != form) { form = f; val w = kotlin.math.ceil(past.paint.measureText(f)).toInt() + 1; past.minWidth = w; ahead.minWidth = w }
        past.text = a; ahead.text = b
    }
    fun clock(s: String) { if (clock.text.toString() != s) clock.text = s }
    fun light(color: Int?) = halo.to(color)
    fun logo(paths: List<String>?) { drawn = false; logo.setImageDrawable(null); if (!paths.isNullOrEmpty()) logo.logo(paths) { drawn = it } }
    fun tongues(w: String?, s: String?) { words.now(w); sound.now(s) }

    // MARK: coming and going

    private fun fade(v: View, to: Float, gone: Boolean = false) {
        v.animate().cancel(); if (to > 0) v.visibility = VISIBLE
        v.animate().alpha(to).setDuration(FADE).withEndAction { if (gone && to == 0f) v.visibility = GONE }.start()
    }
    fun show(line: Boolean) { val focus = if (line) bar else play; if (look != Look.SHOWN) { look = Look.SHOWN; fade(shade, 1f); fade(who, 1f); fade(emblem, 0f, true); fade(tech, 1f); fade(rest, 1f, true) }; focus.requestFocus() }
    fun hide() { if (look == Look.HIDDEN) return; look = Look.HIDDEN; close(false); scenes(false); fade(emblem, 0f, true); fade(shade, 0f); fade(who, 0f); fade(rest, 0f, true) }
    /** A long pause: the picture, the words, and softly the name. */
    fun rest() { if (look == Look.REST) return; look = Look.REST; close(false); scenes(false); slow { fade(shade, 0.45f); fade(who, if (drawn) 0f else 0.8f); if (drawn) fade(emblem, 0.92f); fade(tech, 0f); fade(rest, 0f, true) } }
    private fun slow(f: () -> Unit) { f(); listOf(shade, who, tech, rest, emblem).forEach { it.animate().setDuration(700).setInterpolator(DecelerateInterpolator()) } }
    /** The scenes over the line. */
    fun scenes(on: Boolean) {
        if (on == (reel.tag == true)) return
        reel.tag = on; fade(reel, if (on) 1f else 0f, true); if (!on) reel.forget()
    }
    val watching get() = reel.tag == true

    // MARK: the arrows

    /** true: it was for us. On the line itself right and left belong to the film. */
    fun arrow(k: Int): Boolean {
        if (choosing) { val n = menu.indexOfChild(menu.focusedChild); if (k == KeyEvent.KEYCODE_DPAD_UP) menu.getChildAt(n - 1)?.requestFocus() else if (k == KeyEvent.KEYCODE_DPAD_DOWN) menu.getChildAt(n + 1)?.requestFocus(); return true }
        val top = actions.filter { it.visibility == VISIBLE }; val low = listOf(words, sound, lamp); val f = findFocus()
        fun beside(l: List<View>): View? { val n = l.indexOf(f) + if (k == KeyEvent.KEYCODE_DPAD_LEFT) 1 else -1; return l.getOrNull(n) }
        when (k) {
            KeyEvent.KEYCODE_DPAD_UP -> if (f in low) bar.requestFocus() else if (f !in top) (above.takeIf { it in top && it !== actions[0] && it !== actions[1] } ?: actions[4]).requestFocus()
            KeyEvent.KEYCODE_DPAD_DOWN -> if (f in top) bar.requestFocus() else if (f !in low) below.requestFocus()
            KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT -> when {
                f === bar -> return false
                f in top -> beside(top)?.requestFocus()
                f in low -> (beside(low) ?: if (k == KeyEvent.KEYCODE_DPAD_LEFT) play else null)?.requestFocus()
                f === play && k == KeyEvent.KEYCODE_DPAD_RIGHT -> bar.requestFocus()
            }
            else -> return false
        }
        return true
    }
}
