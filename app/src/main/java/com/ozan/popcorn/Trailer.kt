package com.ozan.popcorn

import android.annotation.SuppressLint
import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.Toast
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder
import java.util.Calendar

/**
 * The trailer with Hebrew words. The film database hardly knows any, but the distributors in Israel, and people who translate, put them on YouTube.
 * So the same search is made there that a person would make, and only what surely belongs to this film is taken.
 */
object Trailers {
    class Clip(val key: String, val hebrew: Boolean)
    private class Found(val key: String, val title: String, val channel: String, val seconds: Int, val year: Int, val order: Int)
    private val kept = java.util.concurrent.ConcurrentHashMap<String, List<Clip>>()
    /** What was found stays for some days: the search is what takes longest. */
    private val times = java.util.concurrent.ConcurrentHashMap<String, Long>(); private var file: java.io.File? = null
    fun init(c: android.content.Context) {
        val f = java.io.File(c.cacheDir, "trailers2.json"); file = f; val now = System.currentTimeMillis()
        runCatching { JSONObject(f.readText()).let { j -> j.keys().forEach { k -> val o = j.getJSONObject(k); val at = o.getLong("t")
            if (now - at < 5 * 86_400_000L) { times[k] = at; kept[k] = o.getJSONArray("c").objects().map { Clip(it.getString("k"), it.optBoolean("h")) } } } } }
    }
    fun known(t: Title) = kept[t.key]
    @Synchronized private fun save() {
        val f = file ?: return; val j = JSONObject()
        times.entries.sortedByDescending { it.value }.take(400).forEach { (k, at) -> kept[k]?.let { l -> j.put(k, JSONObject().put("t", at).put("c", JSONArray(l.map { JSONObject().put("k", it.key).put("h", it.hebrew) }))) } }
        runCatching { val n = java.io.File(f.path + ".new"); n.writeText(j.toString()); n.renameTo(f) }
    }

    /** The best first. The next one is for a clip that may be shown only on YouTube itself. */
    suspend fun of(t: Title, d: JSONObject?): List<Clip> {
        kept[t.key]?.let { return it }
        val known = known(d)
        val searched = if (t.israeli) emptyList() else search(t, d)
        val out = (known.filter { it.hebrew } + searched + known.filter { !it.hebrew }.take(3)).distinctBy { it.key }.toMutableList()
        // The film database seldom says that a clip is translated, but its own name on YouTube does.
        for (i in 0 until minOf(2, out.size)) if (!out[i].hebrew && (t.israeli || translatedAlready(called(out[i].key)))) out[i] = Clip(out[i].key, true)
        if (out.isNotEmpty()) { kept[t.key] = out; if (searched.isNotEmpty() || t.israeli) { times[t.key] = System.currentTimeMillis(); save() } }
        return out
    }

    /** What the clip is called on YouTube itself. */
    private suspend fun called(key: String): String = Net.text("https://www.youtube.com/oembed?format=json&url=" + URLEncoder.encode("https://www.youtube.com/watch?v=$key", "UTF-8"))?.let { runCatching { JSONObject(it).optString("title") }.getOrNull() } ?: ""
    /** A Hebrew name with "טריילר" in it, or one that says it is translated: the words are in the picture already. */
    private fun translatedAlready(name: String) = hebrew.containsMatchIn(name) && (trailer.containsMatchIn(name) || translated.containsMatchIn(name))

    fun known(d: JSONObject?): List<Clip> {
        fun score(v: JSONObject) = (if (v.optString("iso_639_1") == "he") 100 else 0) + (when (v.optString("type")) { "Trailer" -> 40; "Teaser" -> 20; else -> 0 }) + if (v.optBoolean("official")) 5 else 0
        return d?.optJSONObject("videos")?.optJSONArray("results")?.objects()?.filter { it.optString("site") == "YouTube" && score(it) >= 20 }
            ?.sortedByDescending(::score)?.mapNotNull { v -> v.text("key")?.let { Clip(it, v.optString("iso_639_1") == "he" || translatedAlready(v.optString("name"))) } } ?: emptyList()
    }

    private suspend fun search(t: Title, d: JSONObject?): List<Clip> {
        val original = d?.text(if (t.kind.movies) "original_title" else "original_name") ?: ""
        val english = if (original.any { it in 'a'..'z' || it in 'A'..'Z' }) original else ""
        val found = LinkedHashMap<String, Found>()
        val asks = listOfNotNull("${t.name} טריילר מתורגם ${t.year ?: ""}", english.ifEmpty { null }?.let { "$it ${t.year ?: ""} טריילר מתורגם לעברית" })
        // Both at once, and in their order.
        val pages = coroutineScope { asks.map { q -> async { Net.text("https://www.youtube.com/results?hl=en&search_query=" + URLEncoder.encode(q.trim(), "UTF-8"),
                mapOf("User-Agent" to "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/130.0 Safari/537.36", "Accept-Language" to "en", "Cookie" to "SOCS=CAI"))?.let(::read) } }.awaitAll() }
        pages.filterNotNull().forEach { l -> l.forEach { f -> found.putIfAbsent(f.key, f) } }
        return found.values.mapNotNull { f -> score(f, t, english)?.let { it to f } }.sortedByDescending { it.first }.take(4).onEach { (s, f) -> android.util.Log.i("Popcorn", "found $s ${f.key} ${f.seconds}s ${f.year} ${f.channel}: ${f.title}") }.map { Clip(it.second.key, true) }
    }

    private val hebrew = Regex("[א-ת]")
    private val translated = Regex("מתורגם|תרגום|מתורגמת|כתוביות|מדובב|דיבוב|עברית|hebrew|heb ?sub", RegexOption.IGNORE_CASE)
    private val trailer = Regex("טריילר|טיזר|קדימון|trailer|teaser", RegexOption.IGNORE_CASE)
    private val other = Regex("ביקורת|סקירה|תגוב|ריאקשן|reaction|review|פרודי|parody|מאחורי הקלעים|סצנה|ראיון|משחק|gameplay|הסבר|fan ?made|concept|פסקול|soundtrack|ניתוח|דירוג", RegexOption.IGNORE_CASE)
    private val houses = Regex("פורום פילם|forum ?film|united king|יונייטד קינג|קולנוע לב|lev cinema|טוליפ|tulip|סרטי נחשון|nachshon|גלובוס|globus|warner bros.*(israel|ישראל)|disney.*(israel|ישראל)|דיסני|universal.*(israel|ישראל)|sony.*(israel|ישראל)|netflix.*(israel|ישראל)|yes|cellcom|hot|סרט.*מתורגמ|טריילרים", RegexOption.IGNORE_CASE)

    private fun words(s: String) = s.lowercase().replace(Regex("[\"'׳״`’]"), "").split(Regex("[^\\p{L}\\p{N}]+")).filter { it.isNotEmpty() }
    private fun has(all: List<String>, name: String): Boolean { val w = words(name); return w.isNotEmpty() && all.windowed(w.size).any { it == w } }

    private fun score(f: Found, t: Title, english: String): Double? {
        val all = words(f.title)
        val byHebrew = has(all, t.name); val byEnglish = english.isNotEmpty() && has(all, english)
        if (!byHebrew && !byEnglish || !trailer.containsMatchIn(f.title) || other.containsMatchIn(f.title.replace(t.name, "").replace(english.ifEmpty { "\u0000" }, "", true))) return null
        // Hebrew words in the name of the clip, or it is one more English one.
        if (!hebrew.containsMatchIn(f.title)) return null
        if (f.seconds !in 15..330) return null
        val year = t.year
        if (year != null) {
            val said = Regex("(?<!\\d)(19|20)\\d\\d(?!\\d)").findAll(f.title).map { it.value.toInt() }.filter { y -> !t.name.contains("$y") && !english.contains("$y") }.toList()
            if (said.isNotEmpty() && said.none { it in year - 1..year + 1 }) return null
            // Another film of the same name, from before this one was thought of.
            if (f.year < year - 2) return null
        }
        // "2", "3": the next part of the story is another film.
        val mine = words(t.name) + words(english); if (all.any { it.toIntOrNull() in 2..12 && it !in mine } && Regex("(?:${Regex.escape(t.name)}|${Regex.escape(english.ifEmpty { "\u0000" })})\\s*[:\\-]?\\s*([2-9]|1[0-2])(?!\\d)", RegexOption.IGNORE_CASE).containsMatchIn(f.title)) return null
        var s = 0.0
        if (translated.containsMatchIn(f.title)) s += 4
        if (byHebrew) s += 2; if (byEnglish) s += 1
        if (houses.containsMatchIn(f.channel)) s += 3 else if (hebrew.containsMatchIn(f.channel)) s += 1
        if (Regex("טיזר|teaser", RegexOption.IGNORE_CASE).containsMatchIn(f.title)) s -= 1.5
        if (f.seconds >= 60) s += 1
        return s - f.order * 0.12
    }

    /** What the page of results holds. */
    private fun read(page: String): List<Found> {
        val from = page.indexOf("ytInitialData = ").takeIf { it >= 0 } ?: return emptyList(); val to = page.indexOf(";</script>", from); if (to < 0) return emptyList()
        val j = runCatching { JSONObject(page.substring(from + 16, to)) }.getOrNull() ?: return emptyList()
        val out = ArrayList<Found>(); val now = Calendar.getInstance().get(Calendar.YEAR)
        fun said(o: JSONObject?) = o?.text("simpleText") ?: o?.optJSONArray("runs")?.objects()?.joinToString("") { it.optString("text") } ?: ""
        fun walk(x: Any?) {
            when (x) {
                is JSONArray -> for (i in 0 until x.length()) walk(x.opt(i))
                is JSONObject -> {
                    val v = x.optJSONObject("videoRenderer")
                    if (v != null) {
                        val long = said(v.optJSONObject("lengthText")).split(":").mapNotNull { it.toIntOrNull() }.fold(0) { a, b -> a * 60 + b }
                        val ago = Regex("(\\d+) year").find(said(v.optJSONObject("publishedTimeText")))?.groupValues?.get(1)?.toInt() ?: 0
                        v.text("videoId")?.let { out += Found(it, said(v.optJSONObject("title")), said(v.optJSONObject("ownerText")), long, now - ago, out.size) }
                    } else x.keys().forEach { walk(x.opt(it)) }
                }
            }
        }
        walk(j)
        return out.take(25)
    }
}

/** The trailer, here and not in another app. YouTube's own player, on the whole screen. */
@SuppressLint("SetJavaScriptEnabled")
class TrailerScreen(a: MainActivity, private val t: Title, private val clips: List<Trailers.Clip>) : Screen(a) {
    private var at = 0; private var web: WebView? = null; private var playing = false; private var gone = false
    private val word = a.label(18f, CREAM, R.font.rubik_medium).apply { text = "טוען טריילר…" }
    private val time = a.label(16f, CREAM, R.font.rubik_bold)
    private val sheet = View(a).apply { setBackgroundColor(NIGHT) }
    private val line = View(a).apply { background = rounded(CREAM, a.dp(2).toFloat()); pivotX = 0f; scaleX = 0f }
    private val foot = LinearLayout(a).apply {
        orientation = LinearLayout.VERTICAL; layoutDirection = View.LAYOUT_DIRECTION_LTR; alpha = 0f; setPadding(dp(48), dp(40), dp(48), dp(30)); background = android.graphics.drawable.GradientDrawable(android.graphics.drawable.GradientDrawable.Orientation.BOTTOM_TOP, intArrayOf(0xCC000000.toInt(), 0))
        addView(a.label(20f, CREAM, R.font.rubik_bold).apply { text = sided(t.name) + " · טריילר"; textAlignment = View.TEXT_ALIGNMENT_VIEW_END; layoutDirection = View.LAYOUT_DIRECTION_RTL; textAlignment = View.TEXT_ALIGNMENT_VIEW_START }, LinearLayout.LayoutParams(MATCH, WRAP))
        addView(FrameLayout(a).apply { background = rounded(Color.parseColor("#4DFFFFFF"), dp(2).toFloat()); addView(line, FrameLayout.LayoutParams(MATCH, MATCH)) }, LinearLayout.LayoutParams(MATCH, dp(4)).apply { topMargin = dp(12) })
        addView(time, LinearLayout.LayoutParams(WRAP, WRAP).apply { topMargin = dp(8) })
    }
    private val glass = View(a).apply { isFocusable = true; isClickable = true; defaultFocusHighlightEnabled = false; setOnClickListener { js("toggle()") } }
    private val away = Runnable { if (playing) foot.animate().alpha(0f).setDuration(300).start() }
    private var slow = 0
    private val late = Runnable { if (!playing) { if (++slow >= 2) outside() else next() } }
    override val view = FrameLayout(a).apply {
        setBackgroundColor(Color.BLACK)
        addView(sheet, FrameLayout.LayoutParams(MATCH, MATCH)); addView(word, FrameLayout.LayoutParams(WRAP, WRAP, Gravity.CENTER)); addView(foot, FrameLayout.LayoutParams(MATCH, WRAP, Gravity.BOTTOM)); addView(glass, FrameLayout.LayoutParams(MATCH, MATCH))
    }

    private inner class Ears {
        @JavascriptInterface fun state(s: Int) { view.post { heard(s) } }
        @JavascriptInterface fun time(now: Double, all: Double) { view.post { if (all > 0) { line.scaleX = (now / all).coerceIn(0.0, 1.0).toFloat(); time.text = "${clock(now)} / ${clock(all)}" } } }
        /** YouTube wants to see a person first. That holds for every clip here, so its own app shows it. */
        @JavascriptInterface fun wall() { view.post { outside() } }
        @JavascriptInterface fun bad() { view.post { next() } }
    }

    override fun shown(first: Boolean) {
        if (!first) return
        glass.requestFocus()
        // Some boxes come without a browser inside.
        val w = runCatching { WebView(a) }.getOrNull() ?: return outside()
        web = w
        w.settings.javaScriptEnabled = true; w.settings.mediaPlaybackRequiresUserGesture = false; w.settings.domStorageEnabled = true
        w.setBackgroundColor(Color.BLACK); w.webChromeClient = object : WebChromeClient() {
            override fun onConsoleMessage(m: android.webkit.ConsoleMessage): Boolean { if ("ermissions" !in m.message() && "ecognized" !in m.message()) android.util.Log.i("Popcorn", "trailer: " + m.message().take(400)); return true }
            override fun getDefaultVideoPoster(): android.graphics.Bitmap = android.graphics.Bitmap.createBitmap(1, 1, android.graphics.Bitmap.Config.ARGB_8888)
        }; w.isFocusable = false; w.descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
        w.webViewClient = object : android.webkit.WebViewClient() { 
            override fun onPageCommitVisible(v: WebView, url: String?) = eyes(v)
            override fun onPageFinished(v: WebView, url: String?) = eyes(v)
            private fun eyes(v: WebView) { v.evaluateJavascript("window.late=${Voice.of(false)};window.words=${if (clips[at].hebrew) 0 else 1}", null); v.evaluateJavascript(TRAILER_EYES, null) }
        }
        w.addJavascriptInterface(Ears(), "app");
        // Always on the screen: a page that isn't seen doesn't start a video by itself. Until it plays a dark sheet lies over it.
        view.addView(w, 0, FrameLayout.LayoutParams(MATCH, MATCH))
        load()
    }
    private fun load() {
        playing = false; word.visibility = View.VISIBLE; sheet.visibility = View.VISIBLE; android.util.Log.i("Popcorn", "trailer ${clips[at].key} ${clips[at].hebrew} of ${clips.size}"); view.removeCallbacks(late); view.postDelayed(late, 14_000)
        val clip = clips[at]; val more = if (clip.hebrew) "" else "&cc_lang_pref=he&cc_load_policy=1"
        // YouTube refuses to play in apps that don't say who they are.
        web?.loadUrl("https://www.youtube.com/embed/${clip.key}?autoplay=1&controls=0&rel=0&fs=0&disablekb=1&iv_load_policy=3&playsinline=1&hl=he$more", mapOf("Referer" to "https://com.ozan.popcorn/"))
    }
    private fun heard(s: Int) {
        if (gone) return
        when (s) {
            1 -> { val was = playing; playing = true; view.removeCallbacks(late); word.visibility = View.GONE; sheet.visibility = View.GONE; if (was) hide(1500) else show() }
            2 -> { playing = false; view.removeCallbacks(away); foot.animate().alpha(1f).setDuration(150).start() }
            0 -> a.onBackPressed()
        }
    }
    private fun show() { foot.animate().alpha(1f).setDuration(150).start(); hide(3000) }
    private fun hide(after: Long) { view.removeCallbacks(away); view.postDelayed(away, after) }
    private fun js(s: String) { web?.evaluateJavascript(s, null) }
    /** May not be shown here, or doesn't answer: the next one, and at the end YouTube's own app. */
    private fun next() { if (gone) return; if (at + 1 < clips.size) { at++; load() } else outside() }
    private fun outside() {
        if (gone) return
        val i = Intent(Intent.ACTION_VIEW, Uri.parse("https://www.youtube.com/watch?v=${clips[0].key}"))
        runCatching { a.startActivity(Intent(i).setPackage("com.google.android.youtube.tv")) }.recoverCatching { a.startActivity(i) }.onFailure { Toast.makeText(a, "הטריילר לא נפתח", Toast.LENGTH_SHORT).show() }
        a.onBackPressed()
    }
    override fun arrow(key: Int): Boolean { js("jump(${if (key == KeyEvent.KEYCODE_DPAD_RIGHT) 10 else -10})"); show(); return true }
    override fun hidden() { if (gone) return; gone = true; view.removeCallbacks(late); view.removeCallbacks(away); web?.let { it.stopLoading(); it.loadUrl("about:blank"); view.removeView(it); it.destroy() }; web = null }
}

/** The page is YouTube's own. Only its video is asked how it goes. */
const val TRAILER_EYES = """(function(){if(window.pop)return;window.pop=1;var last=-9,n=0,wall=0,told=0;function V(){return document.querySelector('video')}
var st=document.createElement('style');st.textContent='[data-pop]{opacity:0!important}.ytp-caption-segment{background:transparent!important;color:#fff!important;font-family:Arial,"Noto Sans Hebrew",sans-serif!important;font-weight:700!important;text-shadow:0 0 3px #000,0 0 3px #000,0 1px 3px #000,1px 0 2px #000,-1px 0 2px #000!important}';(document.head||document.documentElement).appendChild(st);
var ring=[],pool=[],seenL=null,draws=0,since=0,slowL=0;
function lagging(){return window.late>0&&!window.dull&&!window.quiet}
function place(v){for(var i=0;i<pool.length;i++){var c=pool[i].style;c.left=v.style.left||0;c.top=v.style.top||0;c.width=v.style.width||'100%';c.height=v.style.height||'100%'}}
function clearLag(){ring=[];if(seenL){seenL.style.visibility='hidden';seenL=null}}
function unlag(v){clearLag();for(var i=0;i<pool.length;i++)pool[i].remove();pool=[];if(v)v.style.opacity=''}
function take(v){if(!lagging()){if(pool.length)unlag(v);return}
if(v.videoWidth&&v.currentTime>0){var W=Math.min(960,Math.max(480,Math.round(v.clientWidth*(window.devicePixelRatio||1)))),H=Math.round(W*v.videoHeight/v.videoWidth),c=null;
for(var i=0;i<pool.length;i++)if(pool[i]!==seenL&&ring.every(function(r){return r.c!==pool[i]})){c=pool[i];break}
if(!c&&pool.length<Math.ceil(window.late/33)+3){c=document.createElement('canvas');c.setAttribute('data-late','1');c.style.cssText='position:absolute;visibility:hidden;pointer-events:none;object-fit:contain';v.parentElement.insertBefore(c,v.nextSibling);pool.push(c);place(v)}
if(c){if(c.width!=W||c.height!=H){c.width=W;c.height=H}try{c.getContext('2d',{alpha:false}).drawImage(v,0,0,W,H);ring.push({t:performance.now(),c:c});draws++;v.style.opacity='0'}catch(x){window.dull=1;console.log('state-late no '+x);unlag(v)}}}}
function turnL(){var now=performance.now(),r=null;while(ring.length&&ring[0].t+window.late<=now)r=ring.shift();if(r){r.c.style.visibility='visible';if(seenL&&seenL!==r.c)seenL.style.visibility='hidden';seenL=r.c}requestAnimationFrame(turnL)}
function hook(v){if(v.hooked)return;v.hooked=1;v.addEventListener('emptied',function(){clearLag();since=0});
if(v.requestVideoFrameCallback){var f=function(){take(v);v.requestVideoFrameCallback(f)};v.requestVideoFrameCallback(f)}else{var l=-1,g=function(){if(v.currentTime!=l){l=v.currentTime;take(v)}requestAnimationFrame(g)};g()}requestAnimationFrame(turnL)}
function watchL(v){hook(v);if(!lagging()){if(pool.length)unlag(v);return}place(v);var now=performance.now();if(v.paused||v.readyState<3||!since){since=now;draws=0;return}
if(now-since>4000){var q=draws*1000/(now-since);since=now;draws=0;if(!window.toldL){window.toldL=1;console.log('state-late '+window.late+' fps '+q.toFixed(1))}if(q<15){if(++slowL>=2){window.dull=1;console.log('state-late too slow '+q.toFixed(1));unlag(v)}}else slowL=0}}
function cap(y){return /caption/.test((y.className&&y.className.baseVal===undefined?y.className:'')+' '+(y.id||''))}
function veil(y){if(y.hasAttribute('data-late')||/^(STYLE|SCRIPT|LINK)$/.test(y.tagName)||/(^| )(video-ads|ytp-ad)/.test(y.getAttribute('class')||''))return;if(window.words&&cap(y)){y.removeAttribute('data-pop');return}
if(window.words&&y.querySelector('.caption-window,.ytp-caption-window-container')){y.removeAttribute('data-pop');for(var i=0;i<y.children.length;i++)veil(y.children[i]);return}
if(!y.hasAttribute('data-pop'))y.setAttribute('data-pop','')}
function bare(){var v=V();if(!v)return;for(var x=v;x&&x.parentElement&&x!==document.body;x=x.parentElement){var c=x.parentElement.children;for(var i=0;i<c.length;i++)if(c[i]!==x)veil(c[i])}}
var due=0;new MutationObserver(function(){if(due)return;due=1;requestAnimationFrame(function(){due=0;bare()})}).observe(document.documentElement,{childList:true,subtree:true});bare();
function talk(){var p=document.getElementById('movie_player');if(!p||!p.getOption)return;try{
if(!window.words){if(p.unloadModule)p.unloadModule('captions');told++;return}
if(p.loadModule)p.loadModule('captions');var l=p.getOption('captions','tracklist')||[];if(!l.length){told++;return}
var he=/^(he|iw)/,t=l.filter(function(x){return he.test(x.languageCode)})[0];
if(!t){t=l.filter(function(x){return /^en/.test(x.languageCode)})[0]||l[0];var g=(p.getOption('captions','translationLanguages')||[]).filter(function(x){return he.test(x.languageCode)})[0]||{languageCode:'iw',languageName:'Hebrew'};t=Object.assign({},t,{translationLanguage:g})}
p.setOption('captions','track',t);p.setOption('captions','fontSize',2);told=99;console.log('state-words '+t.languageCode)}catch(x){told++}}
window.toggle=function(){var v=V();if(v){v.paused?v.play():v.pause()}};window.jump=function(s){var v=V();if(v)v.currentTime=Math.max(0,v.currentTime+s)};
window.still=function(){window.hush=1;var v=V();if(v)v.pause()};
window.other=function(k){var p=document.getElementById('movie_player');if(!p||!p.loadVideoById)return 0;last=-9;n=0;told=0;window.hush=0;p.loadVideoById(k);return 1};
setInterval(function(){var e=document.querySelector('.ytp-error');if(e&&e.offsetHeight>0){if(last!=-5){last=-5;console.log('refused: '+e.innerText);app.bad()}return}
var v=V();if(!v)return;if(window.hush){if(!v.paused)v.pause();last=-9;n=0;return}if(window.quiet)v.muted=true;n++;bare();watchL(v);if(!v.paused&&v.currentTime>0&&told<12)talk();if(n>9&&v.readyState==0&&!wall&&/\bbot\b|בוט/.test(document.body.innerText)){wall=1;console.log('wall');app.wall()}if(v.paused&&v.currentTime==0&&!v.ended&&n%4==1){var b=document.querySelector('.ytp-large-play-button');if(n>8&&b)b.click();else v.play().catch(function(x){console.log('play: '+x)})}
var s=v.ended?0:v.paused?2:v.currentTime>0.1&&(!lagging()||seenL)?1:3;if(s!=last&&!(s==2&&v.currentTime==0)){last=s;console.log('state '+s);app.state(s)}app.time(v.currentTime,v.duration||0)},300)})()"""
