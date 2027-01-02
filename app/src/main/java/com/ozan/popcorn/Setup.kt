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

/** Where a title plays: here, as soon as there are add-ons. */
object Start {
    fun play(a: MainActivity, t: Title, e: Episode?, choose: Boolean = false) {
        if (Addons.usable.isEmpty()) return a.push(SetupScreen(a, t, e))
        PlayerActivity.open(a, Order(t, e, choose = choose))
    }
}

/** The meeting with the phone, the add-ons it sent, and the choices that belong to the TV alone. On the right what there is, on the left what can be chosen in it. */
class SetupScreen(a: MainActivity, private val then: Title? = null, private val episode: Episode? = null) : Screen(a) {
    private enum class Part(val title: String, val icon: Int, val about: String) {
        PHONE("חיבור לאייפון", R.drawable.ic_phone, "התוספים, ההגדרות ומה שראית עוברים לכאן מהאייפון"), HOME("מסך הבית", R.drawable.ic_home, "מה קורה כשמסתובבים בין הסרטים"),
        PLAYER("הגדרות נגן", R.drawable.ic_play, "איך סרט מתנגן ומה קורה בסוף פרק"), SOUND("שמע ושפה", R.drawable.ic_sound, "באיזו שפה הסרט מדבר"),
        WORDS("כתוביות ותרגום", R.drawable.ic_words, "איך הכתוביות נראות ומאיפה הן באות"), SOURCES("איכות ומקורות", R.drawable.ic_film, "איזה קובץ נבחר כשלוחצים על הפעלה"),
        SHOW("אנימציות וצלילים", R.drawable.ic_wait, "מה רואים בזמן שמחפשים מקור"), LIGHT("מצב אווירה", R.drawable.ic_bulb, "האור בחדר הולך אחרי הסרט, ובסוף חוזר למה שהיה"), ABOUT("כללי ואודות", R.drawable.ic_about, "הגרסה, והזיכרון שהאפליקציה תופסת")
    }
    /** One line: what it is, a word about it, and what stands now. */
    private class Line(val title: String, val about: String?, val value: () -> String?, val on: (() -> Boolean)?, val act: () -> Unit)

    private val frame = FrameLayout(a).apply { clipChildren = false }
    override val view: FrameLayout = frame
    private var meeting = false; private var part = if (then != null || Link.phone == null) Part.PHONE else Part.PLAYER
    private val menu = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; clipChildren = false; clipToPadding = false }
    private val pane = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; clipChildren = false; clipToPadding = false; setPadding(dp(16), dp(4), dp(16), dp(54)) }
    private val scroll = android.widget.ScrollView(a).apply { isVerticalScrollBarEnabled = false; isFocusable = false; clipToPadding = false; isVerticalFadingEdgeEnabled = true; setFadingEdgeLength(dp(36)); addView(pane, FrameLayout.LayoutParams(MATCH, WRAP))
        // What is scrolled away ends here, and doesn't run on over the picture above.
        addOnLayoutChangeListener { v, l, t, r, b, _, _, _, _ -> v.clipBounds = android.graphics.Rect(0, 0, r - l, b - t) } }
    /** Above the lines, and it doesn't move with them: the name of the part, and what shows what was chosen. */
    private val head = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(22), dp(40), dp(22), dp(8)) }
    private var show: (() -> Unit)? = null; private var kettle: KettleView? = null
    private var chips: LinearLayout? = null
    private var tabs = emptyMap<Part, View>(); private var lines = emptyList<Pair<View, () -> Unit>>()

    override fun shown(first: Boolean) {
        if (first) meeting = Link.phone == null
        Link.start()
        Link.met = { _, _ ->
            meeting = false; part = Part.PHONE; build()
            if (then != null && Addons.usable.isNotEmpty()) PlayerActivity.open(a, Order(then, episode))
        }
        Link.changed = { if (meeting) build() else if (part == Part.PHONE) fill() }
        if (Ambience.on && Ambience.found.isEmpty()) light()
        build()
    }
    private fun light() { Ambience.news = { if (!meeting && part == Part.LIGHT) fill() }; Ambience.look() }
    override fun back(): Boolean {
        if (meeting && Link.phone != null) { meeting = false; build(); return true }
        if (!meeting && inside()) { tabs[part]?.requestFocus(); return true }
        Link.closeMeeting(); Link.met = null; Link.changed = null; Ambience.news = null; return false
    }
    /** From a line always to the name of its own part, wherever it stands. */
    override fun arrow(key: Int): Boolean {
        if (meeting) return false
        // Beside each other: an arrow goes from one to the next, and only from the first back to the parts.
        chips?.takeIf { it.hasFocus() }?.let { c ->
            val to = c.indexOfChild(c.focusedChild) + if (key == android.view.KeyEvent.KEYCODE_DPAD_LEFT) 1 else -1
            if (to >= 0) { c.getChildAt(to)?.requestFocus(); return true }
        }
        if (key == android.view.KeyEvent.KEYCODE_DPAD_RIGHT && inside()) { tabs[part]?.requestFocus(); return true }
        if (key == android.view.KeyEvent.KEYCODE_DPAD_LEFT && menu.hasFocus()) { lines.firstOrNull()?.first?.requestFocus(); return true }
        return inside() && key == android.view.KeyEvent.KEYCODE_DPAD_LEFT
    }

    private fun inside() = pane.hasFocus() || head.hasFocus()

    private fun build() {
        frame.removeAllViews()
        if (meeting) { kettle = null; frame.addView(Dusk(a), FrameLayout.LayoutParams(MATCH, MATCH)); return meet() }
        Link.closeMeeting()
        menu.removeAllViews(); listOf(menu, head, scroll).forEach { (it.parent as? android.view.ViewGroup)?.removeView(it) }
        menu.setPadding(a.dp(40), a.dp(34), a.dp(12), a.dp(14))
        menu.addView(a.label(28f, CREAM, R.font.rubik_black).apply { text = "הגדרות" }, LinearLayout.LayoutParams(MATCH, WRAP).apply { bottomMargin = a.dp(14); marginStart = a.dp(14) })
        tabs = Part.entries.associateWith { p -> tab(p).also { menu.addView(it, LinearLayout.LayoutParams(MATCH, a.dp(44)).apply { bottomMargin = a.dp(3) }) } }
        frame.addView(Dusk(a), FrameLayout.LayoutParams(MATCH, MATCH))
        frame.addView(LinearLayout(a).apply {
            clipChildren = false; clipToPadding = false
            addView(menu, LinearLayout.LayoutParams(a.dp(288), MATCH))
            addView(View(a).apply { setBackgroundColor(0x1AFFFFFF) }, LinearLayout.LayoutParams(a.dp(1), MATCH).apply { topMargin = a.dp(40); bottomMargin = a.dp(40) })
            addView(LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; clipChildren = false; addView(head, LinearLayout.LayoutParams(MATCH, WRAP)); addView(scroll, LinearLayout.LayoutParams(MATCH, 0, 1f)) }, LinearLayout.LayoutParams(0, MATCH, 1f).apply { marginStart = a.dp(14); marginEnd = a.dp(26) })
        }, FrameLayout.LayoutParams(MATCH, MATCH))
        fill(); tabs[part]?.requestFocus()
    }

    private fun tab(p: Part) = LinearLayout(a).apply {
        gravity = Gravity.CENTER_VERTICAL; isFocusable = true; isClickable = true; setPadding(dp(14), 0, dp(14), 0); contentDescription = p.title
        background = android.graphics.drawable.StateListDrawable().apply { addState(intArrayOf(android.R.attr.state_focused), rounded(CREAM, dp(12).toFloat())); addState(intArrayOf(android.R.attr.state_selected), rounded(0x24FFFFFF, dp(12).toFloat())) }
        val icon = android.widget.ImageView(a).apply { setImageResource(p.icon); setColorFilter(0xFFC9C9CF.toInt()) }; addView(icon, LinearLayout.LayoutParams(dp(21), dp(21)).apply { marginEnd = dp(13) })
        val name = a.label(16f, 0xFFDEDEE2.toInt(), R.font.rubik_medium).apply { text = p.title }; addView(name, LinearLayout.LayoutParams(0, WRAP, 1f))
        setOnFocusChangeListener { v, on ->
            name.setTextColor(if (on) NIGHT else 0xFFDEDEE2.toInt()); icon.setColorFilter(if (on) NIGHT else 0xFFC9C9CF.toInt()); v.animate().scaleX(if (on) 1.04f else 1f).scaleY(if (on) 1.04f else 1f).setDuration(150).start()
            if (on && !writing && part != p) { part = p; fill() }
        }
        setOnClickListener { lines.firstOrNull()?.first?.requestFocus() }
    }

    /** The lines of the part that is chosen. */
    private fun fill() {
        val at = lines.indexOfFirst { it.first.hasFocus() }; writing = true
        tabs.forEach { (p, v) -> v.isSelected = p == part }
        kettle = null; show = null; chips = null; head.removeAllViews(); pane.removeAllViews(); if (at < 0) scroll.scrollTo(0, 0); val made = ArrayList<Pair<View, () -> Unit>>()
        fun text(s: String, size: Float, color: Int = CREAM, font: Int = R.font.rubik_regular, top: Int = 0) = pane.addView(a.label(size, color, font, 4).apply { text = s; setLineSpacing(0f, 1.2f) }, LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = a.dp(top); marginStart = a.dp(6); marginEnd = a.dp(6) })
        fun put(l: Line) { val (v, again) = line(l); pane.addView(v, LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = a.dp(6) }); made += v to again }
        fun flag(title: String, about: String?, key: String, usual: Boolean, also: () -> Unit = {}) = put(Line(title, about, { null }, { Prefs.flag(key, usual) }) { Prefs.put(key, !Prefs.flag(key, usual)); also(); show?.invoke() })
        fun pick(title: String, about: String?, value: () -> String, act: () -> Unit) = put(Line(title, about, value, null) { act(); show?.invoke() })
        fun <T> turn(key: String, now: T, all: List<T>) { Prefs.put(key, all[(all.indexOf(now) + 1) % all.size] as Any) }
        fun stage(v: View, high: Int) = head.addView(FrameLayout(a).apply { roundCorners(dp(16)); setBackgroundColor(0xFF0E0E11.toInt()); addView(v, FrameLayout.LayoutParams(MATCH, MATCH)) }, LinearLayout.LayoutParams(MATCH, a.dp(high)).apply { topMargin = a.dp(12) })
        head.addView(a.label(24f, CREAM, R.font.rubik_bold).apply { text = part.title }, LinearLayout.LayoutParams(MATCH, WRAP)); head.addView(a.label(13.5f, DIM).apply { text = part.about }, LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = a.dp(2) })
        when (part) {
            Part.PHONE -> {
                stage(PairView(a).apply { met = Link.phone != null }, 168)
                head.addView(LinearLayout(a).apply {
                    gravity = Gravity.CENTER
                    addView(View(a).apply { background = rounded(if (Link.phone != null) 0xFF34C759.toInt() else 0xFF6B6B72.toInt(), dp(5).toFloat()) }, LinearLayout.LayoutParams(dp(9), dp(9)).apply { marginEnd = dp(8) })
                    addView(a.label(16f, CREAM, R.font.rubik_medium).apply { text = Link.phone?.let { "${ltr(it)} מחובר" } ?: "עוד לא מחובר" })
                    if (Link.phone != null) addView(a.label(14f, DIM).apply { text = if (Addons.list.isEmpty()) "  ·  אין תוספים" else "  ·  " + Addons.list.joinToString("  ·  ") { ltr(it.name) + if (it.on) "" else " (כבוי)" } })
                }, LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = a.dp(10) })
                pick(if (Link.phone == null) "חיבור לאייפון" else "חיבור מחדש", "מקלידים באייפון קוד שמופיע כאן", { "" }) { meeting = true; build() }
                flag("מוכן גם כשפופקורן סגור", "האייפון מוצא את הטלוויזיה גם כשהאפליקציה לא פתוחה", "stayReady", true) { if (Prefs.ready) LinkService.keep(a) else a.stopService(Intent(a, LinkService::class.java)) }
                if (!Link.mayOpen) pick("אישור פתיחה מהאייפון", "פעם אחת, כדי שסרט מהאייפון ייפתח גם כשפופקורן סגור", { "" }) {
                    runCatching { a.startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${a.packageName}"))) }
                        .recoverCatching { a.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${a.packageName}"))) }
                }
            }
            Part.HOME -> {
                flag("טריילר שמתנגן לבד", "כשנשארים רגע על סרט", "teasers", true)
                flag("קול בטריילר", null, "teaserSound", true)
                flag("בלי אנימה וסדרות מהמזרח הרחוק", "להיטים עולמיים נשארים. אנימה רק בעמוד הז׳אנר שלה, ובחיפוש הכול נמצא", "noFarEast", true)
                pick("סדר הז׳אנרים", "במסך הבית: לחיצה ארוכה על ז׳אנר, ואז ימינה ושמאלה. כאן חוזרים לסדר הרגיל", { if (Prefs.text("genreOrder", "").isEmpty()) "רגיל" else "שלי" }) { Filter.order = Filter.entries.toList() }
                flag("המשך צפייה במסך הראשי של הסטרימר", "שורה של פופקורן מחוץ לאפליקציה", "homeShelf", true) { HomeRow.soon(0) }
            }
            Part.PLAYER -> {
                flag("ניגון אוטומטי של הפרק הבא", null, "autoNext", true)
                flag("כפתור דילוג על הפתיח", null, "skipIntro", true)
                flag("התאמת קצב התמונה לסרט", "המסך מחשיך לרגע בהתחלה", "matchRate", false)
                pick("משך קפיצה", null, { "${Prefs.jump} שניות" }) { turn("jump", Prefs.jump, listOf(5, 10, 15, 30)) }
                pick("סנכרון בטריילרים", "נפרד מהסרטים, כי הנגן של YouTube עובד אחרת", { Prefs.number("voiceClip", Voice.SAME).let { if (it == Voice.SAME) "כמו בסרטים" else if (it == 0) "בלי תיקון" else "$it אלפיות" } }) { turn("voiceClip", Prefs.number("voiceClip", Voice.SAME), listOf(Voice.SAME, 0, 100, 150, 200, 250, 300, 350, 400, 500, 600)) }
                flag("סנכרון דרך החומרה", "ניסיוני, בשיטה של נטפליקס. כשזה עובד לא צריך תיקון, והמספר למטה לא משפיע", "tunnel", false) { Voice.refused = false }
                pick("סנכרון קול ותמונה", null, { Voice.said(Voice.of(false)) }) { a.push(SyncScreen(a)) }
            }
            Part.SOUND -> flag("תמיד בשמע המקורי", "לא לבחור לבד קובץ בשפה אחרת. דיבוב לעברית בוחרים בנגן, תחת שמע", "originalSound", true)
            Part.WORDS -> {
                val sample = WordsView(a); val picture = android.widget.ImageView(a).apply { scaleType = android.widget.ImageView.ScaleType.CENTER_CROP; background = android.graphics.drawable.GradientDrawable(android.graphics.drawable.GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(0xFF1B2440.toInt(), 0xFF6A3A52.toInt(), 0xFFC7683F.toInt())) }
                (Store.recents().firstOrNull { it.title.backdrop != null }?.title?.backdrop ?: Kept.get("home-movie")?.second?.firstNotNullOfOrNull { r -> r.items.firstOrNull { it.backdrop != null }?.backdrop })?.let { picture.show(Tmdb.image(it, "w780")) }
                stage(FrameLayout(a).apply {
                    addView(picture, FrameLayout.LayoutParams(MATCH, MATCH)); addView(View(a).apply { background = android.graphics.drawable.GradientDrawable(android.graphics.drawable.GradientDrawable.Orientation.BOTTOM_TOP, intArrayOf(0x99000000.toInt(), 0x00000000)) }, FrameLayout.LayoutParams(MATCH, dp(90), Gravity.BOTTOM))
                    addView(sample, FrameLayout.LayoutParams(MATCH, WRAP, Gravity.BOTTOM).apply { bottomMargin = dp(12) })
                }, 172)
                show = { sample.face(); sample.text = "לא חשבתי שנגיע עד לכאן."; sample.textSize = 25f * Prefs.size / 100; sample.visibility = if (Prefs.language.isEmpty()) View.INVISIBLE else View.VISIBLE }; show?.invoke()
                val all = ArrayList<TextView>(); fun mark() = all.forEachIndexed { i, v -> v.isSelected = i == Prefs.look }
                chips = LinearLayout(a).apply {
                    clipChildren = false; isBaselineAligned = false
                    Prefs.looks.forEachIndexed { i, n -> addView(a.pill(n) { Prefs.wear(i); mark(); show?.invoke(); made.forEach { it.second() } }.also { all += it; made += it to {} }, LinearLayout.LayoutParams(0, dp(38), 1f).apply { if (i > 0) marginStart = dp(8) }) }
                }; mark()
                pane.addView(chips, LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = a.dp(6); bottomMargin = a.dp(4) })
                fun own(name: String, value: () -> String, act: () -> Unit) = pick(name, null, value) { act(); Prefs.keepOwn(); mark() }
                own("גודל", { "${Prefs.size}%" }) { Prefs.put("wordsSize", if (Prefs.size >= 160) 80 else Prefs.size + 10) }
                own("גופן", { Prefs.faceName }) { Prefs.put("wordsLook", Prefs.nextFace) }
                own("צבע", { Prefs.tone.first }) { Prefs.put("wordsTone", (Prefs.number("wordsTone", 0) + 1) % 4) }
                own("קו מתאר", { when { Prefs.edge == 0 -> "בלי"; Prefs.edge < 60 -> "דק"; Prefs.edge < 110 -> "רגיל"; else -> "עבה" } }) { Prefs.put("wordsEdge", when { Prefs.edge == 0 -> 45; Prefs.edge < 60 -> 70; Prefs.edge < 110 -> 130; else -> 0 }) }
                pick("שפה", null, { when (Prefs.language) { "he" -> "עברית"; "en" -> "אנגלית"; "" -> "בלי כתוביות"; else -> ltr(Prefs.language) } }) { turn("subtitleLanguage", Prefs.language, listOf("he", "en", "")) }
                flag("סנכרון אוטומטי", "מזיז את הכתוביות לפי הקול בסרט", "autoSync", true)
                flag("תרגום אוטומטי כשאין עברית", null, "autoTranslate", false)
            }
            Part.SOURCES -> {
                pick("איכות מרבית", "קובץ חד יותר לא ייבחר לבד", { if (Prefs.most >= 2160) "4K" else "${Prefs.most}p" }) { turn("mostLines", Prefs.most, listOf(2160, 1080, 720)) }
                flag("בחירת מקור חכמה", "מחכה רגע לתוסף הטוב יותר, במקום לקחת את הראשון שענה", "smartSources", true)
                flag("עדיפות לגרסת IMAX", "כשיש אחת באותה איכות", "preferImax", true)
                text(if (Addons.list.isEmpty()) "אין תוספים. הם מגיעים מהאייפון." else "תוספים: " + Addons.list.joinToString(" · ") { ltr(it.name) + if (it.on) "" else " (כבוי)" } + ". מוסיפים ומכבים אותם באייפון.", 13.5f, DIM, top = 12)
            }
            Part.SHOW -> {
                val box = FrameLayout(a); stage(box, 190); val hands = android.os.Handler(android.os.Looper.getMainLooper())
                fun run(aloud: Boolean) {
                    hands.removeCallbacksAndMessages(null); val k = kettle ?: KettleView(a).also { kettle = it; box.addView(it, 0, FrameLayout.LayoutParams(MATCH, a.dp(330), Gravity.TOP).apply { topMargin = -a.dp(36) }) }
                    k.aloud = aloud; k.again(); k.boil(true)
                    if (aloud) { hands.postDelayed({ if (k.isAttachedToWindow) k.open() }, 5200); hands.postDelayed({ if (k.isAttachedToWindow) run(false) }, 6900) }
                }
                show = { run(false) }; run(false)
                // To see it to its end, and to hear it.
                val whole = a.pill("צפייה חוזרת", R.drawable.ic_play) { run(true) }
                box.addView(whole, FrameLayout.LayoutParams(WRAP, a.dp(38), Gravity.BOTTOM or Gravity.END).apply { setMargins(a.dp(12), a.dp(12), a.dp(12), a.dp(12)) }); made += whole to {}
                pick("האנימציה", null, { if (Bag.chosen) "שקית במיקרוגל" else "סיר" }) { Prefs.put("popcornShow", if (Bag.chosen) "pot" else "bag") }
                flag("צלילי פצפוץ", null, "popSound", true)
            }
            Part.LIGHT -> {
                val room = RoomView(a); stage(room, 196); room.films(scope, listOf("home-movie", "home-tv", "home-series").mapNotNull { Kept.get(it)?.second }.flatten().flatMap { r -> r.items.take(6) }.mapNotNull { it.backdrop }.distinct()); show = { room.on = Ambience.on; room.scene = Ambience.scene; room.soft = Prefs.flag("moodSoft", false); room.ring = Ambience.ring }; show?.invoke()
                flag("מצב אווירה", if (!Ambience.on) null else Ambience.found.ifEmpty { "מחפש את האורות ברשת…" }, "moodLight", false) { if (Ambience.on) light() else Ambience.leaves(); again = true }
                if (Ambience.on) {
                    pick("האור", "ענבר חם וקבוע, או צבע שמתחלף עם הסרט. כשאין לסרט גרסה קלה, נשאר ענבר", { if (Ambience.scene) "לפי הסצנה" else "ענבר חם" }) { Prefs.put("moodKind", if (Ambience.scene) "film" else "scene") }
                    flag("סנכרון הצבע העליון של התקרה", "כבוי: רק לד הטלוויזיה משנה צבע", "moodRing", false) { Ambience.ringChanged() }
                    pick("עוצמה", null, { if (Prefs.flag("moodSoft", false)) "עדינה" else "רגילה" }) { Prefs.put("moodSoft", !Prefs.flag("moodSoft", false)) }
                    flag("האור נושם עם הפופקורן", "בזמן שמחפשים מקור: אור חם שמתחזק, והבזק קטן כשהסרט מתחיל", "moodCook", true)
                    pick("לנסות בחדר עכשיו", "האור משתנה לכמה שניות וחוזר", { "" }) { Ambience.test() }
                }
            }
            Part.ABOUT -> {
                put(Line("גרסה", null, { ltr(BuildConfig.VERSION_NAME) }, null) {})
                pick("ניקוי תמונות שמורות", "מפנה מקום. התמונות יורדות שוב כשצריך אותן", { "${(a.cacheDir.walkBottomUp().filter { it.isFile }.sumOf { it.length() } / 1_000_000)}MB" }) { coil.Coil.imageLoader(a).let { it.memoryCache?.clear(); @OptIn(coil.annotation.ExperimentalCoilApi::class) it.diskCache?.clear() } }
            }
        }
        lines = made
        if (at >= 0) (lines.getOrNull(at) ?: lines.lastOrNull())?.first?.requestFocus()
        writing = false
        if (at < 0) listOf(head, scroll).forEach { it.alpha = 0f; it.translationX = -a.dp(14).toFloat(); it.animate().alpha(1f).translationX(0f).setDuration(200).start() }
    }
    /** What was pressed changes which lines there are. */
    private var again = false
    /** The lines are written anew: a focus that falls on a part meanwhile isn't a choice of it. */
    private var writing = false

    private fun line(l: Line): Pair<View, () -> Unit> {
        val title = a.label(16.5f, CREAM, R.font.rubik_medium, 2).apply { text = l.title }; val about = l.about?.let { a.label(13f, DIM, lines = 2).apply { text = it } }
        val value = a.label(15f, CORN, R.font.rubik_medium); val switch = l.on?.let { Switch(a) }; val arrow = if (l.on == null && l.value().isNullOrEmpty()) android.widget.ImageView(a).apply { setImageResource(R.drawable.ic_back); setColorFilter(DIM); rotation = 180f } else null
        fun again() { value.text = l.value() ?: ""; l.on?.let { switch?.on = it() } }
        val v = LinearLayout(a).apply {
            gravity = Gravity.CENTER_VERTICAL; isFocusable = true; isClickable = true; minimumHeight = dp(46); setPadding(dp(18), dp(6), dp(18), dp(6)); contentDescription = l.title
            background = android.graphics.drawable.StateListDrawable().apply { addState(intArrayOf(android.R.attr.state_focused), rounded(CREAM, dp(14).toFloat())); addState(intArrayOf(), rounded(0x17FFFFFF, dp(14).toFloat())) }
            addView(LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; addView(title); about?.let { addView(it, LinearLayout.LayoutParams(WRAP, WRAP).apply { topMargin = dp(2) }) } }, LinearLayout.LayoutParams(0, WRAP, 1f))
            switch?.let { addView(it, LinearLayout.LayoutParams(dp(46), dp(27)).apply { marginStart = dp(14) }) } ?: arrow?.let { addView(it, LinearLayout.LayoutParams(dp(18), dp(18)).apply { marginStart = dp(14) }) } ?: addView(value, LinearLayout.LayoutParams(WRAP, WRAP).apply { marginStart = dp(14) })
            setOnFocusChangeListener { v, on ->
                v.animate().scaleX(if (on) 1.025f else 1f).scaleY(if (on) 1.025f else 1f).setDuration(150).start()
                title.setTextColor(if (on) NIGHT else CREAM); about?.setTextColor(if (on) 0xFF55555C.toInt() else DIM); value.setTextColor(if (on) NIGHT else CORN); arrow?.setColorFilter(if (on) NIGHT else DIM); switch?.lit = on
            }
            setOnClickListener { l.act(); again(); if (this@SetupScreen.again) { this@SetupScreen.again = false; fill() } }
        }
        again(); return v to ::again
    }

    /** The code that is typed on the phone. */
    private fun meet() {
        val code = Link.code ?: Link.openMeeting(); val body = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL; clipChildren = false; clipToPadding = false }
        fun text(s: String, size: Float, color: Int, font: Int, top: Int) = body.addView(a.label(size, color, font, 3).apply { text = s; gravity = Gravity.CENTER; textAlignment = View.TEXT_ALIGNMENT_CENTER; setLineSpacing(0f, 1.25f) }, LinearLayout.LayoutParams(a.dp(640), WRAP).apply { topMargin = a.dp(top) })
        body.addView(android.widget.ImageView(a).apply { background = rounded(0x24FFFFFF, dp(18).toFloat()); setImageResource(R.drawable.ic_phone); setPadding(dp(14), dp(14), dp(14), dp(14)) }, LinearLayout.LayoutParams(a.dp(64), a.dp(64)))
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

    /** In the gold of the corn when it is on. Green is kept for a connection that is well. */
    class Switch(c: Context) : View(c) {
        private val p = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG); private var way = -1f; private var run: android.animation.ValueAnimator? = null
        var lit = false; set(v) { field = v; invalidate() }
        var on = false; set(v) { field = v; val to = if (v) 1f else 0f; if (way < 0) { way = to; invalidate() } else if (way != to) { run?.cancel(); run = android.animation.ValueAnimator.ofFloat(way, to).setDuration(160).apply { addUpdateListener { way = it.animatedValue as Float; invalidate() }; start() } } }
        override fun onDraw(c: android.graphics.Canvas) {
            val h = height.toFloat(); val w = width.toFloat(); val m = h * 0.1f
            p.color = androidx.core.graphics.ColorUtils.blendARGB(if (lit) 0xFFB9B9C0.toInt() else 0xFF3E3E45.toInt(), CORN, way.coerceIn(0f, 1f)); c.drawRoundRect(0f, 0f, w, h, h / 2, h / 2, p)
            p.color = android.graphics.Color.WHITE; c.drawCircle(w - h / 2 - (w - h) * way, h / 2, h / 2 - m, p)        // it goes to the left, the way the language does
        }
    }
}
