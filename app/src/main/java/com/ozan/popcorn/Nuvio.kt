package com.ozan.popcorn

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import org.json.JSONObject

/** Opens titles in Nuvio on this very device, the way its own row on the TV's home screen does. */
object Nuvio {
    class Target(val content: String, val logo: String?, val backdrop: String?)

    /** By IMDb number when there is one, since most sources know only that. */
    fun target(t: Title, d: JSONObject?): Target {
        val imdb = d?.optJSONObject("external_ids")?.text("imdb_id")?.takeIf { it.startsWith("tt") }
        return Target(imdb ?: "tmdb:${t.tmdb}", Tmdb.image(logo(d), "w500"), Tmdb.image(d?.text("backdrop_path") ?: t.backdrop, "w1280"))
    }

    fun details(t: Title) = "/${t.kind.tmdb}/${t.tmdb}?language=he-IL&append_to_response=external_ids,images,videos,recommendations&include_image_language=he,en,null&include_video_language=he,en"

    /** The logo of the title: Hebrew, else English. */
    fun logo(d: JSONObject?): String? = logos(d).firstOrNull()
    /** All the Hebrew ones, or where there is none the English ones. */
    fun logos(d: JSONObject?): List<String> {
        val all = d?.optJSONObject("images")?.optJSONArray("logos")?.objects()?.filter { it.optString("file_path").endsWith(".png") } ?: return emptyList()
        return all.filter { it.text("iso_639_1") == "he" }.ifEmpty { all.filter { it.text("iso_639_1") == "en" } }.mapNotNull { it.text("file_path") }.take(4)
    }

    fun play(c: Context, t: Title, target: Target, e: Episode?) {
        if (e == null && t.kind == Kind.SERIES || !target.content.startsWith("tt")) return open(c, t, e)
        val i = Intent(Intent.ACTION_VIEW, Uri.parse("nuvio://episode"))
            .putExtra("launchMode", "stream").putExtra("contentType", t.kind.id).putExtra("contentId", target.content)
            .putExtra("videoId", if (e == null) target.content else "${target.content}:${e.season}:${e.number}").putExtra("name", t.name)
        if (e != null) { i.putExtra("season", e.season).putExtra("episode", e.number); e.name?.let { i.putExtra("episodeTitle", it) } }
        Tmdb.image(t.poster, "w342")?.let { i.putExtra("poster", it) }
        target.backdrop?.let { i.putExtra("backdrop", it) }
        target.logo?.let { i.putExtra("logo", it) }
        if (start(c, i)) Store.opened(t, e) else open(c, t, e)
    }

    /** The title's own page in Nuvio. */
    fun open(c: Context, t: Title, e: Episode? = null) {
        if (start(c, Intent(Intent.ACTION_VIEW, Uri.parse("nuvio://tmdb/${t.kind.id}/${t.tmdb}")))) Store.opened(t, e)
        else Toast.makeText(c, "Nuvio לא מותקן על הסטרימר", Toast.LENGTH_LONG).show()
    }

    // Nuvio ignores a new title while another title's page is on top, so its old screens are closed first.
    private fun start(c: Context, i: Intent) = runCatching { c.startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)) }.isSuccess
}
