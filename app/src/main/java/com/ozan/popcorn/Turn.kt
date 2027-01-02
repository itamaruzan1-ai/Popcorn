package com.ozan.popcorn

import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/** A title that leads for weeks doesn't look the same for weeks: every few hours another of its good pictures stands there. Nothing is exchanged before the
 *  eyes: what was learned now is used from the next time. */
object Turn {
    private class Pics(val at: Long, val posters: List<String>, val wide: List<String>)
    private val all = ConcurrentHashMap<String, Pics>(); private lateinit var file: File
    private var slot = 0L; private var since = 0L; private var work: Job? = null
    private const val HOURS = 8 * 3_600_000L

    fun init(c: Context) {
        file = File(c.cacheDir, "turn.json"); again()
        runCatching { JSONObject(file.readText()).let { j -> j.keys().forEach { k -> j.getJSONObject(k).let { all[k] = Pics(it.getLong("t"), it.getJSONArray("p").strings(), it.getJSONArray("b").strings()) } } } }
    }
    /** The home page is being shown anew. */
    fun again() { val n = System.currentTimeMillis() / HOURS; if (n != slot) { slot = n; since = System.currentTimeMillis() } }

    fun of(t: Title): Title {
        val p = all[t.key]?.takeIf { it.at < since } ?: return t
        fun one(l: List<String>, usual: String?) = if (l.size < 2) usual else l[((slot + t.tmdb) % l.size).toInt()]
        return t.copy(poster = one(p.posters, t.poster), backdrop = if (t.backdrop == null) null else one(p.wide, t.backdrop))
    }
    /** Those that are seen first in every shelf, slowly and aside. */
    fun learn(scope: CoroutineScope, rails: List<Rail>) {
        if (work?.isActive == true) return
        work = scope.launch(Dispatchers.IO) {
            delay(12_000); var n = 0; val now = System.currentTimeMillis()
            for (t in rails.flatMap { it.items.take(if (it.ranked) 10 else 7) }.distinctBy { it.key }) {
                if (now - (all[t.key]?.at ?: 0) < 6 * 86_400_000L) continue
                if (++n > 90) break
                val d = Tmdb.get("/${t.kind.tmdb}/${t.tmdb}/images?include_image_language=he,null") ?: break
                fun take(k: String, language: String?, least: Int) = d.optJSONArray(k)?.objects().orEmpty().filter { it.text("iso_639_1") == language && it.optInt("width") >= least }.mapNotNull { it.text("file_path") }.take(5)
                all[t.key] = Pics(now, take("posters", "he", 600), take("backdrops", null, 1280)); delay(250)
            }
            if (n > 0) runCatching {
                if (all.size > 900) all.entries.sortedBy { it.value.at }.take(300).forEach { all.remove(it.key) }
                file.writeText(JSONObject().apply { all.forEach { (k, p) -> put(k, JSONObject().put("t", p.at).put("p", JSONArray(p.posters)).put("b", JSONArray(p.wide))) } }.toString())
            }
        }
    }
}
