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
    /** A dash stands at its first word. And in the owner's own font, where the room between two words is large, it is made like in the others. */
    fun say(s: String) {
        val t = s.lines().joinToString("\n") { dash.replace(it, "$1") }
        val wide = paint.measureText(" ") / textSize
        text = if (Prefs.face != "mine" || wide <= 0.23f || ' ' !in t) t else android.text.SpannableString(t).apply { t.forEachIndexed { i, c -> if (c == ' ') setSpan(android.text.style.ScaleXSpan(0.22f / wide), i, i + 1, 0) } }
    }
    private val dash = Regex("^([-\u2013\u2014])\\s+")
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
    private lateinit var hud: Hud
    private lateinit var cover: FrameLayout
    private lateinit var backdrop: Backdrop
    private lateinit var logo: ImageView
    private lateinit var name: TextView
    private lateinit var line: TextView
    private lateinit var kettle: KettleView
    private lateinit var status: TextView
    private lateinit var glimpse: Glimpse
    private val eyes by lazy { Eyes(scope, { sitting }, glimpse) }
    private var lit: Pair<Int, Int>? = null
    private val calm = Runnable { if (sitting?.paused == true && goal == null) { eyes.shut(); Ambience.paused() } }
    private lateinit var ways: LinearLayout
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
        name.text = sided(t.name); name.visibility = View.VISIBLE; logo.visibility = View.GONE; hud.title(sided(t.name), ""); hud.logo(null); logo.tag = null
        backdrop.show(t.backdrop); cover.alpha = 1f; cover.visibility = View.VISIBLE; status.text = "מחפש מקורות…"
        glimpse.close(); kettle.again(); kettle.poster(t.poster)
        sitting = null          // while the new one is being made nobody may still speak of the old film, or its logo comes along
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
        glimpse = Glimpse(this, root) { if (goal != null) hud.reel.invalidate() }
        ways = LinearLayout(this).apply {
            gravity = Gravity.CENTER; clipChildren = false; visibility = View.GONE
            listOf(pill("לנסות שוב") { sitting?.again() }, pill("בחירת מקור") { sources() }, pill("חזרה") { finish() }).forEach { addView(it, LinearLayout.LayoutParams(WRAP, dp(40)).apply { marginEnd = dp(10) }) }
        }
        cover.addView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL; clipChildren = false; clipToPadding = false
            addView(logo, LinearLayout.LayoutParams(dp(400), dp(62))); addView(name, LinearLayout.LayoutParams(dp(700), WRAP)); addView(line, LinearLayout.LayoutParams(dp(700), WRAP).apply { topMargin = dp(6) })
            addView(status, LinearLayout.LayoutParams(dp(700), WRAP).apply { topMargin = dp(6) }); addView(ways, LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dp(10) })
            // From the foot of the screen upwards: however much is said, the last line is never cut.
        }, FrameLayout.LayoutParams(MATCH, WRAP, Gravity.BOTTOM).apply { bottomMargin = dp(11) })
        root.addView(cover, FrameLayout.LayoutParams(MATCH, MATCH))

        hud = Hud(this, object : Hud.Does {
            override fun leave() = finish()
            override fun restart() { sitting?.let { it.seek(0.0); it.player.play() }; hideKeys() }
            override fun next() { sitting?.next?.let { n -> hideKeys(); sitting?.go(n) } }
            override fun episodes() = this@PlayerActivity.episodes()
            override fun sources() = this@PlayerActivity.sources()
            override fun more() = this@PlayerActivity.more()
            override fun words() = subtitles()
            override fun sound() = sounds()
            override fun light(mode: Int) = ambience(mode)
            override fun choosing() = lift()
            override fun toggle() { sitting?.toggle(); linger() }
        }) { glimpse.picture(it) }
        root.addView(hud, FrameLayout.LayoutParams(MATCH, MATCH))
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
        root.addView(panel, FrameLayout.LayoutParams(dp(430), WRAP, Gravity.START or Gravity.TOP).apply { setMargins(dp(20), dp(20), dp(20), dp(20)) })
        size()
    }
    private fun size() { words.textSize = 25f * Prefs.size / 100; higher.textSize = words.textSize / resources.displayMetrics.scaledDensity }

    override fun changed() {
        val s = sitting ?: return
        val e = s.episode; val sub = listOfNotNull(e?.let { "עונה ${it.season} · פרק ${it.number}" }, e?.name?.let(::sided)).joinToString("  ·  ")
        line.text = sub; line.visibility = if (sub.isEmpty()) View.GONE else View.VISIBLE
        hud.title(sided(s.title.name), sub)
        if (logo.visibility != View.VISIBLE) Nuvio.logo(s.details)?.let { path -> if (logo.tag != path) { logo.tag = path; hud.logo(Nuvio.logos(s.details)); logo.logo(Nuvio.logos(s.details)) { if (it && sitting === s) { logo.visibility = View.VISIBLE; name.visibility = View.GONE } } } }
        if (kettle.bare) s.details?.text("poster_path")?.let(kettle::poster)
        if (s.title.backdrop == null) s.details?.text("backdrop_path")?.let { backdrop.show(it) }
        hud.series(s.next != null, s.series); hud.paused(s.paused); tellSource(s)
        when (s.stage) {
            Stage.LOOKING -> { uncover(false); low = View.GONE; tell(false, if (s.net == Line.GONE) GONE else if (s.tried > 0) "מחפש מקור אחר…" else "מחפש מקורות…") }
            Stage.STARTING -> { uncover(false); low = View.GONE; tell(s.net != Line.GONE, if (s.net == Line.GONE) GONE else if (s.net == Line.WEAK) "האינטרנט חלש, זה ייקח עוד רגע…" else s.way ?: if (s.tried > 1) "מנסה מקור אחר…" else "מתחילים…") }
            Stage.CHOOSING -> { uncover(false); tell(false, "בחירת מקור"); if (panel.visibility != View.VISIBLE) sources() }
            Stage.TROUBLE -> { uncover(false); tell(false, s.trouble, true); low = View.VISIBLE; ways.getChildAt(1).visibility = if (s.sources.isEmpty()) View.GONE else View.VISIBLE; if (panel.visibility != View.VISIBLE) ways.getChildAt(0).requestFocus() }
            Stage.ON -> { uncover(true); beat() }
        }
        // The light of the room. A short stop, as of a jump, isn't a pause.
        if (s.episode?.let { it.season to it.number } != lit) { lit = s.episode?.let { it.season to it.number }; Ambience.another() }
        hands.removeCallbacks(calm); if (s.stage == Stage.ON) { if (s.paused) hands.postDelayed(calm, 900) else { Ambience.plays(); eyes.open() } } else { eyes.shut(); if (s.stage == Stage.LOOKING || s.stage == Stage.STARTING) Ambience.cooks() else Ambience.cools() }
        if (redraw != null && panel.visibility == View.VISIBLE && live) refill()
        // Stopped from the phone, or going on after a long pause.
        if (s.stage == Stage.ON && panel.visibility != View.VISIBLE) { if (s.paused && goal == null) { if (hud.look == Hud.Look.HIDDEN) hands.postDelayed(leaveKeys, 900) } else if (hud.look == Hud.Look.REST) hideKeys() }
        tellRemote()
    }
    /** What the file says of itself, and where its name is silent, what is really being played. */
    private fun tellSource(s: Sitting) {
        val x = s.source; val v = s.player.videoFormat; val a = s.player.audioFormat; val f = x?.facts
        val lines = f?.quality ?: v?.let { if (it.width >= 3200) "4K" else if (it.width >= 1800) "1080p" else if (it.width >= 1200) "720p" else null }
        val light = if (v?.sampleMimeType == androidx.media3.common.MimeTypes.VIDEO_DOLBY_VISION) "Dolby Vision" else f?.hdr ?: if (v?.colorInfo?.colorTransfer.let { it == androidx.media3.common.C.COLOR_TRANSFER_ST2084 || it == androidx.media3.common.C.COLOR_TRANSFER_HLG }) "HDR" else null
        val sound = if (a?.sampleMimeType == androidx.media3.common.MimeTypes.AUDIO_E_AC3_JOC) "Atmos" else f?.sound
        hud.formats(listOfNotNull(lines, light, sound, if (f?.imax == true) "IMAX" else null, if (f?.dub == true) Hud.DUB else null)); hud.source(x?.addon, x?.bytes?.let(::weight))
        val w = s.picked; val inner = s.inners.firstOrNull { it.id == s.inner }
        fun tongue(l: String) = if (l.isEmpty() || l == "und") null else Tongue.name(l)
        hud.tongues(if (w?.made == true) "תרגום חכם" else if (w != null) tongue(w.language) ?: "פועל" else if (inner != null) tongue(inner.language) ?: "פועל" else "כבוי", if (s.isDubbed) "עברית" else s.sounds.firstOrNull { it.on }?.let { tongue(it.language) })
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
        hud.bar.let { it.length = s.length; it.time = s.time; it.ready = s.buffered; it.goal = goal }
        val now = clock(t); if (now != painted) { painted = now; hud.times(now, if (s.length > 0) clock(s.length - t) else "", s.length); hud.reel.stamp = now; hud.reel.invalidate() }
        if (hud.shown) {
            hud.bar.invalidate(); tellSource(s); glow()
            // Later and later while it stands.
            val hour = java.text.SimpleDateFormat("H:mm", java.util.Locale.US); val at = System.currentTimeMillis()
            hud.clock(ltr(hour.format(at)) + if (s.length > 0) "  ·  מסתיים ב־" + ltr(hour.format(at + ((s.length - t) * 1000 / s.player.playbackParameters.speed).toLong())) else "")
        }
        scene()
        // The next episode, offered while the names go by.
        val n = s.next; val rest = s.length - s.time; val names = s.credits?.let { s.time >= it } ?: false
        val near = n != null && s.length > 300 && (names || rest < max(25.0, min(60.0, s.length * 0.02))) && !passedSoon && !hud.shown
        val k = s.skip; val over = k != null && !hud.shown && panel.visibility != View.VISIBLE
        if (over && ahead.visibility != View.VISIBLE) { ahead.text = k!!.part.say; ahead.alpha = 0f; ahead.visibility = View.VISIBLE; ahead.animate().alpha(1f).setDuration(220).start() } else if (!over) ahead.visibility = View.GONE
        if (near && soon.visibility != View.VISIBLE) { soon.text = "הפרק הבא: ${n!!.name?.let(::sided) ?: "פרק ${n.number}"}"; soon.visibility = View.VISIBLE } else if (!near) soon.visibility = View.GONE
    }

    private var slot = -1
    private fun scene() {
        val g = goal; val s = sitting
        if (g == null || s == null || s.length <= 0 || !hud.shown || !glimpse.open) { if (hud.watching) { hud.scenes(false); slot = -1; glimpse.rest(); lift() }; return }
        val now = (g / 10).toInt(); val first = !hud.watching; hud.reel.count = (s.length / 10).toInt() + 1
        if (now != slot || first) { slot = now; hud.reel.go(now, first) }
        if (first) { hud.scenes(true); lift() }
    }
    /** The words stand over the line of time while it is there, whether one line or two: they grow upwards. */
    private fun lift() {
        val up = if (hud.shown) -dp(Hud.CLEAR - 30).toFloat() else 0f; val seen = if (hud.watching || hud.choosing) 0f else 1f
        listOfNotNull(words, screen.subtitleView).forEach { it.animate().translationY(up).alpha(seen).setDuration(Hud.FADE).setInterpolator(android.view.animation.DecelerateInterpolator()).start() }
        higher.animate().alpha(if (hud.shown) 0f else 1f).setDuration(Hud.FADE).start()
        listOf(toast, better).forEach { it.translationY = if (hud.shown) dp(74).toFloat() else 0f }
    }

    override fun words(text: String, above: String) { words.say(text); higher.say(above) }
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

    /** In a pause the keys leave too, and the name of the film stays. */
    private val leaveKeys = Runnable { if (goal == null && panel.visibility != View.VISIBLE && sitting?.stage == Stage.ON) { if (sitting?.paused == true) { hud.rest(); root.requestFocus(); lift() } else hideKeys() } else if (goal != null) linger() }
    private fun linger() { hands.removeCallbacks(leaveKeys); hands.postDelayed(leaveKeys, 5000) }
    /** The focus stands on the key that plays. Only who jumps stands on the line at once. */
    private fun showKeys(line: Boolean = false) {
        if (sitting?.stage != Stage.ON) return
        val s = sitting!!; hud.show(line); painted = ""; paint(); lift(); linger()
        // Ready before the line moves.
        if (!glimpse.open && s.length > 60) glimpse.begin(s.light(), s.length)
    }
    private fun hideKeys() {
        hands.removeCallbacks(leaveKeys)
        if (hud.look == Hud.Look.HIDDEN) return
        hud.hide(); lift()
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
        if (!hud.shown) showKeys(true) else { if (!hud.bar.isFocused) hud.bar.requestFocus(); linger() }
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
            KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.KEYCODE_SPACE -> { if (down && e.repeatCount == 0 && on) { s.toggle(); showKeys() }; return true }
            KeyEvent.KEYCODE_MEDIA_PLAY -> { if (down) s.player.play(); return true }
            KeyEvent.KEYCODE_MEDIA_PAUSE -> { if (down) { s.player.pause(); showKeys() }; return true }
            KeyEvent.KEYCODE_MEDIA_STOP -> { if (down) finish(); return true }
            KeyEvent.KEYCODE_MEDIA_FAST_FORWARD, KeyEvent.KEYCODE_MEDIA_REWIND -> { if (down) jump(if (k == KeyEvent.KEYCODE_MEDIA_FAST_FORWARD) 1 else -1, e.repeatCount); return true }
            KeyEvent.KEYCODE_MEDIA_NEXT -> { if (down) s.next?.let { s.go(it) }; return true }
        }
        if (panel.visibility == View.VISIBLE) {
            if (k == KeyEvent.KEYCODE_BACK) { if (!down) closePanel(); return true }
            return super.dispatchKeyEvent(e)
        }
        if (!on) return super.dispatchKeyEvent(e)
        if (!hud.shown) {
            // After a long pause any arrow only brings back what was there.
            if (hud.look == Hud.Look.REST && k in KeyEvent.KEYCODE_DPAD_UP..KeyEvent.KEYCODE_DPAD_RIGHT) { if (down && e.repeatCount == 0) showKeys(); return true }
            when {
                ok -> { if (down && e.repeatCount == 0) { if (ahead.visibility == View.VISIBLE) { s.skipIt(); paint() } else if (soon.visibility == View.VISIBLE) s.next?.let { s.go(it) } else if (better.visibility == View.VISIBLE) s.translate() else { s.toggle(); showKeys() } } }
                k == KeyEvent.KEYCODE_DPAD_LEFT || k == KeyEvent.KEYCODE_DPAD_RIGHT -> { if (down) jump(if (k == KeyEvent.KEYCODE_DPAD_RIGHT) 1 else -1, e.repeatCount) }
                k == KeyEvent.KEYCODE_DPAD_UP || k == KeyEvent.KEYCODE_DPAD_DOWN || k == KeyEvent.KEYCODE_MENU -> { if (down) showKeys() }
                k == KeyEvent.KEYCODE_BACK && ahead.visibility == View.VISIBLE -> { if (!down) { s.letItBe(); paint() } }
                k == KeyEvent.KEYCODE_BACK && soon.visibility == View.VISIBLE -> { if (!down) passedSoon = true }
                k == KeyEvent.KEYCODE_BACK && better.visibility == View.VISIBLE -> { if (!down) suggest(null) }
                k == KeyEvent.KEYCODE_BACK -> { if (!down && !e.isCanceled) askToLeave() }
                else -> return super.dispatchKeyEvent(e)
            }
            return true
        }
        linger()
        if (k == KeyEvent.KEYCODE_BACK) { if (!down) { if (hud.choosing) hud.close(true) else hideKeys() }; return true }
        if (hud.bar.isFocused) when {
            k == KeyEvent.KEYCODE_DPAD_LEFT || k == KeyEvent.KEYCODE_DPAD_RIGHT -> { if (down) jump(if (k == KeyEvent.KEYCODE_DPAD_RIGHT) 1 else -1, e.repeatCount); return true }
            ok -> { if (down && e.repeatCount == 0) { if (goal != null) { hands.removeCallbacks(arrive); arrive.run(); hideKeys() } else s.toggle() }; return true }
        }
        if (k in KeyEvent.KEYCODE_DPAD_UP..KeyEvent.KEYCODE_DPAD_RIGHT) { if (down) hud.arrow(k); return true }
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
    private fun entry(main: String, small: String? = null, on: Boolean = false, turn: ((Int) -> Unit)? = null, mark: Int? = null, click: () -> Unit) {
        panelList.addView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; isFocusable = true; isClickable = true; isSelected = on; setPadding(dp(14), dp(9), dp(14), dp(9))
            background = android.graphics.drawable.StateListDrawable().apply {
                addState(intArrayOf(android.R.attr.state_focused), rounded(CREAM, dp(14).toFloat())); addState(intArrayOf(android.R.attr.state_selected), rounded(0x3DFFFFFF, dp(14).toFloat())); addState(intArrayOf(), rounded(0x14FFFFFF, dp(14).toFloat()))
            }
            val a = label(16f, CREAM, R.font.rubik_medium, 2).apply { text = if (on) "✓  $main" else main; if (mark != null) { icon(mark); compoundDrawablePadding = dp(6) } }; addView(a)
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
            if (s.isDubbed) entry("דיבוב לעברית", listOfNotNull(s.source?.facts?.quality, s.source?.addon).joinToString(" · "), true, mark = R.drawable.ic_dubbing_he) { closePanel() }
            if (s.isDubbed) entry("חזרה לשמע המקורי") { closeQuietly(); s.playUndubbed() } else s.dubbed?.let { d -> entry("דיבוב לעברית", listOfNotNull(d.facts.quality, d.addon).joinToString(" · "), mark = R.drawable.ic_dubbing_he) { closeQuietly(); s.playDubbed() } }
            // One track that doesn't say its language, in a dubbed file: the line above says it all.
            if (!(s.isDubbed && s.sounds.size == 1 && unsaid(s.sounds[0]))) s.sounds.forEachIndexed { i, t -> entry(if (!unsaid(t)) Tongue.name(t.language) else if (s.sounds.size == 1) "פס הקול של הסרטון" else "פס קול ${i + 1}", t.name, t.on) { s.pick(t, true) } }
            if (s.mayBeForeign) entry("שומעים שפה אחרת?", "מעבר למקור אחר, וזה לא ייבחר שוב לבד") { closeQuietly(); s.heardForeign() }
            val v = Voice.of(Voice.closed)
            if (Voice.tunnel) entry("סנכרון: דרך החומרה", "לכיבוי: הגדרות, הגדרות נגן") { closePanel() } else entry("סנכרון: ${Voice.said(v)}", "שומעים אחרי שרואים? ימינה. לפני? שמאלה", turn = { Voice.put(v + it * Voice.STEP, Voice.closed) }) { Voice.put(0, Voice.closed); refill() }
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

    /** One line of the choices: a picture, what it is, and a switch or what stands now. It changes where it stands. */
    private fun option(icon: Int, main: String, small: String? = null, on: (() -> Boolean)? = null, value: () -> String = { "" }, click: () -> Unit) {
        val sign = ImageView(this).apply { setImageResource(icon); setColorFilter(CREAM) }; val a = label(15.5f, CREAM, R.font.rubik_medium).apply { text = main }; val b = small?.let { label(12f, DIM, lines = 2).apply { text = it } }
        val now = label(14f, CORN, R.font.rubik_medium); val switch = on?.let { SetupScreen.Switch(this) }
        fun again() { now.text = value(); on?.let { switch?.on = it() } }
        panelList.addView(LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL; isFocusable = true; isClickable = true; minimumHeight = dp(46); setPadding(dp(14), dp(7), dp(14), dp(7)); contentDescription = main
            background = android.graphics.drawable.StateListDrawable().apply { addState(intArrayOf(android.R.attr.state_focused), rounded(CREAM, dp(14).toFloat())); addState(intArrayOf(), rounded(0x14FFFFFF, dp(14).toFloat())) }
            addView(sign, LinearLayout.LayoutParams(dp(21), dp(21)).apply { marginEnd = dp(13) })
            addView(LinearLayout(context).apply { orientation = LinearLayout.VERTICAL; addView(a); b?.let { addView(it, LinearLayout.LayoutParams(WRAP, WRAP).apply { topMargin = dp(2) }) } }, LinearLayout.LayoutParams(0, WRAP, 1f))
            addView(switch ?: now, if (switch != null) LinearLayout.LayoutParams(dp(44), dp(26)).apply { marginStart = dp(12) } else LinearLayout.LayoutParams(WRAP, WRAP).apply { marginStart = dp(12) })
            setOnFocusChangeListener { _, f -> a.setTextColor(if (f) NIGHT else CREAM); b?.setTextColor(if (f) 0xFF4A4A50.toInt() else DIM); now.setTextColor(if (f) NIGHT else CORN); sign.setColorFilter(if (f) NIGHT else CREAM); switch?.lit = f }
            setOnClickListener { click(); again() }
        }, LinearLayout.LayoutParams(MATCH, WRAP).apply { bottomMargin = dp(6) })
        again()
    }
    private fun more() {
        val s = sitting ?: return
        panel("אפשרויות") {
            part(if (s.series) "הסדרה הזאת" else "הסרט הזה")
            option(R.drawable.ic_sources, "מקור מועדף", if (s.series) "לכל הסדרה, מהפעם הבאה" else "מהפעם הבאה", value = { Prefs.rule(s.title).title }) { val r = SourceRule.entries; Door.forget(s.title); Prefs.put("rule.${s.title.key}", r[(Prefs.rule(s.title).ordinal + 1) % r.size].name) }
            option(R.drawable.ic_fill, "מילוי המסך", "מעלים פסים שחורים וחותך מעט מהצדדים", { screen.resizeMode == AspectRatioFrameLayout.RESIZE_MODE_ZOOM }) { screen.resizeMode = if (screen.resizeMode == AspectRatioFrameLayout.RESIZE_MODE_ZOOM) AspectRatioFrameLayout.RESIZE_MODE_FIT else AspectRatioFrameLayout.RESIZE_MODE_ZOOM }
            part("ניגון")
            option(R.drawable.ic_jump, "משך קפיצה", value = { "${Prefs.jump} שניות" }) { Prefs.put("jump", when (Prefs.jump) { 10 -> 15; 15 -> 30; 30 -> 5; else -> 10 }) }
            option(R.drawable.ic_episodes, "מעבר לבד לפרק הבא", on = { Prefs.next }) { Prefs.put("autoNext", !Prefs.next) }
            option(R.drawable.ic_skip, "כפתור דילוג על הפתיח", on = { Prefs.flag("skipIntro", true) }) { Prefs.put("skipIntro", !Prefs.flag("skipIntro", true)) }
            part("תמונה")
            option(R.drawable.ic_film, "איכות מרבית", "מהפעם הבאה", value = { if (Prefs.most == 2160) "4K" else ltr("${Prefs.most}p") }) { Prefs.put("mostLines", when (Prefs.most) { 2160 -> 1080; 1080 -> 720; else -> 2160 }) }
            option(R.drawable.ic_rate, "התאמת קצב התמונה לסרט", "המסך מחשיך לרגע. מהפעם הבאה", { Prefs.rate }) { Prefs.put("matchRate", !Prefs.rate) }
        }
    }
    /** At once, and the film goes on. In a pause the room gets the light of a pause. */
    private fun ambience(mode: Int) {
        val s = sitting ?: return; if (mode == Ambience.mode) return
        Ambience.choose(mode); if (mode == 0) eyes.shut() else if (s.stage == Stage.ON) { Ambience.plays(); if (s.paused) Ambience.paused() else eyes.open() }
        glow(); linger()
    }
    private fun glow() = hud.light(if (!Ambience.on) null else Ambience.glow ?: 0xFFB66E)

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
        val e = s.episode; val isle = Playing.island(); val id = "${s.title.key}|${e?.season}:${e?.number}|${s.length.toInt()}|$isle"
        if (id != told) {
            told = id
            m.setMetadata(MediaMetadata.Builder().putString(MediaMetadata.METADATA_KEY_TITLE, s.title.name).putString(MediaMetadata.METADATA_KEY_ARTIST, e?.let { "S${it.season}E${it.number}" } ?: s.title.year?.toString() ?: "")
                // The third line of its description, which is all that the remote can read from outside.
                .putString(MediaMetadata.METADATA_KEY_ALBUM, "tmdb:${s.title.kind.id}:${s.title.tmdb}" + if (isle == null) "" else " island=$isle")
                .putString(MediaMetadata.METADATA_KEY_MEDIA_ID, "${s.title.kind.id}:${s.title.tmdb}").putLong(MediaMetadata.METADATA_KEY_DURATION, (s.length * 1000).toLong()).build())
        }
        val st = if (s.stage != Stage.ON) PlaybackState.STATE_CONNECTING else if (s.paused) PlaybackState.STATE_PAUSED else if (s.waiting) PlaybackState.STATE_BUFFERING else PlaybackState.STATE_PLAYING
        m.setPlaybackState(PlaybackState.Builder().setActions(PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PAUSE or PlaybackState.ACTION_PLAY_PAUSE or PlaybackState.ACTION_SEEK_TO or PlaybackState.ACTION_STOP or PlaybackState.ACTION_FAST_FORWARD or PlaybackState.ACTION_REWIND or PlaybackState.ACTION_SKIP_TO_NEXT)
            .setState(st, (s.time * 1000).toLong(), if (st == PlaybackState.STATE_PLAYING) 1f else 0f, SystemClock.elapsedRealtime()).build())
    }

    override fun json(source: Boolean): JSONObject = sitting!!.json(source).put("light", Ambience.mode).apply { if (Ambience.on) Ambience.glow?.let { put("hue", it and 0xFFFFFF) } }
    /** Three buttons need the room of a large name. */
    private var low: Int
        get() = ways.visibility
        set(v) { ways.visibility = v; val h = dp(if (v == View.VISIBLE) 38 else 62); if (logo.layoutParams.height != h) { logo.layoutParams = logo.layoutParams.apply { height = h }; name.textSize = if (v == View.VISIBLE) 26f else 38f } }
    override fun leave() = finish()
    override fun act(what: String) {
        val s = sitting ?: return
        val sound = getSystemService(android.media.AudioManager::class.java); fun loud(d: Int) = sound.adjustStreamVolume(android.media.AudioManager.STREAM_MUSIC, d, android.media.AudioManager.FLAG_SHOW_UI)
        // "at:1234.5": the bar on the phone was pulled there.
        if (what.startsWith("at:")) { what.drop(3).toDoubleOrNull()?.let { s.seek(it.coerceIn(0.0, maxOf(0.0, s.length - 2))) }; return }
        // "light:1": nothing, the TV alone, or the ceiling too.
        if (what.startsWith("light:")) { what.drop(6).toIntOrNull()?.takeIf { it in 0..2 }?.let(::ambience); return }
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
