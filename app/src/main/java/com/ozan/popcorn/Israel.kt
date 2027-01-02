package com.ozan.popcorn

import java.time.LocalDate
import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.min

/** What Israel watches. The movie database is worldwide and doesn't know, so lists of our own and local sites are added. */
object Israel {
    private val marks = Regex("[\"'׳״.,:!?–-]")
    fun key(s: String) = s.replace(marks, "").trim().split(Regex("\\s+")).joinToString(" ")
    private fun names(t: Title) = listOf(key(t.name), key(t.original))
    private val year get() = LocalDate.now().year
    private val ids = mapOf("הבריחה" to 336913, "גולסטאר" to 64064)

    private fun weights(path: org.json.JSONArray?): Map<String, Double> =
        path?.let { a -> (0 until a.length()).associate { key(a.getJSONArray(it).getString(0)) to a.getJSONArray(it).getDouble(1) } } ?: emptyMap()
    private fun press(k: Kind) = weights(Catalog.israel.getJSONObject("press").getJSONArray(k.id))
    private fun ofYear(k: Kind, y: Int) = weights(Catalog.israel.getJSONObject("years").getJSONObject(k.id).optJSONArray("$y"))
    private val places by lazy { Kind.entries.associateWith { k -> Catalog.israel.getJSONObject("known").getJSONArray(k.id).strings().mapIndexed { i, s -> key(s) to i }.reversed().toMap() } }

    /** 6 for the best known, 4 for the last of the list. */
    private fun familiar(t: Title): Double? = places[t.kind]!!.let { l -> names(t).mapNotNull { l[it] }.minOrNull()?.let { 6 - 2.0 * it / l.size } }

    private suspend fun find(name: String, k: Kind, fits: (Title) -> Boolean = { true }): Title? {
        val id = ids[key(name)]
        if (k == Kind.SERIES && id != null) return Tmdb.one(k, id)
        return Tmdb.list("/search/${k.tmdb}?query=${enc(name)}", k).filter { it.israeli && key(name) in names(it) && fits(it) }.maxByOrNull { it.year ?: 0 }
    }

    private suspend fun page(url: String) = Net.text(url, mapOf("User-Agent" to "Mozilla/5.0 (Linux; Android 11) AppleWebKit/537.36 Chrome/126 Safari/537.36", "Accept-Language" to "he,en;q=0.8"), keep = 12)
    private fun plain(h: String) = h.replace(Regex("<[^>]+>"), "\n").replace("&quot;", "\"").replace("&#39;", "'").replace("&amp;", "&").replace("&nbsp;", " ")

    /** The films visitors of seret.co.il looked up most this week. */
    suspend fun buzz(): List<Title> {
        val html = page("https://www.seret.co.il/movies/index.asp?catCase=19") ?: return emptyList()
        val he = LinkedHashMap<String, String>(); val en = LinkedHashMap<String, String>()
        Regex("<a\\b[^>]*s_movies\\.asp\\?MID=(\\d+)[^>]*>(.*?)</a>", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE)).findAll(html).forEach { m ->
            val name = plain(m.groupValues[2]).split("\n").joinToString(" ").trim()
            if (name.length !in 2..79) return@forEach
            if (Regex("\\p{InHebrew}").containsMatchIn(name)) he.putIfAbsent(m.groupValues[1], name) else if (Regex("[A-Za-z]").containsMatchIn(name)) en.putIfAbsent(m.groupValues[1], name)
        }
        return en.keys.filter { it in he }.take(20).pmap { id ->
            suspend fun look(s: String) = Tmdb.list("/search/movie?query=${enc(s)}", Kind.MOVIE).filter { (it.year ?: 0) >= year - 2 }
            look(he[id]!!).firstOrNull { key(he[id]!!) in names(it) } ?: look(en[id]!!).let { l -> l.firstOrNull { it.original.equals(en[id], true) } ?: l.firstOrNull() }
        }.filterNotNull().distinctBy { it.key }
    }

    /** Netflix's own weekly top ten in Israel. */
    suspend fun netflix(k: Kind): List<Title> {
        val html = page("https://www.netflix.com/tudum/top10/israel" + if (k.movies) "" else "/tv") ?: return emptyList()
        val list = Regex("data-uia=\"top10-table-row-title\"[^>]*>(.*?)</td>", RegexOption.DOT_MATCHES_ALL).findAll(html).mapNotNull { m ->
            plain(m.groupValues[1]).split("\n").map { it.trim() }.lastOrNull { it.isNotEmpty() && it.toIntOrNull() == null }
                ?.replace(Regex(":\\s*(Season|Part|Volume|Book) \\d+.*$|:\\s*Limited Series$"), "")
        }.distinct().take(10).toList()
        fun bare(s: String) = s.lowercase().filter(Char::isLetterOrDigit)
        return list.withIndex().toList().pmap { (i, n) ->
            val found = Tmdb.list("/search/${k.tmdb}?query=${enc(n)}", k)
            (found.filter { bare(it.original) == bare(n) }.ifEmpty { found.take(8) }).maxByOrNull { it.popularity }?.copy(place = i + 1)
        }.filterNotNull().distinctBy { it.key }
    }

    private class Pool(val met: List<Title>, val wide: List<Title>, val heat: Map<String, Double>)
    private val pools = HashMap<Kind, Pair<Long, Pool>>()

    private suspend fun pool(k: Kind): Pool {
        pools[k]?.let { if (System.currentTimeMillis() - it.first < 6 * 3600_000) return it.second }
        val queries = listOf(Catalog.israeliKnown, Catalog.israeliHot).flatMap { q -> listOf(1, 2).map { q to it } } +
            if (k.movies) (1..3).map { "with_origin_country=IL&with_original_language=he&with_runtime.gte=65&primary_release_date.gte=${year - 1}-01-01&sort_by=popularity.desc" to it } else emptyList()
        val all = LinkedHashMap<String, Title>()
        queries.pmap { (q, p) -> Tmdb.discover(k, q, p) }.flatten().forEach { all[it.key] = it }
        // The press list is of the end of 2026 and fades by itself.
        val fade = (1 - (LocalDate.now().toEpochDay() - LocalDate.of(2026, 12, 26).toEpochDay()) / 200.0).coerceIn(0.0, 1.0)
        val hot = press(k).mapValues { it.value * fade }
        val have = all.values.flatMap(::names).toSet()
        (hot.keys + places[k]!!.keys).filter { it !in have }.pmap { find(it, k) }.filterNotNull().forEach { all[it.key] = it }
        val list = all.values.filter { 10763 !in it.genres && 10767 !in it.genres }
        val heat = list.associate { t -> t.key to (names(t).mapNotNull { hot[it] }.maxOrNull() ?: 0.0) }
        val sorted = list.sortedByDescending { t ->
            var s = heat[t.key]!! + (familiar(t) ?: 0.0) + 0.5 * ln(1.0 + t.votes) + 0.4 * ln(1 + t.popularity)
            s -= (if (k.movies) 0.12 else 0.08) * min(year - (t.year ?: 1990), 30).coerceAtLeast(0)
            if (heat[t.key]!! < 3 && t.genres.any { it == 10764 || it == 99 || it == 10762 }) s -= 3
            s
        }
        val out = Pool(sorted.filter { familiar(it) != null || heat[it.key]!! >= 3.5 || it.votes >= 40 }, sorted.filter { familiar(it) != null || heat[it.key]!! >= 0.8 || it.votes >= 20 }, heat)
        if (sorted.isNotEmpty()) pools[k] = System.currentTimeMillis() to out
        return out
    }

    /** A shelf with the popsicle beside its name. */
    const val ESKIMO = "eskimo"

    suspend fun titles(k: Kind): List<Title> = pool(k).met

    /** The Israeli page: channels, years, nostalgia. */
    suspend fun rails(k: Kind): List<Rail> = Kept.of("israel2-${k.id}", 20.0) {
        val p = pool(k)
        val out = arrayListOf(Rail("il-top", if (k.movies) "הסרטים שכולם מדברים עליהם" else "הסדרות שכולם מדברים עליהן", p.met.take(20)))
        if (!k.movies) out += channels(p)
        // The lemon popsicles by themselves, from the first to the last; they don't stand on another shelf too.
        val lemon = if (k.movies) Tmdb.get("/collection/167552?language=he-IL")?.optJSONArray("parts")?.objects()?.mapNotNull { Title.of(it, k) }?.filter { "אסקימו" in it.original }?.sortedBy { it.date ?: "9999" } ?: emptyList() else emptyList()
        if (lemon.size >= 4) { out[0] = out[0].copy(items = p.met.filter { "אסקימו לימון" !in it.original }.take(20)); out += Rail("il-eskimo", "אסקימו לימון", lemon, ESKIMO) }
        for (y in year downTo if (k.movies) 2020 else year - 2) {
            val big = ofYear(k, y)
            if (big.isEmpty()) continue
            val found = big.keys.toList().pmap { n -> find(n, k) { if (k.movies) abs((it.year ?: y) - y) <= 1 else (it.year ?: y) <= y } }.filterNotNull().distinctBy { it.key }
                .sortedByDescending { t -> names(t).mapNotNull { big[it] }.maxOrNull() ?: 0.0 }
            if (found.size >= 3) out += Rail("il$y", "${if (k.movies) "הסרטים הפופולריים" else "הסדרות הפופולריות"} של $y", found)
        }
        val old = Catalog.israel.getJSONObject("nostalgia").getJSONArray(k.id).strings().pmap { n -> find(n, k) { (it.year ?: 9999) <= 2008 } }.filterNotNull().distinctBy { it.key }.filter { o -> lemon.none { it.key == o.key } }
        if (old.size >= 4) out += Rail("il-nostalgia", "נוסטלגיה", old)
        val classics = p.met.filter { familiar(it) != null && (it.year ?: year) <= year - 6 && (old + lemon).none { o -> o.key == it.key } }.sortedByDescending { familiar(it) }
        if (classics.size >= 4) out += Rail("il-classics", "קלאסיקות שכולם מכירים", classics.take(20))
        out
    }

    private suspend fun channels(p: Pool): List<Rail> {
        class Net(val name: String, val logo: String?)
        val nets = p.wide.take(110).pmap { t -> t to (Tmdb.get("/tv/${t.tmdb}?language=he-IL")?.optJSONArray("networks")?.objects()?.map { Net(it.optString("name").lowercase(), it.text("logo_path")) } ?: emptyList()) }
        return listOf(Triple("il12", "הכי נצפות בקשת 12", listOf("keshet", "קשת")), Triple("il13", "הכי נצפות ברשת 13", listOf("reshet", "רשת")), Triple("il11", "הכי נצפות בכאן 11", listOf("kan 11", "kan11", "כאן")))
            .mapNotNull { (id, title, words) ->
                val items = nets.filter { (_, n) -> n.any { w -> words.any { w.name.startsWith(it) } } }.map { it.first }
                    .sortedByDescending { (p.heat[it.key] ?: 0.0) + (familiar(it) ?: 0.0) * 0.5 + 0.3 * ln(1.0 + it.votes) }.take(15)
                if (items.size < 4) null else Rail(id, title, items)
            }
    }
}
