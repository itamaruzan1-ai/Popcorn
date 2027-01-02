package com.ozan.popcorn

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.drawable.GradientDrawable
import android.media.MediaMetadata
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.text.TextUtils
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.annotation.OptIn
import androidx.core.content.res.ResourcesCompat
import androidx.media3.common.text.CueGroup
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import coil.load
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.json.JSONObject
import kotlin.math.max
import kotlin.math.min

fun clock(t: Double): String { val s = max(0, t.toInt()); return if (s >= 3600) "%d:%02d:%02d".format(java.util.Locale.US, s / 3600, s / 60 % 60, s % 60) else "%d:%02d".format(java.util.Locale.US, s / 60, s % 60) }

/** White words with a black edge, readable on any picture. */
class WordsView(c: Context) : TextView(c) {
    private var spaced = false
    init {
        face(); gravity = Gravity.CENTER; textAlignment = TEXT_ALIGNMENT_CENTER; textDirection = TEXT_DIRECTION_FIRST_STRONG
        setTextColor(Color.WHITE); setPadding(dp(6), dp(4), dp(6), dp(4)); isFocusable = false
        // A comma or a digit from another font would push its line away from the other one.
        if (android.os.Build.VERSION.SDK_INT >= 28) isFallbackLineSpacing = false; includeFontPadding = false; spaced = true; even()
    }
    /** The same distance between two lines in every font, whatever room the font itself asks for. */
    private fun even() { if (spaced) { val f = paint.fontMetrics; setLineSpacing(textSize * 1.2f - (f.descent - f.ascent), 1f) } }
    override fun setTextSize(unit: Int, size: Float) { super.setTextSize(unit, size); even() }
    override fun setTypeface(tf: android.graphics.Typeface?) { super.setTypeface(tf); even() }
    /** The usual one has the shape and the widths of Arial, bold, as on the phone. */
    fun face() { typeface = when (Prefs.face) { "rubik" -> ResourcesCompat.getFont(context, R.font.rubik_medium); "heebo" -> ResourcesCompat.getFont(context, R.font.heebo_medium); "system" -> android.graphics.Typeface.DEFAULT; "arial" -> ResourcesCompat.getFont(context, R.font.liberation_bold); "mine" -> mine(); else -> ResourcesCompat.getFont(context, R.font.words_clean) } }
    /** What is missing in it, often digits and English, comes from ours, or from the system on an older one. */
    private fun mine(): android.graphics.Typeface? = runCatching {
        val f = Prefs.mine!!
        if (android.os.Build.VERSION.SDK_INT >= 29) {
            fun family(x: android.graphics.fonts.Font) = android.graphics.fonts.FontFamily.Builder(x).build()
            android.graphics.Typeface.CustomFallbackBuilder(family(android.graphics.fonts.Font.Builder(f).build())).addCustomFallback(family(android.graphics.fonts.Font.Builder(resources, R.font.words_clean).build())).setSystemFallback("sans-serif").build()
        } else android.graphics.Typeface.createFromFile(f)
    }.getOrNull() ?: ResourcesCompat.getFont(context, R.font.words_clean)
    private var drawing = false
    override fun invalidate() { if (!drawing) super.invalidate() }
    override fun onDraw(c: Canvas) {
        drawing = true
        val edge = Prefs.edge; val tone = Prefs.tone.second
        if (edge > 0) { paint.style = Paint.Style.STROKE; paint.strokeWidth = textSize * edge / 1000f; paint.strokeJoin = Paint.Join.ROUND; setTextColor(0xF2000000.toInt()); super.onDraw(c) }
        paint.style = Paint.Style.FILL; setTextColor(tone); super.onDraw(c)
        drawing = false
    }
}

/** The line of time. Fills from left to right, as on every player. */
class TimeBar(c: Context) : View(c) {
    var length = 0.0; var time = 0.0; var ready = 0.0; var goal: Double? = null
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    init { isFocusable = true; layoutDirection = LAYOUT_DIRECTION_LTR }
    override fun onDraw(c: Canvas) {
        val h = dp(if (isFocused) 5 else 4).toFloat(); val y = height / 2f; val w = width.toFloat()
        fun bar(to: Double, color: Int) { p.color = color; if (to > 0) c.drawRoundRect(0f, y - h / 2, (w * to.coerceIn(0.0, 1.0)).toFloat().coerceAtLeast(h), y + h / 2, h / 2, h / 2, p) }
        bar(1.0, 0x59FFFFFF)
        if (length <= 0) return
        bar(ready / length, 0xB3FFFFFF.toInt()); val at = (goal ?: time) / length
        bar(at, RED)
        if (isFocused && goal == null) { p.color = RED; c.drawCircle((w * at.coerceIn(0.0, 1.0)).toFloat(), y, dp(7).toFloat(), p) }
    }
}

@OptIn(UnstableApi::class)
class PlayerActivity : Activity(), Sitting.Ui, Playing {
    companion object {
        private var order: Order? = null
        private const val CELL = 224
        private const val GONE = "אין אינטרנט. ממשיך לבד כשהוא יחזור"
        fun open(c: Context, o: Order) {
            order = o
            c.startActivity(Intent(c, PlayerActivity::class.java).apply { if (c !is Activity) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) })
        }
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val hands = Handler(Looper.getMainLooper())
    private lateinit var root: FrameLayout
    private lateinit var screen: PlayerView
    private lateinit var words: WordsView
    private lateinit var higher: WordsView         // what asks to stand at the head of the picture
    private lateinit var keys: LinearLayout
    private lateinit var cover: FrameLayout
    private lateinit var backdrop: Backdrop
    private lateinit var logo: ImageView
    private lateinit var name: TextView
    private lateinit var line: TextView
    private lateinit var kettle: KettleView
    private lateinit var status: TextView
    private lateinit var scene: FrameLayout
    private lateinit var cells: List<ImageView>; private lateinit var strip: FrameLayout; private lateinit var veil: View
    private lateinit var glimpse: Glimpse
    private val eyes by lazy { Eyes(scope, { sitting }, glimpse) }
    private var lit: Pair<Int, Int>? = null
    private val calm = Runnable { if (sitting?.paused == true && goal == null) { eyes.shut(); Ambience.paused() } }
    private lateinit var ways: LinearLayout
    private lateinit var bar: TimeBar
    private lateinit var past: TextView
    private lateinit var remains: TextView
    private lateinit var heading: TextView
    private lateinit var under: TextView
    private lateinit var row: LinearLayout
    private lateinit var play: TextView
    private lateinit var parts: TextView
    private lateinit var following: TextView
    private lateinit var facts: TextView
    private lateinit var toast: TextView
    private lateinit var soon: TextView; private lateinit var ahead: TextView
    private lateinit var better: TextView           // "should it be translated?"
    private lateinit var spin: View
    private lateinit var line2: TextView
    private lateinit var panel: LinearLayout
    private lateinit var panelTitle: TextView
    private lateinit var panelList: LinearLayout
    private lateinit var panelScroll: ScrollView
    private var sitting: Sitting? = null
    private var session: MediaSession? = null
    private var goal: Double? = null
    private var passedSoon = false
    private var painted = ""

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        if (Build.VERSION.SDK_INT >= 27) { setTurnScreenOn(true); setShowWhenLocked(true) }
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        build()
        setContentView(root)
        session = MediaSession(this, "popcorn").apply {
            setCallback(object : MediaSession.Callback() {
                override fun onPlay() { sitting?.player?.play() }
                override fun onPause() { sitting?.player?.pause() }
                override fun onStop() { finish() }
                override fun onSeekTo(pos: Long) { sitting?.seek(pos / 1000.0) }
                override fun onFastForward() = jump(1, 0)
                override fun onRewind() = jump(-1, 0)
                override fun onSkipToNext() { sitting?.next?.let { sitting?.go(it) } }
            })
            isActive = true
        }
        scope.launch { while (true) { paint(); delay(250) } }
        start(intent)
    }

    override fun onNewIntent(i: Intent) { super.onNewIntent(i); start(i) }

    private fun start(i: Intent) {
        val o = order; order = null
        if (o != null) return begin(o)
        // popcorn://play/series/1396?s=2&e=5&at=930
        val u = i.data?.takeIf { it.scheme == "popcorn" && it.host == "play" } ?: return if (sitting == null) finish() else Unit
        i.data = null
        val p = u.pathSegments; val id = p.getOrNull(1)?.toIntOrNull() ?: return finish(); val k = if (p[0] == "movie") Kind.MOVIE else Kind.SERIES
        fun n(s: String) = u.getQueryParameter(s)?.toIntOrNull()
        scope.launch {
            val t = Tmdb.one(k, id) ?: return@launch run { say("אין חיבור לאינטרנט"); delay(1500); finish() }
            begin(Order(t, if (k == Kind.SERIES && n("e") != null) Episode(n("s") ?: 1, n("e")!!, null, null, 0, null) else null, n("at")?.toDouble()))
        }
    }

    private fun begin(o: Order) {
        Ambience.another(); eyes.shut()
        sitting?.close(); passedSoon = false; goal = null; painted = ""
        words.text = ""; hideKeys(); closePanel()
        val t = o.title
        name.text = sided(t.name); name.visibility = View.VISIBLE; logo.visibility = View.GONE; heading.text = sided(t.name)
        backdrop.show(t.backdrop); cover.alpha = 1f; cover.visibility = View.VISIBLE; status.text = "מחפש מקורות…"
        glimpse.close(); kettle.again(); kettle.poster(t.poster)
        val s = Sitting(this, o, this); sitting = s; Playing.now = this
        screen.player = s.player
        changed()
    }

    // MARK: what is on the screen

    private fun build() {
        root = FrameLayout(this).apply { layoutDirection = View.LAYOUT_DIRECTION_RTL; setBackgroundColor(Color.BLACK); isFocusable = true; isFocusableInTouchMode = true }
        screen = PlayerView(this).apply { useController = false; setShutterBackgroundColor(Color.BLACK); isFocusable = false; descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS; subtitleView?.visibility = View.GONE; setKeepContentOnPlayerReset(true) }
        root.addView(screen, FrameLayout.LayoutParams(MATCH, MATCH))
        words = WordsView(this)
        spin = android.widget.ProgressBar(this).apply { visibility = View.GONE; indeterminateTintList = android.content.res.ColorStateList.valueOf(CORN) }
        root.addView(spin, FrameLayout.LayoutParams(dp(54), dp(54), Gravity.CENTER))
        line2 = label(16f, CREAM, R.font.rubik_medium).apply { visibility = View.GONE; background = rounded(0xCC17171A.toInt(), dp(18).toFloat()); setPadding(dp(18), dp(8), dp(18), dp(8)) }
        root.addView(line2, FrameLayout.LayoutParams(WRAP, WRAP, Gravity.CENTER).apply { topMargin = dp(64) })

        cover = FrameLayout(this).apply { setBackgroundColor(NIGHT) }
        backdrop = Backdrop(this, "w1280"); cover.addView(backdrop, FrameLayout.LayoutParams(MATCH, MATCH))
        cover.addView(View(this).apply { setBackgroundColor(0xB8000000.toInt()); }, FrameLayout.LayoutParams(MATCH, MATCH)); cover.addView(View(this).apply { background = Glow(null, 0.6f) }, FrameLayout.LayoutParams(MATCH, MATCH))
        logo = ImageView(this).apply { scaleType = ImageView.ScaleType.FIT_CENTER; visibility = View.GONE }
        kettle = KettleView(this, true); cover.addView(kettle, FrameLayout.LayoutParams(MATCH, MATCH))
        name = label(38f, CREAM, R.font.rubik_black).apply { gravity = Gravity.CENTER; textAlignment = View.TEXT_ALIGNMENT_CENTER }
        line = label(16f, CORN, R.font.rubik_medium).apply { gravity = Gravity.CENTER; textAlignment = View.TEXT_ALIGNMENT_CENTER }
        status = label(16f, CREAM, R.font.rubik_medium, 2).apply { gravity = Gravity.CENTER; textAlignment = View.TEXT_ALIGNMENT_CENTER; alpha = 0.8f }
        glimpse = Glimpse(this, root) { if (goal != null) pictures() }
        ways = LinearLayout(this).apply {
            gravity = Gravity.CENTER; clipChildren = false; visibility = View.GONE
            listOf(pill("לנסות שוב") { sitting?.again() }, pill("בחירת מקור") { sources() }, pill("חזרה") { finish() }).forEach { addView(it, LinearLayout.LayoutParams(WRAP, dp(40)).apply { marginEnd = dp(10) }) }
        }
        cover.addView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL; clipChildren = false; clipToPadding = false
            addView(logo, LinearLayout.LayoutParams(dp(400), dp(78))); addView(name, LinearLayout.LayoutParams(dp(700), WRAP)); addView(line, LinearLayout.LayoutParams(dp(700), WRAP).apply { topMargin = dp(8) })
            addView(status, LinearLayout.LayoutParams(dp(700), WRAP).apply { topMargin = dp(8) }); addView(ways, LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dp(14) })
        }, FrameLayout.LayoutParams(MATCH, WRAP, Gravity.TOP).apply { topMargin = dp(406) })
        root.addView(cover, FrameLayout.LayoutParams(MATCH, MATCH))

        heading = label(24f, CREAM, R.font.rubik_bold); under = label(14f, CREAM, R.font.rubik_medium).apply { alpha = 0.8f }
        facts = label(13f, CREAM, R.font.rubik_medium).apply { alpha = 0.75f }
        bar = TimeBar(this); past = label(14f, CREAM, R.font.rubik_medium); remains = label(14f, CREAM, R.font.rubik_medium)
        play = pill("השהיה", R.drawable.ic_pause) { sitting?.toggle(); linger() }
        following = pill("הפרק הבא", R.drawable.ic_next) { sitting?.next?.let { n -> hideKeys(); sitting?.go(n) } }
        parts = pill("פרקים", R.drawable.ic_list) { episodes() }
        row = LinearLayout(this).apply {
            clipChildren = false; clipToPadding = false
            listOf(play, parts, following, pill("כתוביות", R.drawable.ic_words) { subtitles() }, pill("שמע", R.drawable.ic_sound) { sounds() }, pill("מקורות", R.drawable.ic_sources) { sources() }, pill("עוד", R.drawable.ic_more) { more() })
                .forEach { addView(it, LinearLayout.LayoutParams(WRAP, dp(40)).apply { marginEnd = dp(10) }) }
        }
        keys = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.BOTTOM; clipChildren = false; clipToPadding = false; setPadding(dp(48), dp(120), dp(48), dp(30)); visibility = View.GONE; alpha = 0f
            background = GradientDrawable(GradientDrawable.Orientation.BOTTOM_TOP, intArrayOf(0xF2000000.toInt(), 0xB3000000.toInt(), 0x00000000))
            addView(heading, LinearLayout.LayoutParams(MATCH, WRAP)); addView(under, LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dp(2) })
            addView(LinearLayout(context).apply {
                layoutDirection = View.LAYOUT_DIRECTION_LTR; gravity = Gravity.CENTER_VERTICAL
                addView(past, LinearLayout.LayoutParams(dp(66), WRAP)); addView(bar, LinearLayout.LayoutParams(0, dp(28), 1f).apply { setMargins(dp(8), 0, dp(12), 0) }); addView(remains, LinearLayout.LayoutParams(WRAP, WRAP))
            }, LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dp(10) })
            addView(row, LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dp(10) }); addView(facts, LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dp(10) })
        }
        root.addView(keys, FrameLayout.LayoutParams(MATCH, WRAP, Gravity.BOTTOM))
        // A strip of scenes over the time line, while it moves. The one in the middle is where the film will go on.
        veil = View(this).apply { setBackgroundColor(0x99000000.toInt()); alpha = 0f }; root.addView(veil, root.indexOfChild(keys), FrameLayout.LayoutParams(MATCH, MATCH))
        cells = List(5) { ImageView(this).apply { scaleType = ImageView.ScaleType.CENTER_CROP; setBackgroundColor(0xFF1B1B1F.toInt()); roundCorners(dp(6)) } }
        strip = FrameLayout(this).apply { layoutDirection = View.LAYOUT_DIRECTION_LTR; clipChildren = false; cells.forEachIndexed { n, v -> addView(v, FrameLayout.LayoutParams(dp(CELL), dp(126), Gravity.CENTER_HORIZONTAL).apply { }); v.translationX = (n - 2) * dp(CELL + 6).toFloat() } }
        scene = FrameLayout(this).apply {
            visibility = View.GONE; clipChildren = false; addView(strip, FrameLayout.LayoutParams(MATCH, dp(126)).apply { topMargin = dp(4) })
            addView(View(context).apply { background = rounded(Color.TRANSPARENT, dp(9).toFloat(), dp(3), Color.WHITE) }, FrameLayout.LayoutParams(dp(CELL + 8), dp(134), Gravity.CENTER_HORIZONTAL))
        }
        root.addView(scene, FrameLayout.LayoutParams(MATCH, dp(134), Gravity.TOP))
        higher = WordsView(this); root.addView(higher, FrameLayout.LayoutParams(MATCH, WRAP, Gravity.TOP).apply { setMargins(dp(60), dp(26), dp(60), 0) })
        root.addView(words, FrameLayout.LayoutParams(MATCH, WRAP, Gravity.BOTTOM).apply { setMargins(dp(60), 0, dp(60), dp(30)) })

        soon = pill("") { sitting?.next?.let { n -> sitting?.go(n) } }.apply { visibility = View.GONE; isFocusable = false; icon(R.drawable.ic_next); setTextColor(NIGHT); background = rounded(CREAM, dp(19).toFloat()) }
        root.addView(soon, FrameLayout.LayoutParams(WRAP, dp(40), Gravity.BOTTOM or Gravity.END).apply { setMargins(dp(48), 0, dp(48), dp(96)) })
        ahead = pill("") { sitting?.skipIt() }.apply { visibility = View.GONE; isFocusable = false; setPadding(dp(26), 0, dp(26), 0); setTextColor(NIGHT); background = rounded(CREAM, dp(21).toFloat()) }
        root.addView(ahead, FrameLayout.LayoutParams(WRAP, dp(42), Gravity.BOTTOM or Gravity.END).apply { setMargins(dp(48), 0, dp(48), dp(96)) })
        better = pill("") { sitting?.translate() }.apply { visibility = View.GONE; isFocusable = false; icon(R.drawable.ic_words); setTextColor(NIGHT); background = rounded(CREAM, dp(19).toFloat()) }
        root.addView(better, FrameLayout.LayoutParams(WRAP, dp(40), Gravity.TOP or Gravity.END).apply { setMargins(dp(48), dp(36), dp(48), 0) })
        toast = label(15f, CREAM, R.font.rubik_medium).apply { background = rounded(0xE617171A.toInt(), dp(18).toFloat()); setPadding(dp(18), dp(8), dp(18), dp(8)); alpha = 0f }
        root.addView(toast, FrameLayout.LayoutParams(WRAP, WRAP, Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply { topMargin = dp(34) })

        panelTitle = label(20f, CREAM, R.font.rubik_bold); panelList = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; clipChildren = false; clipToPadding = false; setPadding(dp(18), 0, dp(18), dp(40)) }
        panelScroll = ScrollView(this).apply { isVerticalScrollBarEnabled = false; clipToPadding = false; isFocusable = false; addView(panelList, FrameLayout.LayoutParams(MATCH, WRAP)) }
        panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; visibility = View.GONE; background = rounded(0xF0121214.toInt(), dp(22).toFloat())
            addView(panelTitle, LinearLayout.LayoutParams(MATCH, WRAP).apply { setMargins(dp(28), dp(22), dp(28), dp(10)) }); addView(panelScroll, LinearLayout.LayoutParams(MATCH, 0, 1f))
        }
        root.addView(panel, FrameLayout.LayoutParams(dp(430), MATCH, Gravity.START).apply { setMargins(dp(20), dp(20), dp(20), dp(20)) })
        size()
    }
    private fun size() { words.textSize = 25f * Prefs.size / 100; higher.textSize = words.textSize / resources.displayMetrics.scaledDensity }

    override fun changed() {
        val s = sitting ?: return
        val e = s.episode; val sub = listOfNotNull(e?.let { "עונה ${it.season} · פרק ${it.number}" }, e?.name?.let(::sided)).joinToString("  ·  ")
        line.text = sub; line.visibility = if (sub.isEmpty()) View.GONE else View.VISIBLE
        under.text = sub.ifEmpty { s.title.year?.toString() ?: "" }
        if (logo.visibility != View.VISIBLE) Nuvio.logo(s.details)?.let { path -> if (logo.tag != path) { logo.tag = path; logo.logo(Nuvio.logos(s.details)) { if (it && sitting === s) { logo.visibility = View.VISIBLE; name.visibility = View.GONE } } } }
        if (kettle.bare) s.details?.text("poster_path")?.let(kettle::poster)
        if (s.title.backdrop == null) s.details?.text("backdrop_path")?.let { backdrop.show(it) }
        parts.visibility = if (s.series) View.VISIBLE else View.GONE; following.visibility = if (s.next != null) View.VISIBLE else View.GONE
        play.text = if (s.paused) "המשך" else "השהיה"; play.icon(if (s.paused) R.drawable.ic_play else R.drawable.ic_pause)
        facts.text = s.source?.let { x -> listOfNotNull(x.addon, x.facts.quality, x.facts.hdr, if (x.facts.imax) "IMAX" else null, x.facts.sound, if (x.facts.dub) "מדובב" else null, x.bytes?.let(::weight)).joinToString("  ·  ", transform = ::sided) } ?: ""
        when (s.stage) {
            Stage.LOOKING -> { uncover(false); low = View.GONE; tell(false, if (s.net == Line.GONE) GONE else if (s.tried > 0) "מחפש מקור אחר…" else "מחפש מקורות…") }
            Stage.STARTING -> { uncover(false); low = View.GONE; tell(s.net != Line.GONE, if (s.net == Line.GONE) GONE else if (s.net == Line.WEAK) "האינטרנט חלש, זה ייקח עוד רגע…" else s.way ?: if (s.tried > 1) "מנסה מקור אחר…" else "מתחילים…") }
            Stage.CHOOSING -> { uncover(false); tell(false, "בחירת מקור"); if (panel.visibility != View.VISIBLE) sources() }
            Stage.TROUBLE -> { uncover(false); tell(false, s.trouble, true); low = View.VISIBLE; ways.getChildAt(1).visibility = if (s.sources.isEmpty()) View.GONE else View.VISIBLE; if (panel.visibility != View.VISIBLE) ways.getChildAt(0).requestFocus() }
            Stage.ON -> { uncover(true); beat() }
        }
        // The light of the room. A short stop, as of a jump, isn't a pause.
        if (s.episode?.let { it.season to it.number } != lit) { lit = s.episode?.let { it.season to it.number }; Ambience.another() }
        hands.removeCallbacks(calm); if (s.stage == Stage.ON) { if (s.paused) hands.postDelayed(calm, 900) else { Ambience.plays(); eyes.open() } } else eyes.shut()
        if (redraw != null && panel.visibility == View.VISIBLE && live) refill()
        tellRemote()
    }
    private fun tell(hot: Boolean, text: String, cold: Boolean = false) { status.text = text; kettle.cold = cold; if (!cold) kettle.boil(hot) }
    private fun uncover(on: Boolean) {
        if (on && cover.tag == true) return
        cover.animate().cancel()
        if (on) { if (cover.visibility == View.VISIBLE) { cover.tag = true; cover.animate().alpha(0f).setStartDelay(kettle.open() - 320).setDuration(380).withEndAction { cover.visibility = View.GONE; cover.tag = null; kettle.rest() }.start() } }
        else { if (cover.visibility != View.VISIBLE || cover.tag == true) kettle.again(); cover.tag = null; hideKeys(); cover.alpha = 1f; cover.visibility = View.VISIBLE; if (sitting?.stage != Stage.TROUBLE && panel.visibility != View.VISIBLE) root.requestFocus() }
    }

    private fun paint() {
        val s = sitting ?: return
        spin.visibility = if (s.stage == Stage.ON && s.waiting && !s.paused) View.VISIBLE else View.GONE
        // What is wrong, instead of a circle that turns with no reason.
        line2.visibility = if (spin.visibility == View.VISIBLE && s.net != Line.FINE) View.VISIBLE else View.GONE
        line2.text = if (s.net == Line.GONE) GONE else "האינטרנט חלש, אוסף קצת קדימה"
        if (s.stage != Stage.ON) return
        val t = goal ?: s.time
        bar.length = s.length; bar.time = s.time; bar.ready = s.buffered; bar.goal = goal
        val now = clock(t); if (now != painted) { painted = now; past.text = now; remains.text = if (s.length > 0) clock(s.length - t) else "" }
        if (keys.visibility == View.VISIBLE) bar.invalidate()
        scene()
        // The next episode, offered while the names go by.
        val n = s.next; val rest = s.length - s.time; val names = s.credits?.let { s.time >= it } ?: false
        val near = n != null && s.length > 300 && (names || rest < max(25.0, min(60.0, s.length * 0.02))) && !passedSoon
        val k = s.skip; val over = k != null && keys.visibility != View.VISIBLE && panel.visibility != View.VISIBLE
        if (over && ahead.visibility != View.VISIBLE) { ahead.text = k!!.part.say; ahead.alpha = 0f; ahead.visibility = View.VISIBLE; ahead.animate().alpha(1f).setDuration(220).start() } else if (!over) ahead.visibility = View.GONE
        if (near && soon.visibility != View.VISIBLE) { soon.text = "הפרק הבא: ${n!!.name?.let(::sided) ?: "פרק ${n.number}"}"; soon.visibility = View.VISIBLE } else if (!near) soon.visibility = View.GONE
    }

    private val spot = IntArray(2)
    private var slot = -1
    private fun scene() {
        val g = goal; val s = sitting
        if (g == null || s == null || s.length <= 0 || keys.visibility != View.VISIBLE || !glimpse.open) {
            if (scene.visibility == View.VISIBLE) {
                scene.visibility = View.GONE; slot = -1; glimpse.rest(); cells.forEach { it.setImageDrawable(null) }; veil.animate().alpha(0f).setDuration(220).start()
                listOf(heading, under, row, facts, words).forEach { it.alpha = if (it === under) 0.8f else if (it === facts) 0.75f else 1f }
            }
            return
        }
        bar.getLocationInWindow(spot); scene.translationY = (spot[1] - dp(154)).toFloat()
        val now = (g / 10).toInt()
        if (now != slot) {
            val by = now - slot; val first = slot < 0; slot = now; pictures()
            strip.animate().cancel(); strip.translationX = if (first || kotlin.math.abs(by) > 3) 0f else by * dp(CELL + 6).toFloat(); strip.animate().translationX(0f).setDuration(170).start()
        }
        if (scene.visibility != View.VISIBLE) { scene.visibility = View.VISIBLE; veil.animate().alpha(1f).setDuration(200).start(); listOf(heading, under, row, facts, words).forEach { it.alpha = 0f } }
    }
    private fun pictures() {
        val s = sitting ?: return
        cells.forEachIndexed { n, v -> val at = slot + n - 2; v.visibility = if (at < 0 || at * 10.0 >= s.length) View.INVISIBLE else View.VISIBLE; val b = glimpse.picture(at); if (b == null) v.setImageDrawable(null) else v.setImageBitmap(b) }
    }

    override fun words(text: String, above: String) { words.text = text; higher.text = above }
    override fun pictures(cues: CueGroup?) { screen.subtitleView?.apply { visibility = if (cues == null) View.GONE else View.VISIBLE; setCues(cues?.cues ?: emptyList()) } }
    override fun say(text: String) { toast.text = text; toast.translationX = if (cover.visibility == View.VISIBLE) root.width * 0.26f else 0f;      // not over the poster
        toast.animate().cancel(); toast.animate().alpha(1f).setDuration(160).withEndAction { toast.animate().alpha(0f).setStartDelay(2600).setDuration(400).start() }.setStartDelay(0).start() }
    override fun suggest(why: String?) {
        if (why != null) better.text = "$why. לתרגם? לחיצה על OK"
        better.visibility = if (why != null) View.VISIBLE else View.GONE
    }
    private var card: View? = null
    override fun note(head: String, text: String) {
        card?.let(root::removeView)
        val v = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; background = rounded(0xF017171A.toInt(), dp(20).toFloat()); setPadding(dp(20), dp(16), dp(20), dp(16)); isFocusable = false
            addView(label(17f, CORN, R.font.rubik_bold, 2).apply { this.text = "📶  $head" }); addView(label(14f, CREAM, R.font.rubik_medium, 6).apply { this.text = text; setLineSpacing(0f, 1.2f) }, LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dp(6) })
        }
        card = v; root.addView(v, FrameLayout.LayoutParams(dp(290), WRAP, Gravity.TOP or Gravity.LEFT).apply { setMargins(dp(28), dp(28), 0, 0) })
        v.translationX = -dp(330).toFloat(); v.animate().translationX(0f).setDuration(320).start()
        hands.postDelayed({ v.animate().translationX(-dp(330).toFloat()).setDuration(300).withEndAction { root.removeView(v); if (card === v) card = null }.start() }, 11_000)
    }
    override fun over() = finish()

    private val leaveKeys = Runnable { if (sitting?.paused != true) hideKeys() }
    private fun linger() { hands.removeCallbacks(leaveKeys); hands.postDelayed(leaveKeys, 5000) }
    private fun showKeys(focus: View) {
        if (sitting?.stage != Stage.ON) return
        keys.animate().cancel(); keys.visibility = View.VISIBLE; keys.animate().alpha(1f).setDuration(160).start(); words.translationY = -dp(166).toFloat()
        focus.requestFocus(); linger()
        // Ready before the line moves.
        sitting?.let { s -> if (!glimpse.open && s.length > 60) glimpse.begin(s.light(), s.length) }
    }
    private fun hideKeys() {
        hands.removeCallbacks(leaveKeys)
        if (keys.visibility != View.VISIBLE) return
        keys.animate().cancel(); keys.animate().alpha(0f).setDuration(200).withEndAction { keys.visibility = View.GONE }.start(); words.translationY = 0f
        if (panel.visibility != View.VISIBLE) root.requestFocus()
    }

    // MARK: the keys of the remote

    private val arrive = Runnable { goal?.let { g -> sitting?.let { it.seek(g, kotlin.math.abs(g - it.time) > 120) } }; hands.postDelayed(settle, 700) }
    private val settle = Runnable { goal = null }
    /** The longer the key is held, the larger the steps. The film itself moves when the finger rests. */
    private fun jump(sign: Int, held: Int) {
        val s = sitting ?: return; if (s.stage != Stage.ON) return
        val step = Prefs.jump * when { held > 40 -> 12; held > 22 -> 6; held > 8 -> 3; else -> 1 }
        goal = ((goal ?: s.time) + sign * step).coerceIn(0.0, max(0.0, s.length - 1))
        hands.removeCallbacks(settle); hands.removeCallbacks(arrive); hands.postDelayed(arrive, if (glimpse.open) 1000 else 420)
        if (keys.visibility != View.VISIBLE) showKeys(bar) else linger()
        glimpse.look(goal!!)
        paint()
    }

    private var ask: AskView? = null
    /** The film goes on meanwhile, and after a few seconds without an answer the question leaves. */
    private fun askToLeave() {
        val v = AskView(this, "לצאת מהסרט?", "יציאה", "להמשיך לצפות", ::finish, ::unask); ask = v
        root.addView(v, FrameLayout.LayoutParams(MATCH, MATCH)); v.postDelayed({ if (ask === v) unask() }, 7000)
    }
    private fun unask() { ask?.let(root::removeView); ask = null }

    override fun dispatchKeyEvent(e: KeyEvent): Boolean {
        val s = sitting ?: return super.dispatchKeyEvent(e)
        val down = e.action == KeyEvent.ACTION_DOWN; val k = e.keyCode; val on = s.stage == Stage.ON
        ask?.let { if (it.key(e)) return true }
        val ok = k == KeyEvent.KEYCODE_DPAD_CENTER || k == KeyEvent.KEYCODE_ENTER || k == KeyEvent.KEYCODE_NUMPAD_ENTER
        when (k) {
            KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.KEYCODE_SPACE -> { if (down && e.repeatCount == 0 && on) { s.toggle(); showKeys(play) }; return true }
            KeyEvent.KEYCODE_MEDIA_PLAY -> { if (down) s.player.play(); return true }
            KeyEvent.KEYCODE_MEDIA_PAUSE -> { if (down) { s.player.pause(); showKeys(play) }; return true }
            KeyEvent.KEYCODE_MEDIA_STOP -> { if (down) finish(); return true }
            KeyEvent.KEYCODE_MEDIA_FAST_FORWARD, KeyEvent.KEYCODE_MEDIA_REWIND -> { if (down) jump(if (k == KeyEvent.KEYCODE_MEDIA_FAST_FORWARD) 1 else -1, e.repeatCount); return true }
            KeyEvent.KEYCODE_MEDIA_NEXT -> { if (down) s.next?.let { s.go(it) }; return true }
        }
        if (panel.visibility == View.VISIBLE) {
            if (k == KeyEvent.KEYCODE_BACK) { if (!down) closePanel(); return true }
            return super.dispatchKeyEvent(e)
        }
        if (!on) return super.dispatchKeyEvent(e)
        if (keys.visibility != View.VISIBLE) {
            when {
                ok -> { if (down && e.repeatCount == 0) { if (ahead.visibility == View.VISIBLE) { s.skipIt(); paint() } else if (soon.visibility == View.VISIBLE) s.next?.let { s.go(it) } else if (better.visibility == View.VISIBLE) s.translate() else { s.toggle(); showKeys(play) } } }
                k == KeyEvent.KEYCODE_DPAD_LEFT || k == KeyEvent.KEYCODE_DPAD_RIGHT -> { if (down) jump(if (k == KeyEvent.KEYCODE_DPAD_RIGHT) 1 else -1, e.repeatCount) }
                k == KeyEvent.KEYCODE_DPAD_UP || k == KeyEvent.KEYCODE_DPAD_DOWN || k == KeyEvent.KEYCODE_MENU -> { if (down) showKeys(play) }
                k == KeyEvent.KEYCODE_BACK && ahead.visibility == View.VISIBLE -> { if (!down) { s.letItBe(); paint() } }
                k == KeyEvent.KEYCODE_BACK && soon.visibility == View.VISIBLE -> { if (!down) passedSoon = true }
                k == KeyEvent.KEYCODE_BACK && better.visibility == View.VISIBLE -> { if (!down) suggest(null) }
                k == KeyEvent.KEYCODE_BACK -> { if (!down && !e.isCanceled) askToLeave() }
                else -> return super.dispatchKeyEvent(e)
            }
            return true
        }
        linger()
        if (k == KeyEvent.KEYCODE_BACK) { if (!down) hideKeys(); return true }
        if (bar.isFocused) when {
            k == KeyEvent.KEYCODE_DPAD_LEFT || k == KeyEvent.KEYCODE_DPAD_RIGHT -> { if (down) jump(if (k == KeyEvent.KEYCODE_DPAD_RIGHT) 1 else -1, e.repeatCount); return true }
            ok -> { if (down && e.repeatCount == 0) { if (goal != null) { hands.removeCallbacks(arrive); arrive.run(); hideKeys() } else s.toggle() }; return true }
            k == KeyEvent.KEYCODE_DPAD_UP -> { if (down) hideKeys(); return true }
            k == KeyEvent.KEYCODE_DPAD_DOWN -> { if (down) play.requestFocus(); return true }
        } else if (k == KeyEvent.KEYCODE_DPAD_UP) { if (down) bar.requestFocus(); return true }
        return super.dispatchKeyEvent(e)
    }

    // MARK: the side panel

    private var redraw: (() -> Unit)? = null
    private var live = false
    private fun panel(title: String, live: Boolean = false, fill: () -> Unit) {
        hideKeys(); panelTitle.text = title; redraw = fill; this.live = live
        panelList.removeAllViews(); panelScroll.scrollTo(0, 0); fill()
        if (panel.visibility != View.VISIBLE) { panel.visibility = View.VISIBLE; panel.alpha = 0f; panel.translationX = dp(40).toFloat(); panel.animate().alpha(1f).translationX(0f).setDuration(190).start() }
        val first = (0 until panelList.childCount).map { panelList.getChildAt(it) }.let { l -> l.firstOrNull { it.isFocusable && it.isSelected } ?: l.firstOrNull { it.isFocusable } }
        // The size and the timing of the words stand above the chosen ones, and must be seen.
        panelList.post { first?.requestFocus(); if (first != null && first.bottom < panelScroll.height) panelScroll.post { panelScroll.scrollTo(0, 0) } }
    }
    private fun refill() {
        val at = panelList.indexOfChild(panelList.findFocus()); val y = panelScroll.scrollY
        panelList.removeAllViews(); redraw?.invoke()
        val v = panelList.getChildAt(at)?.takeIf { it.isFocusable } ?: (0 until panelList.childCount).map { panelList.getChildAt(it) }.firstOrNull { it.isFocusable }
        panelScroll.scrollTo(0, y); v?.requestFocus()
    }
    private fun closePanel() {
        if (panel.visibility != View.VISIBLE) return
        redraw = null; panel.visibility = View.GONE
        if (sitting?.stage == Stage.CHOOSING) return finish()
        if (sitting?.stage == Stage.TROUBLE) ways.getChildAt(0).requestFocus() else root.requestFocus()
    }
    private fun part(text: String) = panelList.addView(label(13f, CORN, R.font.rubik_bold).apply { this.text = text; setPadding(dp(12), 0, dp(12), 0) }, LinearLayout.LayoutParams(MATCH, WRAP).apply { setMargins(0, dp(14), 0, dp(6)) })
    /** One choice. `turn`: what right and left do on it. */
    private fun entry(main: String, small: String? = null, on: Boolean = false, turn: ((Int) -> Unit)? = null, click: () -> Unit) {
        panelList.addView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; isFocusable = true; isClickable = true; isSelected = on; setPadding(dp(14), dp(9), dp(14), dp(9))
            background = android.graphics.drawable.StateListDrawable().apply {
                addState(intArrayOf(android.R.attr.state_focused), rounded(CREAM, dp(14).toFloat())); addState(intArrayOf(android.R.attr.state_selected), rounded(0x3DFFFFFF, dp(14).toFloat())); addState(intArrayOf(), rounded(0x14FFFFFF, dp(14).toFloat()))
            }
            val a = label(16f, CREAM, R.font.rubik_medium, 2).apply { text = if (on) "✓  $main" else main }; addView(a)
            val b = small?.takeIf { it.isNotBlank() }?.let { x -> label(12f, DIM, lines = 3).apply { text = x } }; b?.let { addView(it, LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dp(3) }) }
            setOnFocusChangeListener { _, f -> a.setTextColor(if (f) NIGHT else CREAM); b?.setTextColor(if (f) 0xFF4A4A50.toInt() else DIM); a.ellipsize = TextUtils.TruncateAt.END }
            setOnClickListener { click() }
            if (turn != null) setOnKeyListener { _, k, e -> if (k == KeyEvent.KEYCODE_DPAD_LEFT || k == KeyEvent.KEYCODE_DPAD_RIGHT) { if (e.action == KeyEvent.ACTION_DOWN) { turn(if (k == KeyEvent.KEYCODE_DPAD_RIGHT) 1 else -1); refill() }; true } else false }
        }, LinearLayout.LayoutParams(MATCH, WRAP).apply { bottomMargin = dp(6) })
    }
    private fun weight(b: Long) = if (b >= 1_000_000_000) "%.1f GB".format(java.util.Locale.US, b / 1e9) else "${b / 1_000_000} MB"

    private fun sources() {
        val s = sitting ?: return
        panel("מקורות", true) {
            if (s.pending > 0) panelList.addView(label(13f, DIM).apply { text = "עוד מחפש…"; setPadding(dp(12), 0, dp(12), dp(8)) })
            s.sources.take(120).groupBy { it.addon }.forEach { (addon, l) ->
                part(addon)
                l.forEach { x -> entry(listOfNotNull(x.facts.quality, x.facts.hdr, if (x.facts.imax) "IMAX" else null, x.facts.codec, x.facts.sound, if (x.facts.dub) "מדובב" else null, x.bytes?.let(::weight)).joinToString(" · ", transform = ::sided).ifEmpty { x.title.replace('\n', ' ') },
                    x.file, x.id == s.source?.id) { closeQuietly(); s.chose(x) } }
            }
            if (s.sources.isEmpty() && s.pending == 0) entry("לא נמצאו מקורות", "לחיצה מחפשת שוב") { closeQuietly(); s.again() }
        }
    }
    private fun closeQuietly() { redraw = null; panel.visibility = View.GONE; root.requestFocus() }

    private fun subtitles() {
        val s = sitting ?: return
        panel("כתוביות", true) {
            if (s.hasWords) entry("תזמון: ${if (s.delay > 0) "+" else ""}${"%.2f".format(java.util.Locale.US, s.delay)} שנ׳", if (s.synced) "סונכרן לבד. ימינה ושמאלה מזיזים" else "ימינה מאחר, שמאלה מקדים", turn = { s.shift(s.delay + it * 0.25) }) { s.shift(0.0); refill() }
            entry("גודל: ${Prefs.size}%", "ימינה מגדיל, שמאלה מקטין", turn = { Prefs.put("wordsSize", (Prefs.size + it * 10).coerceIn(60, 200)); size() }) {}
            entry("גופן: ${Prefs.faceName}", "לחיצה מחליפה") { Prefs.put("wordsLook", Prefs.nextFace); words.face(); higher.face(); refill() }
            entry("ללא כתוביות", on = s.picked == null && s.inner == null) { s.pick(null as OuterWords?) }
            if (s.showsSmart) smart(s)
            // Hebrew and English only; and one that doesn't say, since it may be Hebrew.
            val inside = s.inners.filter { known(it.language) || it.id == s.inner }
            if (inside.isNotEmpty()) part("בתוך הסרט")
            inside.sortedBy { rank(it.language) }.forEachIndexed { i, t -> entry(called(t.language, i), t.name, t.id == s.inner) { s.pick(t, false) } }
            s.outer.filter { !it.made && (known(it.language) || it == s.picked) }.groupBy { it.language }.entries.sortedBy { rank(it.key) }.forEach { (code, l) -> part(if (code == Prefs.language) "מהתוספים" else called(code, 0)); l.take(if (code == Prefs.language) 40 else 8).forEachIndexed { i, w -> entry(called(code, i), listOfNotNull(w.addon, w.name).joinToString(" · "), w == s.picked) { s.pick(w) } } }
        }
    }
    /** The smart translation has a look of its own: white until it is turned on, and then the frame and the logo are in color. The check is there only when the words are ready and on the screen. */
    private fun smart(s: Sitting) {
        val made = s.smart; val p = s.translating; val on = made != null && p == null && s.picked == made; val trouble = s.untranslated; val lit = p != null || made != null && s.picked == made
        val line = when { p != null && p <= 0.0 -> "מכין את התרגום…"; p != null -> "מתרגם לעברית… ${(p * 100).toInt()}%"; trouble != null -> "התרגום נכשל · לחיצה מנסה שוב"; on -> "באמצעות Gemini"; made != null -> "התרגום מוכן"
            !Gemini.on -> "צריך מפתח של Gemini, מוסיפים אותו בפופקורן באייפון"; else -> s.poor ?: "באמצעות Gemini" }
        entry((if (on) "✓  " else "") + "תרגום חכם לעברית  AI", line) { if (made != null && p == null && trouble == null || made != null && p != null) { if (s.picked != made) s.pick(made); closeQuietly() } else if (p == null) { closeQuietly(); s.translate() } }
        val v = panelList.getChildAt(panelList.childCount - 1) as LinearLayout
        val r = dp(14).toFloat();         // The colors stand around the row as they stand in the logo: blue on the right, green below, yellow and orange on the left, red above.
        val colors = intArrayOf(0xFF4087FF.toInt(), 0xFF4087FF.toInt(), 0xFF29B861.toInt(), 0xFFFACC24.toInt(), 0xFFFF9429.toInt(), 0xFFF2453D.toInt(), 0xFF9E6BDB.toInt(), 0xFF4087FF.toInt(), 0xFF4087FF.toInt()); val spots = floatArrayOf(0f, .09f, .25f, .44f, .57f, .73f, .87f, .94f, 1f)
        fun ring() = android.graphics.drawable.PaintDrawable().apply { setCornerRadius(r); shaderFactory = object : android.graphics.drawable.ShapeDrawable.ShaderFactory() { override fun resize(w: Int, h: Int) = android.graphics.SweepGradient(w / 2f, w / 2f, colors, spots).apply { setLocalMatrix(android.graphics.Matrix().apply { setScale(1f, h / max(1, w).toFloat()) }) } } }
        fun framed(inside: Int) = android.graphics.drawable.LayerDrawable(arrayOf(if (lit) ring() else rounded(0x59FFFFFF, r), rounded(inside, r - dp(2)))).apply { setLayerInset(1, dp(2), dp(2), dp(2), dp(2)) }
        v.background = android.graphics.drawable.StateListDrawable().apply { addState(intArrayOf(android.R.attr.state_focused), framed(CREAM)); addState(intArrayOf(), framed(if (lit) 0xFF151518.toInt() else 0xFF151518.toInt())) }
        (v.getChildAt(0) as TextView).let { x -> x.isDuplicateParentStateEnabled = true; x.setCompoundDrawablesRelative(getDrawable(if (lit) R.drawable.gemini else R.drawable.gemini_white)?.mutate()?.apply { if (!lit) setTintList(android.content.res.ColorStateList(arrayOf(intArrayOf(android.R.attr.state_focused), intArrayOf()), intArrayOf(NIGHT, CREAM))); setBounds(0, 0, dp(22), dp(22)) }, null, null, null); x.compoundDrawablePadding = dp(9) }
    }
    /** The language is said only where it isn't the usual one; otherwise one thinks of the sound. */
    private fun called(l: String, i: Int) = if (l == Prefs.language) "כתוביות ${i + 1}" else if (l.isEmpty() || l == "und") "כתוביות, שפה לא ידועה" else "כתוביות ב${Tongue.name(l)}"
    private fun known(l: String) = l == Prefs.language || l == "he" || l == "en" || l.isEmpty() || l == "und"
    private fun rank(l: String) = when (l) { Prefs.language -> 0; "he" -> 1; "en" -> 2; else -> 3 }

    private fun sounds() {
        val s = sitting ?: return
        panel("שמע", true) {
            val unsaid = { t: Inner -> t.language.isEmpty() || t.language == "und" }
            if (s.isDubbed) entry("דיבוב לעברית", listOfNotNull(s.source?.facts?.quality, s.source?.addon).joinToString(" · "), true) { closePanel() }
            if (s.isDubbed) entry("חזרה לשמע המקורי") { closeQuietly(); s.playUndubbed() } else s.dubbed?.let { d -> entry("דיבוב לעברית", listOfNotNull(d.facts.quality, d.addon).joinToString(" · ")) { closeQuietly(); s.playDubbed() } }
            // One track that doesn't say its language, in a dubbed file: the line above says it all.
            if (!(s.isDubbed && s.sounds.size == 1 && unsaid(s.sounds[0]))) s.sounds.forEachIndexed { i, t -> entry(if (!unsaid(t)) Tongue.name(t.language) else if (s.sounds.size == 1) "פס הקול של הסרטון" else "פס קול ${i + 1}", t.name, t.on) { s.pick(t, true) } }
            if (s.mayBeForeign) entry("שומעים שפה אחרת?", "מעבר למקור אחר, וזה לא ייבחר שוב לבד") { closeQuietly(); s.heardForeign() }
            val v = Voice.of(Voice.closed)
            entry("סנכרון: ${Voice.said(v)}", "שומעים אחרי שרואים? ימינה. לפני? שמאלה", turn = { Voice.put(v + it * Voice.STEP, Voice.closed) }) { Voice.put(0, Voice.closed); refill() }
        }
    }

    private fun episodes(season: Int? = null) {
        val s = sitting ?: return; val n = season ?: s.episode?.season ?: 1
        scope.launch {
            val l = s.parts(n)
            panel("עונה $n") {
                s.allSeasons.filter { it != n }.let { o -> if (o.isNotEmpty()) entry("עונה אחרת", "ימינה ושמאלה, או לחיצה לבאה", turn = { d -> (if (d < 0) o.firstOrNull { it > n } else o.lastOrNull { it < n })?.let(::episodes) }) { episodes(o.firstOrNull { it > n } ?: o.first()) } }
                l.forEach { e ->
                    val spot = Store.reached(s.title, e.season, e.number)
                    entry("${e.number}. ${sided(e.name ?: "פרק ${e.number}")}", listOfNotNull(if (!e.aired) "עוד לא עלה" else null, if (e.minutes > 0) "${e.minutes} דק׳" else null, if (Store.isSeen(s.title, e)) "נצפה" else spot?.let { "נעצר ב-${clock(it.at)}" }).joinToString(" · "),
                        e.season == s.episode?.season && e.number == s.episode?.number) { if (e.aired) { closeQuietly(); s.go(e) } }
                }
            }
        }
    }

    private fun more() {
        val s = sitting ?: return
        panel("עוד") {
            entry("מצב אווירה: ${listOf("כבוי", "רק לד הטלוויזיה", "לד ותקרה")[Ambience.mode]}", "האור בחדר. משתנה מיד") {
                Ambience.choose((Ambience.mode + 1) % 3); if (Ambience.on && s.stage == Stage.ON && !s.paused) { Ambience.plays(); eyes.open() } else if (!Ambience.on) eyes.shut(); refill()
            }
            entry("מקור מועדף: ${Prefs.rule(s.title).title}", if (s.series) "לכל הסדרה, מהפעם הבאה" else "מהפעם הבאה") { val r = SourceRule.entries; Door.forget(s.title); Prefs.put("rule.${s.title.key}", r[(Prefs.rule(s.title).ordinal + 1) % r.size].name); refill() }
            entry("מילוי המסך: ${if (screen.resizeMode == AspectRatioFrameLayout.RESIZE_MODE_ZOOM) "כן" else "לא"}", "מעלים פסים שחורים וחותך מעט מהצדדים") { screen.resizeMode = if (screen.resizeMode == AspectRatioFrameLayout.RESIZE_MODE_ZOOM) AspectRatioFrameLayout.RESIZE_MODE_FIT else AspectRatioFrameLayout.RESIZE_MODE_ZOOM; refill() }
            entry("לעבור לבד לפרק הבא: ${if (Prefs.next) "כן" else "לא"}") { Prefs.put("autoNext", !Prefs.next); refill() }
            entry("קפיצה: ${Prefs.jump} שניות") { Prefs.put("jump", when (Prefs.jump) { 10 -> 15; 15 -> 30; 30 -> 5; else -> 10 }); refill() }
            entry("הכי גבוה: ${if (Prefs.most == 2160) "4K" else "${Prefs.most}p"}", "מהפעם הבאה") { Prefs.put("mostLines", when (Prefs.most) { 2160 -> 1080; 1080 -> 720; else -> 2160 }); refill() }
        }
    }

    // MARK: others

    private var beaten: Sitting? = null
    /** Films have 24 pictures a second and most screens show 60, so some stand longer than others. If the owner wants, the screen itself changes. */
    private fun beat() {
        val s = sitting ?: return; if (!Prefs.rate || beaten === s) return
        val f = s.player.videoFormat?.frameRate?.takeIf { it > 10 } ?: return
        beaten = s
        @Suppress("DEPRECATION") val d = windowManager.defaultDisplay; val now = d.mode
        fun off(r: Float): Float { val k = Math.round(r / f); return if (k < 1) 9f else kotlin.math.abs(r / f - k) / k }
        val best = d.supportedModes.filter { it.physicalWidth == now.physicalWidth && it.physicalHeight == now.physicalHeight }.minByOrNull { off(it.refreshRate) } ?: return
        if (off(best.refreshRate) + 0.0005f < off(now.refreshRate)) window.attributes = window.attributes.apply { preferredDisplayModeId = best.modeId }
    }

    private var told = ""
    /** The remote on the phone, and the TV itself, see what plays. */
    private fun tellRemote() {
        val s = sitting ?: return; val m = session ?: return
        val e = s.episode; val id = "${s.title.key}|${e?.season}:${e?.number}|${s.length.toInt()}"
        if (id != told) {
            told = id
            m.setMetadata(MediaMetadata.Builder().putString(MediaMetadata.METADATA_KEY_TITLE, s.title.name).putString(MediaMetadata.METADATA_KEY_ARTIST, e?.let { "S${it.season}E${it.number}" } ?: s.title.year?.toString() ?: "")
                // The third line of its description, which is all that the remote can read from outside.
                .putString(MediaMetadata.METADATA_KEY_ALBUM, "tmdb:${s.title.kind.id}:${s.title.tmdb}")
                .putString(MediaMetadata.METADATA_KEY_MEDIA_ID, "${s.title.kind.id}:${s.title.tmdb}").putLong(MediaMetadata.METADATA_KEY_DURATION, (s.length * 1000).toLong()).build())
        }
        val st = if (s.stage != Stage.ON) PlaybackState.STATE_CONNECTING else if (s.paused) PlaybackState.STATE_PAUSED else if (s.waiting) PlaybackState.STATE_BUFFERING else PlaybackState.STATE_PLAYING
        m.setPlaybackState(PlaybackState.Builder().setActions(PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PAUSE or PlaybackState.ACTION_PLAY_PAUSE or PlaybackState.ACTION_SEEK_TO or PlaybackState.ACTION_STOP or PlaybackState.ACTION_FAST_FORWARD or PlaybackState.ACTION_REWIND or PlaybackState.ACTION_SKIP_TO_NEXT)
            .setState(st, (s.time * 1000).toLong(), if (st == PlaybackState.STATE_PLAYING) 1f else 0f, SystemClock.elapsedRealtime()).build())
    }

    override fun json(source: Boolean): JSONObject = sitting!!.json(source)
    /** Three buttons need the room of a large name. */
    private var low: Int
        get() = ways.visibility
        set(v) { ways.visibility = v; val h = dp(if (v == View.VISIBLE) 42 else 78); if (logo.layoutParams.height != h) { logo.layoutParams = logo.layoutParams.apply { height = h }; name.textSize = if (v == View.VISIBLE) 26f else 38f } }
    override fun leave() = finish()
    override fun act(what: String) {
        val s = sitting ?: return
        val sound = getSystemService(android.media.AudioManager::class.java); fun loud(d: Int) = sound.adjustStreamVolume(android.media.AudioManager.STREAM_MUSIC, d, android.media.AudioManager.FLAG_SHOW_UI)
        // "at:1234.5": the bar on the phone was pulled there.
        if (what.startsWith("at:")) { what.drop(3).toDoubleOrNull()?.let { s.seek(it.coerceIn(0.0, maxOf(0.0, s.length - 2))) }; return }
        when (what) {
            "play" -> s.player.play(); "pause" -> s.player.pause()
            "back" -> s.seek(s.time - 10); "forward" -> s.seek(s.time + 10)
            "next" -> s.next?.let { s.go(it) }
            "louder" -> loud(android.media.AudioManager.ADJUST_RAISE); "softer" -> loud(android.media.AudioManager.ADJUST_LOWER); "mute" -> loud(android.media.AudioManager.ADJUST_TOGGLE_MUTE)
            "stop" -> finish()
        }
    }

    override fun onStop() { super.onStop(); if (!isFinishing) finish() }         // the home key: the place is kept, and the memory is free
    override fun onDestroy() {
        super.onDestroy()
        if (Playing.now === this) Playing.now = null
        hands.removeCallbacksAndMessages(null); Ambience.leaves(); eyes.shut(); scope.cancel(); glimpse.close(); sitting?.close(); sitting = null; session?.release(); HomeRow.soon()
    }
}
