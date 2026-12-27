package com.ozan.popcorn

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

/** A grid of posters, or shelves, with a word in the middle while there is nothing. */
class Waiting(a: MainActivity) : LinearLayout(a) {
    private val text = a.label(17f, DIM, R.font.rubik_medium, 3).apply { textAlignment = View.TEXT_ALIGNMENT_CENTER; gravity = Gravity.CENTER }
    private val picture = ImageView(a).apply { setImageResource(R.drawable.bucket) }
    init { orientation = VERTICAL; gravity = Gravity.CENTER; addView(picture, LayoutParams(dp(84), dp(100))); addView(text, LayoutParams(WRAP, WRAP).apply { topMargin = dp(16) }); isFocusable = false }
    fun say(s: String) { text.text = s; visibility = View.VISIBLE }
    fun gone() { visibility = View.GONE }
}

// MARK: - home

class HomeScreen(a: MainActivity) : Screen(a), Actions {
    private var kind = Kind.MOVIE
    private var rails: List<Rail> = emptyList()
    private var logos: Map<String, String?> = emptyMap()
    private val adapter = RowsAdapter(this)
    private val grid = rowsView(a, adapter)
    private val backdrop = Backdrop(a, "w1280")
    private val name = a.label(34f, CREAM, R.font.rubik_black)
    private val meta = a.label(14f, CORN, R.font.rubik_medium)
    private val story = a.label(14f, DIM, lines = 3).apply { setLineSpacing(0f, 1.12f) }
    private val waiting = Waiting(a)
    private val kinds = Kind.entries.associateWith { k -> a.pill(k.title) { choose(k) } }
    private var loading: Job? = null
    private var look: Job? = null

    override val view = FrameLayout(a).apply {
        addView(backdrop, FrameLayout.LayoutParams(dp(700), dp(394), Gravity.TOP or Gravity.LEFT))
        addView(LinearLayout(a).apply {
            orientation = LinearLayout.VERTICAL; setPaddingRelative(dp(48), dp(74), 0, 0)
            addView(name, LinearLayout.LayoutParams(dp(520), WRAP)); addView(meta, LinearLayout.LayoutParams(dp(520), WRAP).apply { topMargin = dp(4) })
            addView(story, LinearLayout.LayoutParams(dp(470), WRAP).apply { topMargin = dp(6) })
        }, FrameLayout.LayoutParams(WRAP, WRAP, Gravity.TOP or Gravity.START))
        addView(grid, FrameLayout.LayoutParams(MATCH, MATCH).apply { topMargin = dp(224) })
        addView(LinearLayout(a).apply {
            gravity = Gravity.CENTER_VERTICAL; setPadding(dp(48), dp(20), dp(48), 0); clipChildren = false; clipToPadding = false
            addView(ImageView(a).apply { setImageResource(R.drawable.bucket) }, LinearLayout.LayoutParams(dp(30), dp(36)).apply { marginEnd = dp(8) })
            addView(a.label(20f, CREAM, R.font.rubik_black).apply { text = "פופקורן" }, LinearLayout.LayoutParams(WRAP, WRAP).apply { marginEnd = dp(26) })
            fun add(v: View) = addView(v, LinearLayout.LayoutParams(WRAP, dp(38)).apply { marginEnd = dp(10) })
            kinds.values.forEach(::add)
            add(a.pill("חיפוש") { a.push(SearchScreen(a)) }); add(a.pill("הרשימה שלי") { a.push(MineScreen(a)) })
        }, FrameLayout.LayoutParams(MATCH, WRAP))
        addView(waiting, FrameLayout.LayoutParams(MATCH, MATCH))
    }

    override fun shown(first: Boolean) {
        if (!first) { build(); refresh(); return }
        kinds.forEach { (k, v) -> v.isSelected = k == kind }
        waiting.say("מחמם את הפופקורן…")
        scope.launch { logos = withContext(Dispatchers.IO) { Discovery.logos() }; if (rails.isNotEmpty()) build() }
        refresh()
    }

    private fun choose(k: Kind) {
        if (k == kind) return
        kind = k; rails = emptyList()
        kinds.forEach { (x, v) -> v.isSelected = x == k }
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
                        val fresh = rails.isEmpty(); rails = list
                        if (list.isEmpty()) {     // just after the streamer wakes up the network takes a while
                            waiting.say("מחכה לחיבור לאינטרנט…")
                            scope.launch { delay(3000); if (k == kind && rails.isEmpty()) refresh() }
                            return@withContext
                        }
                        waiting.gone(); build()
                        if (a.top === this@HomeScreen && (fresh || a.currentFocus == null)) grid.requestFocus()
                        if (fresh) list.first().items.firstOrNull()?.let(::hero)
                    }
                }
            }
        }
    }

    private fun build() {
        if (rails.isEmpty()) return
        val rows = arrayListOf<Row>(rails.first().row())
        rows += Row.Shelf("hubs", "שירותי הסטרימינג", Catalog.hubs.map { Item.Tile("hub:${it.id}", ltr(it.title), it.tint, logos[it.id], true) })
        val recent = Store.recents().map { it.title }.filter { it.kind == kind }.take(20)
        if (recent.isNotEmpty()) rows += Row.Shelf("recent", "פתחת לאחרונה", recent.map { Item.Poster(it) })
        val mine = Store.wanted().filter { it.kind == kind }
        if (mine.isNotEmpty()) rows += Row.Shelf("mine", "הרשימה שלי", mine.map { Item.Poster(it) })
        rows += Row.Shelf("filters", "קטגוריות", Filter.entries.map { Item.Chip("filter:${it.name}", "${it.emoji}  ${it.title}") })
        rows += rails.drop(1).map { it.row() }
        adapter.submit(rows)
    }

    private fun hero(t: Title) {
        name.text = sided(t.name); meta.text = t.facts(t.reason); story.text = t.overview
        backdrop.show(t.backdrop)
    }

    override fun focus(item: Item) {
        look?.cancel()
        // A quick walk along the shelf doesn't load every picture on the way.
        if (item is Item.Poster) look = scope.launch { delay(180); hero(item.title) }
    }
    override fun hold(item: Item) { if (item is Item.Poster) quickPlay(item.title) else click(item) }
    override fun click(item: Item) {
        when {
            item is Item.Poster -> title(item.title)
            item.id.startsWith("hub:") -> a.openHub(Catalog.hub(item.id.drop(4)), kind)
            item.id == "filter:israeli" -> a.push(ShelvesScreen(a, "ישראלי", kind))
            item.id.startsWith("filter:") -> a.push(CategoryScreen(a, Filter.valueOf(item.id.drop(7)), kind))
        }
    }
    override fun back(): Boolean {
        if (grid.hasFocus() && grid.selectedPosition > 0) { grid.selectedPosition = 0; return true }
        return false
    }
}

// MARK: - a service, a brand

class HubScreen(a: MainActivity, private val hub: Hub, private val brand: Brand?, private var kind: Kind) : Screen(a), Actions {
    private val adapter = RowsAdapter(this)
    private val grid = rowsView(a, adapter)
    private val waiting = Waiting(a)
    private var loading: Job? = null
    private var brandLogos: Map<String, String?> = emptyMap()
    private var rails: List<Rail> = emptyList()
    private val kinds = Kind.entries.associateWith { k -> a.pill(k.title) { choose(k) } }
    private val mark = ImageView(a).apply { scaleType = ImageView.ScaleType.FIT_START }

    override val view = FrameLayout(a).apply {
        addView(View(a).apply { background = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(hub.tint, NIGHT)) }, FrameLayout.LayoutParams(MATCH, dp(420)))
        addView(grid, FrameLayout.LayoutParams(MATCH, MATCH).apply { topMargin = dp(84) })
        addView(LinearLayout(a).apply {
            gravity = Gravity.CENTER_VERTICAL; setPadding(dp(48), dp(24), dp(48), 0); clipChildren = false; clipToPadding = false
            addView(mark, LinearLayout.LayoutParams(dp(44), dp(44)).apply { marginEnd = dp(14) })
            addView(a.label(28f, CREAM, R.font.rubik_black).apply { text = ltr(brand?.title ?: hub.title) }, LinearLayout.LayoutParams(WRAP, WRAP).apply { marginEnd = dp(28) })
            kinds.values.forEach { addView(it, LinearLayout.LayoutParams(WRAP, dp(38)).apply { marginEnd = dp(10) }) }
        }, FrameLayout.LayoutParams(MATCH, WRAP))
        addView(waiting, FrameLayout.LayoutParams(MATCH, MATCH))
    }

    override fun shown(first: Boolean) {
        if (!first) return
        mark.roundCorners(a.dp(10))
        kinds.forEach { (k, v) -> v.isSelected = k == kind }
        kinds[kind]?.requestFocus()
        scope.launch { mark.show(Tmdb.image(withContext(Dispatchers.IO) { Discovery.logos() }[hub.id], "w154")) }
        load()
    }

    private fun choose(k: Kind) { if (k != kind) { kind = k; kinds.forEach { (x, v) -> v.isSelected = x == k }; load() } }

    private fun load() {
        loading?.cancel(); rails = emptyList(); adapter.submit(emptyList()); adapter.rewind(); waiting.say("טוען…")
        val k = kind
        loading = scope.launch {
            val marks = async(Dispatchers.IO) { if (brand == null) hub.brands.pmap { it.id to Discovery.brandLogo(it) }.toMap() else emptyMap() }
            rails = withContext(Dispatchers.IO) { Discovery.hub(hub, brand, k) }
            brandLogos = marks.await()
            if (rails.isEmpty()) return@launch waiting.say("אין כאן כלום כרגע")
            waiting.gone(); build()
            if (a.top === this@HubScreen) grid.requestFocus()
        }
    }

    private fun build() {
        if (rails.isEmpty()) return
        val rows = arrayListOf<Row>()
        if (brand == null && hub.brands.isNotEmpty()) rows += Row.Shelf("brands", "", hub.brands.map {
            Item.Tile("brand:${it.id}", ltr(it.title), Color.argb(255, Color.red(hub.tint) / 2 + 24, Color.green(hub.tint) / 2 + 24, Color.blue(hub.tint) / 2 + 24), brandLogos[it.id], false, !it.colored)
        })
        rows += rails.map { it.row() }
        adapter.submit(rows)
    }

    override fun hold(item: Item) { if (item is Item.Poster) quickPlay(item.title) else click(item) }
    override fun click(item: Item) {
        if (item is Item.Poster) title(item.title)
        else hub.brands.firstOrNull { "brand:${it.id}" == item.id }?.let { a.push(HubScreen(a, hub, it, if (it.source(kind) == null) kind.other else kind)) }
    }
    override fun back(): Boolean { if (grid.hasFocus() && grid.selectedPosition > 0) { grid.selectedPosition = 0; return true }; return false }
}

/** The Israeli page. */
class ShelvesScreen(a: MainActivity, private val name: String, private val kind: Kind) : Screen(a), Actions {
    private val adapter = RowsAdapter(this)
    private val grid = rowsView(a, adapter)
    private val waiting = Waiting(a)
    override val view = FrameLayout(a).apply {
        addView(a.label(28f, CREAM, R.font.rubik_black).apply { text = "$name · ${kind.title}"; setPadding(dp(48), dp(28), dp(48), 0) }, FrameLayout.LayoutParams(MATCH, WRAP))
        addView(grid, FrameLayout.LayoutParams(MATCH, MATCH).apply { topMargin = dp(80) })
        addView(waiting, FrameLayout.LayoutParams(MATCH, MATCH))
    }
    override fun shown(first: Boolean) {
        if (!first) return
        waiting.say("אוסף את מה שישראל רואה…")
        scope.launch {
            val rails = withContext(Dispatchers.IO) { Israel.rails(kind) }
            if (rails.all { it.items.isEmpty() }) return@launch waiting.say("אין חיבור כרגע")
            waiting.gone(); adapter.submit(rails.map { it.row() }); grid.requestFocus()
        }
    }
    override fun click(item: Item) { if (item is Item.Poster) title(item.title) }
    override fun hold(item: Item) { if (item is Item.Poster) quickPlay(item.title) }
}

/** Your own list, and what you liked. */
class MineScreen(a: MainActivity) : Screen(a), Actions {
    private val adapter = RowsAdapter(this)
    private val grid = rowsView(a, adapter)
    private val waiting = Waiting(a)
    override val view = FrameLayout(a).apply {
        addView(a.label(28f, CREAM, R.font.rubik_black).apply { text = "הרשימה שלי"; setPadding(dp(48), dp(28), dp(48), 0) }, FrameLayout.LayoutParams(MATCH, WRAP))
        addView(grid, FrameLayout.LayoutParams(MATCH, MATCH).apply { topMargin = dp(80) })
        addView(waiting, FrameLayout.LayoutParams(MATCH, MATCH))
    }
    override fun shown(first: Boolean) {
        val e = Store.entries().sortedByDescending { it.date }
        val rows = listOf(Triple("רוצה לראות", Vote.want, "want"), Triple("אהבתי", Vote.liked, "liked"), Triple("לא בשבילי", Vote.disliked, "no")).flatMap { (t, v, id) ->
            Kind.entries.mapNotNull { k -> e.filter { it.vote == v && it.title.kind == k }.map { Item.Poster(it.title) }.takeIf { it.isNotEmpty() }?.let { Row.Shelf("$id-${k.id}", "$t · ${k.title}", it) } }
        }
        adapter.submit(rows)
        if (rows.isEmpty()) waiting.say("הרשימה עוד ריקה.\nבעמוד של סרט או סדרה בוחרים \"לרשימה\" או \"אהבתי\".") else { waiting.gone(); if (first || !grid.hasFocus()) grid.requestFocus() }
    }
    override fun click(item: Item) { if (item is Item.Poster) title(item.title) }
    override fun hold(item: Item) { if (item is Item.Poster) quickPlay(item.title) }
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

/** One category, page after page. */
class CategoryScreen(a: MainActivity, private val filter: Filter, private val kind: Kind) : Screen(a), Actions {
    private val items = ItemsAdapter(this)
    private val grid = posterGrid(a, items) { more() }
    private val waiting = Waiting(a)
    private var page = 0; private var busy = false; private var over = false
    override val view = FrameLayout(a).apply {
        addView(a.label(28f, CREAM, R.font.rubik_black).apply { text = "${filter.title} · ${kind.title}"; setPadding(dp(48), dp(28), dp(48), 0) }, FrameLayout.LayoutParams(MATCH, WRAP))
        addView(grid, FrameLayout.LayoutParams(MATCH, MATCH).apply { topMargin = dp(80) })
        addView(waiting, FrameLayout.LayoutParams(MATCH, MATCH))
    }
    override fun shown(first: Boolean) { if (first) { waiting.say("טוען…"); more() } }
    private fun more() {
        if (busy || over) return
        busy = true
        scope.launch {
            val list = withContext(Dispatchers.IO) { (1..2).pmap { Discovery.category(filter, kind, page + it) }.flatten() }
            page += 2; busy = false; over = list.isEmpty()
            val first = items.itemCount == 0
            items.submit((items.items + list.map { Item.Poster(it.copy(place = null)) }).distinctBy { it.id })
            if (items.itemCount == 0) waiting.say("לא הצלחתי לטעון") else { waiting.gone(); if (first) grid.requestFocus() }
        }
    }
    override fun click(item: Item) { if (item is Item.Poster) title(item.title) }
    override fun hold(item: Item) { if (item is Item.Poster) quickPlay(item.title) }
}

class SearchScreen(a: MainActivity) : Screen(a), Actions {
    private val items = ItemsAdapter(this)
    private val grid = posterGrid(a, items)
    private val note = a.label(16f, DIM, R.font.rubik_medium)
    private var job: Job? = null
    private val keyboard get() = a.getSystemService(InputMethodManager::class.java)
    private val field = EditText(a).apply {
        hint = "שם הסרט או הסדרה"; setHintTextColor(DIM); setTextColor(CREAM); textSize = 20f; typeface = resources.getFont(R.font.rubik_medium)
        isSingleLine = true; inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS; imeOptions = EditorInfo.IME_ACTION_SEARCH or EditorInfo.IME_FLAG_NO_EXTRACT_UI
        background = rounded(Color.parseColor("#26FFFFFF"), dp(24).toFloat()); foreground = a.ring(24); setPadding(dp(24), 0, dp(24), 0); gravity = Gravity.CENTER_VERTICAL or Gravity.START
        textAlignment = View.TEXT_ALIGNMENT_VIEW_START
        addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: Editable?) = search(s.toString().trim())
        })
        setOnClickListener { keyboard.showSoftInput(this, 0) }
        setOnEditorActionListener { _, _, _ -> keyboard.hideSoftInputFromWindow(windowToken, 0); if (items.itemCount > 0) grid.requestFocus(); true }
    }
    override val view = LinearLayout(a).apply {
        orientation = LinearLayout.VERTICAL; clipChildren = false
        addView(LinearLayout(a).apply {
            gravity = Gravity.CENTER_VERTICAL; setPadding(dp(48), dp(26), dp(48), 0); clipChildren = false; clipToPadding = false
            addView(field, LinearLayout.LayoutParams(0, dp(48), 1f).apply { marginEnd = dp(12) }); addView(a.pill("חיפוש בקול") { a.listen() }, LinearLayout.LayoutParams(WRAP, dp(38)))
        }, LinearLayout.LayoutParams(MATCH, WRAP))
        addView(note, LinearLayout.LayoutParams(MATCH, WRAP).apply { setMargins(dp(48), dp(16), dp(48), 0) })
        addView(grid, LinearLayout.LayoutParams(MATCH, 0, 1f))
    }

    override fun shown(first: Boolean) {
        if (!first) { if (field.text.isBlank()) search(""); return }
        search("")
        field.requestFocus()
        field.postDelayed({ keyboard.showSoftInput(field, 0) }, 300)
    }
    override fun heard(text: String) { field.setText(text); field.setSelection(field.text.length) }

    private fun search(q: String) {
        job?.cancel()
        if (q.length < 2) {
            val list = (Store.recents().map { it.title } + Store.wanted()).distinctBy { it.key }.take(30)
            note.text = if (list.isEmpty()) "" else "פתחת לאחרונה, והרשימה שלך"
            items.reset(list.map { Item.Poster(it) })
            return
        }
        job = scope.launch {
            delay(280)
            val list = withContext(Dispatchers.IO) { Tmdb.search(q) }
            items.reset(list.map { Item.Poster(it) })
            note.text = if (list.isEmpty()) "לא מצאתי \"$q\"" else "תוצאות עבור \"$q\""
        }
    }
    override fun click(item: Item) { if (item is Item.Poster) title(item.title) }
    override fun hold(item: Item) { if (item is Item.Poster) quickPlay(item.title) }
}

// MARK: - one title

class TitleScreen(a: MainActivity, private val t: Title) : Screen(a), Actions {
    private val adapter = RowsAdapter(this)
    private val grid = rowsView(a, adapter)
    private val backdrop = Backdrop(a, "w1280")
    private val logo = ImageView(a).apply { scaleType = ImageView.ScaleType.FIT_END; visibility = View.GONE }
    private val name = a.label(40f, CREAM, R.font.rubik_black, 2).apply { text = sided(t.name) }
    private val meta = a.label(15f, CORN, R.font.rubik_medium).apply { text = t.facts() }
    private val story = a.label(15f, CREAM, lines = 5).apply { setLineSpacing(0f, 1.15f); text = t.overview; alpha = 0.88f }
    private val play = a.pill("▶  נגן") { start(episode) }
    private val want = a.pill("") { toggle(Vote.want) }
    private val liked = a.pill("") { toggle(Vote.liked) }
    private val no = a.pill("") { toggle(Vote.disliked) }
    private val trailer = a.pill("טריילר") { watchTrailer() }.apply { visibility = View.GONE }

    private var details: JSONObject? = null
    private val ready = scope.async(Dispatchers.IO) { Tmdb.get(Nuvio.details(t)) }
    private var seasons: List<Int> = emptyList()
    private var season = 0
    private var parts: List<Episode> = emptyList()
    private var alike: List<Title> = emptyList()
    private var episode: Episode? = null
    private var turning: Job? = null

    private val head = LinearLayout(a).apply {
        orientation = LinearLayout.VERTICAL; clipChildren = false; clipToPadding = false; setPadding(dp(48), dp(56), dp(48), dp(14)); minimumHeight = dp(380); gravity = Gravity.BOTTOM
        layoutParams = FrameLayout.LayoutParams(MATCH, WRAP)
        addView(logo, LinearLayout.LayoutParams(dp(340), dp(110))); addView(name, LinearLayout.LayoutParams(dp(560), WRAP))
        addView(meta, LinearLayout.LayoutParams(dp(640), WRAP).apply { topMargin = dp(12) }); addView(story, LinearLayout.LayoutParams(dp(540), WRAP).apply { topMargin = dp(8) })
        addView(LinearLayout(a).apply {
            clipChildren = false
            listOf(play, want, liked, no, trailer, a.pill("העמוד ב-Nuvio") { Nuvio.open(a, t) }).forEach { addView(it, LinearLayout.LayoutParams(WRAP, dp(40)).apply { marginEnd = dp(10) }) }
        }, LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dp(18) })
    }
    override val view = FrameLayout(a).apply {
        addView(backdrop, FrameLayout.LayoutParams(MATCH, MATCH))
        addView(grid, FrameLayout.LayoutParams(MATCH, MATCH))
    }

    override fun shown(first: Boolean) {
        if (!first) {   // back from Nuvio: the next one to watch may be another
            if (t.kind == Kind.SERIES) { pick(); build() }
            return
        }
        marks(); backdrop.show(t.backdrop); build()
        grid.addOnChildViewHolderSelectedListener(object : OnChildViewHolderSelectedListener() {
            override fun onChildViewHolderSelected(p: RecyclerView, v: RecyclerView.ViewHolder?, position: Int, sub: Int) { backdrop.animate().alpha(if (position > 0) 0.3f else 1f).setDuration(250).start() }
        })
        grid.post { play.requestFocus() }
        scope.launch {
            val d = ready.await() ?: return@launch
            details = d
            if (t.backdrop == null) backdrop.show(d.text("backdrop_path"))
            Nuvio.logo(d)?.let { path -> logo.load(Tmdb.image(path, "w500")) { listener(onSuccess = { _, _ -> logo.visibility = View.VISIBLE; name.visibility = View.GONE }) } }
            if (story.text.isBlank()) story.text = d.text("overview") ?: withContext(Dispatchers.IO) { Tmdb.get("/${t.kind.tmdb}/${t.tmdb}?language=en-US") }?.text("overview") ?: ""
            seasons = d.optJSONArray("seasons")?.objects()?.filter { it.optInt("season_number") > 0 && it.optInt("episode_count") > 0 }?.map { it.optInt("season_number") }?.sorted() ?: emptyList()
            val minutes = d.optInt("runtime")
            val full = d.optJSONArray("genres")?.objects()?.map { it.optInt("id") }?.let { t.copy(genres = it, rating = d.optDouble("vote_average", t.rating), votes = d.optInt("vote_count", t.votes)) } ?: t
            meta.text = full.facts(if (minutes > 0) (if (minutes >= 60) "${minutes / 60} שע׳ ${minutes % 60} דק׳" else "$minutes דק׳") else null,
                when (seasons.size) { 0 -> null; 1 -> "עונה אחת"; else -> "${seasons.size} עונות" })
            trailer.visibility = if (video() != null) View.VISIBLE else View.GONE
            alike = d.optJSONObject("recommendations")?.optJSONArray("results")?.objects()?.mapNotNull { Title.of(it, t.kind) } ?: emptyList()
            build()
            if (seasons.isNotEmpty()) turn(Store.last(t)?.season?.takeIf { it in seasons } ?: seasons.first())
        }
    }

    private fun turn(s: Int) {
        if (s == season) return
        season = s; build()
        turning?.cancel()
        turning = scope.launch {
            val list = withContext(Dispatchers.IO) { Tmdb.episodes(t.tmdb, s) }
            parts = list
            if (episode == null) pick()
            build()
        }
    }

    /** The one you opened last, else the first. */
    private fun pick() {
        val last = Store.last(t)
        episode = if (last != null) parts.firstOrNull { it.season == last.season && it.number == last.episode } ?: Episode(last.season, last.episode, null, null, 0, null) else parts.firstOrNull()
        episode?.let { play.text = "▶  ${if (last == null) "נגן" else "המשך"} עונה ${it.season} פרק ${it.number}" }
    }

    private fun build() {
        val rows = arrayListOf<Row>(header)
        if (seasons.size > 1) rows += Row.Shelf("seasons", "", seasons.map { Item.Chip("season:$it", "עונה $it", it == season) })
        val last = Store.last(t)
        val shown = parts.filter { it.season == season }
        if (shown.isNotEmpty()) rows += Row.Shelf("parts$season", if (seasons.size > 1) "" else "פרקים", shown.map { Item.Part(it, last?.season == it.season && last.episode == it.number) })
        if (alike.isNotEmpty()) rows += Row.Shelf("alike", "עוד בסגנון הזה", alike.map { Item.Poster(it) })
        adapter.submit(rows)
    }
    private val header = Row.Custom("head", head)

    private fun marks() {
        val v = Store.vote(t)
        want.text = if (v == Vote.want) "✓  ברשימה" else "+  לרשימה"; liked.text = if (v == Vote.liked) "♥  אהבתי" else "♡  אהבתי"; no.text = "לא בשבילי"
        want.isSelected = v == Vote.want; liked.isSelected = v == Vote.liked; no.isSelected = v == Vote.disliked
    }
    private fun toggle(v: Vote) { Store.set(if (Store.vote(t) == v) null else v, t); marks() }

    private fun start(e: Episode?) {
        scope.launch {
            val d = details ?: ready.await()
            Nuvio.play(a, t, Nuvio.target(t, d), e)
        }
    }

    private fun video(): String? {
        val all = details?.optJSONObject("videos")?.optJSONArray("results")?.objects()?.filter { it.optString("site") == "YouTube" } ?: return null
        return (all.firstOrNull { it.optString("type") == "Trailer" } ?: all.firstOrNull())?.text("key")
    }
    private fun watchTrailer() {
        val i = Intent(Intent.ACTION_VIEW, Uri.parse("https://www.youtube.com/watch?v=${video() ?: return}"))
        runCatching { a.startActivity(Intent(i).setPackage("com.google.android.youtube.tv")) }.recoverCatching { a.startActivity(i) }
            .onFailure { Toast.makeText(a, "YouTube לא מותקן על הסטרימר", Toast.LENGTH_SHORT).show() }
    }

    override fun focus(item: Item) { if (item is Item.Chip) { turning?.cancel(); turning = scope.launch { delay(300); turn(item.id.removePrefix("season:").toInt()) } } }
    override fun click(item: Item) {
        when (item) { is Item.Poster -> title(item.title); is Item.Part -> start(item.episode); is Item.Chip -> turn(item.id.removePrefix("season:").toInt()); else -> {} }
    }
    override fun hold(item: Item) { if (item is Item.Poster) quickPlay(item.title) else click(item) }
    override fun back(): Boolean { if (grid.selectedPosition > 0 && grid.hasFocus()) { grid.selectedPosition = 0; grid.post { play.requestFocus() }; return true }; return false }
}
