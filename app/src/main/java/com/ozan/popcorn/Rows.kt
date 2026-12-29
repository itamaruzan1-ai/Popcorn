package com.ozan.popcorn

import android.content.Context
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.leanback.widget.HorizontalGridView
import androidx.leanback.widget.OnChildViewHolderSelectedListener
import androidx.leanback.widget.VerticalGridView
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.RecyclerView
import coil.load
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** One thing in a shelf. */
sealed interface Item {
    val id: String
    data class Poster(val title: Title, val ranked: Boolean = false, val seen: Boolean = title.kind.movies && Store.isSeen(title),
                      val label: String? = null, val named: Boolean = false) : Item { override val id get() = title.key }
    data class Tile(override val id: String, val name: String, val tint: Int, val logo: String?, val square: Boolean, val white: Boolean = false, val picture: String? = null) : Item
    data class Chip(override val id: String, val text: String, val on: Boolean = false, val icon: Int? = null) : Item
    /** A wide picture: `big` has the logo on it, the small one its name under it. */
    data class Wide(val title: Title, val line: String, val big: Boolean = false) : Item { override val id get() = title.key }
    /** A category with a picture out of it. */
    data class Cover(override val id: String, val text: String, val icon: Int, val tint: Int, val picture: String?) : Item
    data class Part(val episode: Episode, val last: Boolean, val seen: Boolean) : Item { override val id get() = "${episode.season}:${episode.number}" }
}

fun Item.title(): Title? = when (this) { is Item.Poster -> title; is Item.Wide -> title; else -> null }

sealed interface Row {
    val id: String
    data class Shelf(override val id: String, val title: String, val items: List<Item>, val logo: String? = null) : Row
    class Custom(override val id: String, val view: View) : Row
}

fun Rail.row() = Row.Shelf(id, title, when (shelf) {
    "athome" -> items.map { Item.Wide(it, it.genreLine(), true) }
    "soon" -> items.map { Item.Poster(it, label = soonText(it.date) ?: "בקרוב") }
    else -> items.mapIndexed { i, t -> Item.Poster(t, ranked && i < 10 && t.place != null) }
}, logo)

private fun same(a: Any, b: Any) = a == b
private class Diff<T : Any>(val a: List<T>, val b: List<T>, val id: (T) -> String) : DiffUtil.Callback() {
    override fun getOldListSize() = a.size
    override fun getNewListSize() = b.size
    override fun areItemsTheSame(i: Int, j: Int) = id(a[i]) == id(b[j])
    override fun areContentsTheSame(i: Int, j: Int) = same(a[i], b[j])
}

/** The sign of what you already saw. */
fun Context.eyeBadge() = ImageView(this).apply {
    setImageResource(R.drawable.ic_eye); background = rounded(0xCC12021E.toInt(), dp(14).toFloat()); setPadding(dp(5), dp(5), dp(5), dp(5)); visibility = View.GONE
}

interface Actions {
    fun click(item: Item)
    fun hold(item: Item) {}
    fun focus(item: Item) {}
}

/** The shelves, one under the other. The one with the focus always stands at the top. */
fun rowsView(c: Context, adapter: RowsAdapter): VerticalGridView = (LayoutInflater.from(c).inflate(R.layout.rows, null) as VerticalGridView).apply {
    windowAlignment = VerticalGridView.WINDOW_ALIGN_NO_EDGE
    windowAlignmentOffset = 0; windowAlignmentOffsetPercent = 0f; itemAlignmentOffsetPercent = 0f
    this.adapter = adapter
    itemAnimator = null
}

class RowsAdapter(private val actions: Actions) : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
    var rows: List<Row> = emptyList(); private set
    private val places = HashMap<String, Int>()
    private val pool = RecyclerView.RecycledViewPool().apply { setMaxRecycledViews(0, 24) }

    /** Every shelf starts from its beginning again. */
    fun rewind() = places.clear()

    private val live = HashSet<Holder>()
    /** Stands on one item of a shelf, also while it is on the screen. */
    fun place(row: String, position: Int) { places[row] = position; live.forEach { if (it.id == row) it.grid.selectedPosition = position } }

    fun submit(new: List<Row>) {
        val d = DiffUtil.calculateDiff(Diff(rows, new) { it.id }, false)
        rows = new
        d.dispatchUpdatesTo(this)
    }

    override fun getItemCount() = rows.size
    override fun getItemViewType(position: Int) = if (rows[position] is Row.Custom) 1 else 0

    override fun onCreateViewHolder(parent: ViewGroup, type: Int): RecyclerView.ViewHolder =
        if (type == 1) object : RecyclerView.ViewHolder(FrameLayout(parent.context).apply { layoutParams = ViewGroup.LayoutParams(MATCH, WRAP); clipChildren = false }) {}
        else Holder(parent.context)

    override fun onBindViewHolder(h: RecyclerView.ViewHolder, position: Int) {
        when (val r = rows[position]) {
            is Row.Custom -> (h.itemView as FrameLayout).let { f ->
                if (r.view.parent !== f) { (r.view.parent as? ViewGroup)?.removeView(r.view); f.removeAllViews(); f.addView(r.view) }
            }
            is Row.Shelf -> (h as Holder).bind(r)
        }
    }

    private inner class Holder(c: Context) : RecyclerView.ViewHolder(LinearLayout(c)) {
        val name = c.label(19f, CREAM, R.font.rubik_bold)
        val logo = ImageView(c).apply { roundCorners(dp(6)) }
        val head = LinearLayout(c).apply {
            gravity = Gravity.CENTER_VERTICAL; setPadding(dp(48), dp(6), dp(48), 0)
            addView(logo, LinearLayout.LayoutParams(dp(26), dp(26)).apply { marginEnd = dp(10) }); addView(name)
        }
        val items = ItemsAdapter(actions)
        val grid = HorizontalGridView(c).apply {
            clipToPadding = false; clipChildren = false; setPadding(dp(48), dp(12), dp(48), dp(14)); horizontalSpacing = dp(14)
            itemAnimator = null; setRecycledViewPool(pool); adapter = items; setRowHeight(WRAP)
        }
        var id = ""

        init {
            (itemView as LinearLayout).apply {
                orientation = LinearLayout.VERTICAL; clipChildren = false; clipToPadding = false; layoutParams = ViewGroup.LayoutParams(MATCH, WRAP)
                addView(head, LinearLayout.LayoutParams(MATCH, dp(34))); addView(grid, LinearLayout.LayoutParams(MATCH, WRAP))
            }
            grid.addOnChildViewHolderSelectedListener(object : OnChildViewHolderSelectedListener() {
                override fun onChildViewHolderSelected(p: RecyclerView, v: RecyclerView.ViewHolder?, position: Int, sub: Int) { if (v != null && position >= 0) places[id] = position }
            })
        }

        fun bind(r: Row.Shelf) {
            live += this
            // Every shelf is exactly as tall as what stands in it.
            val tall = itemView.dp(when (val i = r.items.firstOrNull()) { is Item.Chip -> 38; is Item.Tile -> if (i.square) 74 else 84; is Item.Part -> 172; is Item.Cover -> 92; is Item.Wide -> if (i.big) 164 else 168; else -> 174 })
            grid.setRowHeight(tall)
            grid.layoutParams = grid.layoutParams.apply { height = tall + grid.paddingTop + grid.paddingBottom }
            grid.horizontalSpacing = itemView.dp(if ((r.items.firstOrNull() as? Item.Poster)?.ranked == true) 9 else 14)
            val again = id == r.id && places.isNotEmpty()
            id = r.id
            head.visibility = if (r.title.isEmpty()) View.GONE else View.VISIBLE
            name.text = r.title
            logo.visibility = if (r.logo == null) View.GONE else View.VISIBLE
            logo.show(Tmdb.image(r.logo, "w92"))
            if (again) items.submit(r.items) else { items.reset(r.items); grid.selectedPosition = (places[r.id] ?: 0).coerceIn(0, maxOf(0, r.items.size - 1)) }
        }
    }
}

class ItemsAdapter(private val actions: Actions) : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    var items: List<Item> = emptyList(); private set

    /** Looks again at what was marked meanwhile. */
    fun refresh() = submit(items.map { if (it is Item.Poster) it.copy(seen = it.title.kind.movies && Store.isSeen(it.title)) else it })
    fun reset(new: List<Item>) { items = new; notifyDataSetChanged() }
    fun submit(new: List<Item>) { val d = DiffUtil.calculateDiff(Diff(items, new) { it.id }, false); items = new; d.dispatchUpdatesTo(this) }

    override fun getItemCount() = items.size
    override fun getItemViewType(p: Int) = when (val i = items[p]) { is Item.Poster -> if (i.ranked) 1 else if (i.named) 9 else 0; is Item.Tile -> if (i.square) 3 else 2; is Item.Chip -> 4; is Item.Part -> 5; is Item.Wide -> if (i.big) 7 else 6; is Item.Cover -> 8 }

    override fun onCreateViewHolder(parent: ViewGroup, type: Int): RecyclerView.ViewHolder {
        val c = parent.context
        return when (type) { 0 -> PosterHolder(c, false); 1 -> PosterHolder(c, true); 9 -> PosterHolder(c, false, true); 2 -> TileHolder(c, false); 3 -> TileHolder(c, true); 4 -> ChipHolder(c); 6 -> WideHolder(c, false); 7 -> WideHolder(c, true); 8 -> CoverHolder(c); else -> PartHolder(c) }
    }

    // The shelves share their cards, so a card may have been made by another shelf's adapter: it carries its own item.
    override fun onBindViewHolder(h: RecyclerView.ViewHolder, p: Int) {
        h.itemView.setTag(R.id.item, items[p])
        when (val i = items[p]) {
            is Item.Poster -> (h as PosterHolder).bind(i)
            is Item.Tile -> (h as TileHolder).bind(i)
            is Item.Chip -> (h as ChipHolder).bind(i)
            is Item.Part -> (h as PartHolder).bind(i)
            is Item.Wide -> (h as WideHolder).bind(i)
            is Item.Cover -> (h as CoverHolder).bind(i)
        }
    }

    private fun RecyclerView.ViewHolder.wire(card: View, grow: Float = 1.09f) {
        fun item() = itemView.getTag(R.id.item) as? Item
        card.growOnFocus(grow) { on -> if (on) item()?.let(actions::focus) }
        card.setOnClickListener { item()?.let(actions::click) }
        card.setOnLongClickListener { item()?.let(actions::hold); true }
        card.setOnKeyListener { _, key, e -> if (key == KeyEvent.KEYCODE_MEDIA_PLAY || key == KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE) { if (e.action == KeyEvent.ACTION_UP) item()?.let(actions::hold); true } else false }
    }

    private inner class PosterHolder(c: Context, ranked: Boolean, named: Boolean = false, val card: FrameLayout = FrameLayout(c)) : RecyclerView.ViewHolder(if (ranked) FrameLayout(c) else if (named) LinearLayout(c) else card) {
        val picture = ImageView(c).apply { scaleType = ImageView.ScaleType.CENTER_CROP; roundCorners(dp(9)) }
        val name = c.label(13f, DIM, R.font.rubik_medium, 4).apply { gravity = Gravity.CENTER; textAlignment = View.TEXT_ALIGNMENT_CENTER; setPadding(dp(8), 0, dp(8), 0) }
        /** In the search: what it is and from when, since many posters say it in another language or not at all. */
        val under = if (!named) null else c.label(14f, CREAM, R.font.rubik_medium, 2).apply { gravity = Gravity.CENTER_HORIZONTAL; textAlignment = View.TEXT_ALIGNMENT_CENTER; minLines = 2 }
        val year = if (!named) null else c.label(12f, DIM).apply { gravity = Gravity.CENTER_HORIZONTAL; textAlignment = View.TEXT_ALIGNMENT_CENTER }
        /** A big hollow digit, a good part of it behind the poster. */
        val number = if (!ranked) null else OutlineNumber(c)
        val label = c.label(12f, Color.WHITE, R.font.rubik_bold).apply {
            setPadding(dp(9), dp(4), dp(9), dp(4)); visibility = View.GONE; val r = dp(6).toFloat()
            background = GradientDrawable().apply { setColor(Color.rgb(209, 33, 43)); cornerRadii = floatArrayOf(r, r, r, r, 0f, 0f, 0f, 0f) }
        }
        val eye = c.eyeBadge()
        private val later = Runnable { ask() }
        init {
            picture.background = null
            card.foreground = c.ring(9); card.addView(name, FrameLayout.LayoutParams(MATCH, MATCH)); card.addView(picture, FrameLayout.LayoutParams(MATCH, MATCH))
            card.addView(label, FrameLayout.LayoutParams(WRAP, WRAP, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL))
            card.addView(eye, FrameLayout.LayoutParams(c.dp(26), c.dp(26), Gravity.TOP or Gravity.END).apply { setMargins(c.dp(6), c.dp(6), c.dp(6), 0) })
            if (named) (itemView as LinearLayout).apply {
                orientation = LinearLayout.VERTICAL; clipChildren = false; clipToPadding = false
                // Room for the poster to grow in: the list cuts whatever leaves its own place.
                setPadding(dp(9), dp(10), dp(9), 0); layoutParams = ViewGroup.LayoutParams(dp(134), WRAP)
                addView(card, LinearLayout.LayoutParams(dp(116), dp(174))); addView(under, LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dp(12) }); addView(year, LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dp(1) })
            }
            else if (!ranked) card.layoutParams = ViewGroup.LayoutParams(c.dp(116), c.dp(174))
            else (itemView as FrameLayout).apply {
                clipChildren = false
                number?.let { addView(it, FrameLayout.LayoutParams(WRAP, WRAP, Gravity.BOTTOM or Gravity.END).apply { bottomMargin = dp(6) }) }
                addView(card, FrameLayout.LayoutParams(dp(116), dp(174), Gravity.START))
                layoutParams = ViewGroup.LayoutParams(dp(176), dp(174))
            }
            wire(card)
        }
        fun bind(i: Item.Poster) {
            name.text = i.title.name
            card.contentDescription = i.title.name
            under?.text = sided(i.title.name); year?.text = listOfNotNull(if (i.title.kind.movies) "סרט" else "סדרה", i.title.year?.toString()).joinToString(" · ")
            card.background = rounded(CARD, card.dp(9).toFloat())
            picture.show(Tmdb.image(i.title.poster, "w342"))
            eye.visibility = if (i.seen) View.VISIBLE else View.GONE
            label.visibility = if (i.label == null) View.GONE else View.VISIBLE; label.text = i.label ?: ""
            itemView.removeCallbacks(later)
            // A quick walk along the shelves asks about nothing on the way.
            if (i.ranked) { if (Novelty.known(i.title) != null) ask() else itemView.postDelayed(later, 350) }
            number?.let { n ->
                n.number = i.title.place ?: 0
                // The same share of every number is behind its poster, so a narrow 1 is tucked in like a wide 3.
                val behind = minOf((n.wide * 0.38f).toInt(), itemView.dp(36))
                itemView.layoutParams = itemView.layoutParams.apply { width = itemView.dp(116) + n.wide - behind }
            }
        }
        private fun ask() {
            val i = itemView.getTag(R.id.item) as? Item.Poster ?: return
            Novelty.look(i.title) { n ->
                if ((itemView.getTag(R.id.item) as? Item)?.id != i.id) return@look
                if (i.ranked && n.label.isNotEmpty()) { label.text = n.label; label.visibility = View.VISIBLE }
            }
        }
    }

    private inner class TileHolder(c: Context, val square: Boolean) : RecyclerView.ViewHolder(FrameLayout(c)) {
        val logo = ImageView(c).apply { scaleType = ImageView.ScaleType.FIT_CENTER }
        /** A scene of what is inside, dark enough for the name to stand on it. */
        val scene = ImageView(c).apply { scaleType = ImageView.ScaleType.CENTER_CROP; roundCorners(dp(12)) }
        val shade = View(c)
        val name = c.label(if (square) 15f else 17f, CREAM, R.font.rubik_bold, 2).apply { gravity = Gravity.CENTER; textAlignment = View.TEXT_ALIGNMENT_CENTER }
        init {
            (itemView as FrameLayout).apply { foreground = c.ring(12); layoutParams = ViewGroup.LayoutParams(dp(if (square) 172 else 150), dp(if (square) 74 else 84)) }
            if (square) {   // the service: its icon and its name
                (itemView as FrameLayout).addView(LinearLayout(c).apply {
                    gravity = Gravity.CENTER; logo.roundCorners(dp(9))
                    addView(logo, LinearLayout.LayoutParams(dp(42), dp(42)).apply { marginEnd = dp(10) }); addView(name)
                }, FrameLayout.LayoutParams(MATCH, MATCH))
            } else {
                (itemView as FrameLayout).addView(scene, FrameLayout.LayoutParams(MATCH, MATCH)); (itemView as FrameLayout).addView(shade, FrameLayout.LayoutParams(MATCH, MATCH))
                name.setShadowLayer(c.dp(6).toFloat(), 0f, 0f, 0xB0000000.toInt()); name.setPadding(c.dp(10), 0, c.dp(10), 0)
                (itemView as FrameLayout).addView(name, FrameLayout.LayoutParams(MATCH, MATCH))
                (itemView as FrameLayout).addView(logo, FrameLayout.LayoutParams(MATCH, MATCH).apply { setMargins(c.dp(22), c.dp(18), c.dp(22), c.dp(18)) })
            }
            wire(itemView, 1.07f)
        }
        fun bind(i: Item.Tile) {
            itemView.background = rounded(i.tint, itemView.dp(12).toFloat())
            itemView.contentDescription = i.name
            name.text = i.name
            name.alpha = if (!square && i.logo != null) 0f else 1f
            if (!square) {
                scene.show(Tmdb.image(i.picture, "w300")); val dark = i.tint and 0xFFFFFF
                shade.background = if (i.picture == null) null else GradientDrawable(GradientDrawable.Orientation.BOTTOM_TOP, intArrayOf(dark or (0xD8 shl 24), dark or (0x82 shl 24))).apply { cornerRadius = itemView.dp(12).toFloat() }
            }
            if (square) logo.visibility = if (i.logo == null) View.GONE else View.VISIBLE
            if (i.white) logo.setColorFilter(Color.WHITE) else logo.clearColorFilter()
            logo.show(Tmdb.image(i.logo, if (square) "w154" else "w300"))
        }
    }

    private inner class ChipHolder(c: Context) : RecyclerView.ViewHolder(c.pill("") {}) {
        init { itemView.layoutParams = ViewGroup.LayoutParams(WRAP, itemView.dp(38)); wire(itemView, 1.06f) }
        fun bind(i: Item.Chip) { (itemView as TextView).let { it.text = i.text; it.icon(i.icon); it.isSelected = i.on } }
    }

    private inner class WideHolder(c: Context, val big: Boolean) : RecyclerView.ViewHolder(LinearLayout(c)) {
        val picture = ImageView(c).apply { scaleType = ImageView.ScaleType.CENTER_CROP; roundCorners(dp(11)) }
        val logo = ImageView(c).apply { scaleType = ImageView.ScaleType.FIT_END }
        val name = c.label(if (big) 18f else 14f, CREAM, if (big) R.font.rubik_bold else R.font.rubik_medium)
        val more = c.label(12f, if (big) CREAM else DIM)
        val card = FrameLayout(c).apply { background = rounded(CARD, dp(11).toFloat()); foreground = c.ring(11); addView(picture, FrameLayout.LayoutParams(MATCH, MATCH)) }
        private var finding: Job? = null
        init {
            (itemView as LinearLayout).apply {
                orientation = LinearLayout.VERTICAL; clipChildren = false; layoutParams = ViewGroup.LayoutParams(dp(if (big) 292 else 216), WRAP)
                addView(card, LinearLayout.LayoutParams(MATCH, dp(if (big) 164 else 122)))
                if (big) {
                    card.addView(View(c).apply { background = GradientDrawable(GradientDrawable.Orientation.BOTTOM_TOP, intArrayOf(0xE612021E.toInt(), 0x0012021E)).apply { cornerRadius = dp(11).toFloat() } },
                        FrameLayout.LayoutParams(MATCH, dp(104), Gravity.BOTTOM))
                    card.addView(LinearLayout(c).apply {
                        orientation = LinearLayout.VERTICAL; gravity = Gravity.BOTTOM; setPadding(dp(14), 0, dp(14), dp(11))
                        addView(logo, LinearLayout.LayoutParams(dp(150), dp(52))); addView(name, LinearLayout.LayoutParams(MATCH, WRAP)); addView(more, LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dp(5) })
                    }, FrameLayout.LayoutParams(MATCH, MATCH))
                } else { addView(name, LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dp(9) }); addView(more, LinearLayout.LayoutParams(MATCH, WRAP)) }
            }
            wire(card, if (big) 1.04f else 1.05f)
        }
        fun bind(i: Item.Wide) {
            card.contentDescription = i.title.name
            name.text = sided(i.title.name); more.text = i.line; name.visibility = View.VISIBLE
            picture.show(Tmdb.image(i.title.backdrop ?: i.title.poster, if (big) "w780" else "w300"))
            finding?.cancel(); logo.visibility = View.GONE; logo.show(null)
            if (big) finding = scope.launch {
                val path = withContext(Dispatchers.IO) { Logos.of(i.title) } ?: return@launch
                logo.visibility = View.VISIBLE
                logo.load(Tmdb.image(path, "w300")) { listener(onSuccess = { _, _ -> name.visibility = View.GONE }) }
            }
        }
    }

    private inner class CoverHolder(c: Context) : RecyclerView.ViewHolder(FrameLayout(c)) {
        val picture = ImageView(c).apply { scaleType = ImageView.ScaleType.CENTER_CROP; roundCorners(dp(12)) }
        val shade = View(c)
        val name = c.label(17f, Color.WHITE, R.font.rubik_bold)
        init {
            (itemView as FrameLayout).apply {
                foreground = c.ring(12); layoutParams = ViewGroup.LayoutParams(dp(164), dp(92))
                addView(picture, FrameLayout.LayoutParams(MATCH, MATCH)); addView(shade, FrameLayout.LayoutParams(MATCH, MATCH))
                addView(name, FrameLayout.LayoutParams(MATCH, WRAP, Gravity.BOTTOM).apply { setMargins(dp(12), 0, dp(12), dp(10)) })
            }
            wire(itemView, 1.07f)
        }
        fun bind(i: Item.Cover) {
            itemView.background = rounded(i.tint, itemView.dp(12).toFloat()); itemView.contentDescription = i.text
            shade.background = GradientDrawable(GradientDrawable.Orientation.BOTTOM_TOP, intArrayOf((i.tint and 0xFFFFFF) or (0xF2 shl 24), (i.tint and 0xFFFFFF) or (0x59 shl 24))).apply { cornerRadius = itemView.dp(12).toFloat() }
            name.text = i.text; name.icon(i.icon)
            picture.show(Tmdb.image(i.picture, "w300"))
        }
    }

    private inner class PartHolder(c: Context) : RecyclerView.ViewHolder(LinearLayout(c)) {
        val picture = ImageView(c).apply { scaleType = ImageView.ScaleType.CENTER_CROP; roundCorners(dp(9)) }
        val card = FrameLayout(c).apply { background = rounded(CARD, dp(9).toFloat()); foreground = c.ring(9); addView(picture, FrameLayout.LayoutParams(MATCH, MATCH)) }
        val eye = c.eyeBadge()
        val name = c.label(14f, CREAM, R.font.rubik_medium)
        val more = c.label(12f, DIM)
        init {
            (itemView as LinearLayout).apply {
                card.addView(eye, FrameLayout.LayoutParams(dp(28), dp(28), Gravity.TOP or Gravity.END).apply { setMargins(dp(7), dp(7), dp(7), 0) })
                orientation = LinearLayout.VERTICAL; clipChildren = false; layoutParams = ViewGroup.LayoutParams(dp(210), WRAP)
                addView(card, LinearLayout.LayoutParams(MATCH, dp(118))); addView(name, LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dp(10) }); addView(more, LinearLayout.LayoutParams(MATCH, WRAP))
            }
            wire(card, 1.05f)
        }
        fun bind(i: Item.Part) {
            val e = i.episode
            card.contentDescription = "פרק ${e.number}"
            name.text = sided("${e.number}. ${e.name ?: "פרק ${e.number}"}")
            val date = e.shortDate
            eye.visibility = if (i.seen) View.VISIBLE else View.GONE; picture.alpha = if (i.seen) 0.45f else 1f; name.setTextColor(if (i.seen) DIM else CREAM)
            more.text = listOfNotNull(if (i.last) "פתחת לאחרונה" else null, if (e.date != null && e.date > day(0)) "יעלה ב-$date" else date, if (e.minutes > 0) "${e.minutes} דק׳" else null).joinToString(" · ")
            more.setTextColor(if (i.last) CORN else DIM)
            picture.show(Tmdb.image(e.still, "w300"))
        }
    }
}
