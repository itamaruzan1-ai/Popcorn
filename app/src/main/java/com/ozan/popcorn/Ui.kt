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
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.TextView
import androidx.core.content.res.ResourcesCompat
import coil.dispose
import coil.load

val NIGHT = Color.parseColor("#0E0A1A")
val CREAM = Color.parseColor("#FFF4DF")
val CORN = Color.parseColor("#FFC64B")
val DIM = Color.parseColor("#B8AFCB")
val CARD = Color.parseColor("#221A38")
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
        addState(intArrayOf(android.R.attr.state_selected), rounded(Color.parseColor("#3D2F66"), dp(19).toFloat()))
        addState(intArrayOf(), rounded(Color.parseColor("#26FFFFFF"), dp(19).toFloat()))
    }
    setTextColor(ColorStateList(arrayOf(intArrayOf(android.R.attr.state_focused), intArrayOf(android.R.attr.state_selected), intArrayOf()), intArrayOf(NIGHT, CORN, CREAM)))
    growOnFocus(1.06f)
    setOnClickListener { click(this) }
}

/** A small line icon before the words, in the color of the words. */
fun TextView.icon(res: Int?) {
    val d = res?.let { context.getDrawable(it)?.mutate() }?.apply { setBounds(0, 0, dp(18), dp(18)); setTintList(textColors) }
    setCompoundDrawablesRelative(d, null, null, null)
    compoundDrawablePadding = dp(8)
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
        addView(View(c).apply { background = GradientDrawable(GradientDrawable.Orientation.RIGHT_LEFT, intArrayOf(NIGHT, 0xE60E0A1A.toInt(), 0x400E0A1A, 0x260E0A1A)) }, LayoutParams(MATCH, MATCH))
        addView(View(c).apply { background = GradientDrawable(GradientDrawable.Orientation.BOTTOM_TOP, intArrayOf(NIGHT, 0xCC0E0A1A.toInt(), 0x000E0A1A, 0x000E0A1A)) }, LayoutParams(MATCH, MATCH))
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
