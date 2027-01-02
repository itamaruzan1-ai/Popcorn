package com.ozan.popcorn

/** Which source starts by itself: what each add-on is good at, what the owner wants for a title, and whether a file is the right one. The same rules as on the phone. */

@Suppress("EnumEntryName") enum class AddonKind(val title: String) { collector("AIOStreams"), telegram("StreamGram"), other("תוסף אחר") }
@Suppress("EnumEntryName") enum class SourceRule(val title: String) { auto("אוטומטי"), collector("תמיד AIOStreams"), telegram("תמיד StreamGram"), dub("דיבוב עברי כשקיים") }

private val I = RegexOption.IGNORE_CASE
private fun r(p: String) = Regex(p, I)

/** What the names tell about the picture and the sound. */
data class Facts(val lines: Int, val hdr: String?, val codec: String?, val sound: String?, val tongues: Set<String>, val slow: Boolean, val imax: Boolean, val dub: Boolean, val bytes: Long?, val fake: Boolean) {
    val quality get() = when (lines) { 0 -> null; 2160 -> "4K"; else -> "${lines}p" }

    companion object {
        val video = r("""\.(mkv|mp4|avi|m4v|mov|ts|m2ts|wmv|webm|mpg)\b""")
        private val sharp = listOf(2160 to r("""\b(2160p?|4k|uhd)\b"""), 1440 to r("""\b1440p?\b"""), 1080 to r("""\b(1080[pi]?|fhd)\b"""), 720 to r("""\b720p?\b"""), 480 to r("""\b(576|480|360)p?\b"""))
        private val light = listOf("Dolby Vision" to r("""\b(dv|dovi|dolby[ .]?vision)\b"""), "HDR10+" to r("""\bhdr10(\+|plus)"""), "HDR" to r("""\bhdr"""))
        private val codecs = listOf("AV1" to r("""\bav1\b"""), "HEVC" to r("""\b(hevc|[hx][ .]?265)\b"""), "H.264" to r("""\b(avc|[hx][ .]?264)\b"""))
        private val sounds = listOf("Atmos" to r("""\batmos\b"""), "TrueHD" to r("""\btrue[ .-]?hd\b"""), "DTS" to r("""\bdts"""), "DD+" to r("""\b(ddp|dd\+|e-?ac-?3)"""))
        private val imaxed = r("""\bimax\b"""); private val slowly = r("""uncached|⏳|⬇|\bdownload\b|not ready""")
        private val dubbed = r("""מדובב|דיבוב לעברית|דיבוב עברי|דובר עברית|heb(rew)?[ .-]?dub|dub(bed)?[ .-]?heb"""); private val undubbed = r("""(לא|אינו|ללא) (מדובב|דיבוב)""")
        private val weight = r("""([0-9]+(?:[.,][0-9]+)?)\s*(TB|GB|MB|GiB|MiB|ג["״]ב|מ["״]ב)(?![A-Za-z])""")
        private val notice = r("""❌|🚫|⛔|⚠|\b(error|failed|expired|invalid|unauthorized|forbidden|rate ?limit(ed)?|not (available|found|configured)|no (streams|results|sources)|unavailable|tutorial|guide|configure|install|subscribe|donate)\b|שגיאה|הדרכה|מדריך|לא נמצא|לא זמין|אין תוצאות|פג תוקף|הרשמה""")
        private val written = r("""\b(hebrew|heb|english|eng|russian|rus|arabic)[ .-]?sub[a-z]*""")
        private val flags = mapOf("🇷🇺" to "ru", "🇬🇧" to "en", "🇺🇸" to "en", "🇦🇺" to "en", "🇨🇦" to "en", "🇫🇷" to "fr", "🇮🇹" to "it", "🇪🇸" to "es", "🇲🇽" to "es", "🇩🇪" to "de", "🇵🇱" to "pl", "🇧🇷" to "pt", "🇵🇹" to "pt",
            "🇮🇳" to "hi", "🇺🇦" to "uk", "🇮🇱" to "he", "🇯🇵" to "ja", "🇰🇷" to "ko", "🇨🇳" to "zh", "🇹🇼" to "zh", "🇹🇷" to "tr", "🇸🇦" to "ar", "🇨🇿" to "cs", "🇭🇺" to "hu")
        private val named = listOf("russian|rus|1x ?bet|lost ?film|hd ?rezka|rezka|new ?studio|ru ?dub|jaskier|alex ?film|cold ?film|baibako|kubik v kube|red ?head ?sound|le-?production|tvshows ?studio|idea ?film|kerob|mvo|dvo|megapeer|rutor|rutracker|kinozal|nnm-?club|selezen|seriya|d[ab] rus|dub ?rus" to "ru", "english|eng" to "en", "french|truefrench|vff|vfq|vostfr" to "fr", "italian|ita" to "it", "spanish|castellano|latino|esp" to "es", "german|ger" to "de",
            "polish|dubbing pl|lektor" to "pl", "hindi|tamil|telugu" to "hi", "ukrainian|ukr" to "uk", "hebrew|heb" to "he", "japanese|jpn" to "ja", "korean|kor" to "ko", "turkish|tur" to "tr", "portuguese|dublado" to "pt")
            .map { r("\\b(${it.first})\\b") to it.second }
        private val cyrillic = Regex("[\u0400-\u04FF]{3}"); private val several = r("""\b(multi|dual)([ ._-]?audio)?\b""")

        fun of(said: String): Facts {
            val t = said.replace('_', ' ')
            fun has(x: Regex) = x.containsMatchIn(t)
            val lines = sharp.firstOrNull { has(it.second) }?.first ?: 0; val dub = has(dubbed) && !has(undubbed)
            val bytes = weight.find(t)?.let { m ->
                val u = m.groupValues[2].lowercase(); val n = m.groupValues[1].replace(',', '.').toDoubleOrNull() ?: 0.0
                (n * (if ('t' in u) 1e12 else if ('g' in u || 'ג' in u) 1e9 else 1e6)).toLong().takeIf { it > 0 }
            }
            val tongues = HashSet<String>()
            if (dub) tongues += "he"
            flags.forEach { (f, c) -> if (f in t) tongues += c }
            val sound = written.replace(t, "")             // words on the screen are not the sound
            named.forEach { (w, c) -> if (w.containsMatchIn(sound)) tongues += c }
            if (has(cyrillic)) tongues += "ru"
            if (has(several)) tongues += "*"
            return Facts(lines, light.firstOrNull { has(it.second) }?.first, codecs.firstOrNull { has(it.second) }?.first, sounds.firstOrNull { has(it.second) }?.first, tongues,
                has(slowly), has(imaxed), dub, bytes, lines == 0 && bytes == null && !has(video) && has(notice))
        }
    }
}

/** Through which door a title was reached. Whoever comes from the page of the dubbed ones wants it dubbed, and whoever finds the same film among the cartoons
 *  wants the film itself. What was chosen by hand for a title is stronger than both. */
object Door {
    private fun mark(t: Title) = "door.${t.key}"
    fun forget(t: Title) = Prefs.put(mark(t), false)
    fun came(t: Title, dubbed: Boolean?) {
        if (dubbed == null) return
        if (dubbed) { if (Prefs.rule(t) == SourceRule.auto && Liked.mark(t)?.dub != false) { Prefs.put("rule.${t.key}", SourceRule.dub.name); Prefs.put(mark(t), true) } }
        else if (Prefs.flag(mark(t), false)) { Prefs.put("rule.${t.key}", SourceRule.auto.name); forget(t) }
    }
}

/** Sources that are tried together, before those of the next step. */
data class Step(val from: Set<String>, val dub: Boolean = false) {
    companion object {
        /** `hand`: what was chosen by hand goes on in the next episodes. */
        fun plan(addons: List<Pair<String, AddonKind>>, rule: SourceRule, lead: AddonKind, smart: Boolean, hand: Pair<String, Boolean>?): List<Step> {
            fun of(k: AddonKind) = addons.filter { it.second == k }.map { it.first }.toSet()
            val steps = ArrayList<Step>()
            hand?.let { steps += Step(setOf(it.first), it.second) }
            if (smart) {
                if (rule == SourceRule.dub) steps += Step(of(AddonKind.telegram), true)
                val first = when (rule) { SourceRule.collector -> AddonKind.collector; SourceRule.telegram -> AddonKind.telegram; else -> lead }
                steps += Step(of(first)); steps += Step(of(if (first == AddonKind.telegram) AddonKind.collector else AddonKind.telegram))
                addons.filter { it.second == AddonKind.other }.forEach { steps += Step(setOf(it.first)) }
            } else addons.forEach { steps += Step(setOf(it.first)) }
            return steps.filter { it.from.isNotEmpty() }
        }
    }
}

/** What a file's name says about which film or episode it is. */
object Naming {
    enum class Verdict { WRONG, UNCLEAR, RIGHT }

    /** Only letters and digits, with single spaces, also around it. */
    fun plain(s: String): String {
        val b = StringBuilder()
        for (c in s.lowercase()) { if (c in "'’׳\"״`" || c in '\u0591'..'\u05C7') continue; b.append(if (c.isLetterOrDigit()) c else ' ') }
        return " " + b.split(' ').filter { it.isNotEmpty() }.joinToString(" ") + " "
    }

    private val sE = r("""(?<![a-z0-9])s(\d{1,2})[ -]*e(\d{1,3})(?:[ -]*e(\d{1,3})|-(\d{1,3})(?![0-9p]))?"""); private val x = r("""(?<![a-z0-9])(\d{1,2})x(\d{2,3})(?![0-9])""")
    private val hebrew = r("""(?:עונה|(?<![א-ת])ע)[ '׳]*(\d{1,2})[ ,-]*(?:פרק|פ)(?:ים)?[ '׳]*(\d{1,3})(?:-(\d{1,3})(?![0-9p]))?""")
    private val alone = r("""פרק[ ]*(\d{1,3})(?![0-9p])"""); private val aloneToo = r("""(?<![a-z0-9])(?:ep|episode) ?(\d{1,3})(?![0-9p])"""); private val whole = r("""(?:עונה|season|(?<![a-z0-9])s) ?(\d{1,2})(?![0-9])""")

    /** S01E01, S01E01-E03, 1x01, עונה 1 פרק 1, ע1פ1. */
    fun episode(name: String): Pair<Int?, IntRange>? {
        val s = name.replace('_', ' ').replace('.', ' ')
        fun range(a: Int, b: Int?) = if (b != null && b > a) a..b else a..a
        sE.find(s)?.groupValues?.let { g -> return g[1].toInt() to range(g[2].toInt(), g[3].toIntOrNull() ?: g[4].toIntOrNull()) }
        x.find(s)?.groupValues?.let { g -> return g[1].toInt() to range(g[2].toInt(), null) }
        hebrew.find(s)?.groupValues?.let { g -> return g[1].toInt() to range(g[2].toInt(), g[3].toIntOrNull()) }
        (alone.find(s) ?: aloneToo.find(s))?.groupValues?.let { g -> return null to range(g[1].toInt(), null) }
        return null
    }

    fun check(file: String, names: List<String>, year: Int?, season: Int?, episode: Int?): Verdict {
        val text = plain(file); val known = names.map(::plain).filter { it.length > 2 }.toSet(); val hit = known.any { it in text }
        if (season != null && episode != null) {
            val e = episode(file) ?: return if (whole.find(file.replace('_', ' ').replace('.', ' '))?.groupValues?.get(1)?.toIntOrNull()?.let { it != season } == true) Verdict.WRONG else Verdict.UNCLEAR
            if (episode !in e.second || (e.first != null && e.first != season)) return Verdict.WRONG
            return if (hit && (e.first != null || season == 1)) Verdict.RIGHT else Verdict.UNCLEAR
        }
        if (episode(file)?.first != null) return Verdict.WRONG
        // A year in the name of the film itself says nothing.
        val own = known.flatMap { it.split(' ') }.mapNotNull { it.toIntOrNull() }.toSet()
        val years = text.split(' ').mapNotNull { if (it.length == 4) it.toIntOrNull() else null }.filter { it in 1921..2099 && it !in own }
        if (year != null && years.isNotEmpty() && years.none { kotlin.math.abs(it - year) <= 1 }) return Verdict.WRONG
        if (!hit) return Verdict.UNCLEAR
        // "Shrek 2" is not "Shrek".
        if (years.isEmpty() && known.all { it !in text || Regex(Regex.escape(it) + "([2-9]|ii|iii|iv) (?![01] )", I).containsMatchIn(text) }) return Verdict.WRONG
        return Verdict.RIGHT
    }

    /** The right ones first, of them the sharpest, of those the largest. */
    fun ordered(l: List<Source>): List<Source> = l.sortedWith(compareByDescending<Source> { it.verdict.ordinal }.thenByDescending { it.facts.lines }.thenByDescending { it.bytes ?: 0 })
}

object Tongue {
    private val known = mapOf("heb" to "he", "iw" to "he", "hebrew" to "he", "עברית" to "he", "eng" to "en", "english" to "en", "ara" to "ar", "arabic" to "ar", "rus" to "ru", "russian" to "ru", "fre" to "fr", "fra" to "fr",
        "spa" to "es", "ger" to "de", "deu" to "de", "ita" to "it", "por" to "pt", "jpn" to "ja", "kor" to "ko", "chi" to "zh", "zho" to "zh", "cn" to "zh", "yue" to "zh", "cmn" to "zh", "nb" to "no", "nn" to "no", "nob" to "no", "nor" to "no",
        "tl" to "fil", "hin" to "hi", "tur" to "tr", "pol" to "pl", "dut" to "nl", "nld" to "nl", "swe" to "sv", "dan" to "da", "fin" to "fi", "tha" to "th", "ukr" to "uk", "cze" to "cs", "ces" to "cs", "hun" to "hu", "gre" to "el", "ell" to "el",
        "ind" to "id", "in" to "id", "vie" to "vi", "rum" to "ro", "ron" to "ro")
    fun code(s: String?): String {
        val l = (s ?: "").lowercase().trim()
        known[l]?.let { return it }
        val short = l.takeWhile { it.isLetter() }
        return known[short] ?: if (short.length >= 2) short else l
    }
    fun name(code: String): String = if (code.isEmpty() || code == "und") "לא ידוע" else java.util.Locale(code).getDisplayLanguage(java.util.Locale("he")).ifEmpty { code }
}
