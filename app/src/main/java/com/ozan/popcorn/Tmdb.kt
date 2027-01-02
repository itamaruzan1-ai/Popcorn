package com.ozan.popcorn

import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import okhttp3.Cache
import okhttp3.CacheControl
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.File
import java.net.URLEncoder
import java.time.LocalDate
import java.util.concurrent.TimeUnit

suspend fun <A, B> Iterable<A>.pmap(f: suspend (A) -> B): List<B> = coroutineScope { map { async(Dispatchers.IO) { f(it) } }.awaitAll() }

fun enc(s: String): String = URLEncoder.encode(s, "UTF-8").replace("+", "%20")
fun day(offset: Long): String = LocalDate.now().plusDays(offset).toString()

object Net {
    lateinit var client: OkHttpClient
    fun init(dir: File) {
        client = OkHttpClient.Builder().cache(Cache(File(dir, "http"), 60L * 1024 * 1024))
            .connectTimeout(12, TimeUnit.SECONDS).readTimeout(15, TimeUnit.SECONDS).build()
    }

    /** null: the request failed. */
    suspend fun text(url: String, headers: Map<String, String> = emptyMap(), keep: Int = 0): String? = withContext(Dispatchers.IO) {
        runCatching {
            val r = Request.Builder().url(url).apply { headers.forEach { (k, v) -> header(k, v) } }
            if (keep > 0) r.cacheControl(CacheControl.Builder().maxStale(keep, TimeUnit.HOURS).build())
            client.newCall(r.build()).execute().use { if (it.isSuccessful) it.body?.string() else null }
        }.getOrNull()
    }
}

object Tmdb {
    private val gate = Semaphore(16)        // gentle with the streamer and with TMDB

    fun image(path: String?, size: String): String? = path?.let { if (it.startsWith("http") || it.startsWith("file:")) it else "https://image.tmdb.org/t/p/$size$it" }

    suspend fun get(path: String): JSONObject? = gate.withPermit {
        val key = BuildConfig.TMDB_KEY
        val bearer = key.length > 40
        val url = "https://api.themoviedb.org/3$path" + if (bearer) "" else (if ('?' in path) "&" else "?") + "api_key=$key"
        val body = Net.text(url, if (bearer) mapOf("Authorization" to "Bearer $key") else emptyMap(), keep = 6)
        body?.let { runCatching { JSONObject(it) }.getOrNull() }
    }

    /** The pages of anime and of the dubbed ones, where it belongs. */
    private val drawn = listOf("with_keywords=210024", "with_genres=16&with_original_language=ja", "with_genres=16&with_companies", "with_genres=16&with_networks")
    suspend fun list(path: String, kind: Kind? = null): List<Title> =
        get(path + (if ('?' in path) "&" else "?") + "language=he-IL")?.optJSONArray("results")?.objects()?.mapNotNull { Title.of(it, kind) }
            ?.filter { path.startsWith("/search") || it.close && (!it.unwanted || it.anime && drawn.any { q -> q in path }) } ?: emptyList()

    suspend fun discover(kind: Kind, query: String, page: Int = 1): List<Title> =
        list("/discover/${kind.tmdb}?include_adult=false&page=$page&" + query.replace("|", "%7C"), kind)

    suspend fun two(kind: Kind, query: String): List<Title> = listOf(1, 2).pmap { discover(kind, query, it) }.flatten()

    suspend fun one(kind: Kind, id: Int): Title? = get("/${kind.tmdb}/$id?language=he-IL")?.let { Title.of(it, kind) }

    suspend fun search(q: String): List<Title> {
        val all = list("/search/multi?query=${enc(q)}")
        val digits = q.split(" ").filter { w -> w.isNotEmpty() && w.all(Char::isDigit) }
        if (digits.isEmpty()) return all
        return all.sortedByDescending { t -> digits.count { d -> Regex("(^|\\D)$d(\\D|$)").containsMatchIn(t.name) } }
    }

    private fun bare(s: String) = s.lowercase().filter(Char::isLetterOrDigit)

    /** These very titles, in this order: "Andor|2022". Without a match a title is left out. */
    suspend fun named(names: List<String>, kind: Kind): List<Title> = names.pmap { one ->
        val (name, y) = one.split("|"); val year = y.toInt(); val want = bare(name)
        val found = list("/search/${kind.tmdb}?query=${enc(name)}", kind).filter { kotlin.math.abs((it.year ?: 0) - year) <= 1 }
        found.firstOrNull { bare(it.original) == want }
            ?: found.firstOrNull { bare(it.original).let { o -> o.contains(want) || (o.length > 4 && want.contains(o)) } }
    }.filterNotNull()

    /** The films of whole series, each in its order. */
    suspend fun sagas(names: List<String>): List<Title> = names.pmap { name ->
        val found = get("/search/collection?query=${enc(name)}")?.optJSONArray("results")?.objects() ?: return@pmap emptyList()
        val id = (found.firstOrNull { it.optString("name") == name } ?: found.firstOrNull { it.optString("name").startsWith(name.removeSuffix(" Collection")) })
            ?.optInt("id") ?: return@pmap emptyList()
        get("/collection/$id?language=he-IL")?.optJSONArray("parts")?.objects()?.mapNotNull { Title.of(it, Kind.MOVIE) }
            ?.filter { it.votes > 20 }?.sortedBy { it.year ?: 9999 } ?: emptyList()
    }.flatten()

    suspend fun episodes(show: Int, season: Int): List<Episode> {
        val placeholder = Regex("^\\s*(עונה\\s*\\d+\\s*[-–—:,.|·]?\\s*)?(פרק|Episode)\\s*\\d+\\s*([-–—:,.|·]+\\s*|$)", RegexOption.IGNORE_CASE)      // the number is written beside the name anyway
        fun JSONObject.real() = text("name")?.replace(placeholder, "")?.trim()?.takeIf { it.isNotEmpty() }
        val list = get("/tv/$show/season/$season?language=he-IL")?.optJSONArray("episodes")?.objects() ?: return emptyList()
        // No Hebrew name or story: the English one is better than nothing.
        val english = if (list.any { it.real() == null || it.text("overview") == null })
            get("/tv/$show/season/$season?language=en-US")?.optJSONArray("episodes")?.objects()?.associateBy { it.optInt("episode_number") } ?: emptyMap()
        else emptyMap()
        return list.map {
            val n = it.optInt("episode_number")
            Episode(season, n, it.real() ?: english[n]?.real(), it.text("air_date"), it.optInt("runtime"), it.text("still_path"), it.text("overview") ?: english[n]?.text("overview") ?: "")
        }
    }
}
