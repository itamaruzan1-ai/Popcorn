package com.ozan.popcorn

import android.content.Context
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.ForwardingAudioSink
import androidx.media3.ui.PlayerView

/**
 * Sound and picture together. The film's clock is the sound, so moving what that clock says moves the picture against it.
 * How late the sound comes out, or the picture, is up to the TV, the soundbar or the speaker, and nothing here can know it; the owner says it once.
 * Sound that the TV itself opens (Dolby, DTS) goes another way than plain sound, so it may have a number of its own.
 */
@OptIn(UnstableApi::class)
object Voice {
    const val STEP = 20; const val MOST = 1000
    /** Thousandths of a second. More than zero: the picture waits for the sound. */
    @Volatile private var plain = 0
    @Volatile private var opened: Int? = null
    /** What plays now goes to the TV closed, as it is. */
    @Volatile var closed = false; private set

    /** The chip itself keeps sound and picture together, as Netflix does it. Then nothing is to be moved here. */
    val hardware get() = Prefs.flag("tunnel", false) && !refused
    /** It was asked for, and this box couldn't. Until the next start it isn't tried again. */
    @Volatile var refused = false
    /** It is on right now. */
    @Volatile var tunnel = false; private set

    fun init() { plain = Prefs.number("voice", 0); opened = Prefs.number("voiceClosed", 9999).takeIf { it != 9999 } }
    /** YouTube's own player goes another way than ours, so a trailer may need a number of its own. */
    val clip get() = Prefs.number("voiceClip", SAME).let { if (it == SAME) of(false) else it }
    const val SAME = 9999
    fun of(closed: Boolean) = if (closed) opened ?: plain else plain
    fun put(v: Int, closed: Boolean) {
        val n = v.coerceIn(-MOST, MOST)
        if (closed) { opened = n; Prefs.put("voiceClosed", n) } else { plain = n; Prefs.put("voice", n) }
    }
    fun said(v: Int) = if (v == 0) "בלי תיקון" else if (v > 0) "התמונה מחכה לקול ${ltr("$v")} אלפיות" else "הקול מחכה לתמונה ${ltr("${-v}")} אלפיות"

    private class Sink(inner: AudioSink) : ForwardingAudioSink(inner) {
        private var mine = false
        override fun enableTunnelingV21() { tunnel = true; super.enableTunnelingV21() }
        override fun disableTunneling() { tunnel = false; super.disableTunneling() }
        override fun configure(f: Format, size: Int, channels: IntArray?) { mine = f.sampleMimeType != MimeTypes.AUDIO_RAW; closed = mine; super.configure(f, size, channels) }
        override fun getCurrentPositionUs(ended: Boolean): Long {
            val t = super.getCurrentPositionUs(ended)
            return if (t == AudioSink.CURRENT_POSITION_NOT_SET || ended || tunnel) t else t - of(mine) * 1000L
        }
    }
    class Renderers(c: Context) : DefaultRenderersFactory(c) {
        override fun buildAudioSink(c: Context, floats: Boolean, params: Boolean): AudioSink? = super.buildAudioSink(c, floats, params)?.let { Sink(it) }
    }
}

/** A kernel falls on a line with a pop, again and again. Right and left until the two are one. */
@OptIn(UnstableApi::class)
class SyncScreen(a: MainActivity) : Screen(a) {
    private val player = ExoPlayer.Builder(a, Voice.Renderers(a)).build()
    private val now = a.label(24f, CORN, R.font.rubik_bold)
    private val done = a.pill("מסונכרן", R.drawable.ic_check) { a.onBackPressed() }
    override val view = FrameLayout(a).apply {
        addView(PlayerView(a).apply { useController = false; setShutterBackgroundColor(NIGHT); isFocusable = false; descendantFocusability = android.view.ViewGroup.FOCUS_BLOCK_DESCENDANTS; player = this@SyncScreen.player }, FrameLayout.LayoutParams(MATCH, MATCH))
        addView(LinearLayout(a).apply {
            orientation = LinearLayout.VERTICAL; clipChildren = false; clipToPadding = false; setPadding(dp(48), dp(34), dp(48), dp(34))
            addView(a.label(32f, CREAM, R.font.rubik_black).apply { text = "סנכרון קול ותמונה" }, LinearLayout.LayoutParams(MATCH, WRAP))
            addView(a.label(17f, CREAM, R.font.rubik_medium, 4).apply { setLineSpacing(0f, 1.25f); text = "הפופקורן צריך להתפוצץ בדיוק כשהוא נוגע בקו.\nשומעים אחרי שרואים? לוחצים ימינה.\nשומעים לפני שרואים? לוחצים שמאלה." }, LinearLayout.LayoutParams(dp(400), WRAP).apply { topMargin = dp(12) })
            addView(now, LinearLayout.LayoutParams(dp(400), WRAP).apply { topMargin = dp(24) })
            addView(done, LinearLayout.LayoutParams(WRAP, dp(40)).apply { topMargin = dp(20) })
        }, FrameLayout.LayoutParams(MATCH, MATCH))
    }
    override fun shown(first: Boolean) {
        if (!first) return
        player.setAudioAttributes(AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MOVIE).build(), true)
        player.setMediaItem(MediaItem.fromUri("asset:///intros/sync.mp4")); player.repeatMode = Player.REPEAT_MODE_ONE
        player.prepare(); player.play()
        say(); done.requestFocus()
    }
    private fun say() { now.text = Voice.said(Voice.of(false)) }
    override fun arrow(key: Int): Boolean { Voice.put(Voice.of(false) + if (key == KeyEvent.KEYCODE_DPAD_RIGHT) Voice.STEP else -Voice.STEP, false); say(); return true }
    override fun hidden() { player.release() }
}
