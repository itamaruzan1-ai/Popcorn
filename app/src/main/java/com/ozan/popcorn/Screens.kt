package com.ozan.popcorn

import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.leanback.widget.OnChildViewHolderSelectedListener
import androidx.recyclerview.widget.RecyclerView
import coil.load
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject

private val genreNames = mapOf(35 to "קומדיה", 28 to "אקשן", 53 to "מתח", 18 to "דרמה", 878 to "מדע בדיוני", 16 to "אנימציה", 27 to "אימה", 80 to "פשע", 12 to "הרפתקאות",
    10749 to "רומנטי", 14 to "פנטזיה", 10751 to "משפחה", 9648 to "מסתורין", 36 to "היסטוריה", 10752 to "מלחמה", 99 to "דוקומנטרי", 10402 to "מוזיקה", 37 to "מערבון", 10764 to "ריאליטי")
fun Title.facts(vararg more: String?) = (listOf(if (rating > 0 && votes > 10) "★ %.1f".format(java.util.Locale.US, rating) else null, year?.toString()) + more +
    Taste.common(genres).distinct().mapNotNull { genreNames[it] }.take(3)).filterNotNull().joinToString("  ·  ")

fun Title.genreLine() = Taste.common(genres).distinct().mapNotNull { genreNames[it] }.take(3).joinToString(" · ")

/** The kettle while something is on its way, and a word under it; an empty bucket when nothing is. */
class Waiting(a: Context) : FrameLayout(a) {
    private val text = a.label(17f, DIM, R.font.rubik_medium, 3).apply { textAlignment = View.TEXT_ALIGNMENT_CENTER; gravity = Gravity.CENTER }
    private val kettle = KettleView(a).apply { visibility = View.GONE }
    private val empty = ImageView(a).apply { setImageResource(R.drawable.bucket_empty); adjustViewBounds = true }
    private val column = LinearLayout(a).apply {
        orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL
        addView(empty, LinearLayout.LayoutParams(dp(165), WRAP)); addView(text, LinearLayout.LayoutParams(WRAP, WRAP).apply { topMargin = dp(22) })
    }
    private val soon = Runnable { kettle.boil(true) }
    init {
        isFocusable = false; visibility = View.GONE
        addView(kettle, LayoutParams(MATCH, MATCH)); addView(column, LayoutParams(MATCH, WRAP, Gravity.CENTER))
    }
    /** Something is on its way. */
    fun say(s: String) {
        text.text = s; empty.visibility = View.GONE
        if (kettle.visibility != View.VISIBLE || visibility != View.VISIBLE) { kettle.again(); removeCallbacks(soon); postDelayed(soon, 900) }
        kettle.visibility = View.VISIBLE; visibility = View.VISIBLE; place()
    }
    /** There is nothing, and nothing is coming. */
    fun nothing(s: String) { text.text = s; kettle.visibility = View.GONE; empty.visibility = View.VISIBLE; visibility = View.VISIBLE; place() }
    fun gone() { visibility = View.GONE; removeCallbacks(soon) }
    private fun place() { column.translationY = if (kettle.visibility == View.VISIBLE) height * 0.17f else 0f }
    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) { super.onLayout(changed, l, t, r, b); place() }
}

// MARK: - home

/** What the pages with shelves share: the trailer that plays in the card one stands on. */
abstract class Shelves(a: MainActivity) : Screen(a), Actions {
    protected val teaser = Teaser(a, scope)
    override fun reached(item: Item.Card, card: StretchView) = teaser.want(item.title, place = {
        if (!card.isAttachedToWindow || card.open < 1f || a.top !== this) null else {
            val p = IntArray(2); card.getLocationInWindow(p); val q = IntArray(2); view.getLocationInWindow(q)
            android.graphics.RectF(0f, 0f, card.width.toFloat(), card.height.toFloat()).apply { offset((p[0] - q[0]).toFloat(), (p[1] - q[1]).toFloat()) }
        }
    }, say = card::film)
    override fun left(item: Item.Card) = teaser.stop()
    override fun covered() = teaser.close()
    override fun hidden() = teaser.close()
}

class HomeScreen(a: MainActivity) : Shelves(a) {
    private var kind = Kind.MOVIE
    private var rails: List<Rail> = emptyList()
    private var logos: Map<String, String?> = emptyMap()
    private var covers: Map<Kind, Map<String, String?>> = emptyMap()
    private val adapter = RowsAdapter(this)
    private val grid = rowsView(a, adapter)
    private val waiting = Waiting(a)
    private val kinds = Halves(a, ::choose)
    private val board = Billboard(a, scope, ::quickPlay, ::title)
    private val head = Row.Custom("board", board)
    private var loading: Job? = null
    private val bar = FrameLayout(a).apply {
        clipChildren = false; clipToPadding = false; setPadding(dp(48), dp(14), dp(48), dp(8)); setBackgroundColor(NIGHT)
        addView(a.sign("הגדרות", R.drawable.ic_settings) { a.push(SetupScreen(a)) }, FrameLayout.LayoutParams(WRAP, dp(40), Gravity.START or Gravity.CENTER_VERTICAL))
        addView(LinearLayout(a).apply {
            gravity = Gravity.CENTER_VERTICAL; clipChildren = false
            addView(a.sign("חיפוש", R.drawable.ic_search) { a.push(SearchScreen(a)) }, LinearLayout.LayoutParams(WRAP, dp(40)).apply { marginEnd = dp(4) })
            addView(kinds, LinearLayout.LayoutParams(WRAP, dp(40)))
            addView(a.tab("הרשימה שלי") { a.push(MineScreen(a)) }, LinearLayout.LayoutParams(WRAP, dp(40)).apply { marginStart = dp(4) })
        }, FrameLayout.LayoutParams(WRAP, WRAP, Gravity.CENTER))
        addView(ImageView(a).apply { setImageResource(R.drawable.bucket_small) }, FrameLayout.LayoutParams(dp(31), dp(38), Gravity.END or Gravity.CENTER_VERTICAL))
    }

    override val view = FrameLayout(a).apply {
        addView(teaser, FrameLayout.LayoutParams(dp(BROAD), dp(TALL)))
        addView(grid, FrameLayout.LayoutParams(MATCH, MATCH).apply { topMargin = dp(TOP) })
        addView(bar, FrameLayout.LayoutParams(MATCH, dp(TOP)))
        addView(waiting, FrameLayout.LayoutParams(MATCH, MATCH))
    }
    init {
        kinds[Kind.MOVIE].id = View.generateViewId(); listOf(board.play, board.more).forEach { it.nextFocusUpId = kinds[Kind.MOVIE].id }
        // The trailer of the great picture, while one stands on its keys.
        board.viewTreeObserver.addOnGlobalFocusChangeListener { old, new ->
            fun inside(v: View?): Boolean { var x: View? = v; while (x != null) { if (x === board) return true; x = x.parent as? View }; return false }
            val was = inside(old); val now = inside(new)
            if (now && !was) lift() else if (was && !now) teaser.stop()
        }
    }
    private fun lift() { board.title?.let { t -> teaser.want(t, 1500, { if (a.top === this && grid.selectedPosition <= 0) board.place(view) else null }, board::film) } }

    override fun shown(first: Boolean) {
        if (!first) { build(); refresh(); return }
        kinds.on(kind)
        waiting.say("מחמם את הפופקורן…")
        lookLogos()
        refresh()
    }

    /** Also once the lists are here: at the start there may have been no network yet. */
    private fun lookLogos() {
        if (logos.values.any { it != null }) return
        scope.launch { logos = withContext(Dispatchers.IO) { Discovery.logos() }; if (rails.isNotEmpty()) build() }
    }

    private fun choose(k: Kind) {
        if (k == kind) return
        kind = k; rails = emptyList()
        kinds.on(k)
        adapter.submit(emptyList()); adapter.rewind()
        waiting.say("מחמם את הפופקורן…")
        refresh()
    }

    private fun refresh() {
        loading?.cancel()
        val k = kind
        loading = scope.launch {
            withContext(Dispatchers.IO) {
                Discovery.home(k) { list ->
                    withContext(Dispatchers.Main) {
                        if (k != kind) return@withContext
                        val fresh = rails.isEmpty(); if (fresh) Turn.again(); rails = list.map { it.copy(items = it.items.map(Turn::of)) }; if (list.isNotEmpty()) Turn.learn(scope, list)
                        if (list.isEmpty()) {     // just after the streamer wakes up the network takes a while
                            waiting.say("מחכה לחיבור לאינטרנט…")
                            scope.launch { delay(3000); if (k == kind && rails.isEmpty()) refresh() }
                            return@withContext
                        }
                        waiting.gone(); build()
                        if (fresh) lookLogos()
                        if (covers[k] == null) scope.launch {
                            val found = withContext(Dispatchers.IO) { Discovery.covers(k) }
                            if (found.isNotEmpty()) { covers = covers + (k to found); if (k == kind) build() }
                            // The order of the Israeli page takes a little longer.
                            val israeli = withContext(Dispatchers.IO) { Discovery.israeliCover(k) }
                            if (israeli != null && found.isNotEmpty()) { covers = covers + (k to found + (Filter.israeli.name to israeli)); if (k == kind) build() }
                        }
                        if (a.top === this@HomeScreen && (fresh || a.currentFocus == null)) { grid.requestFocus(); grid.post { if (grid.selectedPosition <= 0) board.take() } }
                    }
                }
            }
        }
    }

    private fun build() {
        if (rails.isEmpty()) return
        // Another one of the first every few hours, and not what was seen already.
        if (board.title?.kind != kind) (rails.firstOrNull { it.id == "athome" } ?: rails.first()).items.take(8).filter { it.backdrop != null }.let { l -> l.filter { !Store.isSeen(it) && Store.vote(it) != Vote.disliked }.ifEmpty { l } }
            .let { l -> if (l.isNotEmpty()) { board.show(l[((System.currentTimeMillis() / 10_800_000) % l.size).toInt()]); if (board.hasFocus()) lift() } }
        val rows = arrayListOf<Row>(head)
        val recent = Store.recents().filter { it.title.kind == kind && !(kind.movies && Store.isSeen(it.title)) }.take(20)
        if (recent.isNotEmpty()) rows += Row.Shelf("recent", "המשך צפייה", recent.map {
            val s = Store.reached(it.title, it.season, it.episode)?.takeIf { s -> s.at > 20 && s.share < Store.ENOUGH }
            Item.Card(it.title.copy(place = null), share = s?.share?.toFloat()?.coerceAtLeast(0.03f) ?: 0f, line = listOfNotNull(if (it.season > 0) "עונה ${it.season} פרק ${it.episode}" else null,
                s?.let { s -> "נשארו ${maxOf(1, ((s.length - s.at) / 60).toInt())} דק׳" }).joinToString("  •  ").ifEmpty { null })
        })
        rows += rails.first().row()
        rows += Row.Shelf("hubs", "שירותי הסטרימינג", Catalog.hubs.map { Item.Tile("hub:${it.id}", ltr(it.title), it.tint, logos[it.id], true) })
        val mine = Store.wanted().filter { it.kind == kind }
        if (mine.isNotEmpty()) rows += Row.Shelf("mine", "הרשימה שלי", mine.map { Item.Card(it.copy(place = null)) })
        val stars = Store.starred().filter { it.kind == kind }
        if (stars.isNotEmpty()) rows += Row.Shelf("stars", "מועדפים", stars.map { Item.Card(it.copy(place = null)) })
        rows += Row.Shelf("filters", "לפי ז׳אנר", Filter.order.map { Item.Cover("filter:${it.name}", it.title, it.icon, it.tint, covers[kind]?.get(it.name), it == moving) })
        val rest = rails.drop(1).map { it.row() }
        rows += rest.take(6)
        val seen = Store.allSeen().filter { it.kind == kind }.take(20)
        if (seen.isNotEmpty()) rows += Row.Shelf("watched", "נצפו לאחרונה", seen.map { Item.Card(it.copy(place = null)) })
        rows += rest.drop(6)
        adapter.submit(rows)
    }

    /** The genre that is being carried to another place. */
    private var moving: Filter? = null
    private fun drop() { if (moving == null) return; moving = null; build() }
    override fun arrow(key: Int): Boolean {
        val f = moving ?: return false; val l = Filter.order.toMutableList(); val at = l.indexOf(f); val to = at + if (key == android.view.KeyEvent.KEYCODE_DPAD_LEFT) 1 else -1
        if (to in l.indices) { l.removeAt(at); l.add(to, f); Filter.order = l; build() }
        return true
    }
    override fun focus(item: Item) { if (moving != null && !item.id.startsWith("filter:")) drop() }
    override fun hold(item: Item) {
        if (item.id.startsWith("filter:")) { moving = Filter.valueOf(item.id.drop(7)); build(); android.widget.Toast.makeText(a, "מזיזים עם ימינה ושמאלה. OK מניח במקום", android.widget.Toast.LENGTH_LONG).show(); return }
        item.title()?.let(::quickPlay) ?: click(item)
    }
    override fun click(item: Item) {
        if (moving != null) return drop()
        when {
            item.title() != null -> title(item.title()!!)
            item.id.startsWith("hub:") -> a.openHub(Catalog.hub(item.id.drop(4)), kind)
            item.id.startsWith("filter:") -> a.push(GenreScreen(a, Filter.valueOf(item.id.drop(7)), kind))
        }
    }
    override fun back(): Boolean {
        if (moving != null) { drop(); return true }
        // From anywhere on the page to the keys at its top. Only from there the next one asks whether to leave.
        if (bar.hasFocus()) return false
        if (grid.selectedPosition > 0) grid.selectedPosition = 0
        kinds[kind].requestFocus(); return true
    }
    private companion object { const val TOP = 62 }
}

// MARK: - a service, a brand

class HubScreen(a: MainActivity, private val hub: Hub, private val brand: Brand?, private var kind: Kind) : Shelves(a) {
    private val adapter = RowsAdapter(this)
    private val grid = rowsView(a, adapter)
    private val waiting = Waiting(a)
    private var loading: Job? = null
    private var brandLogos: Map<String, String?> = emptyMap()
    private var scenes: Map<String, String?> = emptyMap()
    private var rails: List<Rail> = emptyList()
    private val kinds = Halves(a, ::choose)
    private val mark = ImageView(a).apply { scaleType = ImageView.ScaleType.FIT_START }

    override val view = FrameLayout(a).apply {
        addView(View(a).apply { background = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(hub.tint, NIGHT, NIGHT)) }, FrameLayout.LayoutParams(MATCH, dp(420)))
        addView(teaser, FrameLayout.LayoutParams(dp(BROAD), dp(TALL)))
        addView(grid, FrameLayout.LayoutParams(MATCH, MATCH).apply { topMargin = dp(84) })
        addView(LinearLayout(a).apply {
            gravity = Gravity.CENTER_VERTICAL; setPadding(dp(48), dp(24), dp(48), dp(12)); clipChildren = false; clipToPadding = false
            addView(mark, LinearLayout.LayoutParams(dp(44), dp(44)).apply { marginEnd = dp(14) })
            addView(a.label(28f, CREAM, R.font.rubik_black).apply { text = ltr(brand?.title ?: hub.title) }, LinearLayout.LayoutParams(WRAP, WRAP).apply { marginEnd = dp(28) })
            addView(kinds, LinearLayout.LayoutParams(WRAP, dp(46)))
        }, FrameLayout.LayoutParams(MATCH, WRAP))
        addView(waiting, FrameLayout.LayoutParams(MATCH, MATCH))
    }

    override fun shown(first: Boolean) {
        if (!first) return build()
        mark.roundCorners(a.dp(10))
        kinds.on(kind)
        kinds[kind].requestFocus()
        scope.launch { mark.show(Tmdb.image(withContext(Dispatchers.IO) { Discovery.logos() }[hub.id], "w154")) }
        load()
    }

    private fun choose(k: Kind) { if (k != kind) { kind = k; kinds.on(k); load() } }

    private fun load() {
        loading?.cancel(); rails = emptyList(); adapter.submit(emptyList()); adapter.rewind(); waiting.say("טוען…")
        val k = kind
        loading = scope.launch {
            val marks = async(Dispatchers.IO) { if (brand == null) hub.brands.pmap { it.id to Discovery.brandLogo(it) }.toMap() else emptyMap() }
            val seen = async(Dispatchers.IO) { if (brand == null) hub.brands.pmap { it.id to Discovery.brandScene(hub, it, k) }.toMap() else emptyMap() }
            rails = withContext(Dispatchers.IO) { Discovery.hub(hub, brand, k) }
            brandLogos = marks.await(); scenes = seen.await()
            if (rails.isEmpty()) return@launch waiting.nothing("אין כאן כלום כרגע")
            waiting.gone(); build()
            if (a.top === this@HubScreen) grid.requestFocus()
        }
    }

    private fun build() {
        if (rails.isEmpty()) return
        val rows = arrayListOf<Row>()
        if (brand == null && hub.brands.isNotEmpty()) rows += Row.Shelf("brands", "", hub.brands.map {
            Item.Tile("brand:${it.id}", ltr(it.title), Color.argb(255, Color.red(hub.tint) / 2 + 24, Color.green(hub.tint) / 2 + 24, Color.blue(hub.tint) / 2 + 24), brandLogos[it.id], false, !it.colored, scenes[it.id])
        })
        rows += rails.map { it.row() }
        adapter.submit(rows)
    }

    override fun hold(item: Item) { item.title()?.let(::quickPlay) ?: click(item) }
    override fun click(item: Item) {
        item.title()?.let { return title(it) }
        hub.brands.firstOrNull { "brand:${it.id}" == item.id }?.let { a.push(HubScreen(a, hub, it, if (it.source(kind) == null) kind.other else kind)) }
    }
    override fun back(): Boolean { if (grid.hasFocus() && grid.selectedPosition > 0) { grid.selectedPosition = 0; return true }; return false }
}

/** The light of a genre: from the corner where its name stands, and a breath of it from below. Or only black, if the owner likes that better. */
private class Mood(color: Int) : android.graphics.drawable.Drawable() {
    private val c = color and 0xFFFFFF; private val head = android.graphics.Paint(); private val foot = android.graphics.Paint()
    override fun onBoundsChange(b: android.graphics.Rect) {
        fun a(f: Float) = c or ((f * 255).toInt() shl 24)
        val w = b.width().toFloat(); val h = b.height().toFloat(); val tile = android.graphics.Shader.TileMode.CLAMP
        head.shader = android.graphics.RadialGradient(w * 0.86f, -h * 0.12f, w * 0.72f, intArrayOf(a(.40f), a(.24f), a(.09f), a(0f)), floatArrayOf(0f, .35f, .68f, 1f), tile)
        foot.shader = android.graphics.RadialGradient(w * 0.08f, h * 1.16f, w * 0.52f, intArrayOf(a(.22f), a(.08f), a(0f)), floatArrayOf(0f, .55f, 1f), tile)
        head.isDither = true; foot.isDither = true
    }
    override fun draw(k: android.graphics.Canvas) { k.drawRect(bounds, head); k.drawRect(bounds, foot) }
    override fun setAlpha(a: Int) {}
    override fun setColorFilter(f: android.graphics.ColorFilter?) {}
    @Deprecated("Deprecated in Java") override fun getOpacity() = android.graphics.PixelFormat.TRANSLUCENT
}

/** A genre is a small home of its own: a great picture, shelves that only it has, cards that open into their trailer, and at the end everything else, as long as one goes on. */
class GenreScreen(a: MainActivity, private val filter: Filter, private var kind: Kind) : Shelves(a) {
    override val door: Boolean? = filter == Filter.dubbed
    private val shelved = filter == Filter.israeli || filter == Filter.dubbed        // these have their own ways
    private val adapter = RowsAdapter(this)
    private val grid = rowsView(a, adapter)
    private val waiting = Waiting(a)
    private val kinds = Halves(a, ::choose)
    private val board = Billboard(a, scope, ::quickPlay, ::title)
    private val head = Row.Custom("board", board)
    private var rails: List<Rail> = emptyList()
    private var rest: List<Title> = emptyList(); private var page = 0; private var over = false
    private var loading: Job? = null; private var going: Job? = null

    override val view = FrameLayout(a).apply {
        if (Prefs.flag("genreMood", true)) addView(View(a).apply { background = Mood(filter.mood) }, FrameLayout.LayoutParams(MATCH, MATCH))
        addView(teaser, FrameLayout.LayoutParams(dp(BROAD), dp(TALL)))
        addView(grid, FrameLayout.LayoutParams(MATCH, MATCH).apply { topMargin = dp(TOP) })
        addView(FrameLayout(a).apply {
            clipChildren = false; clipToPadding = false; setPadding(dp(48), dp(14), dp(48), dp(8))
            addView(LinearLayout(a).apply {
                gravity = Gravity.CENTER_VERTICAL
                addView(ImageView(a).apply {
                    if (Alive.length(a, filter.name) > 0) setImageDrawable(AliveSign(a, filter.name).also { s -> postDelayed({ s.start() }, 500) }) else setImageResource(filter.icon)
                    imageTintList = android.content.res.ColorStateList.valueOf(CREAM)
                }, LinearLayout.LayoutParams(dp(26), dp(26)).apply { marginEnd = dp(10) })
                addView(a.label(26f, CREAM, R.font.rubik_black).apply { text = filter.title })
            }, FrameLayout.LayoutParams(WRAP, dp(40), Gravity.START or Gravity.CENTER_VERTICAL))
            addView(kinds, FrameLayout.LayoutParams(WRAP, dp(40), Gravity.CENTER))
        }, FrameLayout.LayoutParams(MATCH, dp(TOP)))
        addView(waiting, FrameLayout.LayoutParams(MATCH, MATCH))
    }
    init {
        Kind.entries.forEach { kinds[it].id = View.generateViewId() }
        board.viewTreeObserver.addOnGlobalFocusChangeListener { old, new ->
            fun inside(v: View?): Boolean { var x: View? = v; while (x != null) { if (x === board) return true; x = x.parent as? View }; return false }
            val was = inside(old); val now = inside(new)
            if (now && !was) lift() else if (was && !now) teaser.stop()
        }
    }
    private fun lift() { board.title?.let { t -> teaser.want(t, 1500, { if (a.top === this && grid.selectedPosition <= 0) board.place(view) else null }, board::film) } }

    override fun shown(first: Boolean) { if (first) load() else build() }
    private fun choose(k: Kind) { if (k != kind) { kind = k; load(false) } }

    private fun load(enter: Boolean = true) {
        loading?.cancel(); going?.cancel(); rails = emptyList(); rest = emptyList(); page = 0; over = shelved
        kinds.on(kind); listOf(board.play, board.more).forEach { it.nextFocusUpId = kinds[kind].id }
        adapter.submit(emptyList()); adapter.rewind(); waiting.say(if (filter == Filter.israeli) "אוסף את מה שישראל רואה…" else "מחמם את הפופקורן…")
        val k = kind
        loading = scope.launch {
            val found = withContext(Dispatchers.IO) { when (filter) { Filter.israeli -> Israel.rails(k); Filter.dubbed -> Discovery.dubbed(k); else -> Discovery.genre(filter, k) } }.filter { it.items.isNotEmpty() }
            if (found.isEmpty()) return@launch waiting.nothing("לא הצלחתי לטעון.\nכדאי לבדוק את החיבור ולנסות שוב")
            rails = found.map { it.copy(items = it.items.map(Turn::of)) }; Turn.learn(scope, found)
            // Another one every few hours, not seen yet, and nothing that was sent away.
            val good = rails.take(if (shelved) 3 else 1).flatMap { it.items.take(if (shelved) 6 else 10) }.distinctBy { it.key }.filter { it.backdrop != null }
            good.filter { !Store.isSeen(it) && Store.vote(it) != Vote.disliked }.ifEmpty { good }.let { l -> if (l.isNotEmpty()) board.show(l[((System.currentTimeMillis() / 10_800_000) % l.size).toInt()].copy(place = null)) }
            waiting.gone(); build(); more()
            if (enter && a.top === this@GenreScreen) { grid.requestFocus(); grid.post { if (grid.selectedPosition <= 0) board.take() } }
        }
    }

    private fun build() {
        if (rails.isEmpty()) return
        val rows = arrayListOf<Row>(); if (board.title != null) rows += head
        rows += rails.map { it.row() }
        if (rest.size >= 5) rows += Row.Shelf("rest", if (kind.movies) "עוד ועוד סרטים" else "עוד ועוד סדרות", rest.map { Item.Card(it) })
        adapter.submit(rows)
    }

    /** What didn't stand on any shelf, page after page. */
    private fun more() {
        if (over || going?.isActive == true) return
        val k = kind
        going = scope.launch {
            val list = withContext(Dispatchers.IO) { (1..3).toList().pmap { Discovery.category(filter, k, page + it) }.flatten() }
            page += 3; over = list.isEmpty()
            val there = rails.flatMapTo(HashSet()) { r -> r.items.map { it.key } }.apply { rest.forEach { add(it.key) } }
            rest = rest + list.filter { it.backdrop != null && it.key !in there }.distinctBy { it.key }.map { it.copy(place = null) }
            build()
        }
    }
    override fun reached(item: Item.Card, card: StretchView) { super.reached(item, card); if (rest.takeLast(8).any { it.key == item.title.key }) more() }

    override fun click(item: Item) { item.title()?.let(::title) }
    override fun hold(item: Item) { item.title()?.let(::quickPlay) }
    override fun back(): Boolean { if (grid.hasFocus() && grid.selectedPosition > 0) { grid.selectedPosition = 0; grid.post { board.take() }; return true }; return false }
    private companion object { const val TOP = 62 }
}

/** Your own list, and what you liked. */
class MineScreen(a: MainActivity) : Shelves(a) {
    private val adapter = RowsAdapter(this)
    private val grid = rowsView(a, adapter)
    private val waiting = Waiting(a)
    override val view = FrameLayout(a).apply {
        addView(a.label(28f, CREAM, R.font.rubik_black).apply { text = "הרשימה שלי"; setPadding(dp(48), dp(28), dp(48), 0) }, FrameLayout.LayoutParams(MATCH, WRAP))
        addView(teaser, FrameLayout.LayoutParams(dp(BROAD), dp(TALL)))
        addView(grid, FrameLayout.LayoutParams(MATCH, MATCH).apply { topMargin = dp(80) })
        addView(waiting, FrameLayout.LayoutParams(MATCH, MATCH))
    }
    override fun shown(first: Boolean) {
        val e = Store.entries().sortedByDescending { it.date }
        val rows = listOf(Triple("רוצה לראות", Vote.want, "want"), Triple("אהבתי", Vote.liked, "liked"), Triple("לא בשבילי", Vote.disliked, "no")).flatMap { (t, v, id) ->
            Kind.entries.mapNotNull { k -> e.filter { it.vote == v && it.title.kind == k }.map { Item.Card(it.title) }.takeIf { it.isNotEmpty() }?.let { Row.Shelf("$id-${k.id}", "$t · ${k.title}", it) } }
        }.toMutableList()
        val seen = Store.allSeen()
        rows += Kind.entries.mapNotNull { k -> seen.filter { it.kind == k }.take(60).map { Item.Card(it) }.takeIf { it.isNotEmpty() }?.let { Row.Shelf("seen-${k.id}", "ראיתי · ${k.title}", it) } }
        adapter.submit(rows)
        if (rows.isEmpty()) waiting.nothing("הרשימה עוד ריקה.\nבעמוד של סרט או סדרה בוחרים \"לרשימה\" או \"אהבתי\".") else { waiting.gone(); if (first || !grid.hasFocus()) grid.requestFocus() }
    }
    override fun click(item: Item) { item.title()?.let(::title) }
    override fun hold(item: Item) { item.title()?.let(::quickPlay) }
}

// MARK: - grids

private const val COLUMNS = 6

private fun posterGrid(a: MainActivity, items: ItemsAdapter, end: () -> Unit = {}) = rowsView(a, RowsAdapter(object : Actions { override fun click(item: Item) {} })).apply {
    adapter = items; setNumColumns(COLUMNS); verticalSpacing = a.dp(22); horizontalSpacing = a.dp(22); setPadding(a.dp(48), a.dp(12), a.dp(48), a.dp(40))
    windowAlignmentOffset = a.dp(12)
    addOnChildViewHolderSelectedListener(object : OnChildViewHolderSelectedListener() {
        override fun onChildViewHolderSelected(p: RecyclerView, v: RecyclerView.ViewHolder?, position: Int, sub: Int) { if (position >= items.itemCount - COLUMNS * 3) end() }
    })
}

/** The letters stand here on the page, so that a word is written with the arrows alone. The voice and the phone's keyboard still work. */
class SearchScreen(a: MainActivity) : Screen(a), Actions {
    private val items = ItemsAdapter(this)
    private val grid = posterGrid(a, items).apply { setNumColumns(4); horizontalSpacing = a.dp(12); verticalSpacing = a.dp(12); setPadding(a.dp(8), a.dp(6), a.dp(8), a.dp(40)); windowAlignmentOffset = a.dp(6) }
    private val note = a.label(20f, CREAM, R.font.rubik_bold)
    private val waiting = Waiting(a)
    private var job: Job? = null; private var hebrew = true; private var liked: List<Title> = emptyList()
    private val system get() = a.getSystemService(InputMethodManager::class.java)
    private val field = EditText(a).apply {
        hint = "סרט, סדרה"; setHintTextColor(0xFF77777E.toInt()); setTextColor(Color.WHITE); textSize = 15f; typeface = resources.getFont(R.font.rubik_medium); showSoftInputOnFocus = false
        isSingleLine = true; inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS; imeOptions = EditorInfo.IME_ACTION_SEARCH or EditorInfo.IME_FLAG_NO_EXTRACT_UI
        background = rounded(0xFF1B1B1F.toInt(), dp(8).toFloat()); foreground = a.ring(8); setPadding(dp(14), 0, dp(14), 0); gravity = Gravity.CENTER_VERTICAL or Gravity.START; textAlignment = View.TEXT_ALIGNMENT_VIEW_START
        addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: Editable?) = search(s.toString().trim())
        })
        setOnClickListener { system.showSoftInput(this, InputMethodManager.SHOW_FORCED) }
        setOnEditorActionListener { _, _, _ -> system.hideSoftInputFromWindow(windowToken, 0); if (items.itemCount > 0) grid.requestFocus(); true }
    }
    private val board = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; clipChildren = false }
    private val ideas = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL }
    private var first: View? = null

    private fun key(name: String, icon: Int? = null, say: String = name, press: () -> Unit) = a.label(14.5f, Color.WHITE, R.font.rubik_medium).apply {
        text = name; gravity = Gravity.CENTER; textAlignment = View.TEXT_ALIGNMENT_CENTER; isFocusable = true; isClickable = true; contentDescription = say; if (icon != null) { icon(icon); setPadding(dp(SIDE - 9), 0, 0, 0) }
        background = android.graphics.drawable.StateListDrawable().apply { addState(intArrayOf(android.R.attr.state_focused), rounded(Color.WHITE, dp(5).toFloat())); addState(intArrayOf(), rounded(0xFF2A2A30.toInt(), dp(5).toFloat())) }
        setTextColor(android.content.res.ColorStateList(arrayOf(intArrayOf(android.R.attr.state_focused), intArrayOf()), intArrayOf(NIGHT, Color.WHITE))); setOnClickListener { press() }
    }
    private fun write(s: String) { field.append(s) }
    private fun wipe() { field.text.let { if (it.isNotEmpty()) it.delete(it.length - 1, it.length) } }
    /** Rows of six, in the order of the alphabet. */
    private fun letters(focus: Int = -1) {
        board.removeAllViews()
        fun row(l: List<Pair<View, Int>>) = board.addView(LinearLayout(a).apply { clipChildren = false; l.forEach { (v, n) -> addView(v, LinearLayout.LayoutParams(dp(SIDE * n + GAP * (n - 1)), dp(29)).apply { marginEnd = dp(GAP) }) } }, LinearLayout.LayoutParams(WRAP, WRAP).apply { bottomMargin = a.dp(GAP) })
        val change = key(if (hebrew) "abc" else "אבג", say = "החלפת שפה") { hebrew = !hebrew; letters(0) }
        row(listOf(change to 2, key("רווח") { write(" ") } to 2, key("⌫", say = "מחיקה") { wipe() }.apply { setOnLongClickListener { field.setText(""); true } } to 2))
        val all = (if (hebrew) "אבגדהוזחטיכךלמםנןסעפףצץקרשת'״" else "abcdefghijklmnopqrstuvwxyz'&-").map { c -> key("$c") { write("$c") } }
        all.chunked(6).forEach { r -> row(r.map { it to 1 }) }
        "1234567890".map { c -> key("$c") { write("$c") } }.chunked(5).forEach { r -> row(r.map { it to 1 }) }
        first = all.first(); if (focus == 0) change.requestFocus()
    }
    private fun idea(name: String, click: () -> Unit) = a.label(15f, CREAM, R.font.rubik_medium).apply {
        text = name; isFocusable = true; isClickable = true; gravity = Gravity.CENTER_VERTICAL or Gravity.START; setPadding(dp(12), 0, dp(12), 0)
        background = android.graphics.drawable.StateListDrawable().apply { addState(intArrayOf(android.R.attr.state_focused), rounded(Color.WHITE, dp(6).toFloat())) }
        setTextColor(android.content.res.ColorStateList(arrayOf(intArrayOf(android.R.attr.state_focused), intArrayOf()), intArrayOf(NIGHT, 0xFFC9C9CF.toInt()))); setOnClickListener { click() }
    }
    private fun offer(l: List<Pair<String, () -> Unit>>) { if (ideas.hasFocus()) return; ideas.removeAllViews(); l.forEach { (n, f) -> ideas.addView(idea(n, f), LinearLayout.LayoutParams(MATCH, a.dp(31))) } }

    override val view = FrameLayout(a).apply {
        clipChildren = false
        addView(LinearLayout(a).apply {
            orientation = LinearLayout.VERTICAL; clipChildren = false
            addView(LinearLayout(a).apply { clipChildren = false; addView(field, LinearLayout.LayoutParams(0, dp(42), 1f).apply { marginEnd = dp(6) }); addView(key("", R.drawable.ic_dubbed, "חיפוש בקול") { a.listen() }.apply { setPadding(dp(12), 0, dp(12), 0); compoundDrawablePadding = 0 }, LinearLayout.LayoutParams(dp(42), dp(42))) }, LinearLayout.LayoutParams(MATCH, WRAP).apply { bottomMargin = dp(12) })
            addView(board, LinearLayout.LayoutParams(WRAP, WRAP)); addView(ideas, LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dp(6) })
        }, FrameLayout.LayoutParams(dp(SIDE * 6 + GAP * 5), MATCH, Gravity.START).apply { marginStart = dp(48); topMargin = dp(28) })
        addView(note, FrameLayout.LayoutParams(dp(560), WRAP, Gravity.START).apply { marginStart = dp(LEFT + 8); topMargin = dp(34) })
        addView(FrameLayout(a).apply { addView(grid, FrameLayout.LayoutParams(MATCH, MATCH)); addView(waiting, FrameLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dp(30) }) }, FrameLayout.LayoutParams(dp(FLAT * 4 + 36 + 16), MATCH, Gravity.START).apply { marginStart = dp(LEFT); topMargin = dp(70) })
    }

    override fun shown(first: Boolean) {
        if (!first) { items.refresh(); return }
        letters(); search(""); this.first?.requestFocus()
        scope.launch { liked = withContext(Dispatchers.IO) { Kind.entries.pmap { Discovery.hot(it) } }.let { (m, s) -> (0 until maxOf(m.size, s.size)).flatMap { listOfNotNull(m.getOrNull(it), s.getOrNull(it)) } }; if (field.text.isBlank()) search("") }
    }
    override fun heard(text: String) { field.setText(text); field.setSelection(field.text.length); grid.requestFocus() }
    private fun card(t: Title) = Item.Card(t.copy(place = null), flat = true)

    private fun search(q: String) {
        job?.cancel()
        if (q.length < 2) {
            waiting.gone(); note.text = "מומלצים בשבילך"
            items.reset((liked.filter { !Store.isSeen(it) && Store.vote(it) != Vote.disliked } + Store.wanted() + Store.recents().map { it.title }).distinctBy { it.key }.take(32).map(::card))
            offer(listOf(Filter.comedy, Filter.action, Filter.family, Filter.horror, Filter.thriller, Filter.animation).map { f -> f.title to { a.push(GenreScreen(a, f, Kind.MOVIE)) } })
            return
        }
        job = scope.launch {
            delay(280)
            val list = withContext(Dispatchers.IO) { Tmdb.search(q) }
            items.reset(list.map(::card)); grid.selectedPosition = 0
            note.text = if (list.isEmpty()) "" else "תוצאות עבור \"$q\""
            offer(list.take(6).map { t -> sided(t.name) to { title(t) } })
            if (list.isEmpty()) waiting.nothing("לא מצאתי \"$q\"") else waiting.gone()
        }
    }
    override fun click(item: Item) { item.title()?.let(::title) }
    override fun hold(item: Item) { item.title()?.let(::quickPlay) }
    override fun back(): Boolean = if (grid.hasFocus()) { first?.requestFocus(); true } else false
    private companion object { const val SIDE = 31; const val GAP = 3; const val LEFT = 292 }
}

// MARK: - one title

class TitleScreen(a: MainActivity, private val t: Title) : Screen(a), Actions {
    private val adapter = RowsAdapter(this)
    private val grid = rowsView(a, adapter)
    private val backdrop = Backdrop(a, "w1280")
    private val logo = ImageView(a).apply { scaleType = ImageView.ScaleType.FIT_END; visibility = View.GONE }
    private val above = a.label(14f, CREAM, R.font.rubik_bold).apply { visibility = View.GONE }
    private val name = a.label(40f, CREAM, R.font.rubik_black, 2).apply { text = sided(t.name) }
    private val meta = a.label(15f, CORN, R.font.rubik_medium).apply { text = t.facts() }
    private val story = a.label(15f, CREAM, lines = 5).apply { setLineSpacing(0f, 1.15f); text = t.overview; alpha = 0.88f }
    private val play = a.pill("נגן", R.drawable.ic_play) { start(episode) }
    private val want = a.pill("") { toggle(Vote.want) }
    private val liked = a.pill("") { toggle(Vote.liked) }
    private val no = a.pill("לא בשבילי", R.drawable.ic_no) { toggle(Vote.disliked) }
    private val seen = a.pill("ראיתי", R.drawable.ic_eye) { Store.markSeen(t, listOf(null), !Store.isSeen(t)); marks() }.apply { visibility = if (t.kind.movies) View.VISIBLE else View.GONE }
    private val trailer = a.pill("טריילר", R.drawable.ic_trailer) { watchTrailer() }.apply {
        visibility = View.GONE
        val grow = onFocusChangeListener; setOnFocusChangeListener { v, on -> grow?.onFocusChange(v, on); if (on) clap() }
    }

    private var details: JSONObject? = null
    private val ready = scope.async(Dispatchers.IO) { Tmdb.get(Nuvio.details(t)) }
    private var seasons: List<Int> = emptyList()
    private var counts: Map<Int, Int> = emptyMap()
    private var looked: Episode? = null            // the one its own page showed last
    private var season = 0
    private var parts: List<Episode> = emptyList()
    private var alike: List<Title> = emptyList()
    private var episode: Episode? = null
    private var turning: Job? = null

    private val head = LinearLayout(a).apply {
        orientation = LinearLayout.VERTICAL; clipChildren = false; clipToPadding = false; setPadding(dp(48), dp(56), dp(48), dp(14)); minimumHeight = dp(380); gravity = Gravity.BOTTOM
        layoutParams = FrameLayout.LayoutParams(MATCH, WRAP)
        addView(above, LinearLayout.LayoutParams(dp(560), WRAP).apply { bottomMargin = dp(6) }); addView(logo, LinearLayout.LayoutParams(dp(340), dp(110))); addView(name, LinearLayout.LayoutParams(dp(560), WRAP))
        addView(meta, LinearLayout.LayoutParams(dp(640), WRAP).apply { topMargin = dp(12) }); addView(story, LinearLayout.LayoutParams(dp(540), WRAP).apply { topMargin = dp(8) })
        addView(LinearLayout(a).apply {
            clipChildren = false
            listOf(play, trailer, want, liked, seen, no).forEach { addView(it, LinearLayout.LayoutParams(WRAP, dp(40)).apply { marginEnd = dp(10) }) }
        }, LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dp(18) })
    }
    // While one walks along the films in the same style, the page shows the one in focus: its scene, its logo and a few words.
    private val otherLogo = ImageView(a).apply { scaleType = ImageView.ScaleType.FIT_END }
    private val otherName = a.label(34f, CREAM, R.font.rubik_black, 2)
    private val otherMeta = a.label(15f, CORN, R.font.rubik_medium)
    private val otherStory = a.label(15f, CREAM, lines = 3).apply { setLineSpacing(0f, 1.12f); alpha = 0.88f }
    private val other = LinearLayout(a).apply {
        orientation = LinearLayout.VERTICAL; gravity = Gravity.BOTTOM; alpha = 0f; setPadding(dp(48), 0, dp(48), 0)
        addView(otherLogo, LinearLayout.LayoutParams(dp(330), dp(104))); addView(otherName, LinearLayout.LayoutParams(dp(560), WRAP))
        addView(otherMeta, LinearLayout.LayoutParams(dp(640), WRAP).apply { topMargin = dp(12) }); addView(otherStory, LinearLayout.LayoutParams(dp(560), WRAP).apply { topMargin = dp(8) })
    }
    private var alikeAt = -1            // which row they are
    private var walking = false
    private var walk: Job? = null

    /** Down to them, or back up to the film of this page. */
    private fun walks(on: Boolean) {
        if (on == walking) return
        walking = on
        // Their row stands at the foot of the screen, and not at its top as the others do.
        grid.windowAlignmentOffset = if (on) a.dp(ROOM) else 0
        for (i in 0 until grid.childCount) grid.getChildAt(i).let { fade(it, grid.getChildAdapterPosition(it), 240) }
        if (!on) { walk?.cancel(); other.animate().alpha(0f).setDuration(160).start(); backdrop.show(t.backdrop ?: details?.text("backdrop_path")) }
    }
    private fun fade(v: View, position: Int, time: Long) {
        val to = if (walking && position in 0 until alikeAt) 0f else 1f
        v.animate().cancel(); if (time == 0L) v.alpha = to else v.animate().alpha(to).setDuration(time).start()
    }
    private fun preview(o: Title) {
        walk?.cancel()
        walk = scope.launch {
            val more = async(Dispatchers.IO) { runCatching { Tmdb.get(Nuvio.details(o)) }.getOrNull() }
            delay(170)          // a quick walk doesn't stop at every one
            other.animate().alpha(0f).setDuration(130).start(); backdrop.show(o.backdrop)
            delay(130)
            val d = kotlinx.coroutines.withTimeoutOrNull(700) { more.await() }
            fun fill(d: JSONObject?) { val m = d?.optInt("runtime") ?: 0; otherMeta.text = o.facts(if (m > 0) (if (m >= 60) "${m / 60} שע׳ ${m % 60} דק׳" else "$m דק׳") else null) }
            fill(d); otherName.text = sided(o.name); otherStory.text = o.overview.ifBlank { d?.text("overview") ?: "" }
            otherLogo.visibility = View.GONE; otherName.visibility = View.VISIBLE
            val paths = Nuvio.logos(d)
            if (paths.isNotEmpty()) {
                val here = kotlinx.coroutines.CompletableDeferred<Boolean>()
                otherLogo.logo(paths) { here.complete(it) }
                if (kotlinx.coroutines.withTimeoutOrNull(900) { here.await() } == true) { otherLogo.visibility = View.VISIBLE; otherName.visibility = View.GONE }
            }
            other.animate().alpha(1f).setDuration(260).start()
            if (d == null) more.await()?.let(::fill)
        }
    }

    override val view = FrameLayout(a).apply {
        addView(backdrop, FrameLayout.LayoutParams(MATCH, MATCH))
        addView(View(a).apply { background = Glow(null, 0.55f) }, FrameLayout.LayoutParams(MATCH, MATCH))
        addView(other, FrameLayout.LayoutParams(MATCH, dp(ROOM - 14)))
        addView(grid, FrameLayout.LayoutParams(MATCH, MATCH))
    }

    override fun shown(first: Boolean) {
        if (!first) {   // back from the film: the next one to watch may be another
            if (t.kind.movies) marks()
            if (t.kind == Kind.SERIES) {
                pick(); build()
                looked?.let { e -> if (e.season != season) turn(e.season) else parts.indexOfFirst { it.number == e.number }.takeIf { it >= 0 }?.let { adapter.place("parts$season", it) } }
            }
            return
        }
        marks(); backdrop.show(t.backdrop); build()
        grid.addOnChildViewHolderSelectedListener(object : OnChildViewHolderSelectedListener() {
            override fun onChildViewHolderSelected(p: RecyclerView, v: RecyclerView.ViewHolder?, position: Int, sub: Int) {
                walks(position == alikeAt && position > 0)
                backdrop.animate().alpha(if (position > 0 && !walking) 0.3f else 1f).setDuration(250).start()
            }
        })
        grid.addOnChildAttachStateChangeListener(object : RecyclerView.OnChildAttachStateChangeListener {
            override fun onChildViewAttachedToWindow(v: View) = fade(v, grid.getChildAdapterPosition(v), 0)
            override fun onChildViewDetachedFromWindow(v: View) {}
        })
        grid.post { play.requestFocus() }
        Novelty.look(t) { if (it.line.isNotEmpty()) { above.text = it.line; above.visibility = View.VISIBLE } }
        scope.launch {
            val d = ready.await() ?: return@launch
            details = d
            if (t.backdrop == null) backdrop.show(d.text("backdrop_path"))
            logo.logo(Nuvio.logos(d)) { if (it) { logo.visibility = View.VISIBLE; name.visibility = View.GONE } }
            if (story.text.isBlank()) story.text = d.text("overview") ?: withContext(Dispatchers.IO) { Tmdb.get("/${t.kind.tmdb}/${t.tmdb}?language=en-US") }?.text("overview") ?: ""
            seasons = d.optJSONArray("seasons")?.objects()?.filter { it.optInt("season_number") > 0 && it.optInt("episode_count") > 0 }?.map { it.optInt("season_number") }?.sorted() ?: emptyList()
            counts = d.optJSONArray("seasons")?.objects()?.associate { it.optInt("season_number") to it.optInt("episode_count") } ?: emptyMap()
            val minutes = d.optInt("runtime")
            val full = d.optJSONArray("genres")?.objects()?.map { it.optInt("id") }?.let { t.copy(genres = it, rating = d.optDouble("vote_average", t.rating), votes = d.optInt("vote_count", t.votes)) } ?: t
            meta.text = full.facts(if (minutes > 0) (if (minutes >= 60) "${minutes / 60} שע׳ ${minutes % 60} דק׳" else "$minutes דק׳") else null,
                when (seasons.size) { 0 -> null; 1 -> "עונה אחת"; else -> "${seasons.size} עונות" }) .let { said ->
                if (Prefs.rule(t) != SourceRule.dub) said else android.text.SpannableStringBuilder("$said  ·  ").apply {
                    val at = length; append("\u00A0 דיבוב עברי"); val i = a.getDrawable(R.drawable.ic_dubbing_he)!!.mutate().apply { setTint(meta.currentTextColor); setBounds(0, 0, a.dp(15), a.dp(15)) }
                    setSpan(android.text.style.ImageSpan(i, if (android.os.Build.VERSION.SDK_INT >= 29) 2 else 1), at, at + 1, 0)
                }
            }
            findTrailer(d)
            build()
            launch { alike = withContext(Dispatchers.IO) { Discovery.alike(full, d) }; build() }
            if (seasons.isNotEmpty()) { pick(); turn(episode?.season?.takeIf { it in seasons } ?: seasons.first()) }
        }
    }

    private fun turn(s: Int) {
        if (s == season) return
        season = s; build()
        turning?.cancel()
        turning = scope.launch {
            val list = withContext(Dispatchers.IO) { Tmdb.episodes(t.tmdb, s) }
            parts = list
            pick()
            // Stands where you go on from.
            (looked ?: episode)?.let { e -> list.indexOfFirst { it.season == e.season && it.number == e.number }.takeIf { it >= 0 }?.let { adapter.place("parts$s", it) } }
            build()
        }
    }

    /** The one you opened and haven't marked, else the one after the furthest you saw, else the first. */
    private fun pick() {
        val last = Store.last(t)?.let { it.season to it.episode }
        val far = Store.furthest(t)
        fun after(a: Pair<Int, Int>, b: Pair<Int, Int>) = compareValuesBy(a, b, { it.first }, { it.second }) > 0
        val coming = details?.optJSONObject("next_episode_to_air")?.takeIf { (it.text("air_date") ?: "") > day(0) }?.let { it.optInt("season_number") to it.optInt("episode_number") }
        var at = when {
            last != null && (far == null || after(last, far)) -> last
            far != null -> when {
                far.second < (counts[far.first] ?: 0) -> far.first to far.second + 1
                seasons.any { it > far.first } -> seasons.first { it > far.first } to 1
                else -> far
            }
            else -> (seasons.firstOrNull() ?: return) to 1
        }
        if (at == coming && far != null) at = far           // it isn't out yet
        episode = parts.firstOrNull { it.season == at.first && it.number == at.second } ?: Episode(at.first, at.second, null, null, 0, null)
        play.text = "${if (last == null && far == null) "נגן" else if (at == far) "שוב" else "המשך"} עונה ${at.first} פרק ${at.second}"
    }

    private fun build() {
        val rows = arrayListOf<Row>(header)
        if (seasons.size > 1) rows += Row.Shelf("seasons", "", seasons.map { Item.Chip("season:$it", "עונה $it", it == season) })
        val last = Store.last(t)
        val shown = parts.filter { it.season == season }
        if (shown.isNotEmpty()) rows += Row.Shelf("parts$season", if (seasons.size > 1) "" else "פרקים", shown.map { Item.Part(it, last?.season == it.season && last.episode == it.number, Store.isSeen(t, it)) })
        if (alike.isNotEmpty()) rows += Row.Shelf("alike", "עוד בסגנון הזה", alike.map { Item.Poster(it) })
        alikeAt = if (alike.isNotEmpty()) rows.size - 1 else -1
        adapter.submit(rows)
    }
    private val header = Row.Custom("head", head)

    private fun marks() {
        val v = Store.vote(t)
        want.text = if (v == Vote.want) "ברשימה" else "לרשימה"; want.icon(if (v == Vote.want) R.drawable.ic_check else R.drawable.ic_plus)
        liked.text = "אהבתי"; liked.icon(if (v == Vote.liked) R.drawable.ic_heart_full else R.drawable.ic_heart); seen.isSelected = Store.isSeen(t); seen.icon(if (seen.isSelected) R.drawable.ic_check else R.drawable.ic_eye)
        if (t.kind.movies) Store.spot(t, null).let { play.text = if (it > 0) "המשך מ-${clock(it)}" else "נגן" }
        want.isSelected = v == Vote.want; liked.isSelected = v == Vote.liked; no.isSelected = v == Vote.disliked
    }
    private fun toggle(v: Vote) { Store.set(if (Store.vote(t) == v) null else v, t); marks() }

    private fun start(e: Episode?) {
        Start.play(a, t, e)
    }

    private var asking = false
    private fun watchTrailer() {
        if (asking) return
        asking = true; trailer.text = "מחפש…"
        scope.launch {
            // Looked for already when the page opened; only a slow network still waits here.
            val l = (kotlinx.coroutines.withTimeoutOrNull(9000) { finding?.await() } ?: Trailers.known(details)); asking = false; trailer.text = "טריילר"
            if (l.isEmpty()) Toast.makeText(a, "לא נמצא טריילר", Toast.LENGTH_SHORT).show() else a.push(TrailerScreen(a, t, l))
        }
    }
    private var finding: kotlinx.coroutines.Deferred<List<Trailers.Clip>>? = null
    private fun findTrailer(d: JSONObject) {
        trailer.visibility = if (Trailers.known(d).isNotEmpty()) View.VISIBLE else View.GONE
        finding = scope.async(Dispatchers.IO) { Trailers.of(t, d) }
        scope.launch { if (finding?.await()?.isNotEmpty() == true) trailer.visibility = View.VISIBLE }
    }

    override fun focus(item: Item) { if (item is Item.Poster) preview(item.title); if (item is Item.Chip) { turning?.cancel(); turning = scope.launch { delay(300); turn(item.id.removePrefix("season:").toInt()) } } }
    override fun click(item: Item) {
        when (item) { is Item.Poster -> title(item.title); is Item.Part -> { looked = item.episode; a.push(EpisodeScreen(a, t, item.episode, parts, seasons, { start(it) }) { looked = it }) } is Item.Chip -> turn(item.id.removePrefix("season:").toInt()); else -> {} }
    }
    override fun hold(item: Item) { if (item is Item.Poster) quickPlay(item.title) else if (item is Item.Part) start(item.episode) else click(item) }
    override fun back(): Boolean { if (grid.selectedPosition > 0 && grid.hasFocus()) { grid.selectedPosition = 0; grid.post { play.requestFocus() }; return true }; return false }
    private companion object { const val ROOM = 288 }
}

// MARK: - one episode

/** What it was about, before playing: OK plays, right and left go to the one before and the one after. */
class EpisodeScreen(a: MainActivity, private val t: Title, private var e: Episode, private var parts: List<Episode>, private val seasons: List<Int>,
                    private val play: (Episode) -> Unit, private val moved: (Episode) -> Unit) : Screen(a) {
    private val backdrop = Backdrop(a, "w1280")
    private val where = a.label(16f, CORN, R.font.rubik_bold)
    private val name = a.label(34f, CREAM, R.font.rubik_black, 2)
    private val meta = a.label(15f, DIM, R.font.rubik_medium)
    private val story = a.label(16f, CREAM, lines = 9).apply { setLineSpacing(0f, 1.18f) }
    private val start = a.pill("נגן פרק", R.drawable.ic_play) { play(e) }
    private val seen = a.pill("ראיתי", R.drawable.ic_eye) { Store.markSeen(t, listOf(e), !Store.isSeen(t, e)); marks() }
    private val before = a.pill("סמן גם את כל הקודמים", R.drawable.ic_checks) { markBefore() }
    private val older = a.label(14f, DIM, R.font.rubik_medium).apply { text = "הפרק הקודם"; icon(R.drawable.ic_back) }
    private val newer = a.label(14f, DIM, R.font.rubik_medium).apply {
        text = "הפרק הבא"; compoundDrawablePadding = dp(8)
        setCompoundDrawablesRelative(null, null, context.getDrawable(R.drawable.ic_next)?.mutate()?.apply { setBounds(0, 0, dp(18), dp(18)); setTintList(textColors) }, null)
    }
    private var going: Job? = null

    override val view = FrameLayout(a).apply {
        addView(backdrop, FrameLayout.LayoutParams(MATCH, MATCH))
        addView(View(a).apply { background = Glow(null, 0.55f) }, FrameLayout.LayoutParams(MATCH, MATCH))
        addView(LinearLayout(a).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_VERTICAL; clipChildren = false; clipToPadding = false; setPadding(dp(48), dp(20), dp(48), dp(44))
            addView(where, LinearLayout.LayoutParams(dp(560), WRAP)); addView(name, LinearLayout.LayoutParams(dp(560), WRAP).apply { topMargin = dp(4) })
            addView(meta, LinearLayout.LayoutParams(dp(560), WRAP).apply { topMargin = dp(8) }); addView(story, LinearLayout.LayoutParams(dp(540), WRAP).apply { topMargin = dp(12) })
            listOf(start, seen, before).forEachIndexed { i, v -> addView(v, LinearLayout.LayoutParams(WRAP, dp(40)).apply { topMargin = dp(if (i == 0) 20 else 10) }) }
        }, FrameLayout.LayoutParams(MATCH, MATCH))
        addView(older, FrameLayout.LayoutParams(WRAP, dp(24), Gravity.BOTTOM or Gravity.START).apply { setMargins(dp(48), 0, dp(48), dp(20)) })
        addView(newer, FrameLayout.LayoutParams(WRAP, dp(24), Gravity.BOTTOM or Gravity.END).apply { setMargins(dp(48), 0, dp(48), dp(20)) })
    }

    override fun shown(first: Boolean) { fill(); if (first) start.requestFocus() }

    private fun fill() {
        where.text = "${sided(t.name)}  ·  עונה ${e.season} פרק ${e.number}"
        name.text = sided(e.name ?: "פרק ${e.number}")
        meta.text = listOfNotNull(if (e.date != null && !e.aired) "יעלה ב-${e.shortDate}" else e.shortDate, if (e.minutes > 0) "${e.minutes} דק׳" else null).joinToString("  ·  ")
        story.text = e.overview.ifBlank { "אין עדיין תיאור לפרק הזה." }
        story.textSize = if (e.overview.length > 520) 14f else 16f
        backdrop.show(e.still ?: t.backdrop)
        val i = parts.indexOfFirst { it.number == e.number }
        older.visibility = if (i > 0 || seasons.any { it < e.season }) View.VISIBLE else View.INVISIBLE
        newer.visibility = if (i in 0 until parts.size - 1 || seasons.any { it > e.season }) View.VISIBLE else View.INVISIBLE
        marks()
    }

    private fun marks() {
        val on = Store.isSeen(t, e)
        seen.isSelected = on; seen.text = if (on) "ראיתי · ביטול הסימון" else "ראיתי"
        val i = parts.indexOfFirst { it.number == e.number }
        val left = parts.take(maxOf(0, i)).any { !Store.isSeen(t, it) } || (seasons.any { it < e.season } && i >= 0 && !Store.isSeen(t, Episode(seasons.last { it < e.season }, 1, null, null, 0, null)))
        if (before.isFocused && !(on && left)) seen.requestFocus()
        before.visibility = if (on && left) View.VISIBLE else View.GONE
    }

    private fun markBefore() {
        val here = e; val now = parts.filter { it.number < here.number }
        scope.launch {
            val old = withContext(Dispatchers.IO) { seasons.filter { it < here.season }.pmap { Tmdb.episodes(t.tmdb, it) }.flatten() }
            Store.markSeen(t, now + old, true)
            marks()
            Toast.makeText(a, "כל הפרקים הקודמים סומנו", Toast.LENGTH_SHORT).show()
        }
    }

    /** The list runs from right to left, so the next one is on the left. At the end of a season comes the next season. */
    override fun arrow(key: Int): Boolean {
        val step = if (key == android.view.KeyEvent.KEYCODE_DPAD_LEFT) 1 else -1
        if (going?.isActive == true) return true
        val to = parts.getOrNull(parts.indexOfFirst { it.number == e.number } + step)
        if (to != null) { go(to); return true }
        val s = if (step > 0) seasons.firstOrNull { it > e.season } else seasons.lastOrNull { it < e.season }
        if (s != null) going = scope.launch {
            val list = withContext(Dispatchers.IO) { Tmdb.episodes(t.tmdb, s) }
            if (list.isNotEmpty()) { parts = list; go(if (step > 0) list.first() else list.last()) }
        }
        return true
    }
    private fun go(to: Episode) { e = to; moved(to); fill(); start.requestFocus() }
}
