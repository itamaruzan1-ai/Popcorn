package com.ozan.popcorn

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.time.LocalDate
import java.time.temporal.ChronoUnit

private val months = listOf("ינואר", "פברואר", "מרץ", "אפריל", "מאי", "יוני", "יולי", "אוגוסט", "ספטמבר", "אוקטובר", "נובמבר", "דצמבר")
private val weekdays = listOf("שני", "שלישי", "רביעי", "חמישי", "שישי", "שבת", "ראשון")

/** "2027-01-06" → "6 בינואר"; another year than this one and the next is written too. */
fun dateText(s: String?): String? = s?.let { runCatching { LocalDate.parse(it) }.getOrNull() }
    ?.let { "${it.dayOfMonth} ב${months[it.monthValue - 1]}" + if (it.year > LocalDate.now().year + 1) " ${it.year}" else "" }

/** "מחר", "בעוד יומיים", up to "בעוד שבוע". Further than that, the date. */
fun soonText(s: String?): String? {
    val day = s?.let { runCatching { LocalDate.parse(it) }.getOrNull() } ?: return null
    return when (val left = day.toEpochDay() - LocalDate.now().toEpochDay()) {
        0L -> "היום"
        1L -> "מחר"
        2L -> "בעוד יומיים"
        in 3L..6L -> "בעוד $left ימים"
        7L -> "בעוד שבוע"
        else -> dateText(s)
    }
}

/** What is new about a title. `label` stands at the foot of a leading poster, `line` above the name. */
data class News(val label: String = "", val line: String = "")

/** Looks a title up once and remembers. Same rules as in the phone remote. */
object Novelty {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val known = HashMap<String, News>()
    private val waiting = HashMap<String, ArrayList<(News) -> Unit>>()

    fun known(t: Title) = known[t.key]

    /** Answers at once when it is known, else a little later. Main thread only. */
    fun look(t: Title, tell: (News) -> Unit) {
        known[t.key]?.let { return tell(it) }
        waiting[t.key]?.let { it += tell; return }
        waiting[t.key] = arrayListOf(tell)
        scope.launch {
            val news = withContext(Dispatchers.IO) {
                Tmdb.get("/${t.kind.tmdb}/${t.tmdb}?language=he-IL&append_to_response=release_dates")?.let { d ->
                    News(label(d, t.kind) ?: "", listOfNotNull(Discovery.rank(t), coming(d, t.kind)).joinToString("  ·  "))
                }
            }
            if (news != null) known[t.key] = news
            waiting.remove(t.key)?.forEach { it(news ?: News()) }
        }
    }

    private fun age(s: String?): Long? = s?.let { runCatching { ChronoUnit.DAYS.between(LocalDate.parse(it), LocalDate.now()) }.getOrNull() }

    /** From TMDB's list of releases: whether it can already be bought or streamed, and if not, from what day.
     *  Here or in America first; other countries only where these say nothing. */
    fun atHome(d: JSONObject): Triple<Boolean, String?, String?> {
        val today = LocalDate.now().toString(); val near = ArrayList<String>(); val far = ArrayList<String>()
        for (c in d.optJSONArray("results")?.objects() ?: emptyList()) {
            val days = c.optJSONArray("release_dates")?.objects()?.filter { it.optInt("type") in 4..5 }?.mapNotNull { it.text("release_date")?.take(10) } ?: emptyList()
            if (c.optString("iso_3166_1") in listOf("IL", "US", "GB")) near += days else far += days
        }
        near.filter { it <= today }.minOrNull()?.let { return Triple(true, null, it) }
        near.minOrNull()?.let { return Triple(false, it, null) }
        far.filter { it <= today }.minOrNull()?.let { return Triple(true, null, it) }
        return Triple(false, far.minOrNull(), null)
    }

    /** "פרק חדש ביום רביעי" */
    private fun coming(d: JSONObject, k: Kind): String? {
        if (k.movies) {
            // What matters is when it can be seen at home, not in the cinemas.
            val (out, next) = atHome(d.optJSONObject("release_dates") ?: return null)
            return if (out) null else soonText(next)?.let { "לצפייה בבית " + if (it == dateText(next)) "מ-$it" else it } ?: if ((age(d.text("release_date")) ?: 999) < 120) "בקרוב לצפייה בבית" else null
        }
        val next = d.optJSONObject("next_episode_to_air") ?: return null
        val date = next.text("air_date") ?: return null
        val left = -(age(date) ?: return null)
        val first = next.optInt("episode_number") == 1
        val what = if (!first) "פרק חדש" else if (next.optInt("season_number") <= 1) "סדרה חדשה" else "עונה ${next.optInt("season_number")}"
        return when {
            left < 0 -> null
            left == 0L -> "$what היום"
            left == 1L -> "$what מחר"
            left < 7 -> "$what ביום ${weekdays[LocalDate.parse(date).dayOfWeek.value - 1]}"
            left < 120 || first -> "$what ב-${dateText(date)}"
            else -> null
        }
    }

    private fun label(d: JSONObject, k: Kind): String? {
        // "New" is what can already be watched well at home, counted from that day. What is still only in the cinemas is "soon", as the line under it says.
        if (k.movies) return age(d.text("release_date"))?.let { a ->
            val (out, _, since) = d.optJSONObject("release_dates")?.let(::atHome) ?: Triple(false, null, null)
            if (!out && a < 120) "בקרוב" else if (out && a < 400 && (age(since) ?: 999) <= 60) "חדש" else null
        }
        val last = d.optJSONArray("seasons")?.objects()?.mapNotNull { s ->
            val n = s.optInt("season_number"); val a = age(s.text("air_date"))
            if (n > 0 && a != null && a >= 0) n to a else null
        }?.maxByOrNull { it.first }
        if (last != null && last.second <= 45) return if (last.first == 1) "סדרה חדשה" else "עונה חדשה"
        return if ((age(d.text("last_air_date")) ?: -1) in 0L..8L) "פרק חדש" else null
    }
}

/** The title's own logo, for the wide cards. */
object Logos {
    private val known = java.util.concurrent.ConcurrentHashMap<String, String>()        // "" for none
    suspend fun of(t: Title): String? {
        known[t.key]?.let { return it.ifEmpty { null } }
        val d = Tmdb.get("/${t.kind.tmdb}/${t.tmdb}/images?include_image_language=he,en") ?: return null
        val path = Nuvio.logo(JSONObject().put("images", d))
        known[t.key] = path ?: ""
        return path
    }
}
