package com.ozan.popcorn

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.ConcurrentHashMap

enum class Vote(val weight: Double) { liked(1.0), want(0.45), disliked(-1.0) }

/** What you told the app. Every change carries its time, removals too, so that syncing with the phone will only have to compare. */
object Store {
    class Entry(val title: Title, val vote: Vote?, val date: Long)
    data class Recent(val title: Title, val date: Long, val season: Int, val episode: Int)

    private lateinit var file: File
    private val votes = LinkedHashMap<String, Entry>()
    private val recent = LinkedHashMap<String, Recent>()
    /** What you marked as seen: a movie has the part "m", a series "2:5". Unmarking keeps the time, with a minus. */
    private class Seen(val title: Title, val parts: HashMap<String, Long>)
    private val seen = LinkedHashMap<String, Seen>()
    /** Where a film or an episode stopped in the player here, or on the phone. */
    class Spot(val at: Double, val length: Double, val date: Long) { val share get() = if (length > 0) (at / length).coerceIn(0.0, 1.0) else 0.0 }
    private class Watched(val title: Title, val parts: HashMap<String, Spot>)
    private val watched = LinkedHashMap<String, Watched>()
    const val ENOUGH = 0.9
    @Volatile var stamp = 0; private set

    fun init(c: Context) {
        file = File(c.filesDir, "store.json")
        val j = runCatching { JSONObject(file.readText()) }.getOrNull() ?: return
        j.optJSONArray("votes")?.objects()?.forEach { o ->
            val t = Title.saved(o.getJSONObject("t"))
            votes[t.key] = Entry(t, Vote.entries.firstOrNull { it.name == o.optString("v") }, o.optLong("d"))
        }
        j.optJSONArray("seen")?.objects()?.forEach { o ->
            val t = Title.saved(o.getJSONObject("t")); val p = o.getJSONObject("p")
            seen[t.key] = Seen(t, HashMap<String, Long>().apply { p.keys().forEach { put(it, p.optLong(it)) } })
        }
        j.optJSONArray("spots")?.objects()?.forEach { o -> spot(o)?.let { (t, part, s) -> watched.getOrPut(t.key) { Watched(t, HashMap()) }.parts[part] = s } }
        j.optJSONArray("recent")?.objects()?.forEach { o ->
            val t = Title.saved(o.getJSONObject("t"))
            recent[t.key] = Recent(t, o.optLong("d"), o.optInt("s"), o.optInt("e"))
        }
    }

    private fun spot(o: JSONObject): Triple<Title, String, Spot>? {
        val t = Title.saved(o.optJSONObject("t") ?: return null); val length = o.optDouble("l", 0.0); val at = o.optDouble("at", -1.0)
        if (t.tmdb == 0 || length < 60 || at < 0) return null
        return Triple(t, if (o.optInt("e") > 0) "${o.optInt("s")}:${o.optInt("e")}" else "m", Spot(at, length, o.optLong("d")))
    }
    private fun json(t: Title, part: String, s: Spot): JSONObject {
        val p = part.split(":").mapNotNull { it.toIntOrNull() }
        return JSONObject().put("t", t.json()).put("s", p.getOrElse(0) { 0 }).put("e", p.getOrElse(1) { 0 }).put("at", s.at).put("l", s.length).put("d", s.date)
    }
    /** Where to go on from. Not from the first moments, and not from the closing titles. */
    @Synchronized fun spot(t: Title, e: Episode?): Double = watched[t.key]?.parts?.get(part(e))?.takeIf { it.at > 20 && it.share < ENOUGH }?.let { maxOf(0.0, it.at - 4) } ?: 0.0
    /** Where every title was last left. Season 0: a film. */
    class Place(val title: Title, val season: Int, val episode: Int, val spot: Spot)
    @Synchronized fun places(): List<Place> = watched.values.mapNotNull { w ->
        val (k, s) = w.parts.maxByOrNull { it.value.date } ?: return@mapNotNull null
        // Marked by hand as seen since then: nothing to go on with. An episode that was finished leads to the next one.
        if (k == "m" && (seen[w.title.key]?.parts?.get(k) ?: 0) > s.date) return@mapNotNull null
        val p = k.split(":").mapNotNull { it.toIntOrNull() }
        Place(w.title, p.getOrElse(0) { 0 }, p.getOrElse(1) { 0 }, s)
    }.sortedByDescending { it.spot.date }
    @Synchronized fun reached(t: Title, season: Int, episode: Int): Spot? = watched[t.key]?.parts?.get(if (episode > 0) "$season:$episode" else "m")
    /** `keep`: also on the disk; not every few seconds. */
    @Synchronized fun put(t: Title, e: Episode?, at: Double, length: Double, keep: Boolean) {
        if (length < 60 || at < 0) return
        val s = Spot(at, length, System.currentTimeMillis()); val k = part(e)
        watched.getOrPut(t.key) { Watched(t.copy(place = null, reason = null), HashMap()) }.parts[k] = s
        val done = s.share >= ENOUGH && (seen[t.key]?.parts?.get(k) ?: 0) <= 0
        if (done) seen.getOrPut(t.key) { Seen(t.copy(place = null, reason = null), HashMap()) }.parts[k] = s.date
        if (keep || done) save()
    }
    /** What changed since then, for the phone. */
    @Synchronized fun since(date: Long): List<JSONObject> = watched.values.flatMap { w -> w.parts.filter { it.value.date > date }.map { it.value.date to json(w.title, it.key, it.value) } }.sortedByDescending { it.first }.take(300).map { it.second }
    /** From the phone. The later one counts. */
    @Synchronized fun merge(l: List<JSONObject>) {
        var any = false; val now = System.currentTimeMillis()
        for (o in l) {
            val (t, k, s) = spot(o) ?: continue
            val w = watched.getOrPut(t.key) { Watched(t, HashMap()) }
            if ((w.parts[k]?.date ?: 0) >= s.date || s.date > now + 86_400_000) continue
            w.parts[k] = s; any = true
            if (s.share >= ENOUGH && (seen[t.key]?.parts?.get(k) ?: 0) == 0L) seen.getOrPut(t.key) { Seen(t, HashMap()) }.parts[k] = s.date
            val p = k.split(":").mapNotNull { it.toIntOrNull() }
            if ((recent[t.key]?.date ?: 0) < s.date) recent[t.key] = Recent(t, s.date, p.getOrElse(0) { 0 }, p.getOrElse(1) { 0 })
        }
        if (any) { save(); HomeRow.soon(3000) }
    }

    private fun part(e: Episode?) = if (e == null) "m" else "${e.season}:${e.number}"
    @Synchronized fun isSeen(t: Title, e: Episode? = null) = (seen[t.key]?.parts?.get(part(e)) ?: 0) > 0
    @Synchronized fun markSeen(t: Title, list: List<Episode?>, on: Boolean) {
        val s = seen.getOrPut(t.key) { Seen(t.copy(place = null, reason = null), HashMap()) }
        val now = System.currentTimeMillis()
        list.forEach { s.parts[part(it)] = if (on) now else -now }
        save(); HomeRow.soon()
    }
    /** Season and number of the furthest episode you saw. */
    @Synchronized fun furthest(t: Title): Pair<Int, Int>? = seen[t.key]?.parts?.filter { it.value > 0 }?.keys
        ?.mapNotNull { k -> k.split(":").mapNotNull { it.toIntOrNull() }.takeIf { it.size == 2 }?.let { it[0] to it[1] } }
        ?.maxWithOrNull(compareBy({ it.first }, { it.second }))
    @Synchronized fun allSeen(): List<Title> = seen.values.filter { s -> s.parts.values.any { it > 0 } }.sortedByDescending { it.parts.values.max() }.map { it.title }

    @Synchronized fun entries(): List<Entry> = votes.values.filter { it.vote != null }
    @Synchronized fun vote(t: Title): Vote? = votes[t.key]?.vote
    @Synchronized fun recents(): List<Recent> = recent.values.sortedByDescending { it.date }
    @Synchronized fun last(t: Title): Recent? = recent[t.key]?.takeIf { it.season > 0 }
    fun wanted(): List<Title> = entries().filter { it.vote == Vote.want }.sortedByDescending { it.date }.map { it.title }

    @Synchronized fun set(vote: Vote?, t: Title) {
        votes[t.key] = Entry(t.copy(place = null, reason = null), vote, System.currentTimeMillis())
        stamp++
        save()
    }

    @Synchronized fun opened(t: Title, e: Episode?) {
        val before = recent[t.key]
        recent[t.key] = Recent(t.copy(place = null, reason = null), System.currentTimeMillis(), e?.season ?: before?.season ?: 0, e?.number ?: before?.episode ?: 0)
        if (recent.size > 80) recents().drop(80).forEach { recent.remove(it.title.key) }
        save()
    }

    private fun save() {
        val j = JSONObject()
            .put("votes", JSONArray(votes.values.map { JSONObject().put("t", it.title.json()).put("v", it.vote?.name ?: "").put("d", it.date) }))
            .put("recent", JSONArray(recent.values.map { JSONObject().put("t", it.title.json()).put("d", it.date).put("s", it.season).put("e", it.episode) }))
            .put("seen", JSONArray(seen.values.map { s -> JSONObject().put("t", s.title.json()).put("p", JSONObject().apply { s.parts.forEach { (k, v) -> put(k, v) } }) }))
            .put("spots", JSONArray(watched.values.flatMap { w -> w.parts.map { json(w.title, it.key, it.value) } }.sortedByDescending { it.optLong("d") }.take(600)))
        val part = File(file.path + ".part")
        runCatching { part.writeText(j.toString()); part.renameTo(file) }
    }
}

/** Lists that were already worked out, on disk: the next start shows them at once. */
object Kept {
    private lateinit var dir: File
    private val memory = ConcurrentHashMap<String, Pair<Long, List<Rail>>>()
    fun init(c: Context) { dir = File(c.cacheDir, "rails").apply { mkdirs() } }

    fun put(name: String, rails: List<Rail>) {
        memory[name] = System.currentTimeMillis() to rails
        runCatching { File(dir, name).writeText(JSONObject().put("d", System.currentTimeMillis()).put("r", JSONArray(rails.map { it.json() })).toString()) }
    }

    /** The lists and their age in hours. */
    fun get(name: String): Pair<Double, List<Rail>>? {
        val k = memory[name] ?: runCatching {
            val j = JSONObject(File(dir, name).readText())
            j.getLong("d") to j.getJSONArray("r").objects().map(Rail::saved)
        }.getOrNull()?.also { memory[name] = it } ?: return null
        return (System.currentTimeMillis() - k.first) / 3600000.0 to k.second
    }

    suspend fun of(name: String, hours: Double, make: suspend () -> List<Rail>): List<Rail> {
        val old = get(name)
        if (old != null && old.first < hours) return old.second
        val new = make()
        if (new.isEmpty() || new.all { it.items.isEmpty() }) return old?.second ?: new
        put(name, new)
        return new
    }
}
