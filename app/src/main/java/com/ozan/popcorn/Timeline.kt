package com.ozan.popcorn

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * When every line inside the video begins, for the whole film, without playing it. An MKV file has an index, and most of the programs that
 * make such files write every subtitle in it. So its beginning and the index are enough: a megabyte or two. The same as on the phone.
 */
object Timeline {
    class Reference(val language: String, val starts: List<Double>)
    private class Element(val id: Long, val from: Long, val length: Long) { val end get() = from + length }
    private class Part(val d: ByteArray, val e: Element)

    private fun element(d: ByteArray, at: Long): Element? {
        if (at < 0 || at >= d.size) return null
        val i = at.toInt(); val f = d[i].toInt() and 255; if (f == 0) return null
        val a = Integer.numberOfLeadingZeros(f) - 23
        if (a > 4 || i + a >= d.size) return null
        var id = 0L; for (x in i until i + a) id = id shl 8 or (d[x].toLong() and 255)
        val s = i + a; val g = d[s].toInt() and 255; if (g == 0) return null
        val b = Integer.numberOfLeadingZeros(g) - 23
        if (s + b > d.size) return null
        val most = (1 shl (8 - b)) - 1; var size = (g and most).toLong(); var open = size == most.toLong()
        for (x in s + 1 until s + b) { val v = d[x].toLong() and 255; size = size shl 8 or v; if (v != 255L) open = false }
        return Element(id, (s + b).toLong(), if (open) 1L shl 42 else size)
    }
    private fun inside(d: ByteArray, e: Element): List<Element> {
        val out = ArrayList<Element>(); var at = e.from
        while (at < min(e.end, d.size.toLong())) { val x = element(d, at) ?: break; out += x; at = x.end }
        return out
    }
    private fun number(d: ByteArray, e: Element): Long { if (e.end > d.size || e.length > 8) return 0; var n = 0L; for (x in e.from until e.end) n = n shl 8 or (d[x.toInt()].toLong() and 255); return n }
    private fun words(d: ByteArray, e: Element) = if (e.end > d.size) "" else String(d, e.from.toInt(), e.length.toInt()).filter { it != '\u0000' }

    /** `fetch`: from where, how many bytes. */
    suspend fun read(fetch: suspend (Long, Int) -> ByteArray?): List<Reference> {
        val head = fetch(0, 192 * 1024) ?: return emptyList()
        val ebml = element(head, 0)?.takeIf { it.id == 0x1A45DFA3L } ?: return emptyList(); val film = element(head, ebml.end)?.takeIf { it.id == 0x18538067L } ?: return emptyList()
        val places = HashMap<Long, Long>(); var tracks: Part? = null; var scale = 1_000_000.0
        suspend fun part(id: Long, most: Long): Part? {
            val at = places[id] ?: return null; val start = fetch(film.from + at, 64 * 1024) ?: return null
            val e = element(start, 0)?.takeIf { it.id == id && it.length > 0 && it.end <= most } ?: return null
            if (e.end <= start.size) return Part(start, e)
            return fetch(film.from + at, e.end.toInt())?.takeIf { it.size >= e.end }?.let { Part(it, e) }
        }
        fun list(d: ByteArray, e: Element) = inside(d, e).filter { it.id == 0x4DBBL }.forEach { seek ->
            val p = inside(d, seek); val i = p.firstOrNull { it.id == 0x53ABL }; val w = p.firstOrNull { it.id == 0x53ACL }
            if (i != null && w != null) places.putIfAbsent(number(d, i), number(d, w))
        }
        var at = film.from
        while (true) {
            val e = element(head, at) ?: break; if (e.id == 0x1F43B675L) break
            places.putIfAbsent(e.id, at - film.from)
            if (e.end <= head.size) when (e.id) {
                0x114D9B74L -> list(head, e)
                0x1549A966L -> inside(head, e).firstOrNull { it.id == 0x2AD7B1L }?.let { scale = number(head, it).toDouble() }
                0x1654AE6BL -> tracks = Part(head, e)
            }
            at = e.end
        }
        // Sometimes the first list only points to a second one, at the end of the file.
        if (0x1C53BB6BL !in places) part(0x114D9B74L, 1L shl 20)?.let { list(it.d, it.e) }
        val all = tracks ?: part(0x1654AE6BL, 4L shl 20) ?: return emptyList()
        val kinds = HashMap<Long, Pair<String, Boolean>>()
        for (t in inside(all.d, all.e)) if (t.id == 0xAEL) {
            var n = 0L; var type = 0L; var language = "eng"; var codec = ""
            for (x in inside(all.d, t)) when (x.id) { 0xD7L -> n = number(all.d, x); 0x83L -> type = number(all.d, x); 0x22B59CL -> language = words(all.d, x); 0x86L -> codec = words(all.d, x) }
            if (type == 0x11L) kinds[n] = Tongue.code(language) to !codec.startsWith("S_TEXT")
        }
        if (kinds.isEmpty()) return emptyList()
        val index = part(0x1C53BB6BL, 12L shl 20) ?: return emptyList(); val starts = HashMap<Long, ArrayList<Double>>()
        for (point in inside(index.d, index.e)) if (point.id == 0xBBL) {
            var time = 0.0
            for (x in inside(index.d, point)) {
                if (x.id == 0xB3L) time = number(index.d, x) * scale / 1e9
                if (x.id != 0xB7L) continue
                val n = number(index.d, inside(index.d, x).firstOrNull { it.id == 0xF7L } ?: continue)
                if (n in kinds) starts.getOrPut(n) { ArrayList() } += time
            }
        }
        // Subtitles that are pictures are written twice, when they come and when they go.
        return starts.mapNotNull { (n, s) -> val k = kinds[n]!!; val l = s.sorted().let { if (k.second) it.filterIndexed { i, _ -> i % 2 == 0 } else it }; if (l.size >= 20) Reference(k.first, l) else null }.sortedByDescending { it.starts.size }
    }
}

/** The whole file of words against the whole film. It may have been made for another speed, or for a version with something more or less in it, so every stretch is asked for itself. */
object Whole {
    class Fit(val cues: List<Cue>, val share: Double, val shift: Double, /** which line of the file each of them is */ val order: List<Int>)

    fun fit(cues: List<Cue>, all: List<Timeline.Reference>): Fit? {
        var best: Fit? = null
        for (r in all.take(6)) for (speed in listOf(1.0, 25 / 23.976, 23.976 / 25, 24 / 23.976, 23.976 / 24, 25.0 / 24, 24.0 / 25)) {
            val f = fit(cues, r.starts, speed) ?: continue
            if (f.share > (best?.share ?: 0.0) + 0.03) best = f
            if (f.share > 0.85) return f
        }
        return best?.takeIf { it.share >= 0.5 }
    }

    private class Place(val at: Double, val by: Double)
    private fun fit(cues: List<Cue>, starts: List<Double>, speed: Double): Fit? {
        val run = if (speed == 1.0) cues else cues.map { Cue(it.from * speed, it.to * speed, it.text, it.top) }
        val places = ArrayList<Place>(); var asked = 0
        for (a in 0 until max(1, starts.size - 12) step 12) {
            val part = starts.subList(a, min(starts.size, a + 24)); if (part.size < 12) continue
            asked++; Sync.delay(part, run)?.let { places += Place(part[part.size / 2], it) }
        }
        if (asked == 0 || (places.size < 2 && asked >= 3) || places.size < asked * 0.4) return null
        // One stretch that says something else than both its neighbours is mistaken.
        val sure = places.filterIndexed { i, p -> val near = listOf(i - 1, i + 1).filter { it in places.indices }; near.isEmpty() || near.any { abs(places[it].by - p.by) < 0.8 } }
        if (sure.isEmpty()) return null
        fun by(t: Double): Double {
            // Between two stretches that nearly agree it moves over slowly; a real cut is a step.
            val r = sure.indexOfFirst { it.at - it.by >= t }
            if (r <= 0) return if (r == 0) sure[0].by else sure.last().by
            val a = sure[r - 1]; val b = sure[r]; val p = (t - a.at + a.by) / max(0.01, b.at - b.by - a.at + a.by)
            return if (abs(a.by - b.by) < 0.5) a.by + (b.by - a.by) * p.coerceIn(0.0, 1.0) else if (p < 0.5) a.by else b.by
        }
        val placed = run.mapIndexed { i, c -> val d = by(c.from); i to Cue(max(0.0, c.from + d), max(0.1, c.to + d), c.text, c.top) }.sortedBy { it.second.from }; val out = placed.map { it.second }
        var i = 0; var hit = 0
        for (c in out) { while (i + 1 < starts.size && abs(starts[i + 1] - c.from) <= abs(starts[i] - c.from)) i++; if (abs(starts[i] - c.from) <= 0.4) hit++ }
        return Fit(out, hit.toDouble() / max(1, min(out.size, starts.size)), sure[sure.size / 2].by, placed.map { it.first })
    }
}
