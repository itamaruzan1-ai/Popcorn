package com.ozan.popcorn

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.sqrt

/** Learns what you like, on the streamer only, and ranks by it. Same method as in the phone remote. */
object Taste {
    private class Facts(val genres: List<Int>, val keywords: List<Int>, val people: List<Int>, val language: String, val decade: Int)

    private val facts = ConcurrentHashMap<String, Facts>()
    private lateinit var file: File

    fun init(c: Context) {
        file = File(c.cacheDir, "facts.json")
        runCatching {
            val j = JSONObject(file.readText())
            j.keys().forEach { k -> j.getJSONObject(k).let { facts[k] = Facts(it.getJSONArray("g").ints(), it.getJSONArray("k").ints(), it.getJSONArray("p").ints(), it.optString("l"), it.optInt("d")) } }
        }
    }

    /** TMDB has separate genre numbers for series; compare them as movie genres. */
    fun common(ids: List<Int>) = ids.flatMap {
        when (it) { 10759 -> listOf(28, 12); 10765 -> listOf(878, 14); 10768 -> listOf(10752); 10762 -> listOf(10751); else -> listOf(it) }
    }
    fun forSeries(id: Int): Int? = when (id) {
        28, 12 -> 10759; 878, 14 -> 10765; 10752 -> 10768; 53 -> 9648
        27, 10749, 36, 10402, 10770 -> null
        else -> id
    }

    /** Everything that teaches something, strongest and newest first. */
    fun lessons(): List<Pair<Title, Double>> {
        val now = System.currentTimeMillis()
        val out = Store.entries().map { it.title to it.vote!!.weight * (0.6 + 0.4 * exp(-(now - it.date) / 86400000.0 / 180)) }.toMutableList()
        val known = out.mapTo(HashSet()) { it.first.key }
        // Only opened: a hint, too weak to bring recommendations of its own.
        out += Store.recents().filter { it.title.key !in known }.map { it.title to 0.1 }
        return out.sortedByDescending { abs(it.second) }
    }

    /** Not to be offered again: only what you said isn't for you. A title you opened or saw may come back. */
    fun hidden(): Set<String> = Store.entries().filter { it.vote == Vote.disliked }.mapTo(HashSet()) { it.title.key }

    private suspend fun learn(titles: List<Title>) {
        val missing = titles.filter { !facts.containsKey(it.key) }
        if (missing.isEmpty()) return
        missing.pmap { t ->
            val d = Tmdb.get("/${t.kind.tmdb}/${t.tmdb}?append_to_response=keywords,credits") ?: return@pmap
            fun ids(a: JSONArray?) = a?.objects()?.map { it.optInt("id") } ?: emptyList()
            val k = d.optJSONObject("keywords"); val c = d.optJSONObject("credits")
            val directors = c?.optJSONArray("crew")?.objects()?.filter { it.optString("job") == "Director" }?.map { it.optInt("id") } ?: emptyList()
            facts[t.key] = Facts(ids(d.optJSONArray("genres")), ids(k?.optJSONArray("keywords") ?: k?.optJSONArray("results")).take(25),
                ids(d.optJSONArray("created_by")) + directors + ids(c?.optJSONArray("cast")).take(6), d.optString("original_language"), (t.year ?: 0) / 10)
        }
        if (facts.size > 2500) facts.clear()
        runCatching {
            val j = JSONObject()
            facts.forEach { (k, f) -> j.put(k, JSONObject().put("g", JSONArray(f.genres)).put("k", JSONArray(f.keywords)).put("p", JSONArray(f.people)).put("l", f.language).put("d", f.decade)) }
            file.writeText(j.toString())
        }
    }

    class Profile {
        var genres = HashMap<Int, Double>(); var keywords = HashMap<Int, Double>(); var people = HashMap<Int, Double>()
        var languages = HashMap<String, Double>(); var decades = HashMap<Int, Double>()
    }
    private fun <K> HashMap<K, Double>.add(k: K, v: Double) { this[k] = (this[k] ?: 0.0) + v }
    private fun <K> HashMap<K, Double>.scale() { val top = values.maxOfOrNull { abs(it) } ?: 0.0; if (top > 0) for (k in keys.toList()) this[k] = this[k]!! / top }
    fun match(ids: List<Int>, w: Map<Int, Double>) = if (ids.isEmpty()) 0.0 else ids.sumOf { w[it] ?: 0.0 } / sqrt(ids.size.toDouble())

    fun profile(): Profile {
        val p = Profile()
        for ((t, w) in lessons()) {
            val f = facts[t.key] ?: continue
            val g = common(f.genres)
            g.forEach { p.genres.add(it, w / sqrt(max(1, g.size).toDouble())) }
            f.keywords.forEach { p.keywords.add(it, w / sqrt(max(1, f.keywords.size).toDouble())) }
            f.people.forEach { p.people.add(it, w) }
            p.languages.add(f.language, w); p.decades.add(f.decade, w)
        }
        p.genres.scale(); p.keywords.scale(); p.people.scale(); p.languages.scale(); p.decades.scale()
        return p
    }

    /** "People who liked X also liked", lists by your genres and themes, then a closer look at the best 70, mixed so that alike titles don't follow each other. */
    suspend fun rank(kind: Kind): List<Title> {
        val learned = lessons()
        learn(learned.take(60).map { it.first })
        val p = profile()
        val pool = LinkedHashMap<String, Title>(); val links = HashMap<String, Double>(); val why = HashMap<String, Pair<String, Double>>()
        learned.filter { it.second > 0.2 && it.first.kind == kind }.take(14)
            .pmap { (t, w) -> Triple(t, w, Tmdb.list("/${kind.tmdb}/${t.tmdb}/recommendations", kind)) }
            .forEach { (t, w, list) ->
                list.forEachIndexed { i, c ->
                    pool.putIfAbsent(c.key, c)
                    val s = w * (1 - i / 30.0)
                    links.add(c.key, s)
                    if (s > (why[c.key]?.second ?: 0.0)) why[c.key] = t.name to s
                }
            }
        val queries = mutableListOf(if (kind.movies) "with_runtime.gte=60&sort_by=popularity.desc&vote_count.gte=400&vote_average.gte=6.3" else "sort_by=popularity.desc&vote_count.gte=120&vote_average.gte=6.8")
        val top = p.genres.filter { it.value > 0.3 }.entries.sortedByDescending { it.value }.take(2).map { it.key }
        val ids = if (kind.movies) top else top.mapNotNull(::forSeries).distinct()
        if (ids.isNotEmpty()) queries += "with_genres=${ids.joinToString(",")}&sort_by=vote_average.desc&vote_count.gte=${if (kind.movies) 1500 else 500}"
        val themes = p.keywords.filter { it.value > 0.35 }.entries.sortedByDescending { it.value }.take(6).map { it.key }
        if (themes.isNotEmpty()) queries += "with_keywords=${themes.joinToString("|")}&sort_by=popularity.desc&vote_count.gte=${if (kind.movies) 400 else 150}&vote_average.gte=${if (kind.movies) 6.5 else 7.0}"
        (queries.pmap { Tmdb.two(kind, it) } + listOf(Tmdb.list("/trending/${kind.tmdb}/week", kind))).flatten().forEach { pool.putIfAbsent(it.key, it) }

        val skip = hidden(); val strongest = max(0.001, links.values.maxOrNull() ?: 0.0)
        val first = pool.values.filter { it.key !in skip }.map { c ->
            c to 1.5 * sqrt((links[c.key] ?: 0.0) / strongest) + 0.8 * match(common(c.genres), p.genres) + 0.5 * (c.quality - 6.4)
        }.sortedByDescending { it.second }.take(70)
        learn(first.map { it.first })
        val scored = first.map { (c, base) ->
            val f = facts[c.key]
            c.copy(reason = why[c.key]?.let { "כי אהבת את ${it.first}" }) to base + if (f == null) 0.0 else
                1.1 * match(f.keywords, p.keywords) + 0.7 * match(f.people, p.people) + 0.35 * (p.languages[f.language] ?: 0.0) + 0.25 * (p.decades[f.decade] ?: 0.0)
        }.toMutableList()
        val out = ArrayList<Title>()
        while (scored.isNotEmpty() && out.size < 40) {
            val last = out.takeLast(3)
            val best = scored.indices.maxByOrNull { i ->
                val (c, s) = scored[i]
                s - last.sumOf { o -> 0.18 * o.genres.intersect(c.genres.toSet()).size + if (o.reason != null && o.reason == c.reason) 0.3 else 0.0 }
            }!!
            out += scored.removeAt(best).first
        }
        return out
    }
}
