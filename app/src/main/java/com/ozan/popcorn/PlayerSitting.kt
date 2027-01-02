package com.ozan.popcorn

import android.content.Context
import android.media.MediaCodecList
import android.os.SystemClock
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import androidx.media3.common.text.CueGroup
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.TransferListener
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.SeekParameters
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** What to play. `source` and `words`: what already plays on the phone, so that nothing has to be looked for. */
class Order(val title: Title, val episode: Episode?, val at: Double? = null, val source: JSONObject? = null, val words: JSONObject? = null, val choose: Boolean = false)

enum class Stage { LOOKING, CHOOSING, STARTING, ON, TROUBLE }

/** A track inside the video. */
class Inner(val group: Tracks.Group, val index: Int, val language: String, val name: String, val on: Boolean, val text: Boolean) { val id get() = "${group.mediaTrackGroup.id}:$index" }

/** What this streamer's own chips can show. */
object Able {
    private val decoders by lazy { runCatching { MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.filter { !it.isEncoder } }.getOrDefault(emptyList()) }
    private fun hard(n: String) = !n.startsWith("OMX.google") && !n.startsWith("c2.android") && !n.contains(".sw.")
    private fun shows(mime: String, w: Int, h: Int) = decoders.any { d -> hard(d.name) && d.supportedTypes.any { it.equals(mime, true) } &&
        runCatching { d.getCapabilitiesForType(mime).videoCapabilities.isSizeSupported(w, h) }.getOrDefault(false) }
    val av1 by lazy { shows(MimeTypes.VIDEO_AV1, 1920, 1080) }
    val hevc by lazy { shows(MimeTypes.VIDEO_H265, 1920, 1080) }
    val sharpest by lazy { if (shows(MimeTypes.VIDEO_H265, 3840, 2160) || shows(MimeTypes.VIDEO_H264, 3840, 2160)) 2160 else 1080 }
    /** Learned while playing: kinds it said it knew and didn't. */
    val refused = HashSet<String>()
    fun knows(f: Facts) = f.codec !in refused && (f.codec != "AV1" || av1) && (f.codec != "HEVC" || hevc)
}

/** The network itself, whatever the source is. */
enum class Line { FINE, WEAK, GONE }

object Meter {
    /** Slower than this may be too slow for some film. Above it a short test can't tell how fast the network really is. */
    const val PLENTY = 2_500_000.0
    private var seen = 0.0 to -1_000_000L
    /** Bytes a second, when it was seen to be weak in the last minutes. */
    val weak: Double? get() = seen.takeIf { SystemClock.elapsedRealtime() - it.second < 240_000 && it.first < PLENTY }?.first
    private val client by lazy { Net.client.newBuilder().cache(null).connectTimeout(6, java.util.concurrent.TimeUnit.SECONDS).readTimeout(6, java.util.concurrent.TimeUnit.SECONDS).callTimeout(9, java.util.concurrent.TimeUnit.SECONDS).build() }

    /** A picture of the film, from where all the pictures come. Bytes a second, or null when nobody answers. */
    suspend fun measure(picture: String?): Double? = withContext(Dispatchers.IO) {
        runCatching {
            client.newCall(okhttp3.Request.Builder().url("https://image.tmdb.org/t/p/original/${picture?.substringAfterLast('/') ?: ""}").build()).execute().use { r ->
                val s = r.body!!.byteStream(); val b = ByteArray(32_768); var n = 0; var first = 0L
                while (n < 1_500_000) { val k = s.read(b); if (k < 0) break; if (n == 0) first = SystemClock.elapsedRealtime(); n += k; if (SystemClock.elapsedRealtime() - first > 4000) break }
                val t = (SystemClock.elapsedRealtime() - first) / 1000.0
                if (n > 60_000 || (n > 0 && t > 2)) n / max(t, 0.05) else PLENTY
            }
        }.getOrNull()?.also { seen = it to SystemClock.elapsedRealtime() }
    }
    suspend fun back(picture: String?) { while (true) { delay(2500); if (measure(picture) != null) return } }
}

/** When the film ran out on a weak network, it collects more before it goes on. */
@OptIn(UnstableApi::class)
private class Patient(bytes: Int) : DefaultLoadControl(androidx.media3.exoplayer.upstream.DefaultAllocator(true, C.DEFAULT_BUFFER_SEGMENT_SIZE), 50_000, 180_000, 1_500, 4_000, bytes, false, 0, false) {
    @Volatile var seconds = 0
    override fun shouldStartPlayback(p: androidx.media3.exoplayer.LoadControl.Parameters): Boolean =
        super.shouldStartPlayback(p) && (!p.rebuffering || p.bufferedDurationUs >= seconds * 1_000_000L)
}

/** One sitting: finds the sources, starts the best one, goes to another when it fails, and remembers where it stopped. The same rules as on the phone. */
@OptIn(UnstableApi::class)
class Sitting(private val c: Context, order: Order, private val ui: Ui) {
    interface Ui {
        fun changed()                       // something in the list of facts below
        fun say(text: String)               // a passing word
        fun note(head: String, text: String) // a card at the side, that stays long enough to be read
        fun words(text: String, above: String = "")
        fun pictures(cues: CueGroup?)       // words that are pictures, from inside the video
        fun suggest(why: String?)           // the Hebrew is poor: should it be translated? null: no more
        fun over()                          // the film ended, or there is nothing to go on to
    }

    var title = order.title; private set
    var episode = order.episode; private set
    var stage = Stage.LOOKING; private set
    var trouble = ""; private set
    var sources: List<Source> = emptyList(); private set
    var pending = 0; private set
    var tried = 0; private set
    /** What the owner asked for, said while it loads. It isn't "another try". */
    var way: String? = null; private set
    var source: Source? = null; private set
    var inners: List<Inner> = emptyList(); private set
    var sounds: List<Inner> = emptyList(); private set
    var outer: List<OuterWords> = emptyList(); private set
    var picked: OuterWords? = null; private set
    var next: Episode? = null; private set
    private var spans: List<Skips.Span> = emptyList(); private var spansAsked = false; private var passed: Skips.Span? = null
    /** The opening that is on now, and can be skipped. */
    var skip: Skips.Span? = null; private set
    val credits: Double? get() = spans.firstOrNull { it.part == Skips.Part.CREDITS }?.from
    fun skipIt() { val s = skip ?: return; passed = s; skip = null; seek(s.to) }
    fun letItBe() { passed = skip; skip = null }
    var delay = 0.0; private set
    var synced = false; private set
    var waiting = true; private set
    var details: JSONObject? = null; private set
    var length = 0.0; private set
    var speed = 0.0; private set
    var net = Line.FINE; private set
    private var doubting: Job? = null           // the network is being asked, before a source is blamed
    private var calm = 0L                       // until then nothing is changed again only because it is slow
    private var waits = 0

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val got = AtomicLong()
    private val heap = Runtime.getRuntime().maxMemory()
    private val patient = Patient(min(160L * 1024 * 1024, max(48L * 1024 * 1024, heap * 45 / 100)).toInt())
    val player: ExoPlayer = ExoPlayer.Builder(c, Voice.Renderers(c).setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_ON).setEnableDecoderFallback(true))
        .setLoadControl(patient)
        .setAudioAttributes(AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MOVIE).build(), true).build()

    private var ids = emptyList<String>()
    private var root = emptyList<String>()
    private var names = emptyList<String>()
    private var original = ""
    private var minutes: Int? = null
    private var israeli = title.israeli
    private var seasons = emptyMap<Int, Int>()
    private val answers = LinkedHashMap<String, List<Source>>()
    private val unanswered = HashSet<String>()
    private val checked = HashSet<String>()
    private val failed = HashSet<String>()
    private val slowOnes = HashSet<String>(); private var proven: String? = null; private var proof: Job? = null
    private val second = HashMap<String, Long>()
    private var notices = 0
    private var late = false
    private var hand: Pair<String, Boolean>? = null
    private var group: String? = null
    private var held: Double? = null
    private var foreign: Source? = null
    private var ownChoice = false
    private var soundSet = false
    private var chosenWords = false
    private var asked = false
    private var byHand = false
    private var warmed = false
    private var hls = false
    private var cues = emptyList<Cue>()
    private var plain = emptyList<Cue>()                   // as in the file, before they were put in time
    private var placed: List<Int>? = null
    private var lines = ArrayList<Double>()
    private val broken = HashSet<String>()
    private val files = HashMap<String, List<Cue>>()       // those that were read already
    private var searching: Job? = null; private var compared = 0
    private var begunAt = 0.0
    private var begun = 0L
    private var saved = 0L
    private var sought = 0L
    private var stalls = ArrayList<Long>()
    private var work: Job? = null; private var patience: Job? = null; private var guardian: Job? = null; private var finding: Job? = null
    private var said = ""; private var saidAbove = ""
    private val now get() = SystemClock.elapsedRealtime()

    val time get() = if (stage == Stage.ON || stage == Stage.STARTING) max(0.0, player.currentPosition / 1000.0) else held ?: 0.0
    val buffered get() = player.bufferedPosition / 1000.0
    val paused get() = !holding && !player.playWhenReady
    /** Until the first picture stands on the screen the sound waits too. Boxes like this one open the picture slowly, and sound that started before it stays ahead of it. */
    private var holding = false; private var pictured = false; private var starting: Job? = null
    val series get() = title.kind == Kind.SERIES
    val isDubbed get() = source?.facts?.dub == true

    companion object {
        private class Heavy(val rate: Double, val kind: AddonKind, val at: Long)
        private var heavy: Heavy? = null            // more than the network could carry, a while ago
        private val facts = HashMap<String, JSONObject>()
        private suspend fun known(path: String): JSONObject? = facts[path] ?: withContext(Dispatchers.IO) { Tmdb.get(path) ?: Tmdb.get(path) }?.also { if (facts.size > 40) facts.clear(); facts[path] = it }
    }

    private var blind = 0L
    private fun tunnel(on: Boolean) { (player.trackSelectionParameters as? androidx.media3.exoplayer.trackselection.DefaultTrackSelector.Parameters)?.let { player.trackSelectionParameters = it.buildUpon().setTunnelingEnabled(on).build() } }
    /** Back to the usual way, and the film goes on. */
    private fun untunnel(why: String) { android.util.Log.i("Popcorn", "tunnel: $why"); Voice.refused = true; blind = 0; tunnel(false); ui.say("סנכרון החומרה לא עבד כאן, חזרתי לרגיל") }
    init {
        if (Voice.hardware) tunnel(true)
        player.addListener(object : Player.Listener {
            override fun onPlaybackStateChanged(state: Int) = state(state)
            override fun onPlayWhenReadyChanged(on: Boolean, why: Int) { if (!on) keep() else if (holding && player.playbackState == Player.STATE_READY) begin() else holding = false; ui.changed() }
            override fun onRenderedFirstFrame() { pictured = true; if (holding && player.playbackState == Player.STATE_READY) begin() }
            override fun onPlayerError(e: PlaybackException) {
                val its = e.errorCode in setOf(PlaybackException.ERROR_CODE_AUDIO_TRACK_INIT_FAILED, PlaybackException.ERROR_CODE_AUDIO_TRACK_WRITE_FAILED, PlaybackException.ERROR_CODE_DECODER_INIT_FAILED, PlaybackException.ERROR_CODE_DECODING_FAILED)
                if (Voice.tunnel && Voice.hardware && its) { untunnel(e.errorCodeName); player.prepare() } else broke(e)
            }
            override fun onTracksChanged(t: Tracks) = tracks(t)
            override fun onCues(g: CueGroup) = heard(g)
        })
        scope.launch { while (true) { delay(100); tick() } }
        scope.launch { var before = 0L; while (true) { delay(1000); val n = got.get(); if (player.isLoading && n > before) came((n - before).toDouble()); before = n } }
        val sent = order.source?.let { Source.sent(it, Addons.list) }
        open(order.choose, sent, order.at, order.words)
    }

    // MARK: finding

    private fun open(choose: Boolean, sent: Source? = null, at: Double? = null, given: JSONObject? = null) {
        listOf(work, patience, guardian, finding, doubting).forEach { it?.cancel() }
        stage = Stage.LOOKING; answers.clear(); unanswered.clear(); checked.clear(); failed.clear(); second.clear(); slowOnes.clear(); proven = null; late = false; held = at; warmed = false; sources = emptyList()
        translator?.cancel(); translating = null; untranslated = null; wants = false; halfway = null; weighing?.cancel(); poor = null; asksDone = false; ui.suggest(null)
        if (hand == null && Prefs.rule(title) == SourceRule.auto) Liked.mark(title)?.let { m -> Addons.usable.firstOrNull { it.name == m.addon }?.let { hand = it.address to m.dub } }
        tried = 0; notices = 0; foreign = null; outer = emptyList(); own(null, false); next = null; chosenWords = false; broken.clear(); files.clear(); searching?.cancel(); compared = 0; lines.clear(); byHand = false; delay = 0.0; synced = false; asked = false; length = 0.0
        spans = emptyList(); spansAsked = false; passed = null; skip = null
        ui.changed()
        // From the phone: it plays there already, so it can start here at once. The rest is looked for meanwhile.
        if (sent != null) {
            hand = sent.from.takeIf { f -> Addons.list.any { it.address == f } }?.let { it to sent.facts.dub }
            play(sent, at, true)
            given?.let { w -> w.text("url")?.let { u -> chosenWords = true; own(OuterWords(u, Tongue.code(w.optString("lang")), w.text("name"), w.optString("addon")), true); delay = w.optDouble("delay", 0.0); byHand = delay != 0.0 } }
        }
        work = scope.launch {
            if (Addons.usable.isEmpty()) { if (sent == null) stop("עוד אין תוספים. מחברים אותם פעם אחת מהאייפון: בפופקורן ← הגדרות ← המכשירים שלי."); return@launch }
            if (series && episode == null) episode = Store.last(title)?.let { Episode(it.season, it.episode, null, null, 0, null) } ?: Episode(1, 1, null, null, 0, null)
            val d = known(Nuvio.details(title)); details = d
            about(d); ui.changed()
            val imdb = title.imdb(d)
            root = listOfNotNull(imdb, "tmdb:${title.tmdb}"); ids = numbers(episode)
            episode?.let { e -> launch { next = after(e); ui.changed() } }
            val usable = Addons.usable.filter { it.pick("stream", title.kind.id, ids) != null }
            unanswered += usable.map { it.address }; pending = unanswered.size
            if (sent != null) words(sent)
            if (!choose && sent == null) patience = launch { delay(Prefs.patience * 1000L); late = true; if (stage == Stage.LOOKING) best()?.let { play(it, held) } }
            var torrents = 0; val silent = ArrayList<String>()
            if (d == null && usable.isEmpty()) return@launch giveUp("אין תשובה מהאינטרנט", choose)
            Addons.sources(title.kind.id, ids) { a -> launch {
                pending--; unanswered -= a.addon.address; torrents += a.torrents; if (a.failed) silent += a.addon.name
                answers[a.addon.address] = a.sources; line()
                if (choose && stage == Stage.LOOKING) { if (sources.isNotEmpty()) stage = Stage.CHOOSING }
                else if (stage == Stage.LOOKING) best()?.let { play(it, held) }
                if (stage != Stage.LOOKING) steps().forEach(::check)
                ui.changed()
            } }
        }
        work?.invokeOnCompletion { e -> if (e == null) scope.launch {
            if (stage != Stage.LOOKING || Addons.usable.isEmpty()) return@launch
            pending = 0; unanswered.clear()
            best()?.let { play(it, held) } ?: giveUp("לא נמצאו מקורות", choose)
        } }
    }
    /** Without a network nothing is found, and that says nothing about the film. It is looked for again by itself when the network is back. */
    private suspend fun giveUp(why: String, choose: Boolean) {
        if (Meter.measure(title.backdrop ?: title.poster) != null) return stop(why)
        net = Line.GONE; ui.changed()
        doubting?.cancel()
        doubting = scope.launch { Meter.back(title.backdrop ?: title.poster); net = Line.FINE; open(choose, at = held) }
    }
    private fun stop(why: String) { guardian?.cancel(); player.stop(); trouble = why; stage = Stage.TROUBLE; ui.changed() }

    private fun numbers(e: Episode?) = root.map { it + if (e != null) ":${e.season}:${e.number}" else "" }
    private fun line() { sources = Addons.list.flatMap { answers[it.address] ?: emptyList() } }

    /** The language it was made in and its length: by these a dubbed source, or one that isn't the film at all, gives itself away. */
    private suspend fun about(d: JSONObject?) {
        minutes = episode?.minutes?.takeIf { it > 0 }; names = listOf(title.name, title.original).filter { it.isNotEmpty() }; original = Tongue.code(title.language)
        if (d == null) return
        if (minutes == null) minutes = d.optInt("runtime").takeIf { it > 0 } ?: d.optJSONArray("episode_run_time")?.ints()?.firstOrNull { it > 0 }
        d.text("original_language")?.let { original = Tongue.code(it) }
        names = (names + listOfNotNull(d.text("title"), d.text("name"), d.text("original_title"), d.text("original_name"))).distinct()
        israeli = d.optJSONArray("origin_country")?.strings()?.contains("IL") == true || d.optJSONArray("production_countries")?.objects()?.any { it.optString("iso_3166_1") == "IL" } == true
        seasons = d.optJSONArray("seasons")?.objects()?.filter { it.optInt("season_number") > 0 }?.associate { it.optInt("season_number") to it.optInt("episode_count") } ?: emptyMap()
        // The English name is often the one in the names of the files.
        if (original != "en") known("/${title.kind.tmdb}/${title.tmdb}?language=en-US")?.let { e -> names = (names + listOfNotNull(e.text("title"), e.text("name"))).distinct() }
        episode?.let { e -> if (e.name == null) parts(e.season).firstOrNull { it.number == e.number }?.let { episode = it; if (it.minutes > 0) minutes = it.minutes } }
    }
    private val lists = HashMap<Int, List<Episode>>()
    suspend fun parts(season: Int): List<Episode> = lists[season] ?: withContext(Dispatchers.IO) { Tmdb.episodes(title.tmdb, season) }.also { if (it.isNotEmpty()) lists[season] = it }
    val allSeasons get() = seasons.keys.sorted()
    private suspend fun after(e: Episode): Episode? {
        parts(e.season).firstOrNull { it.number == e.number + 1 }?.let { return it.takeIf { x -> x.aired } }
        return if (seasons.containsKey(e.season + 1)) parts(e.season + 1).firstOrNull()?.takeIf { it.aired } else null
    }

    private fun steps() = Step.plan(Addons.usable.map { it.address to it.kind }, Prefs.rule(title), Prefs.lead(israeli, series), Prefs.smart, hand)
    /** Telegram is searched by name, so another film or episode may come up. The right one first, and of it the best picture. */
    private fun check(step: Step) {
        val new = step.from.filter { it !in checked && answers[it]?.firstOrNull()?.kind == AddonKind.telegram }
        if (new.isEmpty()) return
        for (a in new) answers[a] = Naming.ordered(answers[a]!!.map { it.copy(verdict = Naming.check(it.file, names, title.year, episode?.season, episode?.number)) })
        checked += new; line()
    }
    private fun wanted(s: Source) = s.facts.dub && (hand?.second == true || (Prefs.smart && Prefs.rule(title) == SourceRule.dub))
    /** Its own text says that it has only another language. */
    /** Files that say nothing of their language, or say it wrong, and were heard to speak another one. */
    private fun mark(s: Source) = s.hash ?: (s.file + "|" + (s.bytes ?: 0))
    val mayBeForeign get() = source != null && !isDubbed && original.isNotEmpty()
    /** "This isn't the language it says": never again by itself, and now the next one, from the same minute. */
    fun heardForeign() {
        val s = source ?: return
        Prefs.put("wrongSound", (Prefs.wrongSound + mark(s)).takeLast(300).joinToString("\n")); failed += s.id
        val n = Step.plan(Addons.usable.map { it.address to it.kind }, SourceRule.auto, Prefs.lead(israeli, series), Prefs.smart, null).firstNotNullOfOrNull { pick(it, dubs = false) } ?: return ui.say("לא נמצא מקור אחר עם השמע המקורי. אפשר לבחור ב״מקורות״")
        take(n); way = "עובר למקור אחר עם השמע המקורי…"; ui.changed()
    }
    private fun otherSound(s: Source) = (original.isNotEmpty() && mark(s) in Prefs.wrongSound) || Prefs.original && !wanted(s) && original.isNotEmpty() && s.facts.tongues.isNotEmpty() && original !in s.facts.tongues && "*" !in s.facts.tongues

    /** The next source to play, or none as long as it is worth waiting for a better add-on. */
    private fun best(): Source? {
        val steps = steps(); val tired = sources.filter { it.id in failed }.groupBy { it.from }.filter { it.value.size >= 3 }.keys; val waits = stage == Stage.LOOKING && !late
        for (s in steps) { check(s); pick(s, tired)?.let { return it }; if (waits && s.from.any { it in unanswered }) return null }
        if (unanswered.isNotEmpty()) return null
        for (s in steps) pick(s)?.let { return it }
        // What is still on its way to the server, or speaks another language, waits for last.
        for (s in steps) pick(s, last = true)?.let { return it }
        return null
    }

    /** Inside one step the order is the add-on's own: the same release as the last episode, else the first that this network and this streamer can carry. */
    private fun pick(step: Step, without: Set<String> = emptySet(), last: Boolean = false, sure: Boolean = false, dubs: Boolean = true): Source? {
        val all = sources.filter { s -> s.from in step.from && s.from !in without && s.id !in failed && !s.facts.fake && s.verdict != Naming.Verdict.WRONG && (!step.dub || s.facts.dub) && (dubs || !s.facts.dub) &&
            (!sure || s.verdict == Naming.Verdict.RIGHT) && (last || (!s.facts.slow && Able.knows(s.facts) && (step.dub || !otherSound(s)))) }
        val most = min(Prefs.most, Able.sharpest); val list = all.filter { it.facts.lines <= most }.ifEmpty { all }; val light = list.filter(::fits)
        // The very one that was chosen for this title before, and watched; in a series the same release.
        Liked.mark(title)?.takeIf { it.dub || !step.dub }?.let { m ->
            val mine = light.filter { it.addon == m.addon && it.facts.dub == m.dub }
            (mine.firstOrNull { it.file == m.file } ?: mine.firstOrNull { it.group != null && it.group == m.group && it.facts.lines == m.lines })?.let { return it }
        }
        if (light.isEmpty()) return list.minByOrNull { rate(it) ?: Double.MAX_VALUE }
        // A lighter file of the same sharpness comes before a less sharp one.
        val first = light.firstOrNull { it.facts.lines == list[0].facts.lines && it.verdict == list[0].verdict } ?: light[0]
        group?.let { g -> light.firstOrNull { it.group == g && it.verdict == first.verdict }?.let { return it } }
        if (Prefs.imax && !first.facts.imax) light.firstOrNull { it.facts.imax && it.facts.lines == first.facts.lines && it.verdict == first.verdict }?.let { return it }
        // Of the same picture, what is like those that were chosen by hand more than once.
        return light.filter { it.facts.lines == first.facts.lines && it.verdict == first.verdict && it.facts.imax == first.facts.imax && it.facts.dub == first.facts.dub }.maxByOrNull(Liked::bonus)?.takeIf { Liked.bonus(it) >= Liked.bonus(first) + 3 } ?: first
    }

    private fun rate(s: Source): Double? { val sec = if (length > 0 && s == source) length else (minutes ?: if (series) 45 else 110) * 60.0; return s.bytes?.let { it / sec } }
    private fun fits(s: Source): Boolean {
        val r = rate(s) ?: return true
        Meter.weak?.let { if (r * 1.25 > it) return false }
        heavy?.let { if (it.kind == s.kind && now - it.at < 1_200_000 && r > it.rate * 0.7) return false }
        return Prefs.carries(s.kind)?.let { r * 1.35 < it } ?: true
    }
    private var measured = 0; private var told = 0L
    private fun came(v: Double) {
        speed = if (speed == 0.0) v else speed * 0.7 + v * 0.3
        val k = source?.kind ?: return
        if (net == Line.WEAK && buffered - time > 45) { net = Line.FINE; patient.seconds = 0; ui.changed() }
        if (++measured < 8 || now - told < 10_000) return
        // With much ahead the film takes only what it needs: that says nothing about what could come, and a film in 1080p would then forbid every 4K.
        if (buffered - time > 15 && speed < (Prefs.carries(k) ?: Double.MAX_VALUE)) return
        told = now; Prefs.carried(Prefs.carries(k)?.let { it * 0.6 + speed * 0.4 } ?: speed, k)
    }

    // MARK: playing

    /** By hand. The same add-on, and the same kind of sound, goes on in the next episodes. */
    /** From the list, by hand. If it is still on after a few minutes, it is liked. */
    fun chose(s: Source) {
        val other = source != s; take(s); if (!other) return
        liking?.cancel()
        liking = scope.launch { var n = 0; while (n < 20) { delay(15_000); if (source != s) return@launch; if (stage == Stage.ON && !paused && !waiting) n++ }; Liked.learn(title, s) }
    }
    private var liking: Job? = null
    fun take(s: Source) { hand = s.from to s.facts.dub; patience?.cancel(); play(s, null, true) }

    private fun play(s: Source, from: Double? = null, chosen: Boolean = false, keepWay: Boolean = false) {
        val at = from ?: if (stage == Stage.ON || stage == Stage.STARTING) time else Store.spot(title, episode)
        if (source != s) { tried++; waits = 0 }
        doubting?.cancel(); doubting = null; patient.seconds = if (net == Line.WEAK) 25 else 0
        way = null
        ownChoice = chosen || (ownChoice && source == s); soundSet = false; begunAt = at; begun = now; measured = 0; speed = 0.0; stalls.clear(); length = 0.0; held = null
        if (!keepWay) hls = (s.filename ?: s.url).substringBefore('?').endsWith(".m3u8", true) || ".m3u8" in s.url
        source = s; stage = Stage.STARTING; waiting = true; inners = emptyList(); sounds = emptyList()
        val lang = if (wanted(s)) "he" else if (Prefs.original) original else ""
        player.trackSelectionParameters = player.trackSelectionParameters.buildUpon().clearOverrides().setPreferredAudioLanguage(lang.ifEmpty { null })
            .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false).setPreferredTextLanguage(null).setIgnoredTextSelectionFlags(C.SELECTION_FLAG_DEFAULT or C.SELECTION_FLAG_FORCED).build()
        player.setMediaSource(film(c, s, hls, counter), if (at > 1) (at * 1000).toLong() else C.TIME_UNSET)
        holding = true; pictured = false; starting?.cancel()
        player.playWhenReady = false
        player.prepare()
        watchOver(30)
        if (ids.isNotEmpty()) words(s)
        Store.opened(title, episode)
        ui.changed()
    }
    private val counter = object : TransferListener {
        override fun onTransferInitializing(s: DataSource, d: DataSpec, n: Boolean) {}
        override fun onTransferStart(s: DataSource, d: DataSpec, n: Boolean) {}
        override fun onBytesTransferred(s: DataSource, d: DataSpec, n: Boolean, bytes: Int) { got.addAndGet(bytes.toLong()) }
        override fun onTransferEnd(s: DataSource, d: DataSpec, n: Boolean) {}
    }

    /** A source that gives nothing for so long is left for the next one. */
    private fun watchOver(seconds: Int) { guardian?.cancel(); guardian = scope.launch { delay(seconds * 1000L); doubt() } }

    private fun state(s: Int) {
        when (s) {
            Player.STATE_READY -> {
                val l = player.duration.takeIf { it > 0 }?.let { it / 1000.0 } ?: 0.0
                // A few seconds that say "the file is still being downloaded" come in place of the film. No film is that short.
                if (stage == Stage.STARTING && l > 0 && l < (minutes?.let { min(600.0, it * 60 * 0.35) } ?: if (series) 120.0 else 600.0)) return notice()
                if (l > 0) length = l
                if (holding) { if (pictured) begin() else if (starting?.isActive != true) starting = scope.launch { delay(3000); begin() }; return }
                stage = Stage.ON; waiting = false; waits = 0; guardian?.cancel()
            }
            Player.STATE_BUFFERING -> if (stage == Stage.ON && !waiting) { waiting = true; watchOver(if (net == Line.WEAK) 90 else 40); if (now - sought > 6000) ranOut() }
            Player.STATE_ENDED -> ended()
            else -> {}
        }
        ui.changed()
    }

    /** Asked while the popcorn is still on the screen, and not in the middle of the film: does this source bring the film faster than it is watched?
     *  When it doesn't, another one of the same quality takes its place, without a word. */
    private fun carries(): Boolean {
        val s = source ?: return true; val r = rate(s) ?: return true
        if (ownChoice || proven == s.id || slowOnes.size >= 3) return true
        fun good() = buffered - time >= 12 || !player.isLoading || (measured >= 2 && speed >= r * 1.25)
        if (good()) { proven = s.id; return true }
        if (proof?.isActive == true) return false
        proof = scope.launch {
            val end = now + 7000
            while (now < end && !good()) { delay(300); if (source != s || !holding) return@launch }
            if (!good() && speed < r) {
                val v = Meter.measure(title.backdrop ?: title.poster) ?: 0.0
                if (source != s || !holding) return@launch
                if (v < Meter.PLENTY && v + speed < r * 1.2) thin(s, v + speed, false, begunAt)
                else {
                    slowOnes += s.id; heavy = Heavy(r, s.kind, now)
                    (equal(s) ?: if (speed > r * 0.8) null else lighter(s, max(speed * 0.85, r * 0.5)))?.let { return@launch play(it, begunAt) }
                    patient.seconds = 20
                }
                if (source != s) return@launch
            }
            proven = s.id; begin()
        }
        return false
    }
    /** As sharp as this one, and IMAX if this one is, but one that arrives in time: a smaller file, or from another add-on. */
    private fun equal(s: Source): Source? {
        val r = rate(s) ?: return null; val most = if (speed > 50_000) min(r * 0.85, speed * 0.85) else r * 0.7
        return sources.filter { o -> o.id != s.id && o.id !in failed && o.id !in slowOnes && !o.facts.slow && !o.facts.fake && o.verdict == s.verdict && Able.knows(o.facts) && !otherSound(o) &&
            o.facts.lines == s.facts.lines && o.facts.dub == s.facts.dub && (rate(o) ?: Double.MAX_VALUE).let { it <= most || (o.kind != s.kind && it < Double.MAX_VALUE && fits(o)) } }
            .maxWithOrNull(compareBy({ if (it.facts.imax == s.facts.imax) 1 else 0 }, { rate(it) ?: 0.0 }))
    }

    private fun begin() {
        if (!holding || stage != Stage.STARTING || !carries()) return
        starting?.cancel(); holding = false; stage = Stage.ON; waiting = false; waits = 0; guardian?.cancel()
        player.playWhenReady = true; ui.changed()
    }

    private fun broke(e: PlaybackException) {
        val s = source ?: return
        // A list of parts that didn't say what it is.
        if (!hls && stage == Stage.STARTING && e.errorCode == PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED) { hls = true; return play(s, begunAt, ownChoice, true) }
        if (e.errorCode in 4001..4005 && stage == Stage.STARTING) s.facts.codec?.let { if (it != "H.264") Able.refused += it }
        // Only what has to do with the way here is doubted. A file that can't be read is a bad file.
        if (e.errorCode in 2000..2999) doubt(dead = true) else fail()
    }

    /** The source whose words are translated, or were. Whoever translates has no better one to go to, so from then on nothing but the owner's own hand changes it. */
    private var rooted: String? = null
    private val stays get() = rooted != null && rooted == source?.id
    private var returns = 0
    /** The translated one doesn't answer: the same one again from the same place, each time a little later, and never another. */
    private fun again(s: Source, at: Double) {
        if (at - begunAt > 30) returns = 0
        if (++returns > 6) { returns = 0; player.stop(); return stop("המקור שתרגמת לא עונה כרגע. לא החלפתי אותו, והתרגום שמור. אפשר לנסות שוב בעוד כמה דקות, או לבחור אחר מהרשימה.") }
        ui.say("המקור נתקע. מחבר אותו מחדש, בלי להחליף"); doubting?.cancel()
        doubting = scope.launch { delay(min(8, returns * 2 - 1) * 1000L); if (source == s) { doubting = null; play(s, at, ownChoice) } }
    }
    private fun fail() {
        val s = source ?: return; val at = time
        if (stays) return again(s, at)
        // It already played well, so this is only a hiccup: the same source once more, from the same place.
        if (at - begunAt > 30 && length > 0 && now - (second[s.id] ?: -200_000L) > 180_000) { second[s.id] = now; return play(s, at, ownChoice) }
        leave(s, at, "המקור לא מגיב, עובר לבא")
    }
    private fun notice() { val s = source ?: return; notices++; leave(s, begunAt, "המקור לא מוכן, עובר לבא") }

    private fun leave(s: Source, at: Double, saying: String) {
        guardian?.cancel(); failed += s.id
        val n = if (failed.size - notices < 6 && notices < 12) best() else null
        val f = foreign
        when {
            n != null -> { if (stage == Stage.ON) ui.say(saying); play(n, at) }        // while the popcorn is on the screen nobody has to know
            (unanswered.isNotEmpty() || work?.isActive == true) && failed.size - notices < 6 -> { player.stop(); stage = Stage.LOOKING; late = true; held = at; ui.changed() }
            f != null -> { foreign = null; ui.say("לא נמצא מקור עם השמע המקורי"); play(f, at, true) }
            else -> stop(if (notices > 0 && notices == failed.size) "המקורות עוד יורדים לשרת. כדאי לנסות שוב בעוד כמה דקות." else "אף מקור לא עבד. אפשר לבחור אחר מהרשימה.")
        }
    }

    /** The film stopped to load. Twice in two minutes means that this source is more than the network can carry. */
    private fun ranOut() {
        val s = source ?: return
        if (now - begun < 8000 || buffered - time > 10) return
        stalls.add(now); stalls.removeAll { now - it > 120_000 }
        if (stalls.size < 2) return
        stalls.clear()
        doubt(stalled = true)
    }

    /** Before a source is blamed, the network itself is asked. When it is the network, going from source to source helps nobody: once to a lighter one,
     *  if there is, and from then on the film stays, and collects more ahead before it goes on. The same as on the phone. */
    private fun doubt(dead: Boolean = false, stalled: Boolean = false) {
        val s = source ?: return
        if (doubting != null && !dead) return
        guardian?.cancel(); doubting?.cancel()
        val at = time
        doubting = scope.launch {
            val v = Meter.measure(title.backdrop ?: title.poster)
            if (source != s) return@launch
            val stuck = dead || waiting || stage == Stage.STARTING
            if (v == null) {
                if (!stuck) { doubting = null; return@launch }
                net = Line.GONE; ui.changed()
                Meter.back(title.backdrop ?: title.poster)
                net = Line.FINE; doubting = null; ui.say("האינטרנט חזר")
                return@launch play(s, at, ownChoice)
            }
            if (!stuck && !stalled) { doubting = null; return@launch }
            val all = v + speed; val need = rate(s) ?: 0.0
            if (v < Meter.PLENTY && (if (need > 0) all < need * 1.2 else v < 500_000)) { doubting = null; return@launch thin(s, all, dead, at) }
            if (stage == Stage.STARTING && !dead && v < 700_000 && waits < 3) { doubting = null; waits++; net = Line.WEAK; ui.changed(); return@launch watchOver(30) }
            // On a weak line a cut says little about the source: it is tried again a few times, each time a little later.
            if (dead && v < Meter.PLENTY && waits < 3) { waits++; net = Line.WEAK; ui.changed(); delay(waits * 1000L); doubting = null; return@launch play(s, at, ownChoice) }
            doubting = null; net = Line.FINE
            if (stalled) slowSource(s) else fail()
        }
    }
    private fun mega(v: Double) = max(1, Math.round(v * 8 / 1_000_000).toInt())
    private fun thin(s: Source, v: Double, dead: Boolean, at: Double) {
        net = Line.WEAK; ui.changed()
        if (stays) { if (dead) again(s, at) else { patient.seconds = 30; watchOver(120) }; return }
        if (now > calm) {
            calm = now + 900_000
            lighter(s, v * 0.75)?.let {
                val need = rate(s)?.let { r -> " והסרט הזה צריך ${mega(r)}" } ?: ""
                ui.note("האינטרנט קצת עייף עכשיו", "מגיעים בערך ${mega(v)} מגה,$need. עברתי ל-${it.facts.quality ?: "גרסה קלה"} כדי שלא ייתקע. כשהאינטרנט יסתדר, אפשר לחזור לאיכות המלאה דרך ״מקורות״.")
                return play(it, at, ownChoice)
            }
        }
        if (++waits > 5) return fail()
        if (dead) play(s, at, ownChoice) else { patient.seconds = 25; watchOver(90) }
    }
    /** The best that fits, else the lightest there is, as long as it is much lighter. A dub stays a dub, and what was chosen by hand stays with its add-on. */
    private fun lighter(s: Source, most: Double): Source? {
        val r = rate(s) ?: Double.MAX_VALUE
        val all = sources.filter { o -> o.id !in failed && !o.facts.slow && !o.facts.fake && o.verdict != Naming.Verdict.WRONG && Able.knows(o.facts) && !otherSound(o) && o.id != s.id && (rate(o) ?: Double.MAX_VALUE) < r * 0.75 &&
            (!wanted(s) || o.facts.dub) && (!ownChoice || (o.from == s.from && o.facts.dub == s.facts.dub)) }
        val light = all.filter { rate(it)!! <= most }
        return steps().firstNotNullOfOrNull { step -> light.filter { it.from in step.from && (!step.dub || it.facts.dub) }.maxWithOrNull(compareBy({ it.facts.lines }, { if (it.facts.imax) 1 else 0 })) }
            ?: all.filter { rate(it)!! < r * 0.6 }.minByOrNull { rate(it)!! }
    }
    /** The network is fine, and still this source stops: its own server is slow. */
    private fun slowSource(s: Source) {
        if (stays) { patient.seconds = 30; return ui.say("המקור איטי. אוסף קדימה, ונשאר איתו בגלל התרגום") }
        if (now < calm) { patient.seconds = 20; return }
        calm = now + 600_000
        val r = rate(s) ?: run { patient.seconds = 20; return }
        heavy = Heavy(r, s.kind, now); slowOnes += s.id
        equal(s)?.let { ui.say("עברתי למקור מהיר יותר, באותה איכות"); return play(it, time, ownChoice) }
        val most = if (speed > 50_000) min(r * 0.7, speed * 0.85) else r * 0.6
        val n = lighter(s, most) ?: run { patient.seconds = 20; return ui.say("אוסף קצת קדימה, כדי שלא ייתקע") }
        ui.say("ממשיך ב-${n.facts.quality ?: "גרסה קלה"}, כדי שלא ייתקע"); play(n, time)
    }

    private fun ended() {
        if (length <= 0) return notice()
        if (time < length * 0.8) return doubt(dead = true)              // the source was cut off in the middle
        Store.put(title, episode, length, length, true)
        val n = next
        if (n != null && Prefs.next) go(n) else ui.over()
    }

    /** Another episode, from the same release where there is one. */
    fun go(e: Episode) { keep(); group = source?.group; player.stop(); episode = e; ownChoice = false; Store.opened(title, e); open(false) }
    fun again() = open(false, at = held)
    fun choose() = open(true)

    private fun tick() {
        if (stage != Stage.ON) return
        val t = time; thaw(t)
        // Sound, and no picture for some seconds.
        if (Voice.tunnel && Voice.hardware && !pictured && player.playbackState == Player.STATE_READY) { if (blind == 0L) blind = now else if (now - blind > 5000) untunnel("no picture") } else blind = 0
        if (picked != null) { val w = Words.at(t - delay, cues); val h = Words.at(t - delay, cues, true); if (w != said || h != saidAbove) { said = w; saidAbove = h; ui.words(w, h) } }
        val ep = episode
        if (!spansAsked && series && ep != null && length > 300 && details != null && Prefs.flag("skipIntro", true)) { spansAsked = true; scope.launch { val l = Skips.of(title, ep, title.imdb(details), length); if (episode == ep) spans = l } }
        skip = spans.firstOrNull { it.part != Skips.Part.CREDITS && it !== passed && t >= it.from && t < it.to - 2 }
        val n = next
        if (!warmed && Prefs.next && n != null && length > 300 && length - t < 150) { warmed = true; Addons.warm(title.kind.id, numbers(n)) }
        if (!paused && !waiting && now - saved > 5000) { val old = saved / 30_000; saved = now; Store.put(title, episode, t, length, saved / 30_000 != old) }
    }
    /** For the small pictures over the time line: plain and light versions of the same film, and at last the very file that plays. */
    fun light(): List<Source> {
        val s = source ?: return emptyList()
        if (net != Line.FINE || Meter.weak != null) return emptyList()
        if (plain(s)) return listOf(s)
        return sources.filter { it.id != s.id && plain(it) && it.id !in failed && !it.facts.slow && !it.facts.fake && it.verdict == Naming.Verdict.RIGHT && it.bytes != null }.sortedBy { it.bytes }.take(3) + s
    }
    fun plain(o: Source) = o.facts.hdr == null && o.facts.lines in 1..1080 && o.facts.codec != "AV1"
    /** Enough of the film is here for something else to use the network a little. */
    val rich get() = stage == Stage.ON && !paused && !waiting && net == Line.FINE && (buffered - time > 25 || (length > 0 && buffered > length - 3))
    val drops: Int get() = player.videoDecoderCounters?.let { it.ensureUpdated(); it.droppedBufferCount } ?: 0
    private var pictures = -1; private var movedAt = 0L; private var thawed = 0L
    /** On some streamers the picture can freeze while the sound goes on. A tiny step back opens it again, as the owner would do by hand. */
    private fun thaw(t: Double) {
        val c = player.videoDecoderCounters ?: return; c.ensureUpdated(); val n = c.renderedOutputBufferCount
        if (n == 0 || n != pictures || !player.isPlaying || waiting || now - sought < 5000 || (length > 0 && t > length - 8)) { pictures = n; movedAt = now; return }
        if (now - movedAt < 3500 || now - thawed < 20_000) return
        android.util.Log.i("Popcorn", "the picture stands at $t, opening it again"); thawed = now; movedAt = now; seek(max(0.0, t - 1))
    }
    fun keep() { if (stage == Stage.ON && time > 5) Store.put(title, episode, time, length, true) }

    // MARK: control

    fun toggle() { if (player.playWhenReady) player.pause() else player.play() }
    fun seek(to: Double, rough: Boolean = false) {
        val t = max(0.0, if (length > 0) min(to, length - 1) else to)
        sought = now; said = ""; saidAbove = ""; ui.words("")
        player.setSeekParameters(if (rough) SeekParameters.CLOSEST_SYNC else SeekParameters.EXACT)
        player.seekTo((t * 1000).toLong())
    }

    // MARK: sound and words

    private fun tracks(t: Tracks) {
        if (stage != Stage.STARTING && stage != Stage.ON || t.isEmpty) return
        val s = source ?: return
        // This streamer has no eyes, or no ears, for it.
        for ((type, what) in listOf(C.TRACK_TYPE_VIDEO to "סוג הווידאו", C.TRACK_TYPE_AUDIO to "סוג השמע")) if (t.containsType(type) && !t.isTypeSupported(type, true)) {
            if (type == C.TRACK_TYPE_VIDEO) s.facts.codec?.let { if (it != "H.264") Able.refused += it }
            scope.launch { if (source == s) leave(s, max(begunAt, time), "הסטרימר לא מכיר את $what הזה, עובר לבא") }
            return
        }
        fun of(type: Int) = t.groups.filter { it.type == type }.flatMap { g -> (0 until g.length).filter { g.isTrackSupported(it, true) }.map { i ->
            val f = g.getTrackFormat(i); val mime = f.sampleMimeType ?: ""
            val more = listOfNotNull(f.label, if (type == C.TRACK_TYPE_AUDIO) (f.codecs ?: mime.substringAfter('/')).uppercase() else null, if (type == C.TRACK_TYPE_AUDIO && f.channelCount > 0) "${f.channelCount} ערוצים" else null)
            Inner(g, i, Tongue.code(f.language), more.joinToString(" · "), g.isTrackSelected(i), listOf("pgs", "vobsub", "dvb", "dvd").none { it in mime.lowercase() || it in (f.codecs ?: "").lowercase() })
        } }
        val new = inners.isEmpty()
        inners = of(C.TRACK_TYPE_TEXT); sounds = of(C.TRACK_TYPE_AUDIO)
        scope.launch { if (source == s) { hearOriginal(); if (new) choose1() ; ui.changed() } }
    }

    private fun override(t: Inner?, type: Int) {
        player.trackSelectionParameters = player.trackSelectionParameters.buildUpon().clearOverridesOfType(type).apply { if (t != null) setOverrideForType(TrackSelectionOverride(t.group.mediaTrackGroup, t.index)) }.build()
    }
    fun pick(t: Inner, sound: Boolean) {
        if (sound) { soundSet = true; override(t, C.TRACK_TYPE_AUDIO) } else { wants = false; chosenWords = true; own(null, false); inner = t.id; override(t, C.TRACK_TYPE_TEXT) }
        ui.changed()
    }
    fun pick(w: OuterWords?) { wants = w?.made == true; searching?.cancel(); chosenWords = true; inner = null; own(w, true); ui.changed() }
    /** The track inside the video whose words are shown. */
    var inner: String? = null; private set

    /** The film speaks its own language. A source that has only another one is left, unless the owner chose it. */
    private fun hearOriginal() {
        val s = source ?: return
        if (soundSet || sounds.isEmpty()) return
        if (wanted(s)) { soundSet = true; sounds.firstOrNull { it.language == "he" }?.let { if (!it.on) override(it, C.TRACK_TYPE_AUDIO) }; return }
        if (!Prefs.original || original.isEmpty()) return
        soundSet = true
        val extra = Regex("comment|descri|director|isolated", RegexOption.IGNORE_CASE)
        val mine = sounds.filter { it.language == original }; val unknown = sounds.filter { it.language in setOf("", "und", "mul", "mis", "zxx", "qaa") }
        val t = mine.firstOrNull { it.on && !extra.containsMatchIn(it.name) } ?: mine.firstOrNull { !extra.containsMatchIn(it.name) } ?: mine.firstOrNull() ?: unknown.firstOrNull { it.on } ?: unknown.firstOrNull()
        if (t != null) { if (!t.on) override(t, C.TRACK_TYPE_AUDIO) }
        else if (!ownChoice) { if (foreign == null) foreign = s; leave(s, max(begunAt, time), "אין במקור הזה שמע מקורי, עובר לבא") }
    }

    private fun words(s: Source) {
        finding?.cancel()
        finding = scope.launch { outer = Addons.words(title.kind.id, ids, s).let { l -> picked?.takeIf { p -> l.none { it.url == p.url } }?.let { listOf(it) + l } ?: l }; asked = true; choose1(); weigh(); ui.changed() }
    }

    /** Inside the video they are always in time, so those come first; then the add-ons'. */
    private fun choose1() {
        val want = Prefs.language; val s = source ?: return
        if (chosenWords) { listen(); return }
        if (want.isEmpty() || (wanted(s) && want == "he")) return
        val t = inners.firstOrNull { it.language == want }
        when {
            t != null -> { own(null, false); inner = t.id; override(t, C.TRACK_TYPE_TEXT) }
            picked != null || inner != null && inners.any { it.id == inner } -> listen()
            ranked(want).isNotEmpty() -> find(want) { choose1() }        // none was good: whatever comes after it
            else -> run {
                // No Hebrew anywhere: English is better than nothing.
                if (asked && want == "he") inners.firstOrNull { it.language == "en" }?.let { inner = it.id; override(it, C.TRACK_TYPE_TEXT) } ?: ranked("en").takeIf { it.isNotEmpty() }?.let { find("en") {} }
            }
        }
    }

    private fun own(w: OuterWords?, load: Boolean) {
        weighing?.cancel(); if (poor != null) { poor = null; ui.suggest(null) }
        picked = w; cues = emptyList(); plain = emptyList(); placed = null; fitter?.cancel(); whole = false; lines.clear(); said = ""; ui.words(""); ui.pictures(null)
        if (w != null) inner = null
        if (w == null && inner == null) override(null, C.TRACK_TYPE_TEXT)
        listen()
        if (w == null || !load) return
        scope.launch {
            val l = read(w)
            if (picked != w) return@launch
            if (l != null) { cues = l; plain = l; fitWhole(w); if (!w.made) weigh(); return@launch ui.changed() }
            picked = null
            // Another one in the same language, also when this one was chosen by hand: nobody chose a message about an error.
            if (ranked(w.language).isEmpty()) { ui.say("לא נמצאו כתוביות תקינות"); return@launch ui.changed() }
            if (chosenWords) ui.say("הכתוביות האלה פגומות, מחליף לאחרות")
            find(w.language) { ui.say("לא נמצאו כתוביות תקינות") }
        }
    }
    private var timeline: Pair<String, List<Timeline.Reference>>? = null
    private var fitter: Job? = null
    private var whole = false           // the whole file is in place already
    /** The times of the whole file at once, by the index of the video, before a single line was heard. */
    private suspend fun times(s: Source): List<Timeline.Reference> {
        if (timeline?.first != s.id) { val l = runCatching { Timeline.read { from, n -> Addons.piece(s, from, n) } }.getOrDefault(emptyList()); timeline = s.id to l; return l }
        return timeline!!.second
    }
    private fun fitWhole(w: OuterWords) {
        fitter?.cancel(); whole = false
        val s = source ?: return
        if (!Prefs.sync || byHand) return
        fitter = scope.launch {
            // The film itself comes first on a weak box and a weak network.
            while (stage != Stage.ON || waiting) delay(500)
            delay(1500)
            val lines = times(s); if (lines.isEmpty() || source != s || picked != w) return@launch
            var f: Whole.Fit?
            do {
                // More of a translation may come meanwhile. The times are found again, with the new words.
                val file = plain
                f = withContext(Dispatchers.Default) { Whole.fit(file, lines) }
                if (source != s || picked != w || byHand) return@launch
            } while (plain !== file)
            if (f == null) { if (!chosenWords && compared < 3) { compared++; better(w) { Whole.fit(it, lines) != null } }; return@launch }
            cues = f.cues; placed = f.order; delay = 0.0; synced = true; whole = true; said = ""
            if (abs(f.shift) > 0.25) ui.say("הכתוביות סונכרנו")
            ui.changed()
        }
    }
    private val fullLength get() = if (length > 0) length else (minutes ?: 0) * 60.0
    /** Those of one language that weren't found to be broken, the ones made for this very file first. */
    private fun ranked(language: String): List<OuterWords> {
        val video = source?.let { it.filename ?: it.title }
        return outer.withIndex().filter { !it.value.made && it.value.language == language && it.value.url !in broken }.sortedByDescending { Fitting.alike(it.value.release, video) - it.index * 0.15 }.map { it.value }
    }
    /** Reads it, once, and looks whether it is really what it says. A message in place of the words is never shown. */
    private suspend fun read(w: OuterWords): List<Cue>? {
        files[w.url]?.let { return it }
        val (d, _) = Addons.bytes(w.url)
        val l = withContext(Dispatchers.Default) { d?.let { runCatching { Words.parse(Words.text(Words.open(it))) }.getOrNull() } ?: emptyList() }
        if (Fitting.judge(l, w.language, fullLength) == null) { broken += w.url; return null }
        files[w.url] = l
        return l
    }
    /** A few are read together, and the one that fits this video best is shown. The slow ones aren't waited for. */
    private fun find(language: String, nothing: () -> Unit) {
        searching?.cancel()
        searching = scope.launch {
            repeat(4) {
                val some = ranked(language).take(4); if (some.isEmpty()) return@repeat
                val video = source?.let { it.filename ?: it.title }
                val asked = some.map { w -> async { read(w) } }
                // The first good one opens a short wait for the others.
                while (asked.any { it.isActive } && asked.none { it.isCompleted && it.getCompleted() != null }) delay(80)
                val end = now + 2000; while (asked.any { it.isActive } && now < end) delay(80)
                val best = some.withIndex().mapNotNull { (i, w) ->
                    val l = asked[i].takeIf { it.isCompleted }?.getCompleted() ?: return@mapNotNull null
                    w to Fitting.alike(w.release, video) - i * 0.15 + (Fitting.judge(l, language, fullLength) ?: -20.0)
                }.maxByOrNull { it.second }?.first
                asked.forEach { it.cancel() }
                if (best != null) { if (picked == null) own(best, true); ui.changed(); return@launch }
            }
            nothing()
        }
    }
    /** These are not in time with the video. Others of the same language are tried against it, and if one is, it takes their place. */
    private fun better(than: OuterWords, fits: (List<Cue>) -> Boolean) {
        searching?.cancel()
        searching = scope.launch {
            for (w in ranked(than.language).filter { it != than }.take(12)) {
                val l = read(w) ?: continue
                val good = withContext(Dispatchers.Default) { fits(l) }
                if (picked != than || chosenWords || byHand) return@launch
                if (good) { ui.say("נמצאו כתוביות שמתאימות יותר"); own(w, true); return@launch ui.changed() }
            }
        }
    }
    val hasWords get() = cues.isNotEmpty()

    // MARK: Hebrew where there is none, or where it is poor

    /** Why it is worth translating although something in Hebrew may be there. null: what there is, is good. */
    var poor: String? = null; private set
    /** How much of it is done. */
    var translating: Double? = null; private set
    /** Why it stopped. */
    var untranslated: String? = null; private set
    private var wants = false           // is shown once its first lines are here, unless something else was picked since
    val smart get() = outer.firstOrNull { it.made }
    val showsSmart get() = Prefs.language == "he" && (smart != null || ranked("en").isNotEmpty())
    private var weighing: Job? = null; private var translator: Job? = null; private var asksDone = false
    private class Half(val of: String, val done: List<Cue>, val ready: Set<Int>)
    private var halfway: Half? = null           // what is translated already, for the next try
    private val wholeHebrew get() = inners.any { it.language == "he" && "forced" !in it.name.lowercase() }
    /** There is English to translate from, and it wasn't done yet. */
    val mayTranslate get() = Prefs.language == "he" && outer.none { it.made } && ranked("en").isNotEmpty()

    /** Looks at the Hebrew that is shown, once it had its chance to be put in time, and at the English beside it. */
    private fun weigh() {
        weighing?.cancel()
        if (Prefs.language != "he" || original == "he" || !Gemini.on) return
        weighing = scope.launch {
            var n = 0
            do { delay(2000) } while (++n < 90 && !(stage == Stage.ON && !waiting && asked && fitter?.isActive != true && searching?.isActive != true))
            val s = source ?: return@launch
            if (!mayTranslate || translating != null || isDubbed || wholeHebrew || stage != Stage.ON) return@launch
            val p = picked; val he = p?.let { files[it.url] }.orEmpty(); val none = ranked("he").none { it.url in files }
            if (none) { if (chosenWords) return@launch } else if (p?.language != "he" || he.isEmpty()) return@launch
            val lines = timeline?.takeIf { it.first == s.id }?.second.orEmpty()
            // From English that isn't in time nothing better comes out.
            val en = ranked("en").take(4).firstNotNullOfOrNull { w -> read(w)?.takeIf { l -> lines.isEmpty() || withContext(Dispatchers.Default) { Whole.fit(l, lines) } != null } } ?: return@launch
            if (source != s || picked != p) return@launch
            if (none && Prefs.translates) return@launch translate()
            val why = if (none) "אין כתוביות בעברית" else {
                val share = if (byHand || lines.isEmpty() && synced) 1.0 else if (lines.isNotEmpty()) withContext(Dispatchers.Default) { Whole.fit(he, lines)?.share ?: 0.0 } else null
                Fitting.poor(he, en, fullLength, share, Fitting.leaked(s.filename ?: s.title)) ?: return@launch
            }
            if (picked != p) return@launch
            poor = why; ui.changed()
            if (asksDone || chosenWords) return@launch
            asksDone = true; ui.suggest(why)
            delay(14_000); ui.suggest(null)
        }
    }

    fun translate() {
        if (translating != null) return
        if (!Gemini.on) return ui.say("מוסיפים מפתח של Gemini בפופקורן באייפון: הגדרות ← תרגום כתוביות")
        weighing?.cancel(); ui.suggest(null); translating = 0.0; untranslated = null; wants = true; rooted = source?.id; ui.say("מכין את התרגום, עוד רגע יש עברית"); ui.changed()
        translator?.cancel()
        translator = scope.launch {
            // The one that is on the screen, or the one that fits this file best; and of the good ones the one that was made for this very version of the film.
            val all = ranked("en").let { l -> picked?.takeIf { it in l }?.let { listOf(it) + (l - it) } ?: l }; val film = source
            val lines = if (Prefs.sync && film != null) times(film) else emptyList()
            var found: Pair<OuterWords, List<Cue>>? = null
            for (w in all.take(6)) {
                val l = read(w) ?: continue
                if (found == null) found = w to l
                if (lines.isEmpty()) break
                if (withContext(Dispatchers.Default) { Whole.fit(l, lines) } != null) { found = w to l; break }
            }
            val (w, file) = found ?: run { translating = null; untranslated = "לא נמצאו כתוביות באנגלית"; ui.changed(); return@launch ui.say("לא נמצאו כתוביות באנגלית לתרגם מהן") }
            val new = OuterWords(OuterWords.MADE + w.url.hashCode(), "he", "תרגום אוטומטי", "Gemini", w.release)
            withContext(Dispatchers.IO) { Gemini.kept(file) }?.let { t -> translating = null; return@launch show(new, file.zip(t) { c, x -> c.copy(text = x) }) }
            var again = 0
            while (true) {
                try { gemini(w, file, new); return@launch } catch (e: Gemini.Trouble) {
                    // There is no other here, so it tries again by itself, from the line where it stopped.
                    if (e.why != Gemini.Why.NET && e.why != Gemini.Why.CROWDED || again >= 12) { translating = null; untranslated = e.why.text; ui.changed(); return@launch ui.say(e.why.text) }
                    if (again++ == 0) ui.say(e.why.text + " ממשיך לנסות לבד")
                    delay(30_000)
                }
            }
        }
    }

    private suspend fun gemini(w: OuterWords, all: List<Cue>, new: OuterWords) {
        val had = halfway?.takeIf { it.of == w.url && it.done.size == all.size }
        val done = ArrayList(had?.done ?: all); val ready = HashSet(had?.ready.orEmpty()); val before = ready.size
        // From what is said now to the end, and the beginning last.
        val t = time - delay; val here = all.indexOfFirst { it.to > t - 5 }.coerceAtLeast(0)
        val order = ((here until all.size) + (0 until here)).filter { it !in ready }; val about = Gemini.about(title, episode); val missing = ArrayList<Int>()
        suspend fun part(ids: List<Int>, quick: Boolean): Map<Int, String> {
            val from = ids.first(); val last = (maxOf(0, from - 8) until from).filter { done[it].text != all[it].text }.map { all[it].text to done[it].text.replace('\n', ' ') }
            return Gemini.translate(ids.map { it to all[it].text }, about, last, quick) { ui.say("Gemini עמוס, ממשיך עם מודל אחר") }
        }
        fun put(i: Int, x: String) { done[i] = all[i].copy(text = Gemini.lines(x)) }
        var at = 0
        while (at < order.size) {
            // A small part first, so that Hebrew is on the screen in seconds.
            val ids = order.subList(at, min(at + if (at == 0) 40 else 150, order.size))
            val got = try { part(ids, at == 0) } catch (e: Gemini.Trouble) {
                if (e.why != Gemini.Why.STRANGE) throw e
                // Too much at once, or something in it was refused: in halves, and what fails again stays in English.
                ids.chunked((ids.size + 1) / 2).map { h -> try { part(h, false) } catch (x: Gemini.Trouble) { if (x.why != Gemini.Why.STRANGE) throw x; emptyMap() } }.fold(emptyMap<Int, String>()) { a, b -> a + b }
            }
            for (i in ids) got[i]?.let { put(i, it); ready += i } ?: run { missing += i }
            halfway = Half(w.url, ArrayList(done), HashSet(ready))
            show(new, ArrayList(done))
            at += ids.size; translating = (before + at).toDouble() / all.size; ui.changed()
        }
        if (missing.isNotEmpty() && missing.size < 200) try { part(missing.sorted(), true).forEach { (i, x) -> if (i in all.indices && missing.remove(i)) put(i, x) }; show(new, ArrayList(done)) } catch (_: Gemini.Trouble) {}
        translating = null; halfway = null; ui.changed()
        if (missing.size * 50 < all.size) withContext(Dispatchers.IO) { Gemini.keep(all, done.map { it.text }) }
    }

    /** The words are shown from the first part on, and the rest takes its place as it comes. */
    private fun show(new: OuterWords, done: List<Cue>) {
        files[new.url] = done
        if (smart?.url != new.url) outer = listOf(new) + outer.filter { !it.made }
        // Until now what was there before stayed.
        if (picked != new) { if (wants) pick(new); return }
        // In time already: only the words change.
        plain = done; val p = placed
        if (cues.size == done.size) cues = cues.mapIndexed { i, c -> c.copy(text = done[p?.get(i) ?: i].text) } else { cues = done; placed = null; fitWhole(new) }
    }

    /** A track inside the video, of any language, keeps the time for the add-ons' words. It isn't shown. */
    private fun listen() {
        if (picked == null || !Prefs.sync || byHand) return
        val t = inners.filter { it.text }.let { l -> l.firstOrNull { "forced" !in it.name.lowercase() } ?: l.firstOrNull() } ?: return
        if (!t.on) override(t, C.TRACK_TYPE_TEXT)
    }
    private fun heard(g: CueGroup) {
        if (picked != null) {
            if (g.cues.isEmpty() || !Prefs.sync || byHand || cues.isEmpty() || whole) return
            val t = g.presentationTimeUs / 1e6
            if (lines.any { abs(it - t) < 0.05 }) return
            lines.add(t); if (lines.size > 16) lines.removeAt(0)
            val now = ArrayList(lines); val file = cues; val from = picked
            scope.launch {
                val d = withContext(Dispatchers.Default) { Sync.delay(now, file) } ?: run {
                    // Sixteen lines, and nothing is at its place: these belong to another version.
                    if (now.size >= 16 && !synced && !chosenWords && compared < 3 && from != null && picked == from) { compared++; lines.clear(); better(from) { Sync.delay(now, it) != null } }
                    return@launch
                }
                if (byHand || picked != from) return@launch
                if (abs(d - delay) > 0.15) { delay = Math.round(d * 100) / 100.0; ui.say("הכתוביות סונכרנו") }
                synced = true
            }
            return
        }
        if (inner == null) return
        // One that asks for the head of the picture says so by its line.
        fun top(c: androidx.media3.common.text.Cue) = c.line != androidx.media3.common.text.Cue.DIMEN_UNSET && (if (c.lineType == androidx.media3.common.text.Cue.LINE_TYPE_FRACTION) c.line in 0f..0.4f else c.line in 0f..6f)
        fun said(top: Boolean) = g.cues.filter { top(it) == top }.mapNotNull { it.text?.toString() }.filter { it.isNotBlank() }.joinToString("\n") { Words.clean(it).lines().joinToString("\n") { l -> Words.straight(l) } }
        ui.pictures(g.takeIf { x -> x.cues.any { it.bitmap != null } })
        ui.words(said(false), said(true))
    }
    /** By the owner. From then on nothing changes it by itself. */
    fun shift(to: Double) { byHand = true; synced = false; delay = Math.round(to.coerceIn(-300.0, 300.0) * 100) / 100.0; said = ""; ui.changed() }

    // MARK: the Hebrew dub

    private var undubbed: Source? = null
    /** The best dubbed file of exactly this film or episode. Only when its own name says so, and never for what was made in Hebrew. */
    val dubbed: Source? get() = if (original == "he") null else Addons.usable.filter { it.kind == AddonKind.telegram && it.address in checked }.map { it.address }.toSet().takeIf { it.isNotEmpty() }?.let { pick(Step(it, true), sure = true) }
    fun playDubbed() { val s = dubbed ?: return; undubbed = source; chosenWords = false; own(null, false); take(s); settle(s); way = "עובר לדיבוב עברי…"; ui.changed() }
    /** The language was chosen, and not only a file: that is known at once, also for the next time it is opened. */
    private fun settle(s: Source) { liking?.cancel(); if (!s.facts.dub && Prefs.rule(title) == SourceRule.dub) { Prefs.put("rule.${title.key}", SourceRule.auto.name); Door.forget(title) }; Liked.learn(title, s) }
    fun playUndubbed() {
        val there = undubbed?.takeIf { u -> u.id !in failed && sources.any { it.id == u.id } }
        val s = there ?: Step.plan(Addons.usable.map { it.address to it.kind }, SourceRule.auto, Prefs.lead(israeli, series), Prefs.smart, null).firstNotNullOfOrNull { pick(it, dubs = false) } ?: return ui.say("לא נמצא מקור עם השמע המקורי")
        take(s); settle(s); way = "חוזר לשמע המקורי…"; ui.changed()
    }

    /** For the phone. */
    fun json(whole: Boolean): JSONObject = JSONObject().put("t", title.json()).put("s", episode?.season ?: 0).put("e", episode?.number ?: 0).put("name", episode?.name ?: "").put("at", time).put("l", length).put("paused", paused).put("on", stage == Stage.ON).put("more", next != null)
        .apply { if (whole) { source?.let { put("source", it.json()) }; picked?.takeIf { !it.made }?.let { put("words", JSONObject().put("url", it.url).put("lang", it.language).put("name", it.name ?: "").put("delay", delay)) } } }

    fun close() { keep(); scope.cancel(); player.release() }
}

/** By IMDb number when there is one, since most sources know only that. */
fun Title.imdb(d: JSONObject?): String? = d?.optJSONObject("external_ids")?.text("imdb_id")?.takeIf { it.startsWith("tt") }

/** How a file is fetched, the way its add-on asked. */
@OptIn(UnstableApi::class)
fun film(c: Context, s: Source, list: Boolean = (s.filename ?: s.url).substringBefore('?').endsWith(".m3u8", true) || ".m3u8" in s.url, meter: TransferListener? = null): MediaSource {
    val http = DefaultHttpDataSource.Factory().setAllowCrossProtocolRedirects(true).setConnectTimeoutMs(15_000).setReadTimeoutMs(25_000).setTransferListener(meter)
        .setUserAgent(s.headers.entries.firstOrNull { it.key.equals("user-agent", true) }?.value ?: "Popcorn").setDefaultRequestProperties(s.headers.filterKeys { !it.equals("user-agent", true) })
    val item = MediaItem.Builder().setUri(s.url).apply { if (list) setMimeType(MimeTypes.APPLICATION_M3U8) }.build()
    return DefaultMediaSourceFactory(DefaultDataSource.Factory(c, http)).createMediaSource(item)
}
