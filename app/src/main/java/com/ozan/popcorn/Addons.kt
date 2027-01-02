package com.ozan.popcorn

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.TimeUnit

/** An add-on: the address of its manifest, and what the manifest says it gives. */
data class Addon(val address: String, val name: String, val manifest: String, val on: Boolean, val role: AddonKind?, val resources: List<Resource>) {
    data class Resource(val name: String, val types: List<String>, val prefixes: List<String>)

    /** By the name in its manifest, which stays when the shown name is changed. What the owner said comes first. */
    val kind: AddonKind get() = role ?: listOf(manifest, address.substringAfter("//").substringBefore("/"), name).map { it.lowercase() }.firstNotNullOfOrNull {
        when { "aiostreams" in it -> AddonKind.collector; "streamgram" in it || "telegram" in it -> AddonKind.telegram; else -> null }
    } ?: AddonKind.other

    /** The first of these ids that the add-on knows. */
    fun pick(resource: String, type: String, ids: List<String>): String? {
        for (r in resources) {
            if (r.name != resource || (r.types.isNotEmpty() && type !in r.types)) continue
            if (r.prefixes.isEmpty()) return ids.firstOrNull()
            ids.firstOrNull { id -> r.prefixes.any { id.startsWith(it) } }?.let { return it }
        }
        return null
    }

    fun json(): JSONObject = JSONObject().put("address", address).put("name", name).put("manifest", manifest).put("on", on).put("role", role?.name ?: "")
        .put("resources", JSONArray(resources.map { JSONObject().put("name", it.name).put("types", JSONArray(it.types)).put("prefixes", JSONArray(it.prefixes)) }))

    companion object {
        fun saved(j: JSONObject) = Addon(j.optString("address"), j.optString("name"), j.optString("manifest"), j.optBoolean("on", true),
            AddonKind.entries.firstOrNull { it.name == j.optString("role") },
            j.optJSONArray("resources")?.objects()?.map { Resource(it.optString("name"), it.optJSONArray("types")?.strings() ?: emptyList(), it.optJSONArray("prefixes")?.strings() ?: emptyList()) } ?: emptyList())

        /** What a manifest says. null: nothing that can be used here. */
        fun read(address: String, j: JSONObject): Addon? {
            val types = j.optJSONArray("types")?.strings() ?: emptyList(); val prefixes = j.optJSONArray("idPrefixes")?.strings() ?: emptyList()
            val all = j.optJSONArray("resources") ?: return null
            val mine = (0 until all.length()).mapNotNull { i ->
                when (val r = all.get(i)) {
                    is String -> Resource(r, types, prefixes)
                    is JSONObject -> Resource(r.optString("name"), r.optJSONArray("types")?.strings() ?: types, r.optJSONArray("idPrefixes")?.strings() ?: prefixes)
                    else -> null
                }
            }.filter { it.name == "stream" || it.name == "subtitles" }
            if (mine.isEmpty()) return null
            return Addon(address, j.text("name") ?: address.substringAfter("//").substringBefore("/"), j.optString("id"), true, null, mine)
        }

        /** What people paste: stremio://, a page that ends in /configure, or the manifest itself. */
        fun address(text: String): String? {
            var s = text.trim()
            if (s.lowercase().startsWith("stremio://")) s = "https://" + s.drop(10)
            if (!s.lowercase().startsWith("http://") && !s.lowercase().startsWith("https://")) return null
            s = s.substringBefore('#')
            val query = s.substringAfter('?', ""); var path = s.substringBefore('?').trimEnd('/')
            if (path.substringAfter("//").isEmpty()) return null
            path = path.removeSuffix("/configure")
            if (!path.endsWith("/manifest.json")) path += "/manifest.json"
            return path + if (query.isEmpty()) "" else "?$query"
        }
    }
}

/** A file of words that an add-on offers. */
/** `release`: all that was said about it, mostly the name of the file it was made for. */
data class OuterWords(val url: String, val language: String, val name: String?, val addon: String, val release: String? = null) {
    /** Translated here, and not a file that can be fetched. */
    val made get() = url.startsWith(MADE)
    companion object { const val MADE = "popcorn-words:" }
}

/** One playable source of a title. */
data class Source(
    val id: String, val addon: String, val from: String, val kind: AddonKind, val url: String, val headers: Map<String, String>, val title: String, val detail: String,
    val filename: String?, val size: Long?, val hash: String?, val group: String?, val words: List<OuterWords>, val facts: Facts, val verdict: Naming.Verdict = Naming.Verdict.RIGHT,
) {
    val bytes get() = size ?: facts.bytes
    /** The line that names the file. */
    val file: String get() = filename ?: detail.lines().filter { it.isNotBlank() }.let { l -> l.firstOrNull { Facts.video.containsMatchIn(it) } ?: l.firstOrNull() } ?: title

    fun json(): JSONObject = JSONObject().put("url", url).put("headers", JSONObject(headers as Map<*, *>)).put("name", title).put("detail", detail).put("file", filename ?: "").put("size", size ?: 0L)
        .put("hash", hash ?: "").put("group", group ?: "").put("from", from).put("addon", addon)

    companion object {
        /** As a stream in an add-on's answer. */
        fun of(o: JSONObject, a: Addon, n: Int): Source? {
            val url = o.text("url")?.takeIf { it.startsWith("http://") || it.startsWith("https://") } ?: return null
            val hints = o.optJSONObject("behaviorHints") ?: JSONObject()
            val name = o.text("name") ?: a.name; val detail = o.text("description") ?: o.text("title") ?: ""; val file = hints.text("filename")
            val h = hints.optJSONObject("proxyHeaders")?.optJSONObject("request")
            return Source("${a.address}#$n", a.name, a.address, a.kind, url, h?.keys()?.asSequence()?.associateWith { h.optString(it) } ?: emptyMap(), name, detail, file,
                hints.optLong("videoSize").takeIf { it > 0 }, hints.text("videoHash"), hints.text("bingeGroup"), words(o.optJSONArray("subtitles"), a.name), Facts.of("$name $detail ${file ?: ""}"))
        }

        /** As the phone sends the one that plays there. */
        fun sent(o: JSONObject, addons: List<Addon>): Source? {
            val url = o.text("url")?.takeIf { it.startsWith("http://") || it.startsWith("https://") } ?: return null
            val a = addons.firstOrNull { it.address == o.optString("from") }; val h = o.optJSONObject("headers")
            val name = o.optString("name"); val detail = o.optString("detail"); val file = o.text("file")
            return Source("phone#$url", o.text("addon") ?: a?.name ?: "האייפון", a?.address ?: "phone", a?.kind ?: AddonKind.other, url, h?.keys()?.asSequence()?.associateWith { h.optString(it) } ?: emptyMap(),
                name, detail, file, o.optLong("size").takeIf { it > 0 }, o.text("hash"), o.text("group"), words(o.optJSONArray("subtitles"), a?.name ?: ""), Facts.of("$name $detail ${file ?: ""}"))
        }

        fun words(l: JSONArray?, addon: String) = l?.objects()?.mapNotNull { o ->
            o.text("url")?.let { OuterWords(it, Tongue.code(o.text("lang") ?: o.optString("language")), o.text("label") ?: o.text("title"), addon, listOfNotNull(o.text("label"), o.text("title"), o.text("id")).maxByOrNull { it.length }) }
        } ?: emptyList()
    }
}

/** The owner's choices for the player. */
object Prefs {
    private lateinit var d: SharedPreferences
    private lateinit var own: File
    fun init(c: Context) { d = c.getSharedPreferences("player", Context.MODE_PRIVATE); own = File(c.noBackupFilesDir, "words-mine.font"); if (flag("moodHeavy", false)) { put("moodHeavy", false); put("moodKind", "scene") } }

    /** A font the owner chose on the phone. It is his, and stays here. */
    val mine: File? get() = own.takeIf { it.exists() }
    fun font(b64: String) {
        if (b64.isEmpty()) { own.delete(); if (text("wordsLook", "clean") == "mine") put("wordsLook", "clean"); return }
        val b = runCatching { android.util.Base64.decode(b64, android.util.Base64.DEFAULT) }.getOrNull()?.takeIf { it.size in 1000..2_000_000 } ?: return
        val t = File(own.path + ".new"); t.writeBytes(b)
        if (runCatching { android.graphics.Typeface.Builder(t).build() }.getOrNull() == null) { t.delete(); return }
        if (t.renameTo(own)) put("wordsLook", "mine")
    }
    fun text(k: String, usual: String) = d.getString(k, usual) ?: usual
    fun flag(k: String, usual: Boolean) = d.getBoolean(k, usual)
    fun number(k: String, usual: Int) = d.getInt(k, usual)
    fun put(k: String, v: Any) = d.edit().apply { when (v) { is Boolean -> putBoolean(k, v); is Int -> putInt(k, v); is Float -> putFloat(k, v); else -> putString(k, v.toString()) } }.apply()

    val language get() = text("subtitleLanguage", "he")
    val most get() = number("mostLines", 2160)
    val jump get() = number("jump", 10)
    val next get() = flag("autoNext", true)
    val original get() = flag("originalSound", true)
    val wrongSound get() = text("wrongSound", "").split("\n").filter { it.isNotEmpty() }
    val sync get() = flag("autoSync", true)
    val translates get() = flag("autoTranslate", false)
    val smart get() = flag("smartSources", true)
    val patience get() = number("smartWait", 8)
    val imax get() = flag("preferImax", true)
    val size get() = number("wordsSize", 100)
    val face get() = text("wordsLook", "clean").let { if (it == "mine" && mine == null) "clean" else it }
    private val faces get() = (mine?.let { listOf("mine" to (nameOf(it) ?: "הגופן שלי")) } ?: emptyList()) + listOf("clean" to "Popcorn Words", "arial" to "Liberation Sans", "system" to "Noto Sans", "heebo" to "Heebo", "rubik" to "Rubik")
    val faceName get() = faces.firstOrNull { it.first == face }?.second ?: faces[0].second
    val nextFace get() = faces[(faces.indexOfFirst { it.first == face } + 1) % faces.size].first
    /** The name that is written in the file of a font. */
    private fun nameOf(f: File): String? { named?.takeIf { it.first == f.lastModified() }?.let { return it.second }; return runCatching {
        val b = f.readBytes()
        fun n(i: Int) = ((b[i].toInt() and 255) shl 8) or (b[i + 1].toInt() and 255)
        fun l(i: Int) = (n(i) shl 16) or n(i + 2)
        val at = (0 until n(4)).map { 12 + 16 * it }.first { String(b, it, 4) == "name" }.let { l(it + 8) }; val words = at + n(at + 4)
        (0 until n(at + 2)).map { at + 6 + 12 * it }.filter { n(it + 6) == 1 }.sortedByDescending { n(it) == 3 && n(it + 4) == 0x409 }.firstNotNullOfOrNull { r ->
            String(b, words + n(r + 10), n(r + 8), if (n(r) == 1) Charsets.ISO_8859_1 else Charsets.UTF_16BE).trim().takeIf { it.isNotEmpty() } }
    }.getOrNull().also { named = f.lastModified() to it } }
    private var named: Pair<Long, String?>? = null

    // MARK: how the words look
    /** How thick the dark edge is, in thousandths of the height. By itself it goes with the font. */
    val edge get() = number("wordsEdge", -1).let { if (it >= 0) it else if (face == "clean" || face == "mine") 70 else 160 }
    val tones = listOf("לבן" to 0xFFFFFFFF.toInt(), "צהוב" to 0xFFFFE14D.toInt(), "אפור" to 0xFFC8C8C8.toInt(), "תכלת" to 0xFF8FE3FF.toInt())
    val tone get() = tones[number("wordsTone", 0).coerceIn(0, 3)]
    /** The same ready ones as on the phone: font, size, colour, edge. */
    val looks = listOf("קלאסי", "קולנועי", "מינימליסטי", "מותאם")
    private fun lookOf(i: Int): List<Any>? = when (i) { 0 -> listOf("heebo", 110, 0, 130); 1 -> listOf(if (mine != null) "mine" else "clean", 100, 0, 70); 2 -> listOf("arial", 90, 2, 45); else -> text("wordsOwn", "").split("|").takeIf { it.size == 4 }?.let { listOf(it[0], it[1].toInt(), it[2].toInt(), it[3].toInt()) } }
    private val wears get() = listOf<Any>(face, size, number("wordsTone", 0), edge)
    val look get() = (0..2).firstOrNull { lookOf(it) == wears } ?: 3
    fun wear(i: Int) { lookOf(i)?.let { (f, s, t, e) -> put("wordsLook", f); put("wordsSize", s); put("wordsTone", t); put("wordsEdge", e) } }
    /** What was changed by hand is kept, to come back to. */
    fun keepOwn() { if (look == 3) put("wordsOwn", wears.joinToString("|")) }
    val rate get() = flag("matchRate", false)
    val ready get() = flag("stayReady", true)
    fun lead(israeli: Boolean, tv: Boolean): AddonKind = AddonKind.entries.firstOrNull { it.name == text("lead.${if (israeli) "il" else "abroad"}.${if (tv) "tv" else "movie"}", "") }
        ?: if (israeli) AddonKind.telegram else AddonKind.collector
    fun rule(t: Title) = SourceRule.entries.firstOrNull { it.name == text("rule.${t.key}", "") } ?: SourceRule.auto
    fun carries(k: AddonKind): Double? = if (System.currentTimeMillis() - d.getLong("carries2.$k.at", 0) < 14_400_000) d.getFloat("carries2.$k", 0f).toDouble().takeIf { it > 0 } else null
    fun carried(v: Double, k: AddonKind) = d.edit().putFloat("carries2.$k", v.toFloat()).putLong("carries2.$k.at", System.currentTimeMillis()).apply()

    /** The same choices as on the phone, when it sends them. */
    fun take(j: JSONObject) = j.keys().forEach { k ->
        when (k) {
            "subtitleLanguage" -> put(k, j.optString(k))
            "autoNext", "originalSound", "autoSync", "autoTranslate", "smartSources", "preferImax" -> put(k, j.optBoolean(k))
            "mostLines", "jump", "smartWait" -> put(k, j.optInt(k))
            else -> if (k.startsWith("lead.") || k.startsWith("rule.")) put(k, j.optString(k))
        }
    }
}

/** The add-ons the owner put in, and what they answer. The app itself has none of its own. Their addresses often hold a personal key, so they are never copied out. */
object Addons {
    class Answer(val addon: Addon, val sources: List<Source>, val torrents: Int, val failed: Boolean)

    private lateinit var file: File
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    @Volatile var list: List<Addon> = emptyList(); private set
    private val client by lazy { Net.client.newBuilder().cache(null).readTimeout(45, TimeUnit.SECONDS).callTimeout(50, TimeUnit.SECONDS).build() }

    fun init(c: Context) {
        file = File(c.noBackupFilesDir, "addons.json")
        list = runCatching { JSONArray(file.readText()).objects().map(Addon::saved) }.getOrDefault(emptyList())
    }
    @Synchronized fun put(l: List<Addon>) {
        list = l
        runCatching { val part = File(file.path + ".part"); part.writeText(JSONArray(l.map { it.json() }).toString()); part.renameTo(file) }
    }
    val usable get() = list.filter { it.on }

    /** From the phone: the addresses, in the owner's order. Their manifests are read here. Returns how many answered. */
    suspend fun take(l: List<JSONObject>): Int {
        val read = l.mapNotNull { o -> Addon.address(o.optString("address"))?.let { it to o } }.pmap { (address, o) ->
            val role = AddonKind.entries.firstOrNull { it.name == o.optString("role") }
            val fresh = json(address)?.let { Addon.read(address, it) } ?: list.firstOrNull { it.address == address }
                ?: runCatching { Addon.saved(o.put("address", address)) }.getOrNull()?.takeIf { it.resources.isNotEmpty() }
            fresh?.copy(on = o.optBoolean("on", true), role = role)
        }.filterNotNull()
        if (read.isNotEmpty()) put(read)
        return read.size
    }

    private suspend fun json(url: String): JSONObject? = withContext(Dispatchers.IO) {
        runCatching {
            client.newCall(Request.Builder().url(url).header("Accept", "application/json").build()).execute().use { if (it.isSuccessful) JSONObject(it.body!!.string()) else null }
        }.getOrNull()
    }

    /** …/manifest.json → …/stream/movie/tt123.json, keeping what stands after the question mark. */
    fun path(a: Addon, vararg parts: String): String {
        val query = a.address.substringAfter('?', "")
        return a.address.substringBefore('?').removeSuffix("manifest.json") + parts.withIndex().joinToString("/") { (i, p) -> if (i == 3) p else enc(p) } + ".json" + if (query.isEmpty()) "" else "?$query"
    }

    private suspend fun ask(a: Addon, type: String, id: String): Answer {
        val l = json(path(a, "stream", type, id))?.optJSONArray("streams")?.objects() ?: return Answer(a, emptyList(), 0, true)
        return Answer(a, l.mapIndexedNotNull { i, o -> Source.of(o, a, i) }, l.count { it.text("url") == null && it.text("infoHash") != null }, false)
    }

    private val ahead = HashMap<String, Pair<Deferred<Answer>, Long>>()
    /** Asks already now for the episode that comes next. */
    fun warm(type: String, ids: List<String>) {
        val now = System.currentTimeMillis()
        ahead.values.removeAll { now - it.second > 600_000 }
        for (a in usable) { val id = a.pick("stream", type, ids) ?: continue; ahead.getOrPut("${a.address}|$id") { scope.async { ask(a, type, id) } to now } }
    }

    /** Every add-on is asked at once, and each answer is handed over as it comes. */
    suspend fun sources(type: String, ids: List<String>, each: (Answer) -> Unit) = coroutineScope {
        for (a in usable) {
            val id = a.pick("stream", type, ids) ?: continue
            val early = ahead.remove("${a.address}|$id")?.takeIf { System.currentTimeMillis() - it.second < 600_000 }
            launch { each(early?.first?.let { runCatching { it.await() }.getOrNull() }?.takeIf { it.sources.isNotEmpty() } ?: ask(a, type, id)) }
        }
    }

    suspend fun words(type: String, ids: List<String>, s: Source): List<OuterWords> {
        val extra = listOfNotNull(s.hash?.let { "videoHash=${enc(it)}" }, s.size?.let { "videoSize=$it" }, s.filename?.let { "filename=${enc(it)}" }).joinToString("&")
        val found = usable.mapNotNull { a -> a.pick("subtitles", type, ids)?.let { a to it } }.pmap { (a, id) ->
            Source.words(json(if (extra.isEmpty()) path(a, "subtitles", type, id) else path(a, "subtitles", type, id, extra))?.optJSONArray("subtitles"), a.name)
        }.flatten()
        return (s.words + found).distinctBy { it.url }
    }

    /** A piece of the film itself. 206: only what was asked for; anything else would be the whole film. */
    suspend fun piece(s: Source, from: Long, length: Int): ByteArray? = withContext(Dispatchers.IO) {
        runCatching {
            client.newCall(Request.Builder().url(s.url).apply { s.headers.forEach { (k, v) -> header(k, v) } }.header("Range", "bytes=$from-${from + length - 1}").build()).execute().use { x ->
                if (x.code != 206) null else { val out = java.io.ByteArrayOutputStream(length); val b = ByteArray(64 * 1024); val i = x.body!!.byteStream()
                    while (out.size() < length) { val n = i.read(b, 0, minOf(b.size, length - out.size())); if (n < 0) break; out.write(b, 0, n) }; out.toByteArray() }
            }
        }.getOrNull()
    }

    /** A file as it is, for the words. The second string says why there is none. */
    suspend fun bytes(url: String): Pair<ByteArray?, String> = withContext(Dispatchers.IO) {
        var trouble = "אין תשובה מהשרת"
        for (agent in listOf(null, "Mozilla/5.0 (Linux; Android 11) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/125.0 Safari/537.36")) {
            val r = runCatching { client.newCall(Request.Builder().url(url).apply { agent?.let { header("User-Agent", it) } }.build()).execute().use { x ->
                if (x.isSuccessful) x.body!!.bytes() else { trouble = "השרת ענה ${x.code}"; null } } }.getOrNull()
            if (r != null && r.isNotEmpty() && r.size < 12_000_000) return@withContext r to ""
            if (r != null) trouble = "הקובץ ריק"
        }
        null to trouble
    }
}
