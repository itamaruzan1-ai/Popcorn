package com.ozan.popcorn

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.time.LocalDate
import java.time.temporal.ChronoUnit

/** The red label at the foot of a leading poster: a new season, a new episode, coming soon. Same rules as in the phone remote. */
object Novelty {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val known = HashMap<String, String>()                       // "" for none
    private val waiting = HashMap<String, ArrayList<(String) -> Unit>>()

    /** Answers at once when it is known, else a little later. Main thread only. */
    fun look(t: Title, tell: (String) -> Unit) {
        known[t.key]?.let { return tell(it) }
        waiting[t.key]?.let { it += tell; return }
        waiting[t.key] = arrayListOf(tell)
        scope.launch {
            val d = withContext(Dispatchers.IO) { Tmdb.get("/${t.kind.tmdb}/${t.tmdb}?language=he-IL") }
            val text = d?.let { label(it, t.kind) } ?: ""
            if (d != null) known[t.key] = text
            waiting.remove(t.key)?.forEach { it(text) }
        }
    }

    private fun age(s: String?): Long? = s?.let { runCatching { ChronoUnit.DAYS.between(LocalDate.parse(it), LocalDate.now()) }.getOrNull() }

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
