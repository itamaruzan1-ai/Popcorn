package com.ozan.popcorn

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Outline
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.widget.LinearLayout
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.TextView
import androidx.core.content.res.ResourcesCompat
import coil.dispose
import coil.load

/** Black, white, and a little of the corn. The color comes from the pictures. */
val NIGHT = Color.parseColor("#000000")
val CREAM = Color.parseColor("#F5F5F7")
val CORN = Color.parseColor("#FFC64B")
val DIM = Color.parseColor("#A7A7AE")
val CARD = Color.parseColor("#1B1B1F")
const val MATCH = ViewGroup.LayoutParams.MATCH_PARENT
const val WRAP = ViewGroup.LayoutParams.WRAP_CONTENT

fun Context.dp(v: Int) = (v * resources.displayMetrics.density + 0.5f).toInt()
fun View.dp(v: Int) = context.dp(v)

fun Context.label(size: Float, color: Int = CREAM, font: Int = R.font.rubik_regular, lines: Int = 1) = TextView(this).apply {
    setTextSize(TypedValue.COMPLEX_UNIT_SP, size); setTextColor(color); typeface = ResourcesCompat.getFont(context, font)
    maxLines = lines; ellipsize = TextUtils.TruncateAt.END; gravity = Gravity.START; textAlignment = View.TEXT_ALIGNMENT_VIEW_START
}

fun rounded(color: Int, radius: Float, stroke: Int = 0, strokeColor: Int = 0): GradientDrawable =
    GradientDrawable().apply { setColor(color); cornerRadius = radius; if (stroke > 0) setStroke(stroke, strokeColor) }

fun View.roundCorners(radius: Int) {
    outlineProvider = object : ViewOutlineProvider() { override fun getOutline(v: View, o: Outline) = o.setRoundRect(0, 0, v.width, v.height, radius.toFloat()) }
    clipToOutline = true
}

/** A frame that appears around whatever has the focus. */
fun Context.ring(radius: Int): Drawable = StateListDrawable().apply {
    addState(intArrayOf(android.R.attr.state_focused), rounded(Color.TRANSPARENT, dp(radius).toFloat(), dp(3), CREAM))
}

fun View.growOnFocus(by: Float = 1.09f, then: (Boolean) -> Unit = {}) {
    isFocusable = true
    setOnFocusChangeListener { v, on -> v.animate().scaleX(if (on) by else 1f).scaleY(if (on) by else 1f).setDuration(130).start(); then(on) }
}

/** A round button: cream when focused; yellow text when it is switched on. */
fun Context.pill(text: String, click: (TextView) -> Unit) = label(15f, CREAM, R.font.rubik_medium).apply {
    this.text = text; gravity = Gravity.CENTER; textAlignment = View.TEXT_ALIGNMENT_CENTER
    setPadding(dp(18), 0, dp(18), 0); minHeight = dp(38); height = dp(38); isClickable = true
    background = StateListDrawable().apply {
        addState(intArrayOf(android.R.attr.state_focused), rounded(CREAM, dp(19).toFloat()))
        addState(intArrayOf(android.R.attr.state_selected), rounded(Color.parseColor("#3C3C42"), dp(19).toFloat()))
        addState(intArrayOf(), rounded(Color.parseColor("#26FFFFFF"), dp(19).toFloat()))
    }
    setTextColor(ColorStateList(arrayOf(intArrayOf(android.R.attr.state_focused), intArrayOf(android.R.attr.state_selected), intArrayOf()), intArrayOf(NIGHT, CORN, CREAM)))
    growOnFocus(1.06f)
    setOnClickListener { click(this) }
}

/** Films or series: two halves of one key. */
class Halves(c: Context, private val choose: (Kind) -> Unit) : android.widget.LinearLayout(c) {
    private val parts = Kind.entries.associateWith { k ->
        c.label(17f, CREAM, R.font.rubik_bold).apply {
            text = k.title; gravity = Gravity.CENTER; textAlignment = View.TEXT_ALIGNMENT_CENTER; setPadding(dp(24), 0, dp(24), 0); isFocusable = true; isClickable = true
            background = StateListDrawable().apply {
                addState(intArrayOf(android.R.attr.state_focused), rounded(CREAM, dp(20).toFloat()))
                addState(intArrayOf(android.R.attr.state_selected), rounded(Color.parseColor("#40FFFFFF"), dp(20).toFloat()))
            }
            setTextColor(ColorStateList(arrayOf(intArrayOf(android.R.attr.state_focused), intArrayOf(android.R.attr.state_selected), intArrayOf()), intArrayOf(NIGHT, CREAM, DIM)))
            setOnClickListener { choose(k) }
        }
    }
    init { parts.values.forEach { addView(it, LayoutParams(WRAP, dp(40))) } }
    fun on(k: Kind) = parts.forEach { (x, v) -> v.isSelected = x == k }
    operator fun get(k: Kind): View = parts[k]!!
}

/** Only a picture; its name comes out when it is reached. */
fun Context.sign(name: String, res: Int, click: () -> Unit) = label(16f, CREAM, R.font.rubik_bold).apply {
    gravity = Gravity.CENTER; isFocusable = true; isClickable = true; contentDescription = name; setPadding(dp(12), 0, dp(12), 0); minWidth = dp(46)
    background = StateListDrawable().apply { addState(intArrayOf(android.R.attr.state_focused), rounded(CREAM, dp(23).toFloat())) }
    setTextColor(ColorStateList(arrayOf(intArrayOf(android.R.attr.state_focused), intArrayOf()), intArrayOf(NIGHT, CREAM)))
    fun draw(on: Boolean) {
        text = if (on) name else ""
        val d = getDrawable(res)?.mutate()?.apply { setBounds(0, 0, dp(22), dp(22)); setTintList(textColors) }
        setCompoundDrawablesRelative(d, null, null, null); compoundDrawablePadding = if (on) dp(8) else 0
    }
    draw(false); setOnFocusChangeListener { _, on -> draw(on) }; setOnClickListener { click() }
}

/** A dark plate with a little light at its head and a thin edge. */
fun Context.plate() = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(0xFF34343B.toInt(), 0xFF1A1A1E.toInt())).apply { cornerRadius = dp(12).toFloat(); setStroke(dp(1), 0x33FFFFFF) }

/** A word at the head of the page that leads to another one. */
fun Context.tab(name: String, click: () -> Unit) = label(16f, CREAM, R.font.rubik_bold).apply {
    text = name; gravity = Gravity.CENTER; isFocusable = true; isClickable = true; setPadding(dp(18), 0, dp(18), 0)
    background = StateListDrawable().apply { addState(intArrayOf(android.R.attr.state_focused), rounded(Color.WHITE, dp(20).toFloat())) }
    setTextColor(ColorStateList(arrayOf(intArrayOf(android.R.attr.state_focused), intArrayOf()), intArrayOf(NIGHT, DIM))); setOnClickListener { click() }
}

/** A small line icon before the words, in the color of the words. */
fun TextView.icon(res: Int?) {
    val d = res?.let { context.getDrawable(it)?.mutate() }?.apply {
        if (res == R.drawable.ic_horror) { val n = (dp(18) * 1.25f).toInt(); setBounds(0, 0, n, n); setTintList(textColors) }        // narrow, so it looks smaller than the others
        else { setBounds(0, 0, dp(18), dp(18)); setTintList(textColors) }
    }
    setCompoundDrawablesRelative(d, null, null, null)
    compoundDrawablePadding = dp(8)
}
/** The same place and size, for a sign that can come to life. */
fun TextView.alive(res: Int, name: String) {
    if (Alive.length(context, name) == 0L) return icon(res)
    val n = if (name == "horror") (dp(18) * 1.25f).toInt() else dp(18)
    setCompoundDrawablesRelative(AliveSign(context, name).apply { setBounds(0, 0, n, n); setTintList(textColors) }, null, null, null); compoundDrawablePadding = dp(8)
}
/** The jaw of the clapper comes down once on its board, and up again. Its picture has the jaw in a part of its own. */
fun TextView.clap() {
    val d = context.getDrawable(R.drawable.ic_clap) as? android.graphics.drawable.AnimatedVectorDrawable ?: return
    d.setBounds(0, 0, dp(18), dp(18)); d.setTintList(textColors); setCompoundDrawablesRelative(d, null, null, null); d.start()
}
fun Context.pill(text: String, icon: Int, click: (TextView) -> Unit) = pill(text, click).apply { icon(icon) }

fun ImageView.show(url: String?) { if (url == null) { dispose(); setImageDrawable(null) } else load(url) { crossfade(150) } }

/** The picture behind everything. Two layers, so that one fades into the next. */
class Backdrop(c: Context, private val size: String) : FrameLayout(c) {
    private val layers = List(2) { ImageView(c).apply { scaleType = ImageView.ScaleType.CENTER_CROP; alpha = 0f } }
    private var front = 0
    private var now: String? = null
    init {
        layers.forEach { addView(it, LayoutParams(MATCH, MATCH)) }
        // The words are on the right, so that side and the foot are dark.
        addView(View(c).apply { background = GradientDrawable(GradientDrawable.Orientation.RIGHT_LEFT, intArrayOf(NIGHT, 0xE6000000.toInt(), 0x40000000, 0x26000000)) }, LayoutParams(MATCH, MATCH))
        addView(View(c).apply { background = GradientDrawable(GradientDrawable.Orientation.BOTTOM_TOP, intArrayOf(NIGHT, 0xCC000000.toInt(), 0x00000000, 0x00000000)) }, LayoutParams(MATCH, MATCH))
    }
    fun show(path: String?) {
        if (path == now) return
        now = path
        val old = layers[front]; front = 1 - front; val new = layers[front]
        new.animate().cancel(); new.alpha = 0f
        old.animate().alpha(0f).setDuration(450).start()
        val url = Tmdb.image(path, size) ?: return new.show(null)
        new.load(url) { listener(onSuccess = { _, _ -> if (now == path) new.animate().alpha(1f).setDuration(450).start() }) }
    }
}

/** One question over the page. Back once more means yes: whoever presses it twice wants out. */
class AskView(c: Context, question: String, yes: String, no: String, private val go: () -> Unit, private val stay: () -> Unit) : FrameLayout(c) {
    private val leave = c.pill(yes) { go() }
    private val keep = c.pill(no) { stay() }
    init {
        setBackgroundColor(0x99000000.toInt()); isClickable = true
        addView(LinearLayout(c).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL; background = rounded(0xF21B1B1F.toInt(), dp(22).toFloat()); setPadding(dp(38), dp(26), dp(38), dp(24)); clipChildren = false; clipToPadding = false
            // As wide as it needs, never cut.
            minimumWidth = dp(340)
            addView(c.label(24f, CREAM, R.font.rubik_bold, 2).apply { text = question; gravity = Gravity.CENTER; textAlignment = View.TEXT_ALIGNMENT_CENTER; setPadding(dp(4), 0, dp(4), 0) }, LinearLayout.LayoutParams(MATCH, WRAP))
            addView(c.label(13f, DIM).apply { text = "חזור פעם נוספת יוצא מיד"; gravity = Gravity.CENTER; textAlignment = View.TEXT_ALIGNMENT_CENTER }, LinearLayout.LayoutParams(WRAP, WRAP).apply { topMargin = dp(6) })
            addView(LinearLayout(c).apply {
                clipChildren = false; gravity = Gravity.CENTER
                addView(leave, LinearLayout.LayoutParams(WRAP, dp(42)).apply { marginEnd = dp(12) }); addView(keep, LinearLayout.LayoutParams(WRAP, dp(42)))
            }, LinearLayout.LayoutParams(WRAP, WRAP).apply { topMargin = dp(20) })
        }, LayoutParams(WRAP, WRAP, Gravity.CENTER))
        alpha = 0f; animate().alpha(1f).setDuration(160).start()
        post { leave.requestFocus() }
    }
    /** Nothing under it hears a key; only the volume goes on to the TV. */
    fun key(e: KeyEvent): Boolean {
        val down = e.action == KeyEvent.ACTION_DOWN
        when (e.keyCode) {
            KeyEvent.KEYCODE_VOLUME_UP, KeyEvent.KEYCODE_VOLUME_DOWN, KeyEvent.KEYCODE_VOLUME_MUTE -> return false
            KeyEvent.KEYCODE_BACK, KeyEvent.KEYCODE_ESCAPE -> if (!down && !e.isCanceled) go()
            KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT -> if (down && e.repeatCount == 0) (if (leave.isFocused) keep else leave).requestFocus()
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> if (!down) { if (keep.isFocused) stay() else go() }
        }
        return true
    }
}

/** A film's own logo, only if it can be read here: some are black, made for a light page, and then its name is better written. */
fun ImageView.logo(paths: List<String>, done: (Boolean) -> Unit) {
    val path = paths.firstOrNull() ?: return done(false)
    load(Tmdb.image(path, "w500")) {
        allowHardware(false)
        listener(onSuccess = { _, r -> if (r.drawable.shines()) done(true) else logo(paths.drop(1), done) }, onError = { _, _ -> logo(paths.drop(1), done) })
    }
}
fun Drawable.shines(): Boolean = runCatching {
    val b = android.graphics.Bitmap.createBitmap(64, 32, android.graphics.Bitmap.Config.ARGB_8888); val old = copyBounds()
    setBounds(0, 0, 64, 32); draw(android.graphics.Canvas(b)); bounds = old
    val all = IntArray(64 * 32); b.getPixels(all, 0, 64, 0, 0, 64, 32)
    val solid = all.filter { Color.alpha(it) > 140 }
    solid.isEmpty() || solid.count { 0.3 * Color.red(it) + 0.59 * Color.green(it) + 0.11 * Color.blue(it) < 58 } < solid.size * 0.4
}.getOrDefault(true)
