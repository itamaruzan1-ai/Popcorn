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
        j.optJSONArray("recent")?.objects()?.forEach { o ->
            val t = Title.saved(o.getJSONObject("t"))
            recent[t.key] = Recent(t, o.optLong("d"), o.optInt("s"), o.optInt("e"))
        }
    }

    private fun part(e: Episode?) = if (e == null) "m" else "${e.season}:${e.number}"
    @Synchronized fun isSeen(t: Title, e: Episode? = null) = (seen[t.key]?.parts?.get(part(e)) ?: 0) > 0
    @Synchronized fun markSeen(t: Title, list: List<Episode?>, on: Boolean) {
        val s = seen.getOrPut(t.key) { Seen(t.copy(place = null, reason = null), HashMap()) }
        val now = System.currentTimeMillis()
        list.forEach { s.parts[part(it)] = if (on) now else -now }
        save()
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
