package com.ozan.popcorn

import org.json.JSONObject

/** Whoever leaves the source that began by itself for another one, and stays with it, tells what is good here. The same rules as on the phone. */
object Liked {
    private fun kept(k: String) = runCatching { JSONObject(Prefs.text(k, "{}")) }.getOrDefault(JSONObject())
    private val titles by lazy { kept("likedTitles") }
    private val traits by lazy { kept("likedTraits") }

    /** The add-on is written by its name: its address may hold a personal key. */
    class Mark(val file: String, val group: String?, val addon: String, val lines: Int, val dub: Boolean)
    fun mark(t: Title): Mark? = titles.optJSONObject(t.key)?.let { Mark(it.optString("file"), it.text("group"), it.optString("addon"), it.optInt("lines"), it.optBoolean("dub")) }

    fun learn(t: Title, s: Source) {
        // The same one again says nothing new about what is liked in general.
        if (mark(t)?.file != s.file) {
            traits.keys().asSequence().toList().forEach { k -> val v = traits.optDouble(k, 0.0) * 0.97; if (v > 0.3) traits.put(k, v) else traits.remove(k) }
            kinds(s).forEach { traits.put(it, traits.optDouble(it, 0.0) + 1) }
        }
        titles.put(t.key, JSONObject().put("file", s.file).put("group", s.group ?: "").put("addon", s.addon).put("lines", s.facts.lines).put("dub", s.facts.dub).put("at", System.currentTimeMillis()))
        if (titles.length() > 250) titles.keys().asSequence().toList().sortedBy { titles.optJSONObject(it)?.optLong("at") ?: 0 }.take(50).forEach(titles::remove)
        Prefs.put("likedTitles", titles.toString()); Prefs.put("likedTraits", traits.toString())
    }
    /** How much it is like what was chosen by hand before. */
    fun bonus(s: Source): Double = minOf(8.0, kinds(s).sumOf { minOf(4.0, traits.optDouble(it, 0.0) * 1.5) })

    private fun kinds(s: Source) = listOfNotNull(team(s.file)?.let { "team:$it" }, s.facts.hdr?.let { "hdr:$it" }, s.facts.codec?.let { "codec:$it" }, "from:${s.addon}")
    private val end = Regex("\\.[A-Za-z0-9]{2,4}$"); private val sign = Regex("-([A-Za-z0-9]{2,15})$")
    /** "Film.2023.2160p.WEB-DL-CMRG.mkv": whoever made it signs at the end. */
    private fun team(file: String) = sign.find(file.replace(end, ""))?.groupValues?.get(1)?.lowercase()?.takeIf { it !in setOf("dl", "rip", "ray", "hd", "ma") }
}
