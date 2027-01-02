package com.ozan.popcorn

import android.content.Context
import android.graphics.Color
import org.json.JSONArray
import org.json.JSONObject

/** Streaming services, their brands and shelves; data lives in assets/hubs.json. */
class Shelf(val title: String, val source: JSONObject, val kind: Kind?) { val isNew get() = source.optString("service") == "@new" }
class Brand(val id: String, val title: String, private val movies: JSONObject?, private val series: JSONObject?, val logo: List<String>?, val colored: Boolean, val shelves: List<Shelf>) {
    fun source(k: Kind) = if (k.movies) movies else series
}
class Hub(val id: String, val title: String, val tint: Int, val brands: List<Brand>, private val movies: List<Shelf>, private val series: List<Shelf>) {
    fun shelves(k: Kind) = (if (k.movies) movies else series).filter { it.title != "אנימה" || Filter.animeOn }
}
class Service(val title: String, val ids: List<Int>, val names: List<String>, val networks: String, val chart: Pair<String, String>?)

object Catalog {
    lateinit var hubs: List<Hub>
    lateinit var israel: JSONObject
    private lateinit var genres: JSONObject
    private lateinit var hand: JSONObject
    /** Israeli shelves that were put together by hand, with what the film database says of each title. */
    fun israeli(k: Kind, vararg ids: String): List<Rail> {
        val all = hand.optJSONArray(k.tmdb)?.let { l -> (0 until l.length()).map { l.getJSONArray(it) }.associateBy { it.getString(0) } } ?: return emptyList()
        return ids.mapNotNull { id -> all[id]?.let { r -> Rail("il-$id", r.getString(1), r.getJSONArray(2).objects().mapNotNull { Title.of(it, k) }) }?.takeIf { it.items.size >= 4 } }
    }
    /** The shelves that only this genre has: a name, and what stands there. */
    fun own(f: Filter, k: Kind): List<Pair<String, String>> = genres.optJSONObject(f.name)?.optJSONArray(k.id)?.let { l -> (0 until l.length()).map { l.getJSONArray(it).let { p -> p.getString(0) to p.getString(1) } } } ?: emptyList()

    val services = mapOf(
        "netflix" to Service("Netflix", listOf(8), listOf("netflix"), "213", "netflix" to "il"),
        "apple" to Service("Apple TV", listOf(350), listOf("apple tv+", "apple tv plus"), "2552", "apple" to "il"),
        "hbo" to Service("HBO Max", listOf(1899), listOf("hbo max", "max"), "49|3186", "hbo" to "il"),
        "disney" to Service("Disney+", listOf(337), listOf("disney+", "disney plus"), "2739", "disney" to "us"),
        "prime" to Service("Prime Video", listOf(9), listOf("amazon prime video"), "1024", "prime" to "il"),
        "mgm" to Service("MGM+", listOf(34), listOf("mgm+", "mgm plus"), "6219|922", null),
        "paramount" to Service("Paramount+", listOf(2303), listOf("paramount+", "paramount plus", "paramount plus premium", "paramount plus essential"), "4330", "paramount" to "us"),
        "hulu" to Service("Hulu", listOf(15), listOf("hulu"), "453|88", "hulu" to "us"),
        "peacock" to Service("Peacock", listOf(386, 387), listOf("peacock premium", "peacock premium plus"), "3353", "peacock" to "us"),
    )

    fun init(c: Context) {
        fun read(n: String) = c.assets.open(n).bufferedReader().use { it.readText() }
        fun kind(s: String?) = when (s) { "movie" -> Kind.MOVIE; "series" -> Kind.SERIES; else -> null }
        fun shelves(a: JSONArray?) = a?.objects()?.map { Shelf(it.optString("t"), it.getJSONObject("s"), kind(it.text("k"))) } ?: emptyList()
        hubs = JSONArray(read("hubs.json")).objects().map { h ->
            val t = h.getJSONArray("tint")
            Hub(h.optString("id"), h.optString("title"), Color.rgb((t.optDouble(0) * 255).toInt(), (t.optDouble(1) * 255).toInt(), (t.optDouble(2) * 255).toInt()),
                h.optJSONArray("brands")?.objects()?.map { b ->
                    Brand(b.optString("id"), b.optString("title"), b.optJSONObject("movies"), b.optJSONObject("series"), b.optJSONArray("logo")?.strings(),
                        b.optBoolean("colored"), shelves(b.optJSONArray("shelves")))
                } ?: emptyList(), shelves(h.optJSONArray("movies")), shelves(h.optJSONArray("series")))
        }
        israel = JSONObject(read("israel.json")); genres = JSONObject(read("genres.json")); hand = JSONObject(read("israel-shelves.json"))
    }

    fun hub(id: String) = hubs.first { it.id == id }

    const val israeliKnown = "with_origin_country=IL&with_original_language=he&without_genres=10763,10767&sort_by=vote_count.desc&vote_count.gte=4"
    const val israeliHot = "with_origin_country=IL&with_original_language=he&without_genres=10763,10767&sort_by=popularity.desc&vote_count.gte=8"

    val order = listOf("mine", "you", "like", "athome", "soon", "top10", "buzz", "wish", "moods", "netflix", "apple", "he", "hbo", "fresh", "disney", "mgm",
        "best", "prime", "paramount", "gems", "again", "hulu", "peacock", "genres")

    fun wishes(k: Kind) = if (k.movies) listOf(
        "אקשן בלי הפסקה" to "with_genres=28&without_genres=16&sort_by=popularity.desc&vote_count.gte=800&vote_average.gte=6.4",
        "יוצאים להרפתקה" to "with_genres=12&sort_by=popularity.desc&vote_count.gte=800&vote_average.gte=6.5",
        "נוסטלגיה" to "primary_release_date.gte=1985-01-01&primary_release_date.lte=2005-12-31&sort_by=vote_count.desc&vote_average.gte=6.8",
    ) else listOf(
        "אקשן בלי הפסקה" to "with_genres=10759&without_genres=16,10765&sort_by=popularity.desc&vote_count.gte=200&vote_average.gte=6.8",
        "יוצאים להרפתקה" to "with_genres=10759,10765&without_genres=16&sort_by=popularity.desc&vote_count.gte=200&vote_average.gte=6.8",
        "נוסטלגיה" to "first_air_date.gte=1988-01-01&first_air_date.lte=2007-12-31&without_genres=10767,10763&sort_by=vote_count.desc&vote_average.gte=7",
    )

    /** Four of these a day, others tomorrow. */
    fun moods(k: Kind): List<Pair<String, String>> {
        val m = "&sort_by=popularity.desc&vote_count.gte=600&vote_average.gte=6.3"
        val s = "&sort_by=popularity.desc&vote_count.gte=150&vote_average.gte=6.8"
        return if (k.movies) listOf(
            "סרט שכל המשפחה תאהב" to "with_genres=10751&without_genres=27$m", "זה באמת קרה" to "with_keywords=9672$m", "השוד המושלם" to "with_keywords=10051$m",
            "קומדיה רומנטית לערב" to "with_genres=35,10749$m", "לשרוד בכל מחיר" to "with_keywords=10349$m", "קופצים בזמן" to "with_keywords=4379$m",
            "סוכנים וריגול" to "with_keywords=470$m", "פחות משעה וארבעים" to "with_runtime.gte=70&with_runtime.lte=100&without_genres=16,99$m",
            "עולם אחרי הסוף" to "with_keywords=4565$m", "מי הרוצח?" to "with_genres=9648,53$m", "ערב אימה" to "with_genres=27$m",
            "סרט שאפשר לראות עם ההורים" to "with_genres=35,18&without_genres=27,53,80&certification_country=US&certification.lte=PG-13$m",
            "יקרה או לא יקרה?" to "with_genres=10749,18$m", "צחוק מובטח" to "with_genres=35&without_genres=16,10749$m",
        ) else listOf(
            "מתחילים ומסיימים בסוף שבוע" to "with_type=2$s", "קומדיות קצרות לפני השינה" to "with_genres=35&with_runtime.lte=32&without_genres=16$s",
            "מי הרוצח?" to "with_genres=80,9648$s", "עולמות אחרים" to "with_genres=10765$s", "זה באמת קרה" to "with_keywords=9672$s",
            "סוכנים וריגול" to "with_keywords=470$s", "דרמות שנכנסות ללב" to "with_genres=18&without_genres=80,10765,9648,16$s",
            "רוצחים סדרתיים" to "with_keywords=10714$s", "משפחה לא בוחרים" to "with_genres=35,10751&without_genres=16$s",
            "סדרות אמריקאיות" to "with_origin_country=US&without_genres=16,10767,10763,10764$s",
            "סדרות בריטיות" to "with_origin_country=GB&without_genres=16,10767,10763,10764$s", "יקרה או לא יקרה?" to "with_keywords=9840&without_genres=16$s",
        )
    }
}

enum class Filter(val icon: Int, val title: String) {
    israeli(R.drawable.ic_israeli, "ישראלי"), dubbed(R.drawable.ic_dubbed, "מדובבים"), comedy(R.drawable.ic_comedy, "קומדיה"), horror(R.drawable.ic_horror, "אימה"), action(R.drawable.ic_action, "אקשן"), thriller(R.drawable.ic_thriller, "מתח"),
    crime(R.drawable.ic_crime, "פשע"), romance(R.drawable.ic_romance, "רומנטי"), scifi(R.drawable.ic_scifi, "מדע בדיוני"), animation(R.drawable.ic_animation, "מצוירים"), anime(R.drawable.ic_anime, "אנימה"), family(R.drawable.ic_family, "משפחה"),
    drama(R.drawable.ic_drama, "דרמה"), adventure(R.drawable.ic_adventure, "הרפתקאות"), war(R.drawable.ic_war, "מלחמה"), documentary(R.drawable.ic_documentary, "דוקו"), fresh(R.drawable.ic_fresh, "חדשים"), classic(R.drawable.ic_classic, "קלאסיקות"), short(R.drawable.ic_short, "קצרים");

    companion object {
        /** He doesn't care for anime, so it is there only when the settings say so. */
        val animeOn get() = Prefs.flag("anime", false)
        /** In the order the owner gave them. What is new since then stands at the end. */
        var order: List<Filter>
            get() { val said = Prefs.text("genreOrder", "").split(",").mapNotNull { n -> entries.firstOrNull { it.name == n } }; return (said + entries.filter { it !in said }).filter { it != anime || animeOn } }
            set(l) = Prefs.put("genreOrder", if (l.filter { it != anime } == entries.filter { it != anime } && (!animeOn || l == entries.toList())) "" else l.joinToString(",") { it.name })
    }

    /** The color over its picture. */
    val tint get() = android.graphics.Color.HSVToColor(floatArrayOf((ordinal * 137.5f + 255f) % 360f, 0.62f, 0.34f))

    /** The light that lies over its page, far from bright. */
    val mood get() = android.graphics.Color.parseColor(when (this) {
        israeli -> "#1F5FD0"; dubbed -> "#E08A1E"; comedy -> "#E0A11E"; horror -> "#B3121D"; action -> "#E0561B"; thriller -> "#1E7F8C"; crime -> "#5A6B85"; romance -> "#D13A78"
        scifi -> "#3A5BE0"; animation -> "#1FA37A"; anime -> "#C2417F"; family -> "#3FA34D"; drama -> "#8A5A3C"; adventure -> "#B8862B"; war -> "#6E7A3A"; documentary -> "#2F8F9E"; fresh -> "#7A3FD6"; classic -> "#A67C45"; short -> "#4D7BD1"
    })

    fun query(k: Kind): String {
        val m = k.movies
        val floor = if (m) "&sort_by=popularity.desc&vote_count.gte=400&vote_average.gte=6.3" else "&sort_by=popularity.desc&vote_count.gte=120&vote_average.gte=6.8"
        fun g(a: Int, b: Int) = "with_genres=${if (m) a else b}$floor"
        return when (this) {
            israeli -> Catalog.israeliKnown
            dubbed -> if (m) "with_genres=16&with_companies=3|6125|521|6704|2251|9383&sort_by=popularity.desc&vote_count.gte=300"
                else "with_genres=16&with_networks=54|13|44&sort_by=popularity.desc&vote_count.gte=30"
            comedy -> g(35, 35)
            horror -> if (m) "with_genres=27&sort_by=popularity.desc&vote_count.gte=300&vote_average.gte=6" else "with_keywords=315058$floor"
            action -> g(28, 10759); thriller -> g(53, 9648); crime -> g(80, 80)
            romance -> if (m) "with_genres=10749$floor" else "with_keywords=9840$floor"
            scifi -> g(878, 10765); animation -> g(16, 16)
            anime -> "with_keywords=210024$floor"
            family -> g(10751, 10751); drama -> g(18, 18); adventure -> g(12, 10759); war -> g(10752, 10768)
            documentary -> if (m) "with_genres=99&sort_by=popularity.desc&vote_count.gte=60&vote_average.gte=6.8" else "with_genres=99&sort_by=popularity.desc&vote_count.gte=30&vote_average.gte=7"
            fresh -> if (m) "primary_release_date.gte=${day(-300)}&sort_by=popularity.desc&vote_count.gte=80&vote_average.gte=6"
                else "first_air_date.gte=${day(-300)}&sort_by=popularity.desc&vote_count.gte=30&vote_average.gte=6.5"
            classic -> if (m) "primary_release_date.lte=1999-12-31&sort_by=vote_count.desc&vote_average.gte=7" else "first_air_date.lte=2004-12-31&sort_by=vote_count.desc&vote_average.gte=7.5"
            short -> if (m) "with_runtime.gte=60&with_runtime.lte=98&sort_by=popularity.desc&vote_count.gte=400&vote_average.gte=6.4" else "with_runtime.gte=10&with_runtime.lte=32$floor"
        }
    }
}
