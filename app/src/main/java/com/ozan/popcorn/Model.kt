package com.ozan.popcorn

import org.json.JSONArray
import org.json.JSONObject

enum class Kind(val tmdb: String, val id: String, val title: String) {
    MOVIE("movie", "movie", "סרטים"), SERIES("tv", "series", "סדרות");
    val movies get() = this == MOVIE
    val other get() = if (movies) SERIES else MOVIE
}

/** A movie or series from TMDB. The key is the same one the phone remote uses, so the two can be synced. */
data class Title(
    val tmdb: Int, val kind: Kind, val name: String, val year: Int?, val poster: String?, val backdrop: String?,
    val overview: String, val rating: Double, val votes: Int, val popularity: Double, val genres: List<Int>,
    val language: String, val original: String, val israeli: Boolean, val place: Int? = null, val reason: String? = null,
    /** The first day, "2027-01-06". */
    val date: String? = null,
) {
    val key get() = "${kind.id}:$tmdb"
    /** Suggested here at all? Not what has no name that can be read here, and not what is watched only in China. The search still finds them. */
    val close get() = israeli || hebrew.containsMatchIn(name) || (name.none { it.isLetter() && !latin.matches(it.toString()) } && (language !in setOf("zh", "cn") || votes >= 500))
    /** A series from the far east, which the owner doesn't want to be offered, unless the whole world watched it. What he looks for by name is always found. */
    val unwanted get() = !israeli && Prefs.flag("noFarEast", true) && (anime || !kind.movies && 16 !in genres && votes < WORLD && language in setOf("ko", "zh", "cn", "ja", "th", "vi", "tl", "id", "ms"))
    /** Drawn in Japan. It has a page of its own among the genres, and the dubbed ones. */
    val anime get() = language == "ja" && 16 in genres
    /** Pulled toward the average when only a few people voted. */
    val quality get() = (votes * rating + 300 * 6.4) / (votes + 300)

    fun json(): JSONObject = JSONObject().put("id", tmdb).put("k", kind.id).put("n", name).put("y", year ?: 0).put("p", poster ?: "")
        .put("b", backdrop ?: "").put("o", overview).put("r", rating).put("v", votes).put("pop", popularity).put("g", JSONArray(genres))
        .put("l", language).put("orig", original).put("il", israeli).put("pl", place ?: 0).put("why", reason ?: "").put("dt", date ?: "")

    companion object {
        /** So many have voted for a world-wide hit, like Squid Game. */
        private const val WORLD = 3000
        private val hebrew = Regex("\\p{InHebrew}")
        private val latin = Regex("\\p{IsLatin}")

        fun of(d: JSONObject, given: Kind? = null): Title? {
            val kind = given ?: when (d.optString("media_type")) { "movie" -> Kind.MOVIE; "tv" -> Kind.SERIES; else -> return null }
            val id = d.optInt("id"); val name = d.text("title") ?: d.text("name") ?: return null
            if (id == 0 || d.optBoolean("adult")) return null
            val poster = d.text("poster_path") ?: return null
            val original = d.text("original_title") ?: d.text("original_name") ?: ""
            val language = d.text("original_language") ?: ""
            val genres = d.optJSONArray("genre_ids")?.ints() ?: d.optJSONArray("genres")?.objects()?.map { it.optInt("id") } ?: emptyList()
            return Title(id, kind, name, (d.text("release_date") ?: d.text("first_air_date"))?.take(4)?.toIntOrNull(), poster, d.text("backdrop_path"),
                d.text("overview") ?: "", d.optDouble("vote_average", 0.0), d.optInt("vote_count"), d.optDouble("popularity", 0.0), genres, language, original,
                language == "he" || d.optJSONArray("origin_country")?.strings()?.contains("IL") == true || hebrew.containsMatchIn(original),
                date = d.text("release_date") ?: d.text("first_air_date"))
        }

        fun saved(d: JSONObject) = Title(d.optInt("id"), if (d.optString("k") == "movie") Kind.MOVIE else Kind.SERIES, d.optString("n"),
            d.optInt("y").takeIf { it > 0 }, d.text("p"), d.text("b"), d.optString("o"), d.optDouble("r", 0.0), d.optInt("v"), d.optDouble("pop", 0.0),
            d.optJSONArray("g")?.ints() ?: emptyList(), d.optString("l"), d.optString("orig"), d.optBoolean("il"),
            d.optInt("pl").takeIf { it > 0 }, d.text("why"), d.text("dt"))
    }
}

/** One shelf of posters. */
data class Rail(val id: String, val title: String, val items: List<Title>, val logo: String? = null, val shelf: String = "", val ranked: Boolean = false) {
    fun json(): JSONObject = JSONObject().put("id", id).put("t", title).put("logo", logo ?: "").put("s", shelf).put("r", ranked)
        .put("i", JSONArray(items.map { it.json() }))
    companion object {
        fun saved(d: JSONObject) = Rail(d.optString("id"), d.optString("t"), d.optJSONArray("i")?.objects()?.map(Title::saved) ?: emptyList(),
            d.text("logo"), d.optString("s"), d.optBoolean("r"))
    }
}

data class Episode(val season: Int, val number: Int, val name: String?, val date: String?, val minutes: Int, val still: String?, val overview: String = "") {
    val aired get() = date != null && date <= day(0)
    val shortDate get() = date?.split("-")?.takeIf { it.size == 3 }?.let { "${it[2].toInt()}.${it[1].toInt()}.${it[0]}" }
}

fun JSONObject.text(k: String): String? = if (isNull(k)) null else optString(k).takeIf { it.isNotBlank() }
fun JSONArray.objects(): List<JSONObject> = (0 until length()).mapNotNull { optJSONObject(it) }
fun JSONArray.strings(): List<String> = (0 until length()).map { optString(it) }
fun JSONArray.ints(): List<Int> = (0 until length()).map { optInt(it) }

/** "Disney+" inside a Hebrew line: without this the plus jumps to the other side. */
fun ltr(s: String) = "\u2066$s\u2069"
/** "!" at the end of a Hebrew title must not jump to its beginning. */
fun sided(s: String) = if (Regex("\\p{InHebrew}").containsMatchIn(s)) "\u2067$s\u2069" else ltr(s)
