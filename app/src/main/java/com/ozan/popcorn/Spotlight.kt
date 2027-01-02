package com.ozan.popcorn

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.GradientDrawable
import android.media.FaceDetector
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.text.TextUtils
import android.util.LruCache
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.animation.DecelerateInterpolator
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.res.ResourcesCompat
import coil.imageLoader
import coil.request.ImageRequest
import coil.request.SuccessResult
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** The measures of the tall cards, in dp. Closed it is a poster, open it is the whole picture. */
const val TALL = 240; const val NARROW = 160; const val BROAD = 427; const val UNDER = 82
val RED = Color.rgb(229, 40, 52)

// MARK: - pictures

/** A scene, and where in it the eye goes: the closed card shows that part of it. */
class Scene(val bitmap: Bitmap, val at: Float)

object Scenes {
    private val kept = object : LruCache<String, Scene>(56 * 1024) { override fun sizeOf(k: String, v: Scene) = v.bitmap.byteCount / 1024 }
    private val logos = object : LruCache<String, Bitmap>(8 * 1024) { override fun sizeOf(k: String, v: Bitmap) = v.byteCount / 1024 }
    private val one = Mutex()           // the faces are looked for one by one: the streamer has other things to do

    fun ready(path: String?) = path?.let { kept.get(it) }
    fun logoReady(t: Title) = logos.get(t.key)

    private suspend fun bitmap(c: Context, url: String, plain: Boolean): Bitmap? {
        val r = c.imageLoader.execute(ImageRequest.Builder(c).data(url).allowHardware(false).apply { if (plain) bitmapConfig(Bitmap.Config.RGB_565) }.build())
        return ((r as? SuccessResult)?.drawable as? BitmapDrawable)?.bitmap
    }
    suspend fun of(c: Context, path: String, wide: Boolean): Scene? = withContext(Dispatchers.Default) {
        kept.get(path) ?: bitmap(c, Tmdb.image(path, if (wide) "w780" else "w500")!!, false)?.let { b -> Scene(b, if (wide) one.withLock { runCatching { eye(b) }.getOrDefault(0.5f) } else 0.5f).also { kept.put(path, it) } }
    }
    /** The title's own name as it is drawn, without the empty room around it. */
    suspend fun logo(c: Context, t: Title): Bitmap? = withContext(Dispatchers.Default) {
        logos.get(t.key)?.let { return@withContext it }
        val path = Logos.of(t) ?: return@withContext null
        val b = bitmap(c, Tmdb.image(path, "w300")!!, false) ?: return@withContext null
        if (!BitmapDrawable(c.resources, b).shines()) return@withContext null          // black, made for a light page
        b.also { logos.put(t.key, it) }
    }

    /** The largest face, and where there is none the busiest part, not too far from the middle. */
    private fun eye(b: Bitmap): Float {
        val w = 320; val h = (320f * b.height / b.width).toInt().coerceIn(2, 400) / 2 * 2
        val small = Bitmap.createBitmap(w, h, Bitmap.Config.RGB_565); Canvas(small).drawBitmap(b, null, RectF(0f, 0f, w.toFloat(), h.toFloat()), Paint(Paint.FILTER_BITMAP_FLAG))
        val faces = arrayOfNulls<FaceDetector.Face>(4); val n = FaceDetector(w, h, 4).findFaces(small, faces)
        val mid = android.graphics.PointF()
        faces.take(n).filterNotNull().filter { it.confidence() > 0.45f && it.eyesDistance() > 9 }.maxByOrNull { it.eyesDistance() }?.let { it.getMidPoint(mid); return (mid.x / w).coerceIn(0f, 1f) }
        val all = IntArray(w * h); small.getPixels(all, 0, w, 0, 0, w, h)
        fun light(p: Int) = Color.red(p) * 3 + Color.green(p) * 6 + Color.blue(p)
        val busy = FloatArray(w)
        for (y in 2 until h step 3) for (x in 1 until w) busy[x] += abs(light(all[y * w + x]) - light(all[y * w + x - 1])).toFloat()
        val window = (h * NARROW / TALL).coerceAtMost(w); var sum = 0f; for (x in 0 until window) sum += busy[x]
        var best = sum; var at = 0; for (x in 1..w - window) { sum += busy[x + window - 1] - busy[x - 1]; if (sum > best) { best = sum; at = x } }
        return 0.5f + ((at + window / 2f) / w - 0.5f) * 0.6f
    }
}

// MARK: - stickers

/** A word about the title, in our own language, with a small picture in colors. */
class Sticker(val icon: Int, val name: String, val text: String)

object Stickers {
    /** Those that are not a genre of their own in the app. */
    private val own = mapOf("music" to R.drawable.ic_music, "reality" to R.drawable.ic_reality, "fantasy" to R.drawable.ic_fantasy)
    private val said = mapOf(
        35 to ("comedy" to listOf("לצחוק בלי לחשוב יותר מדי", "ערב קליל על הספה", "הבדיחות כאן פוגעות")),
        27 to ("horror" to listOf("עדיף עם האור דולק", "לא לראות לבד", "תחזיקו חזק את השמיכה")),
        53 to ("thriller" to listOf("קשה להוריד ממנו את העיניים", "מתח עד הדקה האחרונה", "רק עוד רגע אחד והולכים לישון")),
        28 to ("action" to listOf("אקשן מהדקה הראשונה", "להגביר את הווליום", "אין רגע לנשום")),
        80 to ("crime" to listOf("מי עשה את זה?", "כולם חשודים", "כל רמז חשוב")),
        9648 to ("thriller" to listOf("חידה עד הסוף", "שום דבר לא כמו שהוא נראה")),
        10749 to ("romance" to listOf("פרפרים בבטן", "לראות ביחד, מתחת לשמיכה")),
        878 to ("scifi" to listOf("מסע לעולם אחר", "העתיד כבר כאן", "לשכוח לשעתיים מכדור הארץ")),
        14 to ("fantasy" to listOf("קצת קסם לסוף היום", "עולם שלם לגלות")),
        10751 to ("family" to listOf("לכל המשפחה, על ספה אחת", "גם הגדולים ייהנו")),
        16 to ("animation" to listOf("מצויר, ולא רק לילדים", "צבעים שעושים טוב")),
        12 to ("adventure" to listOf("יוצאים להרפתקה", "מסע שלא שוכחים")),
        99 to ("documentary" to listOf("סיפור אמיתי ששווה להכיר", "המציאות עולה על הדמיון")),
        10752 to ("war" to listOf("סיפור של אומץ")), 36 to ("classic" to listOf("חזרה בזמן")),
        10402 to ("music" to listOf("להגביר ולשיר")), 10764 to ("reality" to listOf("אי אפשר לראות רק פרק אחד")),
        18 to ("drama" to listOf("סיפור שנשאר איתך", "ערב של סיפור טוב", "להכין טישו")))

    fun of(t: Title, going: Boolean = false): List<Sticker> {
        val out = ArrayList<Sticker>()
        if (going) out += Sticker(R.drawable.ic_play, "going", "ממשיכים מאיפה שעצרת")
        t.place?.takeIf { it in 1..10 }?.let { out += Sticker(R.drawable.ic_flame, "rank", if (it == 1) "הכי חם היום" else "מקום $it היום") }
        Novelty.known(t)?.line?.takeIf { it.isNotEmpty() }?.let {
            // The flame is the place of today's list alone. What is still to come has a page of a calendar, and a film that comes home a house.
            val says = it.substringBefore("  ·  ")
            out += if ("לצפייה בבית" in says) Sticker(R.drawable.ic_home, "home", says) else Sticker(R.drawable.ic_episode_today, "episode_today", says)
        }
        if (Store.vote(t) == Vote.want) out += Sticker(R.drawable.ic_bookmark, "mine", "שמרת אותו לערב כזה")
        if (t.israeli) out += Sticker(R.drawable.ic_israeli, "israeli", "תוצרת הארץ")
        if (t.rating >= 8 && t.votes > 1200) out += Sticker(R.drawable.ic_heart_full, "loved", "אחד האהובים שיש")
        // The same title always says the same.
        Taste.common(t.genres).sortedBy { if (it == 18) 1 else 0 }.firstNotNullOfOrNull { said[it] }?.let { (icon, lines) -> out += Sticker(own[icon] ?: Filter.entries.firstOrNull { it.name == icon }?.icon ?: R.drawable.ic_drama, icon, lines[t.tmdb % lines.size]) }
        return out.take(2)
    }

    private val drawn = HashMap<String, Bitmap>()
    /** A picture of its own when there is one (sticker_comedy.png), else our line icon, in a soft run of colors. */
    private val shades = HashMap<String, Bitmap>()
    fun shadow(c: Context, s: Sticker, side: Int): Bitmap = shades.getOrPut("${s.name} $side") {
        val p = picture(c, s, side); val edge = side / 2; val b = Bitmap.createBitmap(side + 2 * edge, side + 2 * edge, Bitmap.Config.ARGB_8888); val at = IntArray(2)
        val soft = p.extractAlpha(Paint().apply { maskFilter = android.graphics.BlurMaskFilter(side / 5f, android.graphics.BlurMaskFilter.Blur.NORMAL) }, at)
        Canvas(b).apply { val k = Paint().apply { color = Color.BLACK; alpha = 190 }; drawBitmap(soft, (edge + at[0]).toFloat(), (edge + at[1]).toFloat(), k); drawBitmap(soft, (edge + at[0]).toFloat(), (edge + at[1]).toFloat(), k) }
        b
    }
    fun picture(c: Context, s: Sticker, side: Int): Bitmap = drawn.getOrPut(s.name) {
        val b = Bitmap.createBitmap(side, side, Bitmap.Config.ARGB_8888); val k = Canvas(b)
        @SuppressLint("DiscouragedApi") val own = c.resources.getIdentifier("sticker_" + s.name, "drawable", c.packageName)
        c.getDrawable(if (own != 0) own else s.icon)?.mutate()?.apply { setBounds(0, 0, side, side); if (own == 0) setTint(Color.WHITE); draw(k) }
        if (own == 0) k.drawRect(0f, 0f, side.toFloat(), side.toFloat(), Paint().apply {
            xfermode = PorterDuffXfermode(PorterDuff.Mode.SRC_IN)
            shader = LinearGradient(side.toFloat(), 0f, 0f, side.toFloat(), intArrayOf(0xFFFFB45C.toInt(), 0xFFFF5F8F.toInt(), 0xFFB26BFF.toInt()), null, Shader.TileMode.CLAMP)
        })
        b
    }
}
fun Context.stickerView(s: Sticker) = label(13f, Color.WHITE, R.font.rubik_medium).apply {
    text = s.text; gravity = Gravity.CENTER_VERTICAL; background = rounded(0xD9000000.toInt(), dp(6).toFloat()); setPadding(dp(9), dp(6), dp(11), dp(6))
    setCompoundDrawablesRelative(BitmapDrawable(resources, Stickers.picture(this@stickerView, s, dp(18))).apply { setBounds(0, 0, dp(18), dp(18)) }, null, null, null); compoundDrawablePadding = dp(7)
}

// MARK: - the card

/** One picture. Closed, a part of it stands like a poster; in focus the same picture opens to its whole width, and nothing in it moves or jumps.
 *  It always has its full size, and draws only as much as is open, so opening costs no new layout. */
class StretchView(c: Context, private val flat: Int = 0) : View(c) {
    private val full = dp(if (flat > 0) flat else BROAD).toFloat(); private val shut = dp(if (flat > 0) flat else NARROW).toFloat(); private val round = dp(8).toFloat()
    private val ink = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG); private val shade = Paint(Paint.ANTI_ALIAS_FLAG); private val plain = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val empty = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = CARD }
    private val frame = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = dp(3).toFloat(); color = Color.WHITE }
    private fun words(size: Int, font: Int) = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { textSize = dp(size).toFloat(); color = Color.WHITE; typeface = ResourcesCompat.getFont(context, font) }
    private val big = words(21, R.font.rubik_black); private val mid = words(13, R.font.rubik_medium); private val tag = words(12, R.font.rubik_bold); private val digit = words(30, R.font.rubik_black)
    private val r = RectF(); private val m = Matrix()
    private var scene: Scene? = null; private var wide = true; private var shader: BitmapShader? = null; private var logo: Bitmap? = null
    private var name = ""; private var label: String? = null; private var place: Int? = null; private var share = 0f; private var seen = false
    private var sticker: Sticker? = null; private var shutName: StaticLayout? = null; private var openName: StaticLayout? = null; private var dark: Shader? = null
    var open = 0f; private set
    /** How much of the picture is left over the film that plays under it. */
    private var still = 1f
    /** While the film runs: the sticker is only its icon, and the name is small, so there is a film to see. */
    private var tuck = 0f; private var tucking: ValueAnimator? = null
    private var opening: ValueAnimator? = null; private var fading: ValueAnimator? = null
    var moved: (() -> Unit)? = null

    private fun lay(s: String, w: Float) = StaticLayout.Builder.obtain(s, 0, s.length, big, w.toInt()).setMaxLines(3).setEllipsize(TextUtils.TruncateAt.END).setIncludePad(false)

    fun bind(t: Title, label: String?, place: Int?, share: Float, seen: Boolean) {
        // A number at the end belongs to the word before it. And the direction is that of the whole name, or on a line of its own it jumps to the wrong side.
        name = t.name.trim().replace(Regex("\\s+(\\d{1,4}[!?.]?)$"), "\u00A0$1"); val way = if (Words.rightToLeft(name)) android.text.TextDirectionHeuristics.RTL else android.text.TextDirectionHeuristics.LTR; this.label = label; this.place = place; this.share = share; this.seen = seen; wide = t.backdrop != null
        sticker = Stickers.of(t, share > 0).firstOrNull()
        shutName = lay(name, shut * 0.84f).setAlignment(Layout.Alignment.ALIGN_CENTER).setTextDirection(way).build(); openName = lay(name, full * 0.5f).setTextDirection(way).setAlignment(if (way === android.text.TextDirectionHeuristics.RTL) Layout.Alignment.ALIGN_NORMAL else Layout.Alignment.ALIGN_OPPOSITE).build()
        set(null); logo = null; still = 1f; fading?.cancel(); tuck = 0f; tucking?.cancel(); invalidate()
    }
    fun retell(t: Title) { sticker = Stickers.of(t, share > 0).firstOrNull(); invalidate() }
    fun set(s: Scene?) { scene = s; shader = s?.let { BitmapShader(it.bitmap, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP) }; ink.shader = shader; invalidate() }
    fun name(b: Bitmap?) { logo = b; invalidate() }
    fun open(on: Boolean, now: Boolean = false) {
        opening?.cancel(); val to = if (on) 1f else 0f; alive(on && !now)
        if (!on) film(false)
        if (now || open == to) { open = to; invalidate(); moved?.invoke(); return }
        opening = ValueAnimator.ofFloat(open, to).apply { duration = 300; interpolator = DecelerateInterpolator(1.7f); addUpdateListener { open = it.animatedValue as Float; invalidate(); moved?.invoke() }; start() }
    }
    /** The picture clears away from over the film, or comes back. */
    fun film(on: Boolean) {
        tucking?.cancel(); val small = if (on) 1f else 0f
        // The name is read first, and a moment later it steps aside.
        if (tuck != small) tucking = ValueAnimator.ofFloat(tuck, small).apply { duration = if (on) 550 else 260; startDelay = if (on) 1300 else 0; interpolator = DecelerateInterpolator(1.6f); addUpdateListener { tuck = it.animatedValue as Float; invalidate() }; start() }
        val to = if (on) 0f else 1f; fading?.cancel(); if (still == to) return
        fading = ValueAnimator.ofFloat(still, to).apply { duration = if (on) 500 else 260; addUpdateListener { still = it.animatedValue as Float; invalidate() }; start() }
    }

    private fun mix(a: Float, b: Float) = if (flat > 0) a else a + (b - a) * open
    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) { dark = LinearGradient(0f, h * 0.45f, 0f, h.toFloat(), 0x00000000, 0xC8000000.toInt(), Shader.TileMode.CLAMP); shade.shader = dark }

    override fun onDraw(k: Canvas) {
        val h = height.toFloat(); val w = mix(shut, full); val x = full - w; r.set(x, 0f, full, h)
        val s = scene
        if (s == null) k.drawRoundRect(r, round, round, empty) else if (still > 0) {
            val bw = s.bitmap.width.toFloat(); val bh = s.bitmap.height.toFloat()
            val scale = if (wide) max(full / bw, h / bh) else max(w / bw, h / bh)
            val long = bw * scale; val c = mix(s.at * long, long / 2).coerceIn(w / 2, max(w / 2, long - w / 2))
            m.setScale(scale, scale); m.postTranslate(x + w / 2 - c, if (wide) (h - bh * scale) / 2 else min(0f, (h - bh * scale) * 0.3f))
            shader?.setLocalMatrix(m); ink.shader = shader; ink.alpha = (255 * still).toInt()
            k.drawRoundRect(r, round, round, ink)
        }
        shade.alpha = (255 * (0.55f + 0.45f * still) * (1 - 0.6f * tuck)).toInt(); k.drawRoundRect(r, round, round, shade)
        val foot = h - dp(14) - (if (share > 0) dp(8) else 0); val mark = label != null
        title(k, x, w, foot - (if (mark) dp(18) * (if (flat > 0) 1f else 1 - open) else 0f))
        if (place != null && open < 1) number(k, x, w)
        if (mark && (open < 1 || flat > 0)) tag(k, x, w, h)
        if (open > 0.5f && flat == 0) sticker?.let { sticker(k, it, x + dp(14), foot, ((open - 0.5f) * 510).toInt()) }
        if (share > 0) { k.save(); path.rewind(); path.addRoundRect(r, round, round, android.graphics.Path.Direction.CW); k.clipPath(path); val y = h - dp(5) - dp(3) * open; plain.color = 0xCCE8E8EC.toInt(); k.drawRect(x, y, full, h, plain); plain.color = RED; k.drawRect(x, y, x + w * share, h, plain); k.restore() }
        if (seen) { plain.color = 0xB3000000.toInt(); k.drawCircle(x + dp(20), dp(20).toFloat(), dp(12).toFloat(), plain); context.getDrawable(R.drawable.ic_eye)?.apply { setBounds(x.toInt() + dp(12), dp(12), x.toInt() + dp(28), dp(28)); draw(k) } }
        if (open > 0) { frame.alpha = (255 * open).toInt(); val i = frame.strokeWidth / 2; r.inset(i, i); k.drawRoundRect(r, round - i, round - i, frame) }
    }

    /** From the middle of the poster to the corner of the picture. */
    private fun title(k: Canvas, x: Float, w: Float, foot: Float) {
        val b = logo
        if (b != null) {
            val rate = b.width.toFloat() / b.height
            fun fit(mw: Float, mh: Float) = if (mw / mh > rate) mh * rate else mw
            val lw = mix(fit(shut * 0.84f, dp(64).toFloat()), fit(full * 0.4f, dp(72).toFloat()) * (1 - 0.5f * tuck)); val lh = lw / rate
            val cx = mix(x + w / 2, full - dp(16) - lw / 2)
            plain.color = Color.BLACK; plain.alpha = 255; r2.set(cx - lw / 2, foot - lh, cx + lw / 2, foot); k.drawBitmap(b, null, r2, plain)
        } else {
            val a = shutName; val o = openName
            if (a != null && (open < 0.5f || flat > 0)) { big.alpha = if (flat > 0) 255 else (255 * (1 - open * 2)).toInt(); k.save(); k.translate(x + (w - a.width) / 2, foot - a.height); a.draw(k); k.restore() }
            if (o != null && open >= 0.5f && flat == 0) { big.alpha = (255 * (open * 2 - 1)).toInt(); k.save(); k.scale(1 - 0.45f * tuck, 1 - 0.45f * tuck, full - dp(16), foot); k.translate(full - dp(16) - o.width, foot - o.height); o.draw(k); k.restore() }
            big.alpha = 255
        }
    }
    private val r2 = RectF()
    private fun number(k: Canvas, x: Float, w: Float) {
        val s = "$place"; val wide = digit.measureText(s); val a = 1 - open; val high = dp(42).toFloat(); val side = max(high * 0.86f, wide + dp(16))
        plain.shader = LinearGradient(0f, 0f, 0f, high, 0xFFE5283A.toInt(), 0xFFB0101F.toInt(), Shader.TileMode.CLAMP); plain.alpha = (255 * a).toInt()
        r2.set(full - side, 0f, full, high); k.save(); k.clipRect(r2); r2.set(full - side, 0f, full, high + round); path.rewind(); path.addRoundRect(r2, floatArrayOf(0f, 0f, round, round, 0f, 0f, round * 2, round * 2), android.graphics.Path.Direction.CW); k.drawPath(path, plain); k.restore(); plain.shader = null
        digit.alpha = (255 * a).toInt(); k.drawText(s, full - side / 2 - wide / 2, high / 2 - (digit.descent() + digit.ascent()) / 2, digit)
    }
    /** The icon of a sticker lives for a moment when its card opens: a heart beats, a flame flickers, a rocket lifts. Then it rests, so that nothing is drawn for nothing. */
    private var living: ValueAnimator? = null; private var beat = -1f
    private fun alive(on: Boolean) {
        living?.cancel(); beat = -1f
        if (!on || sticker == null) return
        living = ValueAnimator.ofFloat(0f, 1f).apply { duration = 2600; startDelay = 260; interpolator = android.view.animation.LinearInterpolator(); addUpdateListener { beat = it.animatedValue as Float; invalidate() }
            addListener(object : android.animation.AnimatorListenerAdapter() { override fun onAnimationEnd(a: android.animation.Animator) { beat = -1f; invalidate() } }); start() }
    }
    private fun live(k: Canvas, name: String, cx: Float, cy: Float, side: Int) {
        val t = beat; if (t < 0) return
        val fade = (1 - t).coerceAtMost(0.5f) * 2; val turn = (t * Math.PI * 2).toFloat()
        fun wave(times: Float) = kotlin.math.sin(turn * times)
        when (name) {
            "loved", "romance", "going" -> { val p = (t * 3) % 1; val s = 1 + 0.2f * fade * (if (p < 0.18f) kotlin.math.sin(p / 0.18f * Math.PI).toFloat() else if (p in 0.24f..0.42f) 0.7f * kotlin.math.sin((p - 0.24f) / 0.18f * Math.PI).toFloat() else 0f); k.scale(s, s, cx, cy) }
            "rank" -> { k.scale(1 + 0.05f * fade * wave(7f), 1 + 0.16f * fade * wave(5f), cx, cy + side / 2f); k.rotate(4 * fade * wave(3f), cx, cy + side / 2f) }
            "scifi" -> k.translate(0f, -dp(3) * fade * (0.5f + 0.5f * wave(2f)))
            "horror", "action" -> k.rotate(9 * fade * wave(9f), cx, cy)
            // The eye blinks twice, the notes sway, the wand is waved.
            "reality" -> { val p = (t * 2) % 1; k.scale(1f, if (p in 0.3f..0.5f) 1 - 0.85f * kotlin.math.sin((p - 0.3f) / 0.2f * Math.PI).toFloat() else 1f, cx, cy) }
            "music" -> { k.rotate(9 * fade * wave(3f), cx, cy); k.translate(0f, -dp(2) * fade * kotlin.math.abs(wave(3f))) }
            "fantasy" -> k.rotate(16 * fade * wave(2f), cx - side / 2f, cy + side / 2f)
            "comedy", "short" -> k.rotate(14 * fade * wave(3f), cx, cy)
            else -> { val s = 1 + 0.16f * fade * kotlin.math.abs(wave(1.5f)); k.scale(s, s, cx, cy) }
        }
    }
    private val path = android.graphics.Path()
    private fun tag(k: Canvas, x: Float, w: Float, h: Float) {
        val s = label ?: return; val tw = tag.measureText(s) + dp(18); val a = if (flat > 0) 255 else ((1 - open) * 255).toInt(); val c = x + w / 2; val y = h - dp(23)
        plain.color = Color.rgb(214, 32, 46); plain.alpha = a; val q = dp(5).toFloat(); path.rewind(); path.addRoundRect(c - tw / 2, y, c + tw / 2, h, floatArrayOf(q, q, q, q, 0f, 0f, 0f, 0f), android.graphics.Path.Direction.CW); k.drawPath(path, plain)
        tag.alpha = a; k.drawText(s, c - tw / 2 + dp(9), y + dp(11.5f.toInt()) - (tag.descent() + tag.ascent()) / 2, tag)
    }
    private fun sticker(k: Canvas, s: Sticker, x: Float, foot: Float, a: Int) {
        val side = dp(18); val most = full * 0.48f; val said = TextUtils.ellipsize(s.text, mid, most, TextUtils.TruncateAt.END).toString(); val tw = mid.measureText(said); val high = dp(29).toFloat()
        // Folded, the plate closes around the icon.
        val wide = (tw + side + dp(26)) + (high - (tw + side + dp(26))) * tuck
        plain.color = Color.BLACK; plain.alpha = (a * 200 / 255 * (1 - tuck)).toInt(); k.drawRoundRect(x, foot - high, x + wide, foot, dp(6).toFloat(), dp(6).toFloat(), plain)
        if (tuck < 1) { k.save(); k.clipRect(x, foot - high, x + max(0f, wide - side - dp(10)), foot); mid.alpha = (a * max(0f, 1 - tuck * 1.6f)).toInt(); k.drawText(said, x + dp(10), foot - high / 2 - (mid.descent() + mid.ascent()) / 2, mid); k.restore() }
        // Without the plate, only a soft shadow, so that it is also seen on snow.
        if (tuck > 0) { plain.alpha = (a * tuck).toInt(); val g = Stickers.shadow(context, s, side); val d = (g.width - side) / 2f; k.drawBitmap(g, x + wide - side - dp(9) + (dp(9) - (high - side) / 2) * tuck - d, foot - high / 2 - side / 2 - d, plain) }
        val ix = x + wide - side - dp(9) + (dp(9) - (high - side) / 2) * tuck; val iy = foot - high / 2 - side / 2
        plain.alpha = a; k.save(); live(k, s.name, ix + side / 2f, iy + side / 2f, side); k.drawBitmap(Stickers.picture(context, s, side), ix, iy, plain); k.restore()
    }
}

// MARK: - what is said under it

/** "סרט · קומדיה · 2026 · 145 דק׳ · 16+" */
object Said {
    suspend fun details(t: Title) = Tmdb.get("/${t.kind.tmdb}/${t.tmdb}?language=he-IL&append_to_response=videos,external_ids,${if (t.kind.movies) "release_dates" else "content_ratings"}&include_video_language=he,en")

    private fun age(t: Title, d: JSONObject): String? {
        val all = d.optJSONObject(if (t.kind.movies) "release_dates" else "content_ratings")?.optJSONArray("results")?.objects() ?: return null
        fun of(c: String) = all.firstOrNull { it.optString("iso_3166_1") == c }?.let { x -> if (t.kind.movies) x.optJSONArray("release_dates")?.objects()?.firstNotNullOfOrNull { it.text("certification") } else x.text("rating") }
        val n = of("IL")?.filter(Char::isDigit)?.toIntOrNull() ?: when (of("US")) { "PG-13" -> 13; "R", "NC-17", "TV-MA" -> 17; "TV-14" -> 14; else -> null }
        return n?.takeIf { it in 7..18 }?.let { ltr("$it+") }
    }
    fun line(t: Title, d: JSONObject?): String {
        val m = d?.optInt("runtime") ?: 0; val seasons = d?.optInt("number_of_seasons") ?: 0
        return listOfNotNull(if (t.kind.movies) "סרט" else "סדרה", t.genreLine().split(" · ").first().ifEmpty { null }, t.year?.toString(), if (m > 0) "$m דקות" else null,
            when { seasons == 1 -> "עונה אחת"; seasons > 1 -> "$seasons עונות"; else -> null }, d?.let { age(t, it) }, if (t.rating > 0 && t.votes > 10) "★ %.1f".format(java.util.Locale.US, t.rating) else null).joinToString("  •  ")
    }
}

// MARK: - the trailer in the picture

/** The trailer, where the picture stands. There is one for a page, and it lies under the cards: the picture clears away from over it. */
@SuppressLint("SetJavaScriptEnabled", "ViewConstructor")
class Teaser(private val a: MainActivity, private val scope: CoroutineScope) : FrameLayout(a) {
    companion object { private var walled = 0 }
    private var web: WebView? = null; private var job: Job? = null; private var plays: ((Boolean) -> Unit)? = null; private var on = false; private var clips: List<Trailers.Clip> = emptyList(); private var at = 0; private var turn = 0
    private val late = Runnable { next() }
    /** The player of YouTube is open and its clip stands: another one starts in it at once, with no page to load. */
    private var warm = false; private var words = false; private var asked = 0L
    init { visibility = View.INVISIBLE; roundCorners(dp(8)); setBackgroundColor(Color.BLACK); layoutDirection = View.LAYOUT_DIRECTION_LTR }

    /** After a moment of standing on it. `place`: where in this page, asked only then, when everything has come to rest. */
    fun want(t: Title, wait: Long = 1500, place: () -> RectF?, say: (Boolean) -> Unit) {
        stop(); if (!Prefs.flag("teasers", true) || walled >= 2) return
        job = scope.launch {
            // It is looked for while the picture is still being looked at, so that the wait is only the wait.
            val from = android.os.SystemClock.uptimeMillis(); asked = from; delay(400)
            val found = Trailers.known(t) ?: withContext(Dispatchers.IO) { runCatching { Trailers.of(t, Said.details(t)) }.getOrDefault(emptyList()) }; if (found.isEmpty()) return@launch
            delay(max(0L, wait - (android.os.SystemClock.uptimeMillis() - from)))
            var r = place(); var tries = 0; while (r == null && tries++ < 6) { delay(120); r = place() }; if (r == null) return@launch
            clips = found; at = 0; plays = say
            (layoutParams as LayoutParams).let { it.gravity = Gravity.TOP or Gravity.LEFT; it.width = r.width().toInt(); it.height = r.height().toInt(); it.leftMargin = r.left.toInt(); it.topMargin = r.top.toInt(); layoutParams = it }
            val w = web ?: runCatching { make() }.getOrNull() ?: return@launch
            // The film fills the place: what is too high for a low one goes over its edges.
            val high = max(r.height(), r.width() * 9 / 16).toInt(); w.layoutParams = LayoutParams(MATCH, high).apply { topMargin = -((high - r.height()) / 2).toInt() }
            visibility = View.VISIBLE; w.onResume(); load()
        }
    }
    private fun load() {
        on = false; removeCallbacks(late); postDelayed(late, 12_000); val c = clips.getOrNull(at) ?: return stop(); turn++; val w = web ?: return stop()
        if (warm) { val n = turn; words = !c.hebrew; w.evaluateJavascript("window.late=${Voice.clip};window.words=${if (words) 1 else 0};window.quiet=${if (Prefs.flag("teaserSound", true)) 0 else 1};var v=document.querySelector('video');if(v&&!window.quiet)v.muted=false;window.other?window.other('${c.key}'):0") { if (n == turn && it != "1") fresh(c) } } else fresh(c)
    }
    private fun fresh(c: Trailers.Clip) {
        warm = false; words = !c.hebrew
        web?.loadUrl("https://www.youtube.com/embed/${c.key}?autoplay=1&controls=0&rel=0&fs=0&disablekb=1&iv_load_policy=3&playsinline=1&hl=he${if (c.hebrew) "" else "&cc_lang_pref=he&cc_load_policy=1"}", mapOf("Referer" to "https://com.ozan.popcorn/"))
    }
    private fun next() { if (plays == null) return; if (at + 1 < min(2, clips.size)) { at++; load() } else stop() }
    private fun make() = WebView(a).also { w ->
        w.settings.javaScriptEnabled = true; w.settings.mediaPlaybackRequiresUserGesture = false; w.settings.domStorageEnabled = true; w.setBackgroundColor(Color.BLACK); w.isFocusable = false
        w.descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
        w.webChromeClient = object : WebChromeClient() { override fun onConsoleMessage(m: android.webkit.ConsoleMessage): Boolean { if ("state" in m.message() || "wall" in m.message() || "refused" in m.message()) android.util.Log.i("Popcorn", "teaser: " + m.message().take(200)); return true }; override fun getDefaultVideoPoster(): Bitmap = Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888) }
        w.webViewClient = object : android.webkit.WebViewClient() { 
            // As soon as there is a page, and not only when the last of it is here: on a streamer that is seconds later.
            override fun onPageCommitVisible(v: WebView, url: String?) = eyes(v)
            override fun onPageFinished(v: WebView, url: String?) = eyes(v)
            private fun eyes(v: WebView) { if (plays != null) { if (!Prefs.flag("teaserSound", true)) v.evaluateJavascript("window.quiet=1", null); v.evaluateJavascript("window.late=${Voice.clip};window.words=${if (words) 1 else 0}", null); v.evaluateJavascript(TRAILER_EYES, null) } }
        }
        w.addJavascriptInterface(Ears(), "app"); addView(w, LayoutParams(MATCH, MATCH)); web = w
    }
    private inner class Ears {
        @JavascriptInterface fun state(s: Int) { val n = turn; post { if (n == turn) heard(s) } }
        @JavascriptInterface fun time(now: Double, all: Double) {}
        /** YouTube wants to see a person first: then there are only pictures, until the app is opened again. */
        @JavascriptInterface fun wall() { post { walled++; stop() } }
        @JavascriptInterface fun bad() { val n = turn; post { if (n == turn) next() } }
    }
    private fun heard(s: Int) { when (s) { 1 -> if (!on && plays != null) { on = true; warm = true; walled = 0; removeCallbacks(late); android.util.Log.i("Popcorn", "teaser: plays after ${android.os.SystemClock.uptimeMillis() - asked} ms"); plays?.invoke(true) }; 0 -> if (on) stop() } }

    /** Back to the picture. */
    fun stop() {
        job?.cancel(); job = null; removeCallbacks(late); val p = plays; plays = null; turn++
        if (on) { on = false; p?.invoke(false); web?.evaluateJavascript("var v=document.querySelector('video');if(v)v.pause()", null); val n = turn; postDelayed({ if (n == turn) leave() }, 280) } else leave()
    }
    private fun leave() {
        visibility = View.INVISIBLE; val w = web ?: return
        if (warm) w.evaluateJavascript("window.still&&window.still()", null) else { w.stopLoading(); w.loadUrl("about:blank"); w.onPause() }
    }
    fun close() { stop(); warm = false; web?.let { removeView(it); it.destroy() }; web = null }
}

// MARK: - the great picture at the head

/** One title over the whole width, with the ways into it. */
@SuppressLint("ViewConstructor")
class Billboard(private val a: MainActivity, private val scope: CoroutineScope, private val go: (Title) -> Unit, private val about: (Title) -> Unit) : FrameLayout(a) {
    var title: Title? = null; private set
    private val picture = ImageView(a).apply { scaleType = ImageView.ScaleType.CENTER_CROP }
    private val logo = ImageView(a).apply { scaleType = ImageView.ScaleType.FIT_END; adjustViewBounds = false }
    private val name = a.label(38f, Color.WHITE, R.font.rubik_black, 2)
    private val meta = a.label(13.5f, Color.WHITE, R.font.rubik_medium)
    private val story = a.label(14f, 0xFFD8D8DC.toInt(), lines = 2).apply { setLineSpacing(0f, 1.15f) }
    private val marks = LinearLayout(a).apply { gravity = Gravity.CENTER_VERTICAL }
    val play = a.key("הפעל", R.drawable.ic_play, true) { title?.let(go) }
    val more = a.key("מידע נוסף", null, false) { title?.let(about) }
    private val box = FrameLayout(a).apply {
        roundCorners(dp(14))
        addView(picture, LayoutParams(MATCH, MATCH))
        addView(View(a).apply { background = GradientDrawable(GradientDrawable.Orientation.RIGHT_LEFT, intArrayOf(0xE6000000.toInt(), 0x99000000.toInt(), 0x1A000000, 0x00000000)) }, LayoutParams(MATCH, MATCH))
        addView(View(a).apply { background = GradientDrawable(GradientDrawable.Orientation.BOTTOM_TOP, intArrayOf(0x99000000.toInt(), 0x00000000)) }, LayoutParams(MATCH, dp(120), Gravity.BOTTOM))
        addView(View(a).apply { background = rounded(Color.TRANSPARENT, dp(14).toFloat(), dp(1), 0x40FFFFFF) }, LayoutParams(MATCH, MATCH))
    }
    init {
        clipChildren = false; layoutParams = LayoutParams(MATCH, dp(HIGH + 16))
        addView(box, LayoutParams(MATCH, dp(HIGH)).apply { marginStart = dp(48); marginEnd = dp(48) })
        addView(LinearLayout(a).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.BOTTOM; clipChildren = false; clipToPadding = false
            addView(logo, LinearLayout.LayoutParams(dp(300), dp(96))); addView(name, LinearLayout.LayoutParams(dp(420), WRAP))
            addView(meta, LinearLayout.LayoutParams(dp(520), WRAP).apply { topMargin = dp(12) }); addView(story, LinearLayout.LayoutParams(dp(430), WRAP).apply { topMargin = dp(6) })
            addView(LinearLayout(a).apply { clipChildren = false; addView(play, LinearLayout.LayoutParams(WRAP, dp(42)).apply { marginEnd = dp(10) }); addView(more, LinearLayout.LayoutParams(WRAP, dp(42))) }, LinearLayout.LayoutParams(WRAP, WRAP).apply { topMargin = dp(16) })
        }, LayoutParams(WRAP, dp(HIGH), Gravity.START or Gravity.TOP).apply { marginStart = dp(76); bottomMargin = 0; topMargin = -dp(24) })
        addView(marks, LayoutParams(WRAP, WRAP, Gravity.END or Gravity.TOP).apply { marginEnd = dp(66); topMargin = dp(HIGH - 48) })
    }
    private var clears = 1f
    private val aside = Runnable { tuck(true) }
    fun film(on: Boolean) {
        picture.animate().alpha(if (on) 0f else 1f).setDuration(if (on) 500 else 260).start(); removeCallbacks(aside)
        if (on) postDelayed(aside, 1300) else tuck(false)
    }
    /** What is written steps aside for the film: a small name right over the keys, and stickers that are only their icons. */
    private fun tuck(on: Boolean) {
        val down = if (on) (meta.height + story.height + dp(18)).toFloat() else 0f; val k = if (on) 0.6f else 1f; val long = if (on) 550L else 260L
        listOf(logo, name).forEach { v -> v.pivotX = v.width.toFloat(); v.pivotY = v.height.toFloat(); v.animate().scaleX(k).scaleY(k).translationY(down).setDuration(long).start() }
        listOf(meta, story).forEach { it.animate().alpha(if (on) 0f else 1f).setDuration(long * 2 / 3).start() }
        small = on; if (marks.childCount > 0) { android.transition.TransitionManager.beginDelayedTransition(marks, android.transition.ChangeBounds().setDuration(long)); fold() }
    }
    private var small = false
    private fun fold() { for (i in 0 until marks.childCount) (marks.getChildAt(i) as? TextView)?.let { v -> v.background?.alpha = if (small) 0 else 255; v.text = if (small) "" else v.tag as? String ?: v.text; v.compoundDrawablePadding = if (small) 0 else dp(7); v.setPadding(dp(if (small) 6 else 9), dp(6), dp(if (small) 6 else 11), dp(6)) } }
    fun place(over: View): RectF? { if (!box.isAttachedToWindow || box.width == 0) return null; val p = IntArray(2); box.getLocationInWindow(p); val q = IntArray(2); over.getLocationInWindow(q); return RectF(0f, 0f, box.width.toFloat(), box.height.toFloat()).apply { offset((p[0] - q[0]).toFloat(), (p[1] - q[1]).toFloat()) } }

    fun show(t: Title) {
        if (t.key == title?.key) return
        title = t; name.text = sided(t.name); name.visibility = View.VISIBLE; logo.visibility = View.GONE; meta.text = Said.line(t, null); story.text = t.overview; picture.alpha = 1f; removeCallbacks(aside); small = false; listOf(meta, story).forEach { it.animate().cancel(); it.alpha = 1f }; listOf(logo, name).forEach { it.animate().cancel(); it.scaleX = 1f; it.scaleY = 1f; it.translationY = 0f }
        picture.show(Tmdb.image(t.backdrop, "w1280")); stick(t); play.contentDescription = "הפעל, ${t.name}"
        Novelty.look(t) { if (title === t) stick(t) }
        scope.launch {
            val d = withContext(Dispatchers.IO) { runCatching { Said.details(t) }.getOrNull() }; if (title !== t) return@launch
            meta.text = Said.line(t, d); if (t.overview.isBlank()) story.text = d?.text("overview") ?: ""
            val path = withContext(Dispatchers.IO) { Logos.of(t) } ?: return@launch
            if (title === t) logo.logo(listOf(path)) { if (it && title === t) { logo.visibility = View.VISIBLE; name.visibility = View.GONE } }
        }
    }
    private fun stick(t: Title) { marks.removeAllViews(); Stickers.of(t).forEach { marks.addView(a.stickerView(it).apply { tag = text.toString() }, LinearLayout.LayoutParams(WRAP, WRAP).apply { marginStart = dp(8) }) }; if (small) fold() }
    fun take() = play.requestFocus()
    companion object { const val HIGH = 356 }
}

/** The keys on the great picture: white when they are reached. */
fun Context.key(text: String, icon: Int?, first: Boolean, click: () -> Unit): TextView = pill(text) { click() }.apply {
    textSize = 15f; setPadding(dp(24), 0, dp(24), 0); height = dp(42); contentDescription = text; icon(icon)
    background = android.graphics.drawable.StateListDrawable().apply { addState(intArrayOf(android.R.attr.state_focused), rounded(Color.WHITE, dp(21).toFloat())); addState(intArrayOf(), rounded(if (first) 0x59FFFFFF else 0x38FFFFFF, dp(21).toFloat())) }
}
