package com.ozan.popcorn

import android.content.ContentValues
import android.content.Context
import android.media.tv.TvContract
import android.media.tv.TvContract.WatchNextPrograms as Next
import android.net.Uri
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * The row "continue watching" of the box's own home screen. Android keeps one list that all the apps write into, and every launcher may show it.
 * Each app sees only what it wrote itself. A title is there once: where it stopped, or the episode that comes next.
 */
object HomeRow {
    private lateinit var app: Context
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var work: Job? = null
    private const val MOST = 12; private const val DAYS = 90L
    private class Card(val title: Title, val episode: Episode?, val spot: Store.Spot, val next: Boolean)
    private class Row(val id: Long, val key: String?, val removed: Boolean, val date: Long)

    fun init(c: Context) { app = c.applicationContext; soon(4000) }
    /** Several changes come together; once is enough. */
    @Synchronized fun soon(wait: Long = 800) {
        if (!::app.isInitialized) return
        work?.cancel(); work = scope.launch { delay(wait); runCatching { write() }.onFailure { Log.w("Popcorn", "home row " + it.toString()) } }
    }

    private suspend fun card(p: Store.Place): Card? {
        val done = p.spot.share >= Store.ENOUGH
        if (p.season == 0) return if (done || p.spot.at < 20) null else Card(p.title, null, p.spot, false)
        val list = Tmdb.episodes(p.title.tmdb, p.season)
        val here = list.firstOrNull { it.number == p.episode } ?: Episode(p.season, p.episode, null, null, 0, null)
        if (!done) return Card(p.title, here, p.spot, false)
        val after = list.firstOrNull { it.number > p.episode } ?: if (list.isEmpty()) null else Tmdb.episodes(p.title.tmdb, p.season + 1).firstOrNull()
        return after?.takeIf { it.aired && !Store.isSeen(p.title, it) }?.let { Card(p.title, it, p.spot, true) }
    }

    private suspend fun write() {
        val r = app.contentResolver
        val since = System.currentTimeMillis() - DAYS * 86_400_000
        val cards = if (Prefs.flag("homeShelf", true)) Store.places().filter { it.spot.date > since }.take(MOST * 2).mapNotNull { card(it) }.take(MOST) else emptyList()
        val rows = ArrayList<Row>()
        r.query(Next.CONTENT_URI, arrayOf(Next._ID, Next.COLUMN_INTERNAL_PROVIDER_ID, Next.COLUMN_BROWSABLE, Next.COLUMN_LAST_ENGAGEMENT_TIME_UTC_MILLIS), null, null, null)?.use { c ->
            while (c.moveToNext()) rows += Row(c.getLong(0), c.getString(1), !c.isNull(2) && c.getInt(2) == 0, c.getLong(3))
        } ?: return
        val left = rows.toMutableList()
        for (c in cards) {
            val old = left.firstOrNull { it.key == c.title.key }?.also { left.remove(it) }
            // Taken off the home screen by hand: it stays off until it is watched again.
            if (old != null && old.removed) { if (old.date >= c.spot.date) continue; r.delete(TvContract.buildWatchNextProgramUri(old.id), null, null) }
            val v = values(c)
            if (old != null && !old.removed) r.update(TvContract.buildWatchNextProgramUri(old.id), v, null, null) else r.insert(Next.CONTENT_URI, v)
        }
        Log.i("Popcorn", "home row: ${cards.size} cards, ${rows.size} were there")
        left.forEach { r.delete(TvContract.buildWatchNextProgramUri(it.id), null, null) }
    }

    private fun values(c: Card) = ContentValues().apply {
        val t = c.title; val e = c.episode; val film = e == null
        put(Next.COLUMN_INTERNAL_PROVIDER_ID, t.key)
        put(Next.COLUMN_TYPE, if (film) Next.TYPE_MOVIE else Next.TYPE_TV_EPISODE)
        put(Next.COLUMN_WATCH_NEXT_TYPE, if (c.next) Next.WATCH_NEXT_TYPE_NEXT else Next.WATCH_NEXT_TYPE_CONTINUE)
        put(Next.COLUMN_LAST_ENGAGEMENT_TIME_UTC_MILLIS, c.spot.date)
        put(Next.COLUMN_TITLE, t.name)
        put(Next.COLUMN_SHORT_DESCRIPTION, (e?.overview?.ifEmpty { null } ?: t.overview).take(250))
        if (e != null) {
            put(Next.COLUMN_SEASON_DISPLAY_NUMBER, "${e.season}"); put(Next.COLUMN_EPISODE_DISPLAY_NUMBER, "${e.number}"); put(Next.COLUMN_EPISODE_TITLE, e.name ?: "פרק ${e.number}")
        } else { putNull(Next.COLUMN_SEASON_DISPLAY_NUMBER); putNull(Next.COLUMN_EPISODE_DISPLAY_NUMBER); putNull(Next.COLUMN_EPISODE_TITLE) }
        val poster = Tmdb.image(t.poster, "w500"); val wide = Tmdb.image(e?.still ?: t.backdrop, "w780")
        put(Next.COLUMN_POSTER_ART_URI, poster ?: wide)
        put(Next.COLUMN_POSTER_ART_ASPECT_RATIO, if (poster != null) 5 else Next.ASPECT_RATIO_16_9)
        put(Next.COLUMN_THUMBNAIL_URI, wide ?: poster); put(Next.COLUMN_THUMBNAIL_ASPECT_RATIO, if (wide != null) Next.ASPECT_RATIO_16_9 else 5)
        put(Next.COLUMN_LAST_PLAYBACK_POSITION_MILLIS, if (c.next) 0 else (c.spot.at * 1000).toInt())
        val long = if (c.next) (e?.minutes ?: 0) * 60_000 else (c.spot.length * 1000).toInt()
        if (long > 0) put(Next.COLUMN_DURATION_MILLIS, long) else putNull(Next.COLUMN_DURATION_MILLIS)
        put(Next.COLUMN_INTENT_URI, android.content.Intent(android.content.Intent.ACTION_VIEW, Uri.parse("popcorn://play/${if (film) "movie" else "series"}/${t.tmdb}" + if (e != null) "?s=${e.season}&e=${e.number}" else ""))
            .setPackage(app.packageName).toUri(android.content.Intent.URI_INTENT_SCHEME))
    }
}
