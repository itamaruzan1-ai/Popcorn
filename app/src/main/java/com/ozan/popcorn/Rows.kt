package com.ozan.popcorn

import android.content.Context
import android.graphics.Color
import android.graphics.Paint
import android.view.Gravity
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.res.ResourcesCompat
import androidx.leanback.widget.HorizontalGridView
import androidx.leanback.widget.OnChildViewHolderSelectedListener
import androidx.leanback.widget.VerticalGridView
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.RecyclerView

/** One thing in a shelf. */
sealed interface Item {
    val id: String
    data class Poster(val title: Title, val ranked: Boolean = false) : Item { override val id get() = title.key }
    data class Tile(override val id: String, val name: String, val tint: Int, val logo: String?, val square: Boolean, val white: Boolean = false) : Item
    data class Chip(override val id: String, val text: String, val on: Boolean = false) : Item
    data class Part(val episode: Episode, val last: Boolean) : Item { override val id get() = "${episode.season}:${episode.number}" }
}

sealed interface Row {
    val id: String
    data class Shelf(override val id: String, val title: String, val items: List<Item>, val logo: String? = null) : Row
    class Custom(override val id: String, val view: View) : Row
}

fun Rail.row() = Row.Shelf(id, title, items.mapIndexed { i, t -> Item.Poster(t, ranked && i < 10 && t.place != null) }, logo)

private fun same(a: Any, b: Any) = a == b
private class Diff<T : Any>(val a: List<T>, val b: List<T>, val id: (T) -> String) : DiffUtil.Callback() {
    override fun getOldListSize() = a.size
    override fun getNewListSize() = b.size
    override fun areItemsTheSame(i: Int, j: Int) = id(a[i]) == id(b[j])
    override fun areContentsTheSame(i: Int, j: Int) = same(a[i], b[j])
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
    var items: List<Item> = emptyList(); private set

    fun reset(new: List<Item>) { items = new; notifyDataSetChanged() }
    fun submit(new: List<Item>) { val d = DiffUtil.calculateDiff(Diff(items, new) { it.id }, false); items = new; d.dispatchUpdatesTo(this) }

    override fun getItemCount() = items.size
    override fun getItemViewType(p: Int) = when (val i = items[p]) { is Item.Poster -> if (i.ranked) 1 else 0; is Item.Tile -> if (i.square) 3 else 2; is Item.Chip -> 4; is Item.Part -> 5 }

    override fun onCreateViewHolder(parent: ViewGroup, type: Int): RecyclerView.ViewHolder {
        val c = parent.context
        return when (type) { 0 -> PosterHolder(c, false); 1 -> PosterHolder(c, true); 2 -> TileHolder(c, false); 3 -> TileHolder(c, true); 4 -> ChipHolder(c); else -> PartHolder(c) }
    }

    // The shelves share their cards, so a card may have been made by another shelf's adapter: it carries its own item.
    override fun onBindViewHolder(h: RecyclerView.ViewHolder, p: Int) {
        h.itemView.setTag(R.id.item, items[p])
        when (val i = items[p]) {
            is Item.Poster -> (h as PosterHolder).bind(i)
            is Item.Tile -> (h as TileHolder).bind(i)
            is Item.Chip -> (h as ChipHolder).bind(i)
            is Item.Part -> (h as PartHolder).bind(i)
        }
    }

    private fun RecyclerView.ViewHolder.wire(card: View, grow: Float = 1.09f) {
        fun item() = itemView.getTag(R.id.item) as? Item
        card.growOnFocus(grow) { on -> if (on) item()?.let(actions::focus) }
        card.setOnClickListener { item()?.let(actions::click) }
        card.setOnLongClickListener { item()?.let(actions::hold); true }
        card.setOnKeyListener { _, key, e -> if (key == KeyEvent.KEYCODE_MEDIA_PLAY || key == KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE) { if (e.action == KeyEvent.ACTION_UP) item()?.let(actions::hold); true } else false }
    }

    private inner class PosterHolder(c: Context, ranked: Boolean, val card: FrameLayout = FrameLayout(c)) : RecyclerView.ViewHolder(if (ranked) FrameLayout(c) else card) {
        val picture = ImageView(c).apply { scaleType = ImageView.ScaleType.CENTER_CROP; roundCorners(dp(9)) }
        val name = c.label(13f, DIM, R.font.rubik_medium, 4).apply { gravity = Gravity.CENTER; textAlignment = View.TEXT_ALIGNMENT_CENTER; setPadding(dp(8), 0, dp(8), 0) }
        /** A big hollow digit, a little of it behind the poster. */
        val number = if (!ranked) null else TextView(c).apply {
            textSize = 104f; typeface = ResourcesCompat.getFont(c, R.font.rubik_black); includeFontPadding = false; setTextColor(Color.parseColor("#8E7FBF"))
            paint.style = Paint.Style.STROKE; paint.strokeWidth = dp(2).toFloat(); letterSpacing = -0.06f; gravity = Gravity.END or Gravity.BOTTOM
        }
        init {
            picture.background = null
            card.foreground = c.ring(9); card.addView(name, FrameLayout.LayoutParams(MATCH, MATCH)); card.addView(picture, FrameLayout.LayoutParams(MATCH, MATCH))
            if (!ranked) card.layoutParams = ViewGroup.LayoutParams(c.dp(116), c.dp(174))
            else (itemView as FrameLayout).apply {
                clipChildren = false
                number?.let { addView(it, FrameLayout.LayoutParams(WRAP, WRAP, Gravity.BOTTOM or Gravity.END).apply { bottomMargin = -dp(10) }) }
                addView(card, FrameLayout.LayoutParams(dp(116), dp(174), Gravity.START))
                layoutParams = ViewGroup.LayoutParams(dp(176), dp(174))
            }
            wire(card)
        }
        fun bind(i: Item.Poster) {
            name.text = i.title.name
            card.contentDescription = i.title.name
            card.background = rounded(CARD, card.dp(9).toFloat())
            picture.show(Tmdb.image(i.title.poster, "w342"))
            number?.let { n -> n.text = "${i.title.place}"; itemView.layoutParams = itemView.layoutParams.apply { width = itemView.dp(if ((i.title.place ?: 0) > 9) 226 else 176) } }
        }
    }

    private inner class TileHolder(c: Context, val square: Boolean) : RecyclerView.ViewHolder(FrameLayout(c)) {
        val logo = ImageView(c).apply { scaleType = ImageView.ScaleType.FIT_CENTER }
        val name = c.label(if (square) 15f else 17f, CREAM, R.font.rubik_bold, 2).apply { gravity = Gravity.CENTER; textAlignment = View.TEXT_ALIGNMENT_CENTER }
        init {
            (itemView as FrameLayout).apply { foreground = c.ring(12); layoutParams = ViewGroup.LayoutParams(dp(if (square) 172 else 150), dp(if (square) 74 else 84)) }
            if (square) {   // the service: its icon and its name
                (itemView as FrameLayout).addView(LinearLayout(c).apply {
                    gravity = Gravity.CENTER; logo.roundCorners(dp(9))
                    addView(logo, LinearLayout.LayoutParams(dp(42), dp(42)).apply { marginEnd = dp(10) }); addView(name)
                }, FrameLayout.LayoutParams(MATCH, MATCH))
            } else {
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
            if (square) logo.visibility = if (i.logo == null) View.GONE else View.VISIBLE
            if (i.white) logo.setColorFilter(Color.WHITE) else logo.clearColorFilter()
            logo.show(Tmdb.image(i.logo, if (square) "w154" else "w300"))
        }
    }

    private inner class ChipHolder(c: Context) : RecyclerView.ViewHolder(c.pill("") {}) {
        init { itemView.layoutParams = ViewGroup.LayoutParams(WRAP, itemView.dp(38)); wire(itemView, 1.06f) }
        fun bind(i: Item.Chip) { (itemView as TextView).text = i.text; itemView.isSelected = i.on }
    }

    private inner class PartHolder(c: Context) : RecyclerView.ViewHolder(LinearLayout(c)) {
        val picture = ImageView(c).apply { scaleType = ImageView.ScaleType.CENTER_CROP; roundCorners(dp(9)) }
        val card = FrameLayout(c).apply { background = rounded(CARD, dp(9).toFloat()); foreground = c.ring(9); addView(picture, FrameLayout.LayoutParams(MATCH, MATCH)) }
        val name = c.label(14f, CREAM, R.font.rubik_medium)
        val more = c.label(12f, DIM)
        init {
            (itemView as LinearLayout).apply {
                orientation = LinearLayout.VERTICAL; clipChildren = false; layoutParams = ViewGroup.LayoutParams(dp(210), WRAP)
                addView(card, LinearLayout.LayoutParams(MATCH, dp(118))); addView(name, LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dp(10) }); addView(more, LinearLayout.LayoutParams(MATCH, WRAP))
            }
            wire(card, 1.05f)
        }
        fun bind(i: Item.Part) {
            val e = i.episode
            card.contentDescription = "פרק ${e.number}"
            name.text = sided("${e.number}. ${e.name ?: "פרק ${e.number}"}")
            val date = e.date?.split("-")?.takeIf { it.size == 3 }?.let { "${it[2].toInt()}.${it[1].toInt()}.${it[0]}" }
            more.text = listOfNotNull(if (i.last) "כאן עצרת" else null, if (e.date != null && e.date > day(0)) "יעלה ב-$date" else date, if (e.minutes > 0) "${e.minutes} דק׳" else null).joinToString(" · ")
            more.setTextColor(if (i.last) CORN else DIM)
            picture.show(Tmdb.image(e.still, "w300"))
        }
    }
}
