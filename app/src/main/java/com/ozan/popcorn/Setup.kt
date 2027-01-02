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

/** The meeting with the phone, the add-ons it sent, and the few choices that belong to the TV alone. */
class SetupScreen(a: MainActivity, private val then: Title? = null, private val episode: Episode? = null) : Screen(a) {
    private val body = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_VERTICAL; clipChildren = false; clipToPadding = false; setPadding(dp(48), dp(24), dp(48), dp(24)) }
    override val view = FrameLayout(a).apply { addView(android.widget.ScrollView(a).apply { isFillViewport = true; isVerticalScrollBarEnabled = false; isFocusable = false; clipChildren = false; addView(body, FrameLayout.LayoutParams(MATCH, WRAP)) }, FrameLayout.LayoutParams(MATCH, MATCH)) }
    private var meeting = false

    override fun shown(first: Boolean) {
        if (first) meeting = Link.phone == null
        Link.start()
        Link.met = { phone, n ->
            meeting = false; build()
            Toast.makeText(a, "מחובר ל-$phone · $n תוספים", Toast.LENGTH_LONG).show()
            if (then != null && Addons.usable.isNotEmpty()) PlayerActivity.open(a, Order(then, episode))
        }
        Link.changed = { build() }
        if (Ambience.on && Ambience.found.isEmpty()) { Ambience.news = ::quietly; Ambience.look() }
        build()
    }
    override fun back(): Boolean { if (meeting && Link.phone != null) { meeting = false; build(); return true }; Link.closeMeeting(); Link.met = null; Link.changed = null; Ambience.news = null; return false }

    private fun text(s: String, size: Float, color: Int = CREAM, font: Int = R.font.rubik_regular, top: Int = 0) =
        body.addView(a.label(size, color, font, 4).apply { text = s; setLineSpacing(0f, 1.2f) }, LinearLayout.LayoutParams(a.dp(760), WRAP).apply { topMargin = a.dp(top) })
    private fun keys(vararg l: TextView) = body.addView(LinearLayout(a).apply { clipChildren = false; l.forEach { addView(it, LinearLayout.LayoutParams(WRAP, dp(40)).apply { marginEnd = dp(10) }) } }, LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = a.dp(12) })
    private fun choice(name: String, key: String, usual: Boolean, also: () -> Unit = {}) = a.pill("$name: ${if (Prefs.flag(key, usual)) "כן" else "לא"}") { Prefs.put(key, !Prefs.flag(key, usual)); also(); build(name) }

    /** Written anew, and whoever stands on a key goes on standing there. */
    private fun quietly() = build((body.findFocus() as? TextView)?.text?.toString()?.substringBefore(':'))
    private fun build(focus: String? = null) {
        body.removeAllViews()
        if (meeting) {
            val code = Link.code ?: Link.openMeeting()
            text("חיבור לאייפון", 32f, CREAM, R.font.rubik_black)
            text("באייפון, באותה רשת Wi-Fi: פופקורן ← הגדרות ← המכשירים שלי, ומקלידים את הקוד:", 17f, DIM, top = 8)
            body.addView(a.label(64f, CORN, R.font.rubik_black).apply { text = ltr(code.take(3) + " " + code.drop(3)); letterSpacing = 0.08f }, LinearLayout.LayoutParams(WRAP, WRAP).apply { topMargin = a.dp(10) })
            text("התוספים וההגדרות עוברים לכאן לבד, ומאז אפשר להעביר סרט מהאייפון לטלוויזיה באמצע.", 15f, DIM, top = 8)
            if (then != null) keys(a.pill("בינתיים ב-Nuvio", R.drawable.ic_out) { Nuvio.open(a, then, episode) }) else keys(a.pill("חזרה") { a.onBackPressed() })
        } else {
            Link.closeMeeting()
            text("הגדרות", 32f, CREAM, R.font.rubik_black)
            text(Link.phone?.let { "מחובר ל-${ltr(it)}" } ?: "עוד לא מחובר לאייפון", 17f, CORN, R.font.rubik_medium, 6)
            text(if (Addons.list.isEmpty()) "אין תוספים" else "תוספים: " + Addons.list.joinToString(" · ") { ltr(it.name) + if (it.on) "" else " (כבוי)" }, 15f, DIM, top = 4)
            keys(a.pill(if (Link.phone == null) "חיבור לאייפון" else "חיבור מחדש", R.drawable.ic_phone) { meeting = true; build() },
                choice("מוכן גם כשהאפליקציה סגורה", "stayReady", true) { if (Prefs.ready) LinkService.keep(a) else a.stopService(Intent(a, LinkService::class.java)) })
            if (!Link.mayOpen) {
                text("כדי שהאייפון יוכל לפתוח סרט גם כשפופקורן סגור, צריך לאשר לו פעם אחת להופיע מעל אפליקציות אחרות.", 14f, DIM, top = 14)
                keys(a.pill("לאשר") { runCatching { a.startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${a.packageName}"))) }
                    .recoverCatching { a.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${a.packageName}"))) } })
            }
            text("הבית", 18f, CREAM, R.font.rubik_bold, 18)
            keys(choice("טריילר לבד בתוך התמונה", "teasers", true), choice("עם קול", "teaserSound", true))
            text("הנגן", 18f, CREAM, R.font.rubik_bold, 18)
            keys(choice("פרק הבא לבד", "autoNext", true), choice("דלג על ההקדמה", "skipIntro", true), choice("תמיד בשמע המקורי", "originalSound", true), choice("סנכרון כתוביות", "autoSync", true))
            keys(a.pill("גודל כתוביות: ${Prefs.size}%", R.drawable.ic_words) { Prefs.put("wordsSize", if (Prefs.size >= 160) 80 else Prefs.size + 10); build("גודל כתוביות") },
                a.pill("גופן כתוביות: ${Prefs.faceName}") { Prefs.put("wordsLook", Prefs.nextFace); build("גופן כתוביות") }, choice("לתרגם לבד כשאין עברית", "autoTranslate", false))
            body.addView(WordsView(a).apply { text = "ככה ייראו הכתוביות בסרט"; textSize = 25f * Prefs.size / 100 }, LinearLayout.LayoutParams(WRAP, WRAP).apply { topMargin = a.dp(8) })
            keys(a.pill("אנימציית הפופקורן: ${if (Bag.chosen) "מיקרוגל" else "סיר"}") { Prefs.put("popcornShow", if (Bag.chosen) "pot" else "bag"); build("אנימציית הפופקורן") }, choice("צלילי פצפוץ", "popSound", true))
            text("מצב אווירה", 18f, CREAM, R.font.rubik_bold, 18)
            text("האור בחדר הולך אחרי הסרט, ובסוף חוזר למה שהיה.", 14f, DIM, top = 2)
            keys(choice("מצב אווירה", "moodLight", false) { if (Ambience.on) { Ambience.news = ::quietly; Ambience.look() } else Ambience.leaves() }, *(if (!Ambience.on) emptyArray() else arrayOf(
                a.pill("האור: ${if (Ambience.scene) "לפי הסצנה" else "סרט, קבוע"}") { Prefs.put("moodKind", if (Ambience.scene) "film" else "scene"); Prefs.put("moodHeavy", false); build("האור") },
                a.pill("עוצמה: ${if (Prefs.flag("moodSoft", false)) "עדינה" else "רגילה"}") { Prefs.put("moodSoft", !Prefs.flag("moodSoft", false)); build("עוצמה") },
                a.pill("לנסות עכשיו") { Ambience.test(); Toast.makeText(a, "האור משתנה לכמה שניות וחוזר", Toast.LENGTH_SHORT).show() })))
            if (Ambience.on) text(Ambience.found.ifEmpty { "מחפש את האורות ברשת…" } + if (Prefs.flag("moodHeavy", false)) ". לפי הסצנה הכביד על הסטרימר, ולכן האור קבוע" else "", 14f, DIM, top = 6)
            keys(a.pill("סנכרון קול ותמונה", R.drawable.ic_sound) { a.push(SyncScreen(a)) }, choice("המשך צפייה במסך הבית", "homeShelf", true) { HomeRow.soon(0) }, choice("התאמת קצב התמונה לסרט", "matchRate", false), choice("תעדוף מקורות חכם", "smartSources", true))
        }
        text("פופקורן · גרסה ${ltr(BuildConfig.VERSION_NAME)}", 13f, DIM, top = 16)
        val all = ArrayList<View>(); fun walk(v: View) { if (v.isFocusable) all += v else if (v is android.view.ViewGroup) for (i in 0 until v.childCount) walk(v.getChildAt(i)) }
        walk(body); (all.firstOrNull { focus != null && (it as? TextView)?.text?.startsWith(focus) == true } ?: all.firstOrNull())?.requestFocus()
    }
}
