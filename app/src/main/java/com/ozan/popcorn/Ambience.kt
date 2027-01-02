package com.ozan.popcorn

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.util.Log
import android.view.PixelCopy
import android.view.SurfaceView
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.Inet4Address
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.Socket
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sqrt

/** What both lights show: one colour, and how bright each of them is (1-100). */
data class Hue(val hue: Float, val sat: Float, val ring: Int, val strip: Int) {
    val rgb: Int get() = Color.HSVToColor(floatArrayOf(hue, sat / 100, 1f)) and 0xFFFFFF
    /** Far enough to be worth a change in the room. */
    fun differs(o: Hue): Boolean {
        fun ch(h: Hue) = h.rgb.let { c -> val k = sqrt(h.strip / 60.0); listOf(c shr 16 and 255, c shr 8 and 255, c and 255).map { it * k / 255 } }
        val a = ch(this); val b = ch(o); return sqrt(a.indices.sumOf { (a[it] - b[it]).pow(2) }) > 0.13
    }
}

/** One connection that talks JSON, an object to a line. Both lights work this way. */
private class Wire(val host: String, port: Int, private val key: String, timeout: Int, private val heard: (JSONObject) -> Unit) {
    private val s = Socket().apply { tcpNoDelay = true; keepAlive = true; connect(InetSocketAddress(host, port), timeout) }
    private val waiting = ConcurrentHashMap<String, CompletableFuture<JSONObject>>()
    @Volatile var alive = true; private set
    init {
        Thread({
            try {
                val r = s.getInputStream().bufferedReader()
                while (true) { val l = r.readLine() ?: break; val o = runCatching { JSONObject(l) }.getOrNull() ?: continue; (if (o.has(key)) waiting.remove(o.get(key).toString()) else null)?.complete(o) ?: runCatching { heard(o) } }
            } catch (_: Exception) {}
            close()
        }, "light $host").apply { isDaemon = true }.start()
    }
    fun ask(o: JSONObject, wait: Long = 2500): JSONObject {
        if (!alive) throw IOException("closed")
        val f = CompletableFuture<JSONObject>(); val id = o.get(key).toString(); waiting[id] = f
        try { synchronized(s) { s.getOutputStream().apply { write((o.toString().replace("\\/", "/") + "\r\n").toByteArray()); flush() } }; return f.get(wait, TimeUnit.MILLISECONDS) }
        catch (e: Exception) { close(); throw IOException(e) } finally { waiting.remove(id) }
    }
    fun close() { alive = false; runCatching { s.close() }; waiting.values.forEach { it.completeExceptionally(IOException("closed")) } }
}
private class Refused(s: String) : IOException(s)

/** The ceiling: a white light, and a coloured ring around it whose commands begin with bg_. */
private class Ceiling(private val heard: (JSONObject) -> Unit) {
    private var wire: Wire? = null; private var n = 0
    var fade = 1600
    private fun call(m: String, vararg p: Any): JSONArray {
        for (turn in 0..1) try {
            val w = wire?.takeIf { it.alive } ?: Wire(Ambience.lamp, LAMP, "id", 1500) { if (it.optString("method") == "props") it.optJSONObject("params")?.let(heard) }.also { wire = it }
            val r = w.ask(JSONObject().put("id", ++n).put("method", m).put("params", JSONArray(p)))
            r.optJSONObject("error")?.let { e -> val s = e.optString("message"); if ("quota" in s && turn == 0) { w.close(); return@let }; throw Refused(s) } ?: return r.optJSONArray("result") ?: JSONArray()
        } catch (e: Refused) { throw e } catch (e: IOException) { wire?.close(); wire = null; if (turn == 1) throw e }
        throw IOException("no answer")
    }
    fun read(): JSONObject { val v = call("get_prop", *PROPS); if (v.length() != PROPS.size) throw Refused("get_prop"); return JSONObject().apply { PROPS.forEachIndexed { i, k -> put(k, v.opt(i)?.toString() ?: "") } } }
    /** Colour and brightness in one command, so that one doesn't cut off the fade of the other. */
    private fun glide(pre: String, mode: Int, value: Int, bright: Int) {
        try { call(pre + "start_cf", 1, 1, "$fade,$mode,$value,$bright") }
        catch (_: Refused) { call(pre + if (mode == 1) "set_rgb" else "set_ct_abx", value, "smooth", fade); call(pre + "set_bright", bright, "smooth", fade) }
    }
    private var ring = false
    /** The white one goes down and the colour comes up. */
    fun enter(was: JSONObject, h: Hue, ringToo: Boolean) {
        ring = was.optString("bg_power") == "on"
        if (white(was)) {
            call("set_power", "off", "smooth", fade); ring = false       // it may pull the ring with it
            if (!ringToo) call("bg_set_power", if (was.optString("bg_power") == "on") "on" else "off", "smooth", 400)
        }
        if (ringToo) paint(h)
    }
    /** Only the ring, as it was: the white one stays down. */
    fun ringBack(was: JSONObject) { ringAsWas(was); ring = was.optString("bg_power") == "on" }
    fun paint(h: Hue) { if (!ring) { call("bg_set_power", "on", "smooth", fade); ring = true }; glide("bg_", 1, max(1, h.rgb), h.ring) }
    fun restore(was: JSONObject) {
        fun i(k: String, usual: Int) = was.optString(k).toIntOrNull() ?: usual
        if (white(was)) {
            if (was.optString("active_mode") == "1") { call("set_power", "on", "smooth", fade, 5); call("set_bright", i("nl_br", 50).coerceIn(1, 100), "smooth", fade) }
            else { call("set_power", "on", "smooth", fade, 1); glide("", 2, i("ct", 4000).coerceIn(1700, 6500), i("bright", 100).coerceIn(1, 100)) }
        }
        ringAsWas(was)
        plainly(was)
    }
    private fun ringAsWas(was: JSONObject) {
        fun i(k: String, usual: Int) = was.optString(k).toIntOrNull() ?: usual
        if (was.optString("bg_power") != "on") { call("bg_set_power", "off", "smooth", fade) }
        else {
            call("bg_set_power", "on", "smooth", 400); val b = i("bg_bright", 50).coerceIn(1, 100)
            when (was.optString("bg_lmode")) { "2" -> glide("bg_", 2, i("bg_ct", 4000).coerceIn(1700, 6500), b); "3" -> glide("bg_", 1, rgb(i("bg_hue", 0), i("bg_sat", 0)), b); else -> glide("bg_", 1, i("bg_rgb", 0xFFFFFF).coerceIn(1, 0xFFFFFF), b) }
        }
    }
    /** The same again in plain words, so that it also says so to whoever asks it. */
    private fun plainly(was: JSONObject) {
        fun i(k: String, usual: Int) = was.optString(k).toIntOrNull() ?: usual
        Thread.sleep(fade + 200L)
        if (white(was) && was.optString("active_mode") != "1") { call("set_ct_abx", i("ct", 4000).coerceIn(1700, 6500), "sudden", 0); call("set_bright", i("bright", 100).coerceIn(1, 100), "sudden", 0) }
        if (was.optString("bg_power") == "on") {
            when (was.optString("bg_lmode")) { "2" -> call("bg_set_ct_abx", i("bg_ct", 4000).coerceIn(1700, 6500), "sudden", 0); "3" -> call("bg_set_hsv", i("bg_hue", 0).coerceIn(0, 359), i("bg_sat", 0).coerceIn(0, 100), "sudden", 0); else -> call("bg_set_rgb", i("bg_rgb", 0xFFFFFF).coerceIn(1, 0xFFFFFF), "sudden", 0) }
            call("bg_set_bright", i("bg_bright", 50).coerceIn(1, 100), "sudden", 0)
        }
    }
    fun close() { wire?.close(); wire = null }
    companion object {
        const val LAMP = 55443
        val PROPS = arrayOf("main_power", "power", "bright", "ct", "active_mode", "nl_br", "bg_power", "bg_lmode", "bg_hue", "bg_sat", "bg_rgb", "bg_ct", "bg_bright", "bg_flowing")
        fun white(p: JSONObject) = p.optString("main_power").ifEmpty { p.optString("power") } == "on"
        fun rgb(h: Int, s: Int) = max(1, Color.HSVToColor(floatArrayOf(h.toFloat(), s / 100f, 1f)) and 0xFFFFFF)
    }
}

/** The strip behind the TV. 1 power, 2 mode, 4 brightness 0-1000, 5 hue, 6 saturation 0-1000. It fades by itself, for about a second and a half. */
private class Strip(private val heard: (JSONObject) -> Unit) {
    private var wire: Wire? = null; private var last = 0L
    private fun call(cmd: Int, msg: JSONObject): JSONObject {
        for (turn in 0..1) try {
            val w = wire?.takeIf { it.alive } ?: Wire(Ambience.strip.ifEmpty { throw IOException("unknown") }, PORT, "sn", 1500) { if (it.optInt("cmd") == 10) it.optJSONObject("msg")?.optJSONObject("data")?.let(heard) }.also { wire = it }
            last = max(last + 1, System.currentTimeMillis())
            val r = w.ask(JSONObject().put("cmd", cmd).put("pv", 0).put("sn", "$last").put("msg", msg)); if (r.optInt("res") != 0) throw Refused("${r.optInt("res")}")
            return r.optJSONObject("msg") ?: JSONObject()
        } catch (e: Refused) { throw e } catch (e: IOException) { wire?.close(); wire = null; if (turn == 1) throw e }
        throw IOException()
    }
    fun read(): JSONObject = call(2, JSONObject().put("attr", JSONArray().put(0))).optJSONObject("data") ?: throw Refused("read")
    private fun set(d: JSONObject) { call(3, JSONObject().put("attr", JSONArray(d.keys().asSequence().map { it.toInt() }.sorted().toList())).put("data", d)) }
    fun paint(h: Hue) = set(said(h))
    fun restore(was: JSONObject) {
        if (was.optInt("1") == 0) return set(JSONObject().put("1", 0))
        // What it says is not in use is not sent back to it.
        val d = JSONObject().put("1", was.get("1")).put("2", was.optInt("2"))
        for (k in listOf("4", "5", "6", "8")) was.opt(k)?.let { v -> if (v is Number && v.toInt() in 0..1000) d.put(k, v) }
        if (was.optInt("2") != 0) was.optString("7").takeIf { it.isNotEmpty() }?.let { d.put("7", it) } else d.remove("8")
        set(d)
    }
    fun close() { wire?.close(); wire = null }
    companion object {
        const val PORT = 5555
        fun said(h: Hue): JSONObject = JSONObject().put("1", 1).put("2", 0).put("4", h.strip.coerceIn(1, 100) * 10).put("5", h.hue.roundToInt() % 360).put("6", (h.sat * 10).roundToInt().coerceIn(0, 1000))
    }
}

/** The light of the room goes with the film. All of it happens aside: whatever the lights do or don't do, the film never knows. */
object Ambience {
    val on get() = Prefs.flag("moodLight", false)
    val scene get() = Prefs.text("moodKind", "film") == "scene"
    private val soft get() = Prefs.flag("moodSoft", false)
    /** The coloured ring of the ceiling goes along with the strip, if the owner wants it to. */
    val ring get() = Prefs.flag("moodRing", false)
    /** 0 nothing, 1 the strip of the TV, 2 the ceiling with it. */
    val mode get() = if (!on) 0 else if (ring) 2 else 1
    val lamp get() = Prefs.text("moodLamp", "10.0.0.18"); val strip get() = Prefs.text("moodStrip", "")

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private sealed class Want { object Film : Want(); object Pause : Want(); object Leave : Want(); data class Scene(val h: Hue) : Want(); object Try : Want(); object Ring : Want() }
    private val wants = Channel<Want>(Channel.UNLIMITED)
    private val ceiling = Ceiling { lampSaid(it) }; private val band = Strip { stripSaid(it) }
    private var wasLamp: JSONObject? = null; private var wasStrip: JSONObject? = null
    @Volatile private var inside = false; @Volatile private var free = false            // somebody touched the light: it is his until the next film
    private val mine = ArrayDeque<Pair<Long, Hue>>(); private var sent = 0L; private var doubt = false; private var shown: Hue? = null
    private var scanned = 0L; private var lampOut = 0; private var stripOut = 0           // how many times in a row it didn't answer
    /** For the settings. */
    @Volatile var found = ""; private set
    var news: (() -> Unit)? = null

    /** The warm amber that the owner has in his room anyway. In a pause the same, a little stronger, so that one sees where to walk. */
    private val film get() = if (soft) Hue(30f, 57f, 7, 13) else Hue(30f, 57f, 20, 32)
    private val rest get() = if (soft) Hue(30f, 57f, 13, 20) else Hue(30f, 57f, 30, 44)
    private fun say(s: String) { Log.i("Popcorn", "lights: $s") }

    init {
        scope.launch {
            while (true) {
                var w = wants.receive()
                // Only the newest matters, unless the room was asked to go back on the way.
                while (true) { val n = wants.tryReceive().getOrNull() ?: break; if (w != n && (w == Want.Leave || w == Want.Ring || (w == Want.Film && n !is Want.Scene && n != Want.Leave) || (w == Want.Film && !inside && n != Want.Leave))) { runCatching { serve(w) } }; w = n }
                runCatching { serve(w) }.onFailure { say("$w: $it") }
            }
        }
    }

    // MARK: what the player tells

    private var told: String? = null
    /** A film began, or goes on. */
    fun plays() { if (!on) return; if (told != "plays") { told = "plays"; wants.trySend(Want.Film) } }
    fun paused() { if (!on || told != "plays") return; told = "paused"; wants.trySend(Want.Pause) }
    /** Another one: whoever changed the light has had it until now. */
    fun another() { if (free) { free = false; inside = false; Prefs.put("moodBefore", "") }; told = null }
    fun leaves() { if (told == null && !inside) return; told = null; wants.trySend(Want.Leave) }
    fun scene(h: Hue) { if (on && told == "plays") wants.trySend(Want.Scene(h)) }
    /** Chosen while a film plays, and seen at once. */
    fun choose(mode: Int) {
        val was = this.mode; Prefs.put("moodLight", mode > 0); if (mode > 0) Prefs.put("moodRing", mode == 2)
        if (mode == 0) leaves() else if (was > 0) ringChanged() else { free = false; told = null }
    }
    fun ringChanged() { wants.trySend(Want.Ring) }
    fun test() { wants.trySend(Want.Try) }
    /** From the scene back to one colour. */
    fun fixed() { if (told == "plays") { wants.trySend(Want.Scene(film)) } }

    // MARK: the lights, one thing after another

    private suspend fun serve(w: Want) {
        when (w) {
            Want.Film -> if (!free) { if (!inside) enter() else shown?.takeIf { scene }?.let { paint(it, 1200) } ?: paint(film, 1200) }
            Want.Pause -> if (inside && !free) paint(rest, 900, keep = false)
            is Want.Scene -> if (inside && !free && told == "plays") {
                if (shown?.differs(w.h) == false) return
                val left = sent + 2000 - SystemClock.elapsedRealtime(); if (left > 0) delay(left)
                // What came meanwhile is newer. And if something else was seen on the strip, it is asked first.
                if (!wants.isEmpty) return
                if (doubt) { doubt = false; val d = band.read(); if (!ours(d)) return touched("strip $d") }
                paint(w.h, 1800)
            }
            Want.Leave -> leave()
            Want.Ring -> if (inside && !free) wasLamp?.let { l -> ceiling.fade = 1200; val h = synchronized(mine) { mine.lastOrNull()?.second } ?: film; if (ring) ceiling.paint(h) else ceiling.ringBack(l) }
            Want.Try -> { free = false; find(true); if (!inside) { enter(); delay(4000); leave() } }
        }
    }

    private suspend fun enter() {
        if (strip.isEmpty()) find(false)
        // What was left from a film that was cut off in the middle is the room as it was, as long as it still looks the way it was left.
        val kept = runCatching { JSONObject(Prefs.text("moodBefore", "")) }.getOrNull()?.takeIf { System.currentTimeMillis() - it.optLong("at") < 43_200_000 }
        val h = film
        coroutineScope {
            val a = async { runCatching { val n = ceiling.read(); if (kept?.has("lamp") == true && !Ceiling.white(n) && n.optString("bg_power") == "on") kept.getJSONObject("lamp") else n }.onFailure { say("no ceiling: $it") }.getOrNull() }
            val b = async { runCatching { val n = band.read(); if (kept?.has("strip") == true && kept.optJSONObject("last")?.let { near(n, it) } == true) kept.getJSONObject("strip") else n }.onFailure { say("no strip: $it") }.getOrNull() }
            wasLamp = a.await(); wasStrip = b.await()
        }
        if (wasLamp == null && wasStrip == null) { if (!scannedLately) { find(true); wasLamp = runCatching { ceiling.read() }.getOrNull(); wasStrip = runCatching { band.read() }.getOrNull() }; if (wasLamp == null && wasStrip == null) return say("nobody answers") }
        lampOut = 0; stripOut = 0; keep(h); inside = true; shown = null; note(h); ceiling.fade = 2200
        coroutineScope {
            wasLamp?.let { l -> async { runCatching { ceiling.enter(l, h, ring) }.onFailure { say("ceiling: $it") } } }
            wasStrip?.let { async { runCatching { band.paint(h) }.onFailure { say("strip: $it") } } }
        }
        say("in, ceiling ${wasLamp != null} strip ${wasStrip != null}")
    }
    private fun keep(h: Hue) = Prefs.put("moodBefore", JSONObject().put("at", System.currentTimeMillis()).apply { wasLamp?.let { put("lamp", it) }; wasStrip?.let { put("strip", it) }; put("last", Strip.said(h)) }.toString())
    private suspend fun paint(h: Hue, fade: Int, keep: Boolean = true) {
        note(h); if (keep) shown = h; ceiling.fade = fade
        coroutineScope {
            // One that is silent is left alone, and doesn't hold up the other.
            if (wasLamp != null && ring && lampOut < 2) async { runCatching { ceiling.paint(h) }.onSuccess { lampOut = 0 }.onFailure { lampOut++; say("ceiling: $it") } }
            if (wasStrip != null && stripOut < 2) async { runCatching { band.paint(h) }.onSuccess { stripOut = 0 }.onFailure { stripOut++; say("strip: $it") } }
        }
    }
    private suspend fun leave() {
        if (inside && !free) {
            inside = false; ceiling.fade = 1600
            coroutineScope {
                wasLamp?.let { l -> async { runCatching { ceiling.restore(l) }.recoverCatching { ceiling.restore(l) }.onFailure { say("ceiling stays: $it") } } }
                wasStrip?.let { l -> async { runCatching { band.restore(l) }.recoverCatching { band.restore(l) }.onFailure { say("strip stays: $it") } } }
            }
            say("out")
        }
        inside = false; shown = null; wasLamp = null; wasStrip = null; synchronized(mine) { mine.clear() }; doubt = false; Prefs.put("moodBefore", ""); ceiling.close(); band.close()
    }

    // MARK: whose change was it

    private fun note(h: Hue) { sent = SystemClock.elapsedRealtime(); synchronized(mine) { mine.addLast(sent to h); while (mine.size > 1 && sent - mine.first().first > 9000) mine.removeFirst() } }
    private fun recent() = synchronized(mine) { mine.map { it.second } }
    private fun touched(why: String) { if (!free) { free = true; say("touched by hand: $why") } }
    private fun settling() = SystemClock.elapsedRealtime() - sent < 4000

    private fun lampSaid(p: JSONObject) {
        if (!inside || free || wasLamp == null) return
        if (p.optString("main_power") == "on") return touched("white on")
        if (!ring) return                 // the ring isn't ours now
        if (p.optString("bg_power") == "off" && !settling()) return touched("ring off")
        val ours = recent(); val was = wasLamp ?: return
        p.optString("bg_rgb").toIntOrNull()?.let { c ->
            fun close(o: Int) = listOf(16, 8, 0).all { abs((c shr it and 255) - (o shr it and 255)) <= 14 }
            if (ours.none { close(it.rgb) } && was.optString("bg_rgb") != "$c") return touched("ring colour $c")
        }
        p.optString("bg_bright").toIntOrNull()?.let { b -> if (ours.none { abs(it.ring - b) <= 3 } && was.optString("bg_bright") != "$b") return touched("ring brightness $b") }
        if (p.has("bg_ct") && was.optString("bg_ct") != p.optString("bg_ct")) touched("ring white")
    }
    private fun near(d: JSONObject, o: JSONObject): Boolean {
        fun n(j: JSONObject, k: String) = (j.opt(k) as? Number)?.toInt()
        for (k in listOf("1", "2", "4", "5", "6")) { val a = n(d, k) ?: continue; val b = n(o, k) ?: continue
            val far = when (k) { "1" -> if ((a > 0) != (b > 0)) 1 else 0; "2" -> abs(a - b); "5" -> abs(a - b).let { min(it, 360 - it) } - 5; else -> abs(a - b) - 35 }
            if (far > 0) return false }
        return true
    }
    private fun ours(d: JSONObject) = recent().any { near(d, Strip.said(it)) }
    /** It may also tell of the way between two colours, so close to a change of ours it is only a doubt. */
    private fun stripSaid(d: JSONObject) { if (!inside || free || wasStrip == null || ours(d)) return; if (settling()) doubt = true else touched("strip $d") }

    // MARK: where they are

    private val scannedLately get() = scanned != 0L && SystemClock.elapsedRealtime() - scanned < 1_800_000
    fun look() { scope.launch { find(true); news?.let { n -> Handler(android.os.Looper.getMainLooper()).post { n() } } } }
    private suspend fun find(all: Boolean) {
        if (!all && scannedLately) return
        scanned = SystemClock.elapsedRealtime(); val gate = Semaphore(28)
        fun lampAt(h: String) = runCatching { Wire(h, Ceiling.LAMP, "id", 700) {}.let { w -> try { w.ask(JSONObject().put("id", 1).put("method", "get_prop").put("params", JSONArray().put("bg_power")), 1200).optJSONArray("result")?.optString(0).orEmpty().isNotEmpty() } finally { w.close() } } }.getOrDefault(false)
        fun stripAt(h: String) = runCatching { Wire(h, Strip.PORT, "sn", 700) {}.let { w -> try { val sn = "${System.currentTimeMillis()}"; w.ask(JSONObject().put("cmd", 0).put("pv", 0).put("sn", sn).put("msg", JSONObject()), 1200).optJSONObject("msg")?.let { it.has("did") && it.optString("dtp") != "00" } ?: false } finally { w.close() } } }.getOrDefault(false)
        var l = lamp.takeIf { lampAt(it) }; var s = strip.takeIf { it.isNotEmpty() && stripAt(it) }
        if (l == null || s == null) {
            val me = runCatching { NetworkInterface.getNetworkInterfaces().toList().filter { it.isUp && !it.isLoopback }.flatMap { it.inetAddresses.toList() }.filterIsInstance<Inet4Address>().filter { it.isSiteLocalAddress }.map { it.hostAddress!! } }.getOrDefault(emptyList())
            withTimeoutOrNull(25_000) { coroutineScope {
                me.map { it.substringBeforeLast('.') }.distinct().take(2).flatMap { p -> (1..254).map { "$p.$it" } }.filter { it !in me }.map { h -> async { gate.withPermit { if (l == null && lampAt(h)) l = h; if (s == null && stripAt(h)) s = h } } }.awaitAll()
            } }
        }
        l?.let { Prefs.put("moodLamp", it) }; s?.let { Prefs.put("moodStrip", it) }
        found = listOfNotNull(if (l != null) "מנורת התקרה" else null, if (s != null) "פס הלד" else null).joinToString(" ו").let { if (it.isEmpty()) "לא נמצאו אורות ברשת" else "נמצאו: $it" }
        say("found ${l != null} ${s != null}")
    }

    // MARK: the colour of a scene

    /** Out of a small picture of the film: a colour that stands out, not the grey average of everything. null: nothing to say. */
    fun colour(px: IntArray, w: Int, h: Int, soft: Boolean): Hue? {
        fun luma(c: Int) = (0.299f * (c shr 16 and 255) + 0.587f * (c shr 8 and 255) + 0.114f * (c and 255)) / 255
        fun row(y: Int) = (0 until w).maxOf { luma(px[y * w + it]) }
        fun col(x: Int) = (0 until h).maxOf { luma(px[it * w + x]) }
        // The black bars are not part of the picture.
        var t = 0; while (t < h / 3 && row(t) < 0.035f) t++; var b = h; while (b > h * 2 / 3 && row(b - 1) < 0.035f) b--
        var l = 0; while (l < w / 3 && col(l) < 0.035f) l++; var r = w; while (r > w * 2 / 3 && col(r - 1) < 0.035f) r--
        val bins = FloatArray(36); val hsv = FloatArray(3); var light = 0f; var n = 0; var weight = 0f
        val hs = FloatArray((b - t) * (r - l)); val ss = FloatArray(hs.size); val ws = FloatArray(hs.size)
        for (y in t until b) for (x in l until r) {
            val c = px[y * w + x]; Color.colorToHSV(c, hsv); light += luma(c)
            val k = hsv[1].pow(1.6f) * hsv[2].pow(0.8f); hs[n] = hsv[0]; ss[n] = hsv[1]; ws[n] = k; weight += k; bins[(hsv[0] / 10).toInt() % 36] += k; n++
        }
        if (n == 0) return null
        light /= n
        val most = if (soft) 0.45f else 1f; val lift = sqrt(light.coerceIn(0f, 0.6f) / 0.6f)
        fun made(hue: Float, sat: Float) = Hue(hue, sat.coerceIn(0f, 100f), (3 + 27 * lift * most).roundToInt(), (5 + 50 * lift * most).roundToInt())
        // A dark scene, or one without colours: a weak cold light and not a made-up colour.
        if (weight / n < 0.012f) return made(225f, if (light < 0.05f) 80f else 35f)
        val top = (0 until 36).maxByOrNull { bins[it] + 0.7f * (bins[(it + 1) % 36] + bins[(it + 35) % 36]) }!!; val mid = top * 10f + 5
        var dx = 0f; var sum = 0f; var sat = 0f
        for (i in 0 until n) { val d = ((hs[i] - mid + 540) % 360) - 180; if (abs(d) <= 25) { dx += d * ws[i]; sat += ss[i] * ws[i]; sum += ws[i] } }
        if (sum <= 0) return null
        return made((mid + dx / sum + 360) % 360, 100 * (sat / sum * 1.25f).coerceIn(0.35f, 1f))
    }
}

/** Looks at the film now and then, at a picture as small as a stamp, and checks that this costs the film nothing. */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class Eyes(private val c: Context, private val scope: CoroutineScope, private val view: () -> SurfaceView?, private val player: () -> androidx.media3.exoplayer.ExoPlayer?) {
    private var job: Job? = null; private val w = 48; private val h = 27
    private val small by lazy { Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888) }
    private val aside by lazy { HandlerThread("eyes", android.os.Process.THREAD_PRIORITY_BACKGROUND).apply { start() } }
    @Volatile private var busy = false; @Volatile private var misses = 0; @Volatile private var took = 0L; @Volatile private var looks = 0; private var last: Hue? = null

    fun open() { if (job?.isActive == true || !Ambience.on || !Ambience.scene) return; job = scope.launch { watch() } }
    fun shut() { job?.cancel(); job = null }
    fun close() { shut(); if (looks > 0) aside.quitSafely() }

    private fun drops(): Int = player()?.videoDecoderCounters?.let { it.ensureUpdated(); it.droppedBufferCount } ?: 0
    private suspend fun watch() {
        delay(1500)
        var open = true; var left = 14; var from = drops(); var with = 0f; var second = false           // windows of 14 looks, and after a bad one the same time without looking
        while (true) {
            if (open) look()
            delay(1000)
            if (misses >= 4) { Log.i("Popcorn", "eyes: the picture can't be read here"); return }
            if (looks >= 8 && took / looks > 90) return heavy("a look takes ${took / looks} ms")
            if (--left > 0) continue
            val n = (drops() - from) / 14f
            if (open) { if (n >= 0.3f) { with = n; open = false } else second = false }
            else { if (n < with * 0.5f) { if (second) return heavy("drops $with a second, without it $n"); second = true }; open = true }
            left = 14; from = drops()
        }
    }
    private fun heavy(why: String) {
        Log.i("Popcorn", "eyes: too heavy, $why"); Prefs.put("moodKind", "film"); Prefs.put("moodHeavy", true); Ambience.fixed()
        android.widget.Toast.makeText(c, "האור לפי הסצנה מכביד על הסטרימר. עברתי לאור קבוע", android.widget.Toast.LENGTH_LONG).show()
    }
    private fun look() {
        val s = view()?.holder?.surface?.takeIf { it.isValid } ?: return; if (busy) return
        busy = true; val at = SystemClock.elapsedRealtime()
        try {
            PixelCopy.request(s, null, small, { r ->
                took += SystemClock.elapsedRealtime() - at; looks++
                if (r == PixelCopy.SUCCESS) { misses = 0; val px = IntArray(w * h); small.getPixels(px, 0, w, 0, 0, w, h); Ambience.colour(px, w, h, Prefs.flag("moodSoft", false))?.let(::saw) } else misses++
                busy = false
            }, Handler(aside.looper))
        } catch (e: Exception) { misses++; busy = false }
    }
    /** Twice in a row, so that a flash of a shot doesn't light up the room. */
    private fun saw(h: Hue) { val l = last; last = h; if (l != null && !l.differs(h)) Ambience.scene(h) }
}
