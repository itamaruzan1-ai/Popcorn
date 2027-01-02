package com.ozan.popcorn

import java.io.ByteArrayInputStream
import java.nio.ByteBuffer
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction
import java.util.zip.GZIPInputStream
import java.util.zip.ZipInputStream
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** `top`: it asks to stand at the head of the picture, since something else is written at its foot. */
data class Cue(val from: Double, val to: Double, val text: String, val top: Boolean = false)

/** Reads SRT, VTT, ASS and MicroDVD. Hebrew files from before Unicode are recognised too. The same as on the phone. */
object Words {
    fun open(d: ByteArray): ByteArray = runCatching {
        if (d.size > 18 && d[0] == 0x1F.toByte() && d[1] == 0x8B.toByte()) return GZIPInputStream(ByteArrayInputStream(d)).use { it.readBytes() }
        if (d.size > 22 && d[0] == 0x50.toByte() && d[1] == 0x4B.toByte()) ZipInputStream(ByteArrayInputStream(d)).use { z ->
            while (true) { val e = z.nextEntry ?: break; if (e.name.substringAfterLast('.').lowercase() in setOf("srt", "vtt", "ass", "ssa", "sub")) return z.readBytes() }
        }
        d
    }.getOrDefault(d)

    fun text(d: ByteArray): String {
        if (d.size > 1 && ((d[0] == 0xFF.toByte() && d[1] == 0xFE.toByte()) || (d[0] == 0xFE.toByte() && d[1] == 0xFF.toByte()))) return String(d, Charsets.UTF_16)
        return runCatching { Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(d)).toString() }
            .getOrElse { String(d, runCatching { Charset.forName("windows-1255") }.getOrDefault(Charsets.ISO_8859_1)) }.removePrefix("\uFEFF")
    }

    fun parse(raw: String): List<Cue> {
        val s = raw.replace("\r\n", "\n").replace('\r', '\n')
        val all = if ("[Events]" in s) ass(s) else if ("-->" in s) srt(s) else frames(s)
        return sided(all.map(::plain).filter { it.text.isNotEmpty() && it.to > it.from }.sortedBy { it.from })
    }

    /** What is said at this moment; two at once stand one over the other. */
    fun at(t: Double, cues: List<Cue>, top: Boolean = false): String {
        var low = 0; var high = cues.size
        while (low < high) { val m = (low + high) / 2; if (cues[m].from <= t) low = m + 1 else high = m }
        val now = ArrayList<String>()
        for (i in low - 1 downTo max(0, low - 6)) if (cues[i].to > t && cues[i].top == top) now.add(0, cues[i].text)
        return now.distinct().joinToString("\n")
    }

    /** Add-ons and sites write themselves into the file. That is not said in the film. */
    private val noise = Regex("""opensubtitles|\bWEBVTT\b|\.(srt|vtt|ass|sub|mkv|mp4)\b|https?://|www\.|\b[a-z0-9-]+\.(com|org|net|co\.il|tv|info)\b|^\s*(=>|>>)|(1080|2160|720)p.*(web|blu|x26|h\.?26)|\bsubtitles? by\b|synced? (and|&) correct""", RegexOption.IGNORE_CASE)
    private fun plain(c: Cue) = c.copy(text = c.text.lines().filter { !noise.containsMatchIn(it) }.joinToString("\n"))

    private fun time(s: String): Double? {
        val p = s.trim().replace(',', '.').split(':').map { it.toDoubleOrNull() ?: return null }
        return if (p.size in 2..3) p.fold(0.0) { a, b -> a * 60 + b } else null
    }

    private val tags = Regex("""\{\\?[^}]*\}|</?[^>]+>"""); private val signs = Regex("[\u200E\u200F\u202A-\u202E\u2066-\u2069]")
    /** Two spaces in a row, or one that is wider than a space. */
    private val gaps = Regex("[\\s\u00A0\u2000-\u200B\u202F\u205F\u3000\uFEFF]+")
    fun clean(s: String): String = s.replace(tags, "").replace("&amp;", "&").replace("&lt;", "<").replace("&gt;", ">").replace("&nbsp;", " ").replace("&quot;", "\"")
        .lines().map { it.replace(signs, "").replace(gaps, " ").trim() }.filter { it.isNotEmpty() }.joinToString("\n")

    private const val marks = ".,!?:;\u2026"; private const val dashes = "-\u2013\u2014"
    private class Parts(val dashHead: Boolean, val head: String, val words: String, val tail: String, val dashTail: Boolean)
    private fun dots(s: String) = s == "\u2026" || (s.length > 1 && s.all { it == '.' })
    private fun parts(line: String): Parts {
        var s = line
        val first = s.isNotEmpty() && s.first() in dashes; if (first) s = s.drop(1).trimStart()
        val last = s.isNotEmpty() && s.last() in dashes; if (last) s = s.dropLast(1).trimEnd()
        val head = s.takeWhile { it in marks }; s = s.drop(head.length).trimStart()
        val tail = s.takeLastWhile { it in marks }
        return Parts(first, head, s.dropLast(tail.length).trim(), tail, last)
    }
    private val right = Regex("[\u0590-\u05FF\u0600-\u06FF]")
    fun rightToLeft(s: String) = right.containsMatchIn(s)

    /** Many Hebrew files were written for players that only know left to right: what ends the sentence stands before it. */
    fun sided(cues: List<Cue>): List<Cue> {
        var before = 0; var after = 0; var dashBefore = 0; var dashAfter = 0
        for (c in cues) for (l in c.text.lines()) if (rightToLeft(l)) {
            val p = parts(l)
            if (p.head.isNotEmpty() && !dots(p.head)) before++
            if (p.tail.isNotEmpty() && !dots(p.tail)) after++
            if (p.dashHead) dashBefore++
            if (p.dashTail) dashAfter++
        }
        val turned = before >= 2 && before > after
        return cues.map { c -> c.copy(text = c.text.lines().joinToString("\n") { straight(it, turned, turned && dashAfter > dashBefore) }) }
    }

    fun straight(line: String, turned: Boolean = false, dashTurned: Boolean = false): String {
        if (!rightToLeft(line)) return line
        val p = parts(line)
        if (p.words.isEmpty() || (p.words.first().isDigit() && p.head.lastOrNull() == '.')) return line
        var tail = p.tail; var dashHead = p.dashHead; var dashTail = p.dashTail
        if (p.head.isNotEmpty()) tail = if (p.tail.isEmpty() || dots(p.tail)) p.head.reversed() else if (dots(p.head)) p.tail else p.tail + p.head.reversed()
        if (turned && dashTail && !dashHead && (dashTurned || line.endsWith(" -"))) { dashHead = true; dashTail = false }
        if (p.head.isEmpty() && dashHead == p.dashHead) return line
        return (if (dashHead) "- " else "") + p.words + tail + if (dashTail) "-" else ""
    }

    private val high = Regex("""\{[^}]*\\(an[789]|a([567]|1[01])(?!\d))[^}]*\}"""); private val place = Regex("""\bline:(-?[\d.]+)(%?)""")
    /** "{\\an8}" in SRT, "line:10%" in VTT. */
    private fun high(text: String, more: String = ""): Boolean = high.containsMatchIn(text) || place.find(more)?.let { m -> val n = m.groupValues[1].toDoubleOrNull() ?: return@let false; if (m.groupValues[2] == "%") n < 45 else n in 0.0..6.0 } == true

    private fun srt(s: String): List<Cue> {
        val out = ArrayList<Cue>(); var now: Pair<Double, Double>? = null; var more = ""; val lines = ArrayList<String>()
        fun close() { now?.let { val l = lines.joinToString("\n"); out += Cue(it.first, it.second, clean(l), high(l, more)) }; now = null; lines.clear() }
        for (line in s.split('\n')) {
            val i = line.indexOf("-->")
            if (i >= 0) {
                // The number, or the name, that stood above it was taken for a line of the one before.
                val apart = lines.size > 1 && lines[lines.size - 2].isBlank()
                if (lines.isNotEmpty() && lines.last().isNotEmpty() && (apart || lines.last().trim().toIntOrNull() != null)) lines.removeAt(lines.size - 1)
                close()
                val a = time(line.substring(0, i)); val b = time(line.substring(i + 3).trimStart().takeWhile { it != ' ' })
                if (a != null && b != null) { now = a to b; more = line.substring(i + 3) }
            } else if (now != null) lines += line
        }
        close()
        return out
    }

    /** "{100}{160}words|more words": counted in frames. */
    private fun frames(s: String): List<Cue> {
        var rate = 23.976
        return s.split('\n').mapNotNull { line ->
            val p = line.split("}", limit = 3); if (p.size != 3) return@mapNotNull null
            val a = p[0].drop(1).toDoubleOrNull(); val b = p[1].drop(1).toDoubleOrNull(); if (a == null || b == null) return@mapNotNull null
            p[2].trim().toDoubleOrNull()?.takeIf { a <= 1 && it > 10 }?.let { rate = it; return@mapNotNull null }
            Cue(a / rate, b / rate, clean(p[2].replace("|", "\n")))
        }
    }

    private val drawing = Regex("""\\p[1-9]""")
    private fun ass(s: String): List<Cue> {
        var order = listOf("layer", "start", "end", "style", "name", "marginl", "marginr", "marginv", "effect", "text"); var events = false; val out = ArrayList<Cue>()
        // The place may be written in the style, in the line itself, or as a point on the picture.
        var tall = 288.0; var shape = emptyList<String>(); val above = HashSet<String>(); val point = Regex("""\\(?:pos|move)\(\s*[-\d.]+\s*,\s*([-\d.]+)"""); val own = Regex("""\\an\d""")
        for (line in s.split('\n')) {
            if (line.startsWith("PlayResY:")) line.substringAfter(':').trim().toDoubleOrNull()?.let { tall = it }
            if (!events && line.startsWith("Format:")) shape = line.drop(7).split(',').map { it.trim().lowercase() }
            if (!events && line.startsWith("Style:")) { val p = line.drop(6).split(',').map { it.trim() }; if (p.getOrNull(shape.indexOf("alignment")) in setOf("7", "8", "9")) p.getOrNull(shape.indexOf("name"))?.let { above += it } }
            if (line.startsWith("[")) { events = line.startsWith("[Events]"); continue }
            if (!events) continue
            if (line.startsWith("Format:")) order = line.drop(7).split(',').map { it.trim().lowercase() }
            else if (line.startsWith("Dialogue:")) {
                val p = line.drop(9).split(",", limit = order.size); if (p.size != order.size || "start" !in order || "end" !in order) continue
                val from = time(p[order.indexOf("start")]); val to = time(p[order.indexOf("end")])
                if (from == null || to == null || drawing.containsMatchIn(p.last())) continue
                val said = p.last(); val y = point.find(said)?.groupValues?.get(1)?.toDoubleOrNull()
                val top = if (y != null) y < tall * 0.4 else if (own.containsMatchIn(said)) high(said) else p.getOrNull(order.indexOf("style"))?.trim() in above
                out += Cue(from, to, clean(p.last().replace("\\N", "\n").replace("\\n", "\n").replace("\\h", " ")), top)
            }
        }
        return out
    }
}

/** Puts a file of words in time by the subtitles inside the video, in whatever language: people speak at the same moments in every translation. */
object Sync {
    /** `starts`: when lines inside the video began. Returns how much later the file has to be, or null when it isn't clear. */
    fun delay(starts: List<Double>, cues: List<Cue>): Double? {
        if (starts.size < 6) return null
        val reach = 90.0; val step = 0.1; val low = starts.min(); val high = starts.max()
        val near = cues.map { it.from }.filter { it > low - reach - 1 && it < high + reach + 1 }
        if (near.size < 6) return null
        val votes = IntArray((2 * reach / step).toInt() + 3)
        for (s in starts) near.filter { abs(s - it) <= reach }.map { ((s - it + reach) / step).roundToInt() }.toSet().forEach { votes[it]++ }
        val sums = IntArray(votes.size) { i -> (max(0, i - 2)..min(votes.size - 1, i + 2)).sumOf { votes[it] } }
        val best = sums.indices.maxBy { sums[it] }; val about = best * step - reach
        // The very middle of the lines that agree.
        val off = starts.map { s -> near.map { s - it }.minBy { abs(it - about) } }.filter { abs(it - about) <= 0.35 }.sorted()
        if (off.size < 5 || off.size < starts.size * 0.6) return null
        // Another place that is nearly as good means that it was luck.
        val rival = sums.indices.filter { abs(it - best) > 8 }.maxOfOrNull { sums[it] } ?: 0
        return if (rival <= sums[best] * 0.75) off[off.size / 2] else null
    }
}
