package com.ozan.popcorn

import org.json.JSONObject

/** Where the opening of an episode begins and ends, as people have marked it. Two open lists know it; nothing but the number of the episode is sent. */
object Skips {
    enum class Part(val say: String) { INTRO("דלג על ההקדמה"), RECAP("דלג על התקציר"), CREDITS("") }
    class Span(val part: Part, val from: Double, val to: Double)

    suspend fun of(t: Title, e: Episode, imdb: String?, length: Double): List<Span> {
        val first = Net.text("https://api.theintrodb.org/v4/media?tmdb_id=${t.tmdb}&season=${e.season}&episode=${e.number}&duration_ms=${(length * 1000).toLong()}", keep = 48)?.let { read(it, length) } ?: emptyList()
        if (first.any { it.part == Part.INTRO } || imdb?.startsWith("tt") != true) return first
        val second = Net.text("https://api.introdb.app/segments?imdb_id=$imdb&season=${e.season}&episode=${e.number}", keep = 48)?.let { read(it, length) } ?: emptyList()
        return first + second.filter { s -> first.none { it.part == s.part } }
    }

    /** The one answers with lists, the other with one of each; the times are called the same. */
    fun read(body: String, length: Double): List<Span> {
        val j = runCatching { JSONObject(body) }.getOrNull() ?: return emptyList(); val out = ArrayList<Span>()
        for ((key, part) in listOf("intro" to Part.INTRO, "recap" to Part.RECAP, "credits" to Part.CREDITS, "outro" to Part.CREDITS))
            for (o in j.optJSONArray(key)?.objects() ?: listOfNotNull(j.optJSONObject(key))) {
                val from = if (o.isNull("start_ms")) 0.0 else o.optDouble("start_ms") / 1000; val to = if (o.isNull("end_ms")) length else o.optDouble("end_ms") / 1000
                // An opening is short and not at the end. What doesn't look like one is not offered.
                val fits = if (part == Part.CREDITS) from > length * 0.6 && from < length - 5 else to - from in 4.0..300.0 && to < length * 0.6
                if (fits) out += Span(part, from, to)
            }
        return out
    }
}
