package com.ozan.popcorn

/** Which file of words belongs to this very video. Sites send a message in place of the file when something went wrong there, and the same film
 *  comes in many versions, each with other times. The same rules as on the phone. */
object Fitting {
    /** null: not the words of any film. Otherwise the more the better. `length` 0: not known yet. */
    fun judge(cues: List<Cue>, language: String, length: Double): Double? {
        val end = cues.lastOrNull()?.to ?: return null
        val least = if (length > 600.0 || length == 0.0) 15 else 3
        if (least > cues.size) return null           // a message, or only the songs
        val letters = when (language) { "he" -> '\u05D0'..'\u05EA'; "ar" -> '\u0621'..'\u064A'; else -> null }
        if (letters != null && cues.count { c -> c.text.any { it in letters } } < cues.size * 0.3) return null
        if (length <= 600) return 0.0
        val part = end / length
        // Later than the end of the film: a longer version, or another film. Long before it: only half.
        return if (part > 1.04 || part < 0.6) -8.0 else if (part < 0.8) -1.0 else 2.0
    }

    private fun words(s: String) = s.lowercase().split(Regex("[^\\p{L}\\p{N}]+")).filter { it.isNotEmpty() }
    private val kinds = listOf("disc" to setOf("bluray", "blu", "bdrip", "brrip", "bdremux", "remux", "uhd", "bd"), "web" to setOf("web", "webrip", "webdl", "amzn", "nf", "dsnp", "hmax", "atvp", "max", "itunes"),
        "tv" to setOf("hdtv", "pdtv", "dsr"), "dvd" to setOf("dvdrip", "dvd", "dvdr"), "cam" to setOf("cam", "hdcam", "ts", "telesync", "hdts"))
    private val cuts = listOf("extended", "unrated", "directors", "theatrical", "imax", "remastered", "uncut")
    private fun kind(w: Set<String>) = kinds.firstOrNull { k -> k.second.any { it in w } }?.first
    private val part = Regex("s\\d{1,2}e\\d{1,3}")

    private val bad = Regex("\\b(hd|cam)[ ._-]?rip\\b|screener|\\bscr\\b|leaked|telecine|\\bhdtc\\b", RegexOption.IGNORE_CASE)
    /** Filmed in a cinema, or leaked before its time. What is found in Hebrew for those is mostly bad. */
    fun leaked(video: String) = kind(words(video).toSet()) == "cam" || bad.containsMatchIn(video)
    private val sound = Regex("^\\s*[\\[(♪][^\\n]*[\\])♪]\\s*$")
    /** Why this Hebrew isn't good enough. null: it is. `share`: how many of its lines begin where the film has one; null when nobody knows. */
    fun poor(he: List<Cue>, en: List<Cue>, length: Double, share: Double?, leaked: Boolean): String? {
        // What only describes sounds is mostly left out in Hebrew, and that is fine.
        val said = en.count { !sound.matches(it.text) }
        if (said > 60 && he.size < said * 0.55) return "יש מעט מאוד כתוביות בעברית"
        val end = he.lastOrNull()?.to
        if (end != null && length > 1200) {
            if (end < length * 0.75 && (en.lastOrNull()?.to ?: 0.0) > length * 0.82) return "הכתוביות בעברית נגמרות באמצע"
            if (share == null && end > length * 1.04) return "הכתוביות בעברית לא מתאימות לגרסה הזאת"
        }
        if (share != null && share < 0.6) return "הכתוביות בעברית לא מתאימות לגרסה הזאת"
        if (he.count { c -> c.text.any { it in '\u05D0'..'\u05EA' } } < he.size * 0.75) return "חלק מהכתוביות לא בעברית"
        return if (leaked && share == null) "בסרט מודלף הכתוביות בעברית לרוב חלשות" else null
    }

    /** How much the name of the words is like the name of the video: the same release has the same times. */
    fun alike(words: String?, video: String?): Double {
        if (words == null || video == null) return 0.0
        val a = words(words); val b = words(video.replace(Regex("\\.[A-Za-z0-9]{2,4}$"), "")); val x = a.toSet(); val y = b.toSet()
        if (a.size < 3 || b.size < 3) return 0.0
        var s = 5.0 * x.count { it in y } / minOf(x.size, y.size)
        b.last().let { g -> if (g.length > 2 && g.toIntOrNull() == null && g in x) s += 5 }          // whoever made the release signs at its end
        val k = kind(x); val v = kind(y); if (k != null && v != null) s += if (k == v) 3 else -2
        cuts.forEach { if ((it in x) != (it in y)) s -= 1.5 }
        val p = a.firstOrNull(part::matches); val q = b.firstOrNull(part::matches); if (p != null && q != null && p != q) s -= 20
        return s
    }
}
