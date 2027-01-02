package com.ozan.popcorn

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.Toast
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

abstract class Screen(val a: MainActivity) {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    abstract val view: View
    var focus: View? = null
    /** Shown for the first time, or again after another page was closed. */
    open fun shown(first: Boolean) {}
    /** true: the page used the key itself. */
    open fun back() = false
    /** An arrow the page wants for itself. */
    open fun arrow(key: Int) = false
    open fun heard(text: String) {}
    /** It leaves for good. */
    open fun hidden() {}
    /** Another page lies over it, or the whole app is away. */
    open fun covered() {}

    /** What a poster does everywhere: a press opens its page, a long one plays. */
    fun title(t: Title) { Door.came(t, door); a.push(TitleScreen(a, t)) }
    /** true: the page of the dubbed ones. false: another category. */
    open val door: Boolean? = null
    fun quickPlay(t: Title) {
        Door.came(t, door)
        if (t.kind == Kind.SERIES) return title(t)
        Start.play(a, t, null)
    }
}

class MainActivity : Activity() {
    private lateinit var root: FrameLayout
    private val stack = ArrayList<Screen>()
    private var intro: IntroView? = null
    val top get() = stack.lastOrNull()

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        Intros.restart()
        root = FrameLayout(this).apply { layoutDirection = View.LAYOUT_DIRECTION_RTL; setBackgroundColor(NIGHT) }
        setContentView(root)
        push(HomeScreen(this))
        intent.getStringExtra("open")?.let(::goTo)
    }

    /** "disney", "search" or "movie:603": opens the app straight at that page. */
    private fun goTo(place: String) {
        val (kind, id) = place.substringBefore(':') to place.substringAfter(':', "").toIntOrNull()
        when {
            place == "search" -> push(SearchScreen(this))
            place == "setup" -> push(SetupScreen(this))
            place == "sync" -> push(SyncScreen(this))
            kind == "genre" -> Filter.entries.firstOrNull { it.name == place.split(":").getOrNull(1) }?.let { push(GenreScreen(this, it, if (place.endsWith(":series")) Kind.SERIES else Kind.MOVIE)) }
            id != null -> stack.last().scope.launch {
                Tmdb.one(if (kind == "movie") Kind.MOVIE else Kind.SERIES, id)?.let { push(TitleScreen(this@MainActivity, it)) }
            }
            else -> Catalog.hubs.firstOrNull { it.id == place }?.let { openHub(it) }
        }
    }

    fun push(s: Screen, fade: Long = 220) {
        val under = stack.lastOrNull()
        under?.focus = currentFocus; under?.covered()
        // A page that is covered must not take the focus back when its lists arrive.
        (under?.view as? ViewGroup)?.descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
        stack += s
        root.addView(s.view, FrameLayout.LayoutParams(MATCH, MATCH))
        // Pages with a picture or a color of their own have the light over it, or none.
        if (s is HomeScreen || s is GenreScreen || s is HubScreen || s is TitleScreen || s is EpisodeScreen) s.view.setBackgroundColor(NIGHT) else s.view.background = Glow(NIGHT)
        if (under != null) {
            s.view.alpha = 0f
            s.view.animate().alpha(1f).setDuration(fade).withEndAction { if (stack.lastOrNull() !== under) under.view.visibility = View.INVISIBLE }.start()
        }
        s.shown(true)
    }

    private fun pop() {
        val s = stack.removeAt(stack.size - 1); val under = stack.last()
        s.scope.cancel(); s.hidden()
        under.view.visibility = View.VISIBLE
        (under.view as? ViewGroup)?.descendantFocusability = ViewGroup.FOCUS_BEFORE_DESCENDANTS
        under.focus?.takeIf { it.isAttachedToWindow }?.requestFocus() ?: under.view.requestFocus()
        s.view.animate().cancel()
        s.view.animate().alpha(0f).setDuration(180).withEndAction { root.removeView(s.view) }.start()
        under.shown(false)
    }

    /** A service's page: its opening the first time, a quiet fade after that. The page loads behind the opening. */
    fun openHub(h: Hub, k: Kind = Kind.MOVIE) {
        val file = Intros.next(this, h.id)
        val page = HubScreen(this, h, null, k)
        if (file == null) return push(page, 420)
        val v = IntroView(this, file) {
            val old = intro ?: return@IntroView
            intro = null
            old.animate().alpha(0f).setDuration(320).withEndAction { root.removeView(old) }.start()
            page.view.requestFocus()
        }
        intro = v
        push(page, 0)
        root.addView(v, FrameLayout.LayoutParams(MATCH, MATCH))
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }

    override fun dispatchKeyEvent(e: KeyEvent): Boolean {
        intro?.let { return if (it.key(e)) true else super.dispatchKeyEvent(e) }
        ask?.let { return if (it.key(e)) true else super.dispatchKeyEvent(e) }
        if (e.action == KeyEvent.ACTION_DOWN && (e.keyCode == KeyEvent.KEYCODE_DPAD_LEFT || e.keyCode == KeyEvent.KEYCODE_DPAD_RIGHT) && stack.last().arrow(e.keyCode)) return true
        return super.dispatchKeyEvent(e)
    }

    private var ask: AskView? = null
    /** The first page is the last one before the TV's own home. */
    private fun askToLeave() {
        val from = currentFocus
        val v = AskView(this, "לצאת מפופקורן?", "יציאה", "להישאר", { unask(); finishAndRemoveTask() }) { unask(); from?.requestFocus() }; ask = v
        root.addView(v, FrameLayout.LayoutParams(MATCH, MATCH))
    }
    private fun unask() { ask?.let(root::removeView); ask = null }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (stack.last().back()) return
        if (stack.size > 1) pop() else askToLeave()
    }

    override fun onStop() { super.onStop(); top?.covered(); intro?.finish(); if (top is SyncScreen || top is ClipSyncScreen || top is TrailerScreen) pop() }
    override fun onRestart() { super.onRestart(); stack.lastOrNull()?.shown(false) }
    override fun onDestroy() { super.onDestroy(); intro?.finish(); stack.forEach { it.scope.cancel(); it.hidden() } }

    fun listen() {
        val i = Intent("android.speech.action.RECOGNIZE_SPEECH").putExtra("android.speech.extra.LANGUAGE_MODEL", "free_form").putExtra("android.speech.extra.LANGUAGE", "he-IL")
        runCatching { @Suppress("DEPRECATION") startActivityForResult(i, 7) }.onFailure { Toast.makeText(this, "אין חיפוש קולי בסטרימר הזה", Toast.LENGTH_SHORT).show() }
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(request: Int, result: Int, data: Intent?) {
        if (request == 7 && result == RESULT_OK) data?.getStringArrayListExtra("android.speech.extra.RESULTS")?.firstOrNull()?.let { stack.last().heard(it) }
    }
}
