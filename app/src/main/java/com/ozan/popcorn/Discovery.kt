package com.ozan.popcorn

import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalDate
import kotlin.math.max
import kotlin.math.sqrt

/** Builds the shelves of the discovery page and of the services' pages. */
object Discovery {
    private val providers = HashMap<Kind, List<JSONObject>>()

    private suspend fun offers(k: Kind): List<JSONObject> = providers[k] ?: (Tmdb.get("/watch/providers/${k.tmdb}?watch_region=US")?.optJSONArray("results")?.objects() ?: emptyList())
        .also { if (it.isNotEmpty()) providers[k] = it }

    /** What the service offers, and its logo. */
    private suspend fun lookup(id: String, k: Kind): Pair<String, String?> {
        val s = Catalog.services[id]!!
        val found = offers(k).filter { it.optInt("provider_id") in s.ids || it.optString("provider_name").lowercase() in s.names }
        val ids = found.map { it.optInt("provider_id") }.ifEmpty { s.ids }
        return "watch_region=US&with_watch_monetization_types=flatrate&with_watch_providers=${ids.joinToString("|")}" to found.firstNotNullOfOrNull { it.text("logo_path") }
    }

    suspend fun logos(): Map<String, String?> = Catalog.hubs.associate { it.id to lookup(it.id, Kind.MOVIE).second }

    suspend fun hot(k: Kind) = (1..2).toList().pmap { Tmdb.list("/trending/${k.tmdb}/day?page=$it", k) }.flatten().distinctBy { it.key }.take(10)

    /** "מקום 1 ב-Apple TV", out of the published rankings that are here anyway. */
    fun rank(t: Title): String? = Catalog.services.entries.filter { it.value.chart != null }.mapNotNull { (id, s) ->
        Kept.get("chart-$id-${t.kind.id}")?.takeIf { it.first < 96 }?.second?.firstOrNull()?.items?.firstOrNull { it.key == t.key }?.place?.let { it to s.title }
    }.minByOrNull { it.first }?.let { (n, name) -> "מקום $n ב-${ltr(name)}" }

    /** Films on their way to be watched at home. `date` is the day they come to streaming; empty while nobody announced one. */
    private suspend fun soonAtHome(): List<Title> {
        val cinema = "primary_release_date.gte=${day(-75)}&primary_release_date.lte=${day(210)}&sort_by=popularity.desc"
        val all = (Tmdb.discover(Kind.MOVIE, "region=US&with_release_type=4&release_date.gte=${day(1)}&release_date.lte=${day(210)}&sort_by=popularity.desc") + Tmdb.two(Kind.MOVIE, cinema)).distinctBy { it.key }
        val found = all.pmap { t ->
            val home = Tmdb.get("/movie/${t.tmdb}/release_dates")?.let { Novelty.atHome(it) }
            if (home == null || home.first) null else t.copy(date = home.second?.takeIf { it > day(0) } ?: "")
        }.filterNotNull()
        // The known days first, the nearest at the head; the rest by how much they are waited for.
        val (dated, open) = found.partition { !it.date.isNullOrEmpty() }
        return dated.sortedBy { it.date }.take(10) + open.sortedByDescending { it.popularity }
    }

    /** What everyone grew up on, dubbed; by popularity alone the shows for toddlers win. One a day. The same as in the phone's app. */
    private val dubbedMovies = listOf("2Biv1mSzaaxWOqvcnDZn4GcYEAb", "mikmak-movie", "wXsQvli6tWqja51pYxXNG1LFIGV", "tyVAGH1vw9JDgxPyTUQPn91nIYc", "2XSeKDmIa2KxaiJy4J9e8FrIZhk", "tPaurpIUskVji5vwV0dhy9pq4Vs", "qdthf9WrRDSaIkGVQGhhJ9pz1hn", "sd4xN5xi8tKRPrJOWwNiZEile7f", "nenJjvfe2Eq8uBMXFJnWj5mw4bi", "59vDC1BuEQvti24OMr0ZvtAK6R1", "c7VbRPlev1bRfKvTxr98erw5T7B", "lxwzY9vNwjDgxWKt3zZ6zcU6rEJ")
    private val dubbedShows = listOf("f3f5OzzYd8m3zN47DAjKs0sbx00", "gzoDeOxJ1mvtoBQdk94l5HzVil2", "5MWFjQ3NuNtNeOE9FdrVLeNMNPs", "mikmak-series", "l0XvAI856XdyDYEfr1njztjH7u0", "eIRe2cNOhvwPPtGDjFVEXGaMkVg", "pDT10nmEBz9RYCV0chJLniLfT5D", "kU98MbVVgi72wzceyrEbClZmMFe", "gbmN2y9Dqm6XKEev1kd8GkGLLn", "d8rse1RgMzXwmZvBpDvcG1VUO2Y", "s1Kr1RntP2b8MdUKTYJxNmcVEBP", "tZq2fV8nmbVcjB7jEAh9Trog0P7", "gmO3aezFgDcrhcymhNSJLGZ3CT")

    /** Titles the owner asked to meet on the Israeli card, among the ones that lead the Israeli page. */
    private val askedMovies = listOf(847414 to "jgPHXzduoImfEH46FbA8o8eMhgn", 10580 to "A7lbu014Gfr5dhohXP79fg72VkO", 1568027 to "3mWDbDn7piiznyEDysEHMGeJldI")
    private val askedShows = listOf(97177 to "jrUhKORA13PslES38kJRRncqzlH")

    /** From the head of the Israeli page, by its own order of what is watched and known here. Another one every day. */
    suspend fun israeliCover(k: Kind): String? {
        val asked = if (k.movies) askedMovies else askedShows
        val paths = Israel.titles(k).filter { t -> t.backdrop != null && asked.none { it.first == t.tmdb } }.take(9).mapNotNull { it.backdrop }.toMutableList()
        asked.forEachIndexed { i, a -> paths.add(minOf(paths.size, i * 4), "/${a.second}.jpg") }
        return paths[LocalDate.now().toEpochDay().toInt() % paths.size]
    }

    /** A picture for every category, each from another title, known ones only, and others tomorrow. */
    suspend fun covers(k: Kind): Map<String, String?> {
        val known = Kept.of("covers3-${k.id}" + (if (Filter.animeOn) "-anime" else ""), 72.0) {
            Filter.entries.filter { it != Filter.israeli && it != Filter.dubbed && (it != Filter.anime || Filter.animeOn) }.pmap { f ->
                val all = Tmdb.discover(k, f.query(k)).filter { it.backdrop != null }
                val good = if (f == Filter.fresh) all else all.filter { it.votes >= (if (k.movies) 1500 else 400) && (it.language == "en" || f == Filter.anime) }
                Rail(f.name, "", (if (good.size >= 3) good else all).take(12))
            }.filter { it.items.isNotEmpty() }
        }
        if (known.isEmpty()) return emptyMap()
        val number = LocalDate.now().toEpochDay().toInt(); val taken = HashSet<String>()
        val dubbed = if (k.movies) dubbedMovies else dubbedShows
        return known.associate { r ->
            val first = number % r.items.size; val turned = r.items.drop(first) + r.items.take(first)
            val t = turned.firstOrNull { it.key !in taken } ?: turned.first(); taken += t.key
            r.id to t.backdrop
        } + (Filter.dubbed.name to dubbed[number % dubbed.size].let { if (it.startsWith("mikmak")) "file:///android_asset/covers/$it.jpg" else "/$it.jpg" })
    }

    /** What is really like it. The database only knows who else watched, and of what few people in the world have seen it knows nothing: beside an Israeli film it puts anything at all. */
    suspend fun alike(t: Title, d: JSONObject): List<Title> {
        val mine = Taste.common(t.genres).toSet(); val drawn = 16 in mine; val real = 99 in mine
        val israeli = t.israeli || d.optJSONArray("production_countries")?.objects()?.any { it.optString("iso_3166_1") == "IL" } == true
        fun near(o: Title): Double { val g = Taste.common(o.genres).toSet(); return if (mine.isEmpty() || g.isEmpty()) 0.0 else g.count { it in mine }.toDouble() / kotlin.math.min(mine.size, g.size) }
        /** A pure comedy is closer to a pure comedy than a thriller that also makes one laugh. */
        fun close(o: Title): Double { val g = Taste.common(o.genres).toSet(); return if (mine.isEmpty() || g.isEmpty()) 0.0 else g.count { it in mine }.toDouble() / (g + mine).size }
        fun kin(o: Title): Boolean { val g = Taste.common(o.genres); return o.key != t.key && (16 in g) == drawn && (99 in g) == real }
        fun age(o: Title) = kotlin.math.abs((o.year ?: 2000) - (t.year ?: 2000))
        // The other films of the same story come first.
        val saga = d.optJSONObject("belongs_to_collection")?.optInt("id")?.takeIf { it > 0 }?.let { id ->
            Tmdb.get("/collection/$id?language=he-IL")?.optJSONArray("parts")?.objects()?.mapNotNull { Title.of(it, Kind.MOVIE) }?.filter { it.key != t.key }?.sortedBy { it.date ?: "9999" } } ?: emptyList()
        if (israeli) {
            // The series a film came from, and the other way round: "קופה ראשית: הסרט".
            val bare = Israel.key(t.name.replace(Regex("(?<![א-ת])ה?סרט(?![א-ת])"), " "))
            val same = if (bare.length < 3) emptyList() else Kind.entries.pmap { k -> Tmdb.list("/search/${k.tmdb}?query=${enc(bare)}", k).filter { it.israeli && it.key != t.key && (" " + Israel.key(it.name) + " ").contains(" $bare ") } }.flatten().sortedByDescending { it.votes }.take(3)
            val g = t.genres.filter { it != 18 }.ifEmpty { t.genres }
            val more = if (g.isEmpty()) emptyList() else (1..2).toList().pmap { Tmdb.discover(t.kind, "with_origin_country=IL&with_original_language=he&with_genres=${g.joinToString("|")}&sort_by=popularity.desc", it) }.flatten()
            val rest = (Israel.titles(t.kind) + more).distinctBy { it.key }.filter { kin(it) && near(it) > 0 }
                .sortedByDescending { close(it) * 4 + 0.5 * kotlin.math.ln(1.0 + it.votes) + 0.3 * kotlin.math.ln(1 + it.popularity) - 0.09 * age(it).coerceAtMost(25) }
            return (same + saga + rest).distinctBy { it.key }.take(24)
        }
        val said = d.optJSONObject("recommendations")?.optJSONArray("results")?.objects()?.mapNotNull { Title.of(it, t.kind) }?.filter { kin(it) && near(it) >= 0.5 } ?: emptyList()
        val fit = if (t.votes >= 60) said else emptyList()
        val more = if (fit.size >= 8 || t.genres.isEmpty()) emptyList() else {
            val years = (t.year ?: 2010).let { "&${if (t.kind.movies) "primary_release_date" else "first_air_date"}.gte=${it - 12}-01-01&${if (t.kind.movies) "primary_release_date" else "first_air_date"}.lte=${it + 12}-12-31" }
            Tmdb.two(t.kind, "with_genres=${t.genres.take(3).joinToString(",")}&with_original_language=${t.language.ifEmpty { "en" }}$years&sort_by=popularity.desc&vote_count.gte=${if (t.language == "en") 200 else 20}").filter { kin(it) }.sortedByDescending { near(it) + 0.1 * kotlin.math.ln(1.0 + it.votes) }
        }
        return (saga + fit + more).distinctBy { it.key }.take(24)
    }

    // MARK: rankings

    /** The top ten a service publishes itself. The free key allows 1,000 questions a month, and three apps share it, so once in two days each. */
    private suspend fun official(id: String, k: Kind): List<Title> {
        val (service, country) = Catalog.services[id]?.chart ?: return emptyList()
        val rails = Kept.of("chart-$id-${k.id}", 47.0) {
            val body = Net.text("https://api.movieofthenight.com/v4/shows/top?country=$country&service=$service&show_type=${if (k.movies) "movie" else "series"}", mapOf("X-API-Key" to BuildConfig.CHARTS_KEY), keep = 20)
                ?: return@of emptyList()
            val list = runCatching { if (body.trimStart().startsWith("[")) JSONArray(body) else JSONObject(body).getJSONArray("shows") }.getOrNull()?.objects() ?: return@of emptyList()
            val start = "${k.tmdb}/"
            listOf(Rail("chart", "", list.take(10).withIndex().toList().pmap { (i, s) ->
                val t = s.text("tmdbId")?.takeIf { it.startsWith(start) }?.removePrefix(start)?.toIntOrNull()
                if (t == null) null else Tmdb.one(k, t)?.copy(place = i + 1)
            }.filterNotNull()))
        }
        return rails.firstOrNull()?.items ?: emptyList()
    }

    private suspend fun netflixIsrael(k: Kind) = official("netflix", k).takeIf { it.size >= 5 } ?: Israel.netflix(k)

    /** No published ranking: what is looked at today counts most, then what is on now, then how popular it is. */
    private suspend fun hotNow(id: String, offer: String, k: Kind): List<Title> = coroutineScope {
        val now = if (k.movies) "primary_release_date.gte=${day(-240)}&primary_release_date.lte=${day(0)}&vote_count.gte=10&sort_by=popularity.desc"
            else "air_date.gte=${day(-30)}&air_date.lte=${day(8)}&first_air_date.lte=${day(0)}&without_genres=10763,10767&vote_count.gte=3&sort_by=popularity.desc"
        val ranks = async { (1..5).pmap { Tmdb.list("/trending/${k.tmdb}/day?page=$it", k) }.flatten().mapIndexed { i, t -> t.key to i }.toMap() }
        val fresh = async { Tmdb.two(k, "$offer&$now") }
        val own = async { if (k.movies) emptyList() else Tmdb.discover(k, "with_networks=${Catalog.services[id]!!.networks}&$now") }
        val old = Tmdb.two(k, "$offer&sort_by=popularity.desc&vote_count.gte=20")
        val new = fresh.await() + own.await(); val isNew = new.map { it.key }.toSet(); val place = ranks.await()
        val all = (new + old).distinctBy { it.key }; val most = max(1.0, all.maxOfOrNull { it.popularity } ?: 1.0)
        all.sortedByDescending { t -> (place[t.key]?.let { 3 * (1 - it / 100.0) } ?: 0.0) + (if (t.key in isNew) 1.5 else 0.0) + sqrt(t.popularity / most) }
            .take(10).mapIndexed { i, t -> t.copy(place = i + 1) }
    }

    // MARK: the home page

    private val rankings = listOf("top10", "apple", "hbo", "netflix", "disney", "prime", "paramount", "hulu", "peacock", "mgm")

    /** A shelf of a service, then one of discovery, in turns: two services never stand one after the other. */
    private fun arranged(all: List<Rail>): List<Rail> {
        // Also what was kept from before.
        val l = all.map { r -> if (r.items.none { it.unwanted }) r else r.copy(items = r.items.filter { !it.unwanted }) }.filter { it.items.size >= 3 }
        val hot = l.filter { it.shelf == "hot" }
        val services = ArrayDeque(l.filter { it.shelf in rankings }.sortedBy { rankings.indexOf(it.shelf) })
        val others = ArrayDeque(l.filter { it.shelf != "hot" && it.shelf !in rankings }.sortedBy { Catalog.order.indexOf(it.shelf) })
        val out = ArrayList(hot)
        while (others.isNotEmpty()) { out += others.removeFirst(); services.removeFirstOrNull()?.let { out += it } }
        return out
    }

    private class Plan(val id: String, val shelf: String, val title: String, val query: String, val logo: String? = null)

    /** A name in Hebrew or in Latin letters: the world's lists of what is coming are full of others. */
    private fun readable(t: Title) = Regex("[A-Za-z\\p{InHebrew}]").containsMatchIn(t.name)

    /** The common shelves come first and are shown at once; `show` is called again when the personal ones are ready. */
    suspend fun home(k: Kind, show: suspend (List<Rail>) -> Unit) {
        val name = "home-${k.id}"
        val old = Kept.get(name)
        if (old != null) { show(arranged(old.second)); if (old.first < 6 && stamps[k] == Store.stamp) return }
        val stamp = Store.stamp
        val hot = hot(k); val skip = Taste.hidden(); val used = hot.mapTo(HashSet()) { it.key }
        if (hot.isEmpty() && Tmdb.get("/configuration") == null) { if (old == null) show(emptyList()); return }
        val p = Taste.profile()
        val plans = arrayListOf<Plan>()
        plans += Plan("top10", "top10", if (k.movies) "10 הסרטים המובילים בנטפליקס ישראל" else "10 הסדרות המובילות בנטפליקס ישראל", "")
        if (k.movies) plans += Plan("buzz", "buzz", "מדוברים בישראל עכשיו", "")
        plans += Plan("he", "he", "ישראלי", "")
        plans += Plan("fresh", "fresh", if (k.movies) "חדשים" else "סדרות חדשות", Filter.fresh.query(k))
        plans += if (k.movies) Plan("athome", "athome", "חדשים לצפייה בבית", "region=US&with_release_type=4&release_date.gte=${day(-75)}&release_date.lte=${day(0)}&vote_count.gte=20&sort_by=popularity.desc")
            else Plan("athome", "athome", "פרקים חדשים השבוע", "air_date.gte=${day(-7)}&air_date.lte=${day(0)}&without_genres=10763,10764,10766,10767&vote_count.gte=40&sort_by=popularity.desc")
        plans += Plan("soon", "soon", "בקרוב", if (k.movies) "" else "first_air_date.gte=${day(1)}&first_air_date.lte=${day(210)}&sort_by=popularity.desc")
        plans += Plan("best", "best", "הטובים בכל הזמנים", "sort_by=vote_average.desc&vote_count.gte=${if (k.movies) 8000 else 2500}")
        plans += Plan("gems", "gems", "פנינים נסתרות", if (k.movies) "sort_by=vote_average.desc&vote_count.gte=300&vote_count.lte=1500&vote_average.gte=7.6" else "sort_by=vote_average.desc&vote_count.gte=120&vote_count.lte=600&vote_average.gte=8")
        for (id in Catalog.services.keys) lookup(id, k).let { (q, logo) -> plans += Plan(id, id, Catalog.services[id]!!.title, q, logo) }
        val floor = if (k.movies) "vote_count.gte=1000&vote_average.gte=6.5" else "vote_count.gte=250&vote_average.gte=7"
        listOf(35 to "קומדיה", 28 to "אקשן", 53 to "מתח", 18 to "דרמה", 878 to "מדע בדיוני", 16 to "אנימציה", 27 to "אימה", 80 to "פשע", 12 to "הרפתקאות", 10749 to "רומנטי")
            .sortedByDescending { p.genres[it.first] ?: 0.0 }.mapNotNull { (g, n) -> (if (k.movies) g else Taste.forSeries(g))?.let { it to n } }.distinctBy { it.first }.take(5)
            .forEach { (g, n) -> plans += Plan("g$g", "genres", n, "with_genres=$g&sort_by=popularity.desc&$floor") }
        Catalog.wishes(k).forEachIndexed { i, (t, q) -> plans += Plan("wish$i", "wish", t, q) }
        val moods = Catalog.moods(k); val today = LocalDate.now().toEpochDay().toInt()
        for (i in 0 until 4) moods[(today * 4 + i) % moods.size].let { (t, q) -> plans += Plan("mood$i", "moods", t, q) }
        val sorted = plans.sortedBy { Catalog.order.indexOf(it.shelf) }

        val got = sorted.pmap { plan ->
            when (plan.id) {
                "top10" -> netflixIsrael(k) to emptyList()
                "buzz" -> Israel.buzz() to emptyList()
                "he" -> Israel.titles(k) to emptyList()
                "soon" -> (if (k.movies) soonAtHome() else Tmdb.two(k, plan.query)) to emptyList()
                in Catalog.services -> {
                    val chart = if (plan.id == "netflix") emptyList() else official(plan.id, k)
                    (if (chart.size >= 5) chart else hotNow(plan.id, plan.query, k)) to Tmdb.discover(k, plan.query + "&sort_by=popularity.desc&vote_count.gte=20")
                }
                else -> Tmdb.two(k, plan.query) to emptyList()
            }
        }
        val rails = arrayListOf<Rail>()
        if (hot.isNotEmpty()) rails += Rail("hot", "פופולרי היום", hot.mapIndexed { i, t -> t.copy(place = i + 1) }, shelf = "hot", ranked = true)
        // Every title stands once on the page: whoever comes first keeps it. A ranking is always shown whole.
        for ((plan, lists) in sorted.zip(got)) {
            val (items, more) = lists
            if (plan.id == "top10" || plan.id in Catalog.services) {
                if (items.size < 4) continue
                val keys = items.map { it.key }.toSet(); used += keys
                val rest = more.filter { it.key !in skip && it.key !in used }.take(10); used += rest.map { it.key }
                val title = if (plan.id == "top10") plan.title else "${if (k.movies) "הסרטים החמים" else "הסדרות החמות"} ב-${ltr(plan.title)}"
                rails += Rail(plan.id, title, items + rest, plan.logo, plan.shelf, true)
            } else {
                val world = plan.shelf == "wish" || plan.shelf == "moods"
                val left = items.distinctBy { it.key }.filter { (plan.id != "soon" || (k.movies || (it.date ?: "") > day(0)) && readable(it)) && (plan.id != "athome" || it.backdrop != null && readable(it) && (!k.movies || (it.date ?: "") > day(-500))) && !(world && it.israeli) && it.key !in skip && it.key !in used }.take(18)
                if (left.size < 4) continue
                used += left.map { it.key }
                rails += Rail(plan.id, plan.title, left, shelf = plan.shelf)
            }
        }
        if (rails.size < 4) { if (old == null) show(rails); return }
        if (old == null) show(arranged(rails))

        val liked = Taste.lessons().filter { it.first.kind == k && it.second > 0.2 }
        if (liked.isNotEmpty()) {
            val you = Taste.rank(k).filter { it.key !in used }.take(20)
            if (you.size >= 4) { rails += Rail("you", "נראה לנו שאלה יקלעו לטעמך", you, shelf = "you"); used += you.map { it.key } }
            for ((t, _) in liked.filter { it.second > 0.6 }.shuffled().take(2)) {
                val l = Tmdb.list("/${k.tmdb}/${t.tmdb}/recommendations", k).filter { it.key !in skip && it.key !in used }.take(18)
                if (l.size >= 4) { rails += Rail("like${t.key}", "כי אהבת את ${sided(t.name)}", l, shelf = "like"); used += l.map { it.key } }
            }
        }
        val out = arranged(rails)
        Kept.put(name, out); stamps[k] = stamp
        show(out)
    }
    private val stamps = HashMap<Kind, Int>().apply { Kind.entries.forEach { put(it, 0) } }

    // MARK: the page of a genre

    /** A celebration of one genre: what is hot in it, the shelves that only it has, and the best, the new and the hidden. Every title stands once. */
    suspend fun genre(f: Filter, k: Kind): List<Rail> = Kept.of("genre1-${f.name}-${k.id}", 12.0) {
        val day = if (k.movies) "primary_release_date" else "first_air_date"; val skip = Taste.hidden(); val quiet = if (f == Filter.anime) "" else "&without_keywords=210024"
        fun real(q: String) = q.replace("@from", "$day.gte").replace("@to", "$day.lte").replace("@new", day(-300)) + quiet
        // What makes it this genre, without how it is sorted.
        val base = f.query(k).split("&").filter { !it.startsWith("sort_by") && !it.startsWith("vote_") }.joinToString("&") + if (f == Filter.horror || f == Filter.thriller || f == Filter.crime || f == Filter.war || f == Filter.romance) "&without_genres=16" else ""
        val timed = f == Filter.fresh || f == Filter.classic
        val known = if (k.movies) 1 else 4      // a series has about a quarter of the votes
        class Want(val id: String, val title: String, val query: String)
        val own = Catalog.own(f, k).mapIndexed { i, (t, q) -> Want("own$i", t, "sort_by=popularity.desc&" + real(q)) }
        // Others at the head tomorrow.
        val turn = if (own.isEmpty()) 0 else (LocalDate.now().toEpochDay() % own.size).toInt(); val turned = own.drop(turn) + own.take(turn)
        val wants = listOf(Want("hot", if (f == Filter.classic) "הקלאסיקות שכולם חוזרים אליהן" else "הכי חמים עכשיו", "sort_by=popularity.desc&vote_count.gte=${60 / known}&" + real(base))) + turned.take(4) +
            listOfNotNull(if (timed) null else Want("new", "חדשים", "sort_by=popularity.desc&vote_count.gte=${40 / known}&" + real("$base&@from=@new"))) + turned.drop(4).take(4) +
            Want("best", "הכי אהובים בכל הזמנים", "sort_by=vote_average.desc&vote_count.gte=${(if (f == Filter.documentary || f == Filter.war || f == Filter.fresh) 400 else 3000) / known}&" + real(base)) + turned.drop(8) +
            Want("gems", "פנינים נסתרות", "sort_by=vote_average.desc&vote_count.gte=${200 / known}&vote_count.lte=${1200 / known}&vote_average.gte=${if (f == Filter.horror) 6.6 else 7.2}&" + real(base))
        val got = wants.pmap { Tmdb.two(k, it.query) }; val used = HashSet<String>(); val out = ArrayList<Rail>()
        for ((w, all) in wants.zip(got)) {
            val left = all.distinctBy { it.key }.filter { it.key !in skip && it.key !in used && it.backdrop != null && readable(it) }.take(if (w.id == "hot") 10 else 20)
            if (left.size < 5) continue
            used += left.map { it.key }
            out += if (w.id == "hot") Rail("hot", w.title, left.mapIndexed { i, t -> t.copy(place = i + 1) }, shelf = "hot", ranked = true) else Rail(w.id, w.title, left.map { it.copy(place = null) })
        }
        out
    }

    // MARK: the page of a service or of a brand in it

    /** What a list didn't say itself; where something is said twice, the later one counts. */
    private fun full(q: String, k: Kind): String {
        val m = LinkedHashMap<String, String>()
        "sort_by=popularity.desc&vote_count.gte=${if (k.movies) 60 else 15}&$q".split("&").forEach { p -> p.split("=", limit = 2).let { if (it.size == 2) m[it[0]] = it[1] } }
        return m.entries.joinToString("&") { "${it.key}=${it.value}" }
    }

    private suspend fun load(s: JSONObject, offer: String, k: Kind): List<Title> = when {
        s.has("lists") -> Tmdb.two(k, full(s.getString("lists"), k))
        s.has("service") -> Tmdb.two(k, full(offer + "&" + s.getString("service").replace("@new", (if (k.movies) "primary_release_date" else "first_air_date") + ".gte=" + day(-540)), k))
        s.has("sagas") -> if (k.movies) Tmdb.sagas(s.getJSONArray("sagas").strings()) else emptyList()
        else -> Tmdb.named(s.getJSONArray("titles").strings(), k)
    }

    suspend fun hub(h: Hub, brand: Brand?, k: Kind): List<Rail> = Kept.of("hub-${h.id}-${brand?.id ?: ""}-${k.id}" + (if (Filter.animeOn) "-anime" else ""), 8.0) {
        val offer = lookup(h.id, k).first
        val ten: List<Title>; val popular: List<Title>; val title: String; val plans: List<Shelf>
        if (brand != null) {
            val s = brand.source(k)
            popular = if (s == null) emptyList() else load(s, offer, k).sortedByDescending { it.popularity }
            ten = popular.take(10).mapIndexed { i, t -> t.copy(place = i + 1) }
            title = "המובילים של ${ltr(brand.title)}"
            plans = brand.shelves.sortedBy { if ((it.kind ?: k) == k) 0 else 1 }
        } else {
            popular = Tmdb.two(k, full(offer, k))
            val chart = if (h.id == "netflix") netflixIsrael(k) else official(h.id, k)
            ten = if (chart.size >= 5) chart else hotNow(h.id, offer, k)
            title = "10 " + (if (k.movies) (if (chart.size >= 5) "הסרטים המובילים" else "הסרטים החמים") else (if (chart.size >= 5) "הסדרות המובילות" else "הסדרות החמות")) + " ב-" + ltr(h.title)
            // As in the services' own apps: what is new there, then what is best there, and the rest after them.
            plans = h.shelves(k).filter { it.isNew }.map { if (it.title in listOf("חדשים", "חדשות")) Shelf("${it.title} ב-${ltr(h.title)}", it.source, it.kind) else it } +
                Shelf(if (k.movies) "סרטים מעולים ב-${ltr(h.title)}" else "סדרות מעולות ב-${ltr(h.title)}",
                    JSONObject().put("service", "sort_by=vote_average.desc&vote_count.gte=${if (k.movies) 1500 else 400}"), null) +
                h.shelves(k).filter { !it.isNew }
        }
        val got = plans.pmap { load(it.source, offer, it.kind ?: k) }
        val out = arrayListOf<Rail>()
        if (ten.isNotEmpty()) out += Rail("ten", title, ten, ranked = true)
        val used = if (brand == null) ten.mapTo(HashSet()) { it.key } else HashSet()
        fun rail(id: String, name: String, items: List<Title>, whole: Boolean) {
            val left = items.distinctBy { it.key }.filter { whole || it.key !in used }.take(if (whole) 40 else 20)
            if (left.size < if (whole) 1 else if (brand == null) 4 else 3) return
            if (!whole) used += left.map { it.key }
            out += Rail(id, name, left)
        }
        plans.forEachIndexed { i, s ->
            val other = s.kind != null && s.kind != k && "סדרות" !in s.title && "סרט" !in s.title
            rail("s$i", s.title + if (other) (if (k.movies) " · סדרות" else " · סרטים") else "", got[i], s.source.has("sagas") || s.source.has("titles"))
        }
        rail("more", if (brand == null) "עוד פופולריים" else "עוד מ-${ltr(brand.title)}", popular, false)
        out
    }

    /** The brand's logo, only when the number really belongs to that brand. */
    suspend fun brandLogo(b: Brand): String? {
        // Without a number the studio is looked for by its name, and only the very same name counts.
        val (path, word) = b.logo ?: return Tmdb.get("/search/company?query=${java.net.URLEncoder.encode(b.title, "UTF-8")}")?.optJSONArray("results")?.objects()
            ?.firstOrNull { b.title.length > 5 && b.id != "originals" && it.optString("name").equals(b.title, true) && it.text("logo_path") != null }?.text("logo_path")
        if (path.startsWith("movie/")) {
            return Tmdb.get("/$path?append_to_response=images&include_image_language=en")?.optJSONObject("images")?.optJSONArray("logos")?.objects()
                ?.mapNotNull { it.text("file_path") }?.firstOrNull { it.endsWith(".png") }
        }
        val d = Tmdb.get("/$path") ?: return null
        return if (d.optString("name").contains(word, true)) d.text("logo_path") else null
    }

    /** A scene out of what leads there now. Disney's own page has plain tiles, and so does ours. */
    suspend fun brandScene(h: Hub, b: Brand, k: Kind): String? {
        if (h.id == "disney") return null
        return Kept.of("scene-${h.id}-${b.id}-${k.id}", 24.0) {
            val kind = if (b.source(k) != null) k else k.other; val s = b.source(kind) ?: return@of emptyList()
            load(s, lookup(h.id, kind).first, kind).filter { it.backdrop != null }.maxByOrNull { it.popularity }?.let { listOf(Rail("scene", "", listOf(it))) } ?: emptyList()
        }.firstOrNull()?.items?.firstOrNull()?.backdrop
    }

    private val stay = setOf(2429, 4413, 6616, 2831, 66837, 67175)
    private val toddlers = Regex("paw patrol|peppa pig|baby shark|cocomelon|teletubbies|thomas (&|and) friends|bluey|pj masks|blippi|masha and", RegexOption.IGNORE_CASE)

    /** The shows for toddlers carry their own rating in America, TV-Y. A few old cartoons have it too, and those stay. */
    private suspend fun grown(list: List<Title>): List<Title> = list.pmap { t ->
        val small = when {
            toddlers.containsMatchIn(t.original) || !t.kind.movies && t.tmdb == 64198 -> true
            t.kind.movies || t.tmdb in stay -> false
            else -> Tmdb.get("/tv/${t.tmdb}/content_ratings")?.optJSONArray("results")?.objects()?.any { it.optString("iso_3166_1") == "US" && it.optString("rating") == "TV-Y" } == true
        }
        if (small) null else t
    }.filterNotNull()

    /** The dubbed ones: the best known, the new ones, then year by year, and further back by decades. The same as on the phone. */
    suspend fun dubbed(k: Kind): List<Rail> = Kept.of("dubbed-${k.id}", 12.0) {
        val now = day(0).take(4).toInt(); val field = if (k.movies) "primary_release_date" else "first_air_date"; val edge = now - 4
        val spans = (0..3).map { Triple("${now - it}", now - it, now - it) } + listOfNotNull(if (edge >= 2020) Triple(if (edge == 2020) "2020" else "2020 עד $edge", 2020, edge) else null) +
            listOf(Triple("שנות ה-2010", 2010, minOf(2019, edge)), Triple("שנות ה-2000", 2000, 2009), Triple("שנות ה-90", 1990, 1999), Triple("הקלאסיקות של פעם", 1900, 1989))
        val studios = if (k.movies) "with_genres=16&with_companies=3|6125|521|6704|2251|9383" else "with_genres=16&with_networks=54|13|44|56"
        val no = Store.entries().filter { it.vote == Vote.disliked }.map { it.title.key }.toSet(); val today = day(0); val recent = day(-400)
        val lists = spans.pmap { (_, from, to) ->
            val votes = if (from >= now - 1) 5 else if (k.movies) 150 else 25          // few have voted for the newest so far
            grown(Tmdb.discover(k, "$studios&$field.gte=$from-01-01&$field.lte=$to-12-31&vote_count.gte=$votes&sort_by=vote_count.desc"))
                .filter { t -> t.key !in no && t.date?.let { it.isNotEmpty() && it <= today } == true }
        }
        val all = lists.flatten().distinctBy { it.key }
        (listOf(Rail("dubtop", "הכי פופולריים", all.sortedByDescending { it.votes }.take(20)), Rail("dubnew", "חדשים", all.filter { it.date!! >= recent }.sortedByDescending { it.date }.take(20))) +
            spans.zip(lists) { s, l -> Rail("dub${s.second}", s.first, l) }).filter { it.items.size >= 4 }
    }

    suspend fun category(f: Filter, k: Kind, page: Int): List<Title> {
        val no = Store.entries().filter { it.vote == Vote.disliked }.map { it.title.key }.toSet()
        val list = if (f == Filter.israeli && page == 1) Israel.titles(k) else Tmdb.discover(k, f.query(k), page).let { if (f == Filter.dubbed) grown(it) else it }
        return list.filter { it.key !in no }
    }
}
