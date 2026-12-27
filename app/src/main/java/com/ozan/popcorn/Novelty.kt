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

/** What is new about a title. `label` stands at the foot of a leading poster, `line` above the name, `mark` is the icon of its service. */
data class News(val label: String = "", val line: String = "", val mark: String? = null)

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
                Tmdb.get("/${t.kind.tmdb}/${t.tmdb}?language=he-IL&append_to_response=watch/providers")?.let { d ->
                    News(label(d, t.kind) ?: "", listOfNotNull(Discovery.rank(t), coming(d, t.kind)).joinToString("  ·  "), Discovery.mark(d, t.kind))
                }
            }
            if (news != null) known[t.key] = news
            waiting.remove(t.key)?.forEach { it(news ?: News()) }
        }
    }

    private fun age(s: String?): Long? = s?.let { runCatching { ChronoUnit.DAYS.between(LocalDate.parse(it), LocalDate.now()) }.getOrNull() }

    /** "פרק חדש ביום רביעי" */
    private fun coming(d: JSONObject, k: Kind): String? {
        if (k.movies) return d.text("release_date")?.takeIf { (age(it) ?: 0) < 0 }?.let { "יוצא ב-${dateText(it)}" }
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
        if (k.movies) return age(d.text("release_date"))?.let { if (it < 0) "בקרוב" else if (it <= 60) "חדש" else null }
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
