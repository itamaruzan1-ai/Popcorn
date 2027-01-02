package com.ozan.popcorn

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast

/** Where a title plays: here, as soon as there are add-ons. */
object Start {
    fun play(a: MainActivity, t: Title, e: Episode?, choose: Boolean = false) {
        if (Addons.usable.isEmpty()) return a.push(SetupScreen(a, t, e))
        PlayerActivity.open(a, Order(t, e, choose = choose))
    }
}

/** The meeting with the phone, the add-ons it sent, and the choices that belong to the TV alone. On the right what there is, on the left what can be chosen in it. */
class SetupScreen(a: MainActivity, private val then: Title? = null, private val episode: Episode? = null) : Screen(a) {
    private enum class Part(val title: String, val icon: Int, val tint: Int) {
        PHONE("האייפון שלי", R.drawable.ic_phone, 0xFF3A6FD8.toInt()), HOME("מסך הבית", R.drawable.ic_home, 0xFF3F7FB8.toInt()), PLAYER("הנגן", R.drawable.ic_play, 0xFFC7434C.toInt()),
        WORDS("כתוביות", R.drawable.ic_words, 0xFF5F63CF.toInt()), WAIT("אנימציית הפופקורן", R.drawable.ic_wait, 0xFFBF7A35.toInt()), LIGHT("מצב אווירה", R.drawable.ic_bulb, 0xFF8A5CC4.toInt())
    }
    /** One line: what it is, a word about it, and what stands now. */
    private class Line(val title: String, val about: String?, val value: () -> String?, val on: (() -> Boolean)?, val act: () -> Unit)

    private val frame = FrameLayout(a).apply { clipChildren = false }
    override val view: FrameLayout = frame
    private var meeting = false; private var part = if (then != null || Link.phone == null) Part.PHONE else Part.HOME
    private val menu = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; clipChildren = false; clipToPadding = false }
    private val pane = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; clipChildren = false; clipToPadding = false; setPadding(dp(14), dp(54), dp(14), dp(54)) }
    private val scroll = android.widget.ScrollView(a).apply { isVerticalScrollBarEnabled = false; isFocusable = false; clipToPadding = false; isVerticalFadingEdgeEnabled = true; setFadingEdgeLength(dp(48)); addView(pane, FrameLayout.LayoutParams(MATCH, WRAP)) }
    private var tabs = emptyMap<Part, View>(); private var lines = emptyList<Pair<View, () -> Unit>>()

    override fun shown(first: Boolean) {
        if (first) meeting = Link.phone == null
        Link.start()
        Link.met = { phone, n ->
            meeting = false; build()
            Toast.makeText(a, "מחובר ל${ltr(phone)} · $n תוספים", Toast.LENGTH_LONG).show()
            if (then != null && Addons.usable.isNotEmpty()) PlayerActivity.open(a, Order(then, episode))
        }
        Link.changed = { if (meeting) build() else if (part == Part.PHONE) fill() }
        if (Ambience.on && Ambience.found.isEmpty()) light()
        build()
    }
    private fun light() { Ambience.news = { if (!meeting && part == Part.LIGHT) fill() }; Ambience.look() }
    override fun back(): Boolean {
        if (meeting && Link.phone != null) { meeting = false; build(); return true }
        if (!meeting && pane.hasFocus()) { tabs[part]?.requestFocus(); return true }
        Link.closeMeeting(); Link.met = null; Link.changed = null; Ambience.news = null; return false
    }
    /** From a line always to the name of its own part, wherever it stands. */
    override fun arrow(key: Int): Boolean {
        if (meeting) return false
        if (key == android.view.KeyEvent.KEYCODE_DPAD_RIGHT && pane.hasFocus()) { tabs[part]?.requestFocus(); return true }
        if (key == android.view.KeyEvent.KEYCODE_DPAD_LEFT && menu.hasFocus()) { lines.firstOrNull()?.first?.requestFocus(); return true }
        return pane.hasFocus() && key == android.view.KeyEvent.KEYCODE_DPAD_LEFT
    }

    private fun build() {
        frame.removeAllViews()
        if (meeting) return meet()
        Link.closeMeeting()
        menu.removeAllViews(); (menu.parent as? android.view.ViewGroup)?.removeView(menu); (scroll.parent as? android.view.ViewGroup)?.removeView(scroll)
        menu.setPadding(a.dp(48), a.dp(40), a.dp(18), a.dp(28))
        menu.addView(a.label(30f, CREAM, R.font.rubik_black).apply { text = "הגדרות" }, LinearLayout.LayoutParams(MATCH, WRAP).apply { bottomMargin = a.dp(18); marginStart = a.dp(10) })
        tabs = Part.entries.associateWith { p -> tab(p).also { menu.addView(it, LinearLayout.LayoutParams(MATCH, a.dp(50)).apply { bottomMargin = a.dp(6) }) } }
        menu.addView(View(a), LinearLayout.LayoutParams(MATCH, 0, 1f))
        menu.addView(a.label(12f, DIM).apply { text = "פופקורן · גרסה ${ltr(BuildConfig.VERSION_NAME)}" }, LinearLayout.LayoutParams(MATCH, WRAP).apply { marginStart = a.dp(10) })
        frame.addView(LinearLayout(a).apply {
            clipChildren = false
            addView(menu, LinearLayout.LayoutParams(a.dp(310), MATCH))
            addView(FrameLayout(a).apply { background = android.graphics.drawable.GradientDrawable(android.graphics.drawable.GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(0xFF16161A.toInt(), 0xFF0B0B0D.toInt())); addView(scroll, FrameLayout.LayoutParams(a.dp(590), MATCH, Gravity.CENTER_HORIZONTAL)) }, LinearLayout.LayoutParams(0, MATCH, 1f))
        }, FrameLayout.LayoutParams(MATCH, MATCH))
        fill(); tabs[part]?.requestFocus()
    }

    private fun tab(p: Part) = LinearLayout(a).apply {
        gravity = Gravity.CENTER_VERTICAL; isFocusable = true; isClickable = true; setPadding(dp(10), 0, dp(14), 0); contentDescription = p.title
        background = android.graphics.drawable.StateListDrawable().apply { addState(intArrayOf(android.R.attr.state_focused), rounded(CREAM, dp(14).toFloat())); addState(intArrayOf(android.R.attr.state_selected), rounded(0x26FFFFFF, dp(14).toFloat())) }
        addView(android.widget.ImageView(a).apply { background = rounded(p.tint, dp(9).toFloat()); setImageResource(p.icon); setColorFilter(android.graphics.Color.WHITE); setPadding(dp(6), dp(6), dp(6), dp(6)) }, LinearLayout.LayoutParams(dp(31), dp(31)).apply { marginEnd = dp(12) })
        val name = a.label(16.5f, CREAM, R.font.rubik_medium).apply { text = p.title }; addView(name, LinearLayout.LayoutParams(0, WRAP, 1f))
        setOnFocusChangeListener { _, on -> name.setTextColor(if (on) NIGHT else CREAM); if (on && part != p) { part = p; fill() } }
        setOnClickListener { lines.firstOrNull()?.first?.requestFocus() }
    }

    /** The lines of the part that is chosen. */
    private fun fill() {
        val at = lines.indexOfFirst { it.first.hasFocus() }
        tabs.forEach { (p, v) -> v.isSelected = p == part }
        pane.removeAllViews(); scroll.scrollTo(0, 0); val made = ArrayList<Pair<View, () -> Unit>>()
        fun text(s: String, size: Float, color: Int = CREAM, font: Int = R.font.rubik_regular, top: Int = 0) = pane.addView(a.label(size, color, font, 4).apply { text = s; setLineSpacing(0f, 1.2f) }, LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = a.dp(top); marginStart = a.dp(6); marginEnd = a.dp(6) })
        fun put(l: Line) { val (v, again) = line(l); pane.addView(v, LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = a.dp(8) }); made += v to again }
        fun flag(title: String, about: String?, key: String, usual: Boolean, also: () -> Unit = {}) = put(Line(title, about, { null }, { Prefs.flag(key, usual) }) { Prefs.put(key, !Prefs.flag(key, usual)); also() })
        fun pick(title: String, about: String?, value: () -> String, act: () -> Unit) = put(Line(title, about, value, null, act))
        text(part.title, 24f, CREAM, R.font.rubik_bold)
        when (part) {
            Part.PHONE -> {
                text(Link.phone?.let { "מחובר ל${ltr(it)}" } ?: "עוד לא מחובר לאייפון", 15f, if (Link.phone == null) DIM else CORN, R.font.rubik_medium, 4)
                text(if (Addons.list.isEmpty()) "אין תוספים. הם מגיעים מהאייפון." else "תוספים: " + Addons.list.joinToString(" · ") { ltr(it.name) + if (it.on) "" else " (כבוי)" }, 14f, DIM, top = 2)
                pick(if (Link.phone == null) "חיבור לאייפון" else "חיבור מחדש", "מקלידים באייפון קוד שמופיע כאן", { "" }) { meeting = true; build() }
                flag("מוכן גם כשפופקורן סגור", "האייפון מוצא את הטלוויזיה גם כשהאפליקציה לא פתוחה", "stayReady", true) { if (Prefs.ready) LinkService.keep(a) else a.stopService(Intent(a, LinkService::class.java)) }
                if (!Link.mayOpen) pick("לאשר פתיחה מהאייפון", "אישור חד פעמי, כדי שסרט מהאייפון ייפתח גם כשפופקורן סגור", { "" }) {
                    runCatching { a.startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${a.packageName}"))) }
                        .recoverCatching { a.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${a.packageName}"))) }
                }
            }
            Part.HOME -> {
                flag("טריילר שמתנגן לבד", "כשנשארים רגע על סרט", "teasers", true)
                flag("קול בטריילר", null, "teaserSound", true)
                flag("המשך צפייה במסך הבית של הסטרימר", "השורה של פופקורן במסך הראשי של הטלוויזיה", "homeShelf", true) { HomeRow.soon(0) }
            }
            Part.PLAYER -> {
                flag("הפרק הבא לבד", null, "autoNext", true)
                flag("כפתור דילוג על ההקדמה", null, "skipIntro", true)
                flag("תמיד בשמע המקורי", "לא לבחור לבד קובץ בשפה אחרת", "originalSound", true)
                flag("בחירת מקור חכמה", "מחכה רגע לתוסף הטוב יותר", "smartSources", true)
                flag("התאמת קצב התמונה לסרט", "המסך מהבהב לרגע בתחילת הסרט", "matchRate", false)
                pick("סנכרון קול ותמונה", "כשהקול מקדים או מאחר", { Voice.said(Voice.of(false)) }) { a.push(SyncScreen(a)) }
            }
            Part.WORDS -> {
                val sample = WordsView(a).apply { text = "ככה ייראו הכתוביות בסרט" }
                pane.addView(FrameLayout(a).apply {
                    roundCorners(dp(14)); background = android.graphics.drawable.GradientDrawable(android.graphics.drawable.GradientDrawable.Orientation.TL_BR, intArrayOf(0xFF2B3A55.toInt(), 0xFF4A3550.toInt(), 0xFF7A4A3A.toInt()))
                    addView(sample, FrameLayout.LayoutParams(MATCH, WRAP, Gravity.BOTTOM).apply { bottomMargin = dp(14) })
                }, LinearLayout.LayoutParams(MATCH, a.dp(128)).apply { topMargin = a.dp(12) })
                fun show() { sample.face(); sample.textSize = 25f * Prefs.size / 100 }; show()
                pick("גודל", null, { "${Prefs.size}%" }) { Prefs.put("wordsSize", if (Prefs.size >= 160) 80 else Prefs.size + 10); show() }
                pick("גופן", null, { Prefs.faceName }) { Prefs.put("wordsLook", Prefs.nextFace); show() }
                flag("סנכרון אוטומטי", "מזיז את הכתוביות לפי הקול בסרט", "autoSync", true)
                flag("לתרגם לבד כשאין עברית", null, "autoTranslate", false)
            }
            Part.WAIT -> {
                text("מופיעה בזמן שמחפשים מקור לסרט.", 14f, DIM, top = 2)
                pick("האנימציה", null, { if (Bag.chosen) "מיקרוגל" else "סיר" }) { Prefs.put("popcornShow", if (Bag.chosen) "pot" else "bag") }
                flag("צלילי פצפוץ", null, "popSound", true)
            }
            Part.LIGHT -> {
                text("האור בחדר הולך אחרי הסרט, ובסוף חוזר בדיוק למה שהיה.", 14f, DIM, top = 2)
                flag("מצב אווירה", null, "moodLight", false) { if (Ambience.on) light() else Ambience.leaves(); fill() }
                if (Ambience.on) {
                    pick("האור", if (Prefs.flag("moodHeavy", false)) "לפי הסצנה הכביד על הסטרימר, ולכן האור קבוע" else "קבוע בכחול עמוק, או מתחלף עם הצבעים של הסרט", { if (Ambience.scene) "לפי הסצנה" else "קבוע" }) { Prefs.put("moodKind", if (Ambience.scene) "film" else "scene"); Prefs.put("moodHeavy", false) }
                    pick("עוצמה", null, { if (Prefs.flag("moodSoft", false)) "עדינה" else "רגילה" }) { Prefs.put("moodSoft", !Prefs.flag("moodSoft", false)) }
                    pick("לנסות עכשיו", "האור משתנה לכמה שניות וחוזר", { "" }) { Ambience.test() }
                    text(Ambience.found.ifEmpty { "מחפש את האורות ברשת…" }, 14f, if (Ambience.found.startsWith("נמצאו")) CORN else DIM, R.font.rubik_medium, 12)
                }
            }
        }
        lines = made
        if (at >= 0) (lines.getOrNull(at) ?: lines.lastOrNull())?.first?.requestFocus()
    }

    private fun line(l: Line): Pair<View, () -> Unit> {
        val title = a.label(16.5f, CREAM, R.font.rubik_medium, 2).apply { text = l.title }; val about = l.about?.let { a.label(13f, DIM, lines = 2).apply { text = it } }
        val value = a.label(15f, CORN, R.font.rubik_medium); val switch = l.on?.let { Switch(a) }; val arrow = if (l.on == null && l.value().isNullOrEmpty()) android.widget.ImageView(a).apply { setImageResource(R.drawable.ic_back); setColorFilter(DIM); rotation = if (scaleX > 0) 0f else 180f } else null
        fun again() { value.text = l.value() ?: ""; l.on?.let { switch?.on = it() } }
        val v = LinearLayout(a).apply {
            gravity = Gravity.CENTER_VERTICAL; isFocusable = true; isClickable = true; minimumHeight = dp(54); setPadding(dp(18), dp(9), dp(18), dp(9)); contentDescription = l.title
            background = android.graphics.drawable.StateListDrawable().apply { addState(intArrayOf(android.R.attr.state_focused), rounded(CREAM, dp(14).toFloat())); addState(intArrayOf(), rounded(0x17FFFFFF, dp(14).toFloat())) }
            addView(LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; addView(title); about?.let { addView(it, LinearLayout.LayoutParams(WRAP, WRAP).apply { topMargin = dp(2) }) } }, LinearLayout.LayoutParams(0, WRAP, 1f))
            switch?.let { addView(it, LinearLayout.LayoutParams(dp(46), dp(27)).apply { marginStart = dp(14) }) } ?: arrow?.let { addView(it, LinearLayout.LayoutParams(dp(18), dp(18)).apply { marginStart = dp(14) }) } ?: addView(value, LinearLayout.LayoutParams(WRAP, WRAP).apply { marginStart = dp(14) })
            setOnFocusChangeListener { _, on ->
                title.setTextColor(if (on) NIGHT else CREAM); about?.setTextColor(if (on) 0xFF55555C.toInt() else DIM); value.setTextColor(if (on) NIGHT else CORN); arrow?.setColorFilter(if (on) NIGHT else DIM); switch?.lit = on
            }
            setOnClickListener { l.act(); again() }
        }
        again(); return v to ::again
    }

    /** The code that is typed on the phone. */
    private fun meet() {
        val code = Link.code ?: Link.openMeeting(); val body = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL; clipChildren = false; clipToPadding = false }
        fun text(s: String, size: Float, color: Int, font: Int, top: Int) = body.addView(a.label(size, color, font, 3).apply { text = s; gravity = Gravity.CENTER; textAlignment = View.TEXT_ALIGNMENT_CENTER; setLineSpacing(0f, 1.25f) }, LinearLayout.LayoutParams(a.dp(640), WRAP).apply { topMargin = a.dp(top) })
        body.addView(android.widget.ImageView(a).apply { background = rounded(Part.PHONE.tint, dp(18).toFloat()); setImageResource(R.drawable.ic_phone); setPadding(dp(14), dp(14), dp(14), dp(14)) }, LinearLayout.LayoutParams(a.dp(64), a.dp(64)))
        text("חיבור לאייפון", 30f, CREAM, R.font.rubik_black, 16)
        text("באייפון, באותה רשת Wi-Fi: פופקורן ← הגדרות ← המכשירים שלי, ומקלידים את הקוד:", 16f, DIM, R.font.rubik_regular, 8)
        body.addView(LinearLayout(a).apply {
            layoutDirection = View.LAYOUT_DIRECTION_LTR
            code.forEachIndexed { i, c -> addView(a.label(40f, CREAM, R.font.rubik_black).apply { text = "$c"; gravity = Gravity.CENTER; textAlignment = View.TEXT_ALIGNMENT_CENTER; background = rounded(0x1FFFFFFF, dp(14).toFloat()) }, LinearLayout.LayoutParams(dp(58), dp(72)).apply { marginStart = dp(if (i == 0) 0 else if (i == 3) 24 else 8) }) }
            contentDescription = code.take(3) + " " + code.drop(3)
        }, LinearLayout.LayoutParams(WRAP, WRAP).apply { topMargin = a.dp(22) })
        text("התוספים וההגדרות עוברים לכאן לבד, ומאז אפשר להעביר סרט מהאייפון לטלוויזיה באמצע.", 14f, DIM, R.font.rubik_regular, 22)
        val key = if (then != null) a.pill("בינתיים ב-Nuvio", R.drawable.ic_out) { Nuvio.open(a, then, episode) } else a.pill("חזרה") { a.onBackPressed() }
        body.addView(key, LinearLayout.LayoutParams(WRAP, a.dp(40)).apply { topMargin = a.dp(20) })
        frame.addView(body, FrameLayout.LayoutParams(MATCH, WRAP, Gravity.CENTER)); key.requestFocus()
    }

    /** Green when it is on, as on the phone. */
    private class Switch(c: Context) : View(c) {
        private val p = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG); private var way = -1f; private var run: android.animation.ValueAnimator? = null
        var lit = false; set(v) { field = v; invalidate() }
        var on = false; set(v) { field = v; val to = if (v) 1f else 0f; if (way < 0) { way = to; invalidate() } else if (way != to) { run?.cancel(); run = android.animation.ValueAnimator.ofFloat(way, to).setDuration(160).apply { addUpdateListener { way = it.animatedValue as Float; invalidate() }; start() } } }
        override fun onDraw(c: android.graphics.Canvas) {
            val h = height.toFloat(); val w = width.toFloat(); val m = h * 0.1f
            p.color = androidx.core.graphics.ColorUtils.blendARGB(if (lit) 0xFFB9B9C0.toInt() else 0xFF3E3E45.toInt(), 0xFF34C759.toInt(), way.coerceIn(0f, 1f)); c.drawRoundRect(0f, 0f, w, h, h / 2, h / 2, p)
            p.color = android.graphics.Color.WHITE; c.drawCircle(w - h / 2 - (w - h) * way, h / 2, h / 2 - m, p)        // it goes to the left, the way the language does
        }
    }
}
