package com.ozan.popcorn

import android.content.Context
import android.graphics.Color
import android.view.KeyEvent
import android.widget.FrameLayout
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView

/**
 * The opening of a service: assets/intros/<service>.mp4, full screen with sound.
 * It plays once for each service every time the app is started; a service without a file simply has none.
 */
object Intros {
    private val seen = HashSet<String>()
    fun restart() = seen.clear()
    /** It didn't play: the next time it is tried again. */
    fun failed(file: String) { seen -= file.substringAfterLast('/').removeSuffix(".mp4") }
    fun next(c: Context, hub: String): String? {
        val file = "$hub.mp4"
        if (hub in seen || c.assets.list("intros")?.contains(file) != true) return null
        seen += hub
        return "asset:///intros/$file"
    }
}

@OptIn(UnstableApi::class)
class IntroView(c: Context, private val file: String, private val done: () -> Unit) : FrameLayout(c) {
    private var over = false
    private val player = ExoPlayer.Builder(c, Voice.Renderers(c)).build()
    private val late = Runnable { Intros.failed(file); finish() }        // a file that doesn't start must not hold the page back

    private val go = Runnable { if (!over) player.play() }

    init {
        setBackgroundColor(Color.BLACK)
        isFocusable = true
        addView(PlayerView(c).apply {
            useController = false; resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT; setShutterBackgroundColor(Color.BLACK)
            isFocusable = false; player = this@IntroView.player
        }, LayoutParams(MATCH, MATCH))
        player.setAudioAttributes(AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MOVIE).build(), true)
        player.addListener(object : Player.Listener {
            override fun onPlaybackStateChanged(state: Int) { if (state == Player.STATE_READY) { removeCallbacks(late); postDelayed(go, 1500) }; if (state == Player.STATE_ENDED) finish() }
            // Sound and picture start together, once the first picture stands.
            override fun onRenderedFirstFrame() { removeCallbacks(go); post(go) }
            override fun onPlayerError(error: PlaybackException) { android.util.Log.w("Popcorn", "intro $file: $error"); Intros.failed(file); finish() }
        })
        player.setMediaItem(MediaItem.fromUri(file))
        player.prepare()
        postDelayed(late, 7000)
    }

    /** OK and Back skip. Volume keys go on to the TV; everything else waits. */
    fun key(e: KeyEvent): Boolean {
        when (e.keyCode) {
            KeyEvent.KEYCODE_VOLUME_UP, KeyEvent.KEYCODE_VOLUME_DOWN, KeyEvent.KEYCODE_VOLUME_MUTE -> return false
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_BACK, KeyEvent.KEYCODE_ESCAPE -> if (e.action == KeyEvent.ACTION_UP && !e.isCanceled) finish()
        }
        return true
    }

    fun finish() {
        if (over) return
        over = true
        removeCallbacks(late); removeCallbacks(go)
        player.release()
        done()
    }
}
