package com.ozan.popcorn

import android.content.Context
import android.graphics.Bitmap
import android.view.TextureView
import android.view.ViewGroup
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.SeekParameters
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import kotlin.math.abs

/**
 * A small picture of the moment the time line is on. A second, silent player jumps to the nearest whole picture. The film keeps the streamer's own chip to itself:
 * this one opens its pictures with the processor, and prefers a light, plain version of the same film where there is one.
 */
@OptIn(UnstableApi::class)
class Glimpse(private val c: Context, private val stage: ViewGroup, private val shown: () -> Unit) {
    private var player: ExoPlayer? = null
    private var glass: TextureView? = null
    private var files: List<Source> = emptyList()
    private var length = 0.0
    private val kept = HashMap<Int, Bitmap>()
    private var want: Double? = null; private var asked = 0.0; private var busy = false; private var ready = false
    val open get() = player != null
    /** What it is open on. */
    var file: Source? = null; private set
    /** For the light of the room: a moment of the film, and it as a stamp. */
    var seen: ((Double, Bitmap) -> Unit)? = null; private var scouting = false
    /** false: not now, it is busy or its owner is looking. */
    fun ahead(at: Double): Boolean { val p = player ?: return false; if (busy || !ready || looking || want != null) return false; busy = true; scouting = true; asked = at; p.seekTo((at * 1000).toLong()); return true }

    fun begin(sources: List<Source>, long: Double) {
        if (player != null || sources.isEmpty()) return
        files = sources; length = long; next()
    }
    private fun next() {
        stop(); val s = files.firstOrNull() ?: return; files = files.drop(1); file = s
        val g = TextureView(c).apply { isFocusable = false; alpha = 0.004f }; glass = g
        stage.addView(g, 0, ViewGroup.LayoutParams(c.dp(224), c.dp(126)))        // behind the film. Beside a film that is narrower than the screen it would show, so it is all but clear; its pictures aren't
        val soft = MediaCodecSelector { mime, secure, tunnel -> MediaCodecSelector.DEFAULT.getDecoderInfos(mime, secure, tunnel).sortedByDescending { it.softwareOnly } }
        val p = ExoPlayer.Builder(c, DefaultRenderersFactory(c).setMediaCodecSelector(soft).setEnableDecoderFallback(true))
            .setLoadControl(DefaultLoadControl.Builder().setBufferDurationsMs(500, 1000, 250, 250).setTargetBufferBytes(6 * 1024 * 1024).setPrioritizeTimeOverSizeThresholds(false).build()).build()
        player = p; busy = true; ready = false
        p.trackSelectionParameters = p.trackSelectionParameters.buildUpon().setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, true).setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true).build()
        p.setSeekParameters(SeekParameters.CLOSEST_SYNC); p.setVideoTextureView(g)
        p.addListener(object : Player.Listener {
            override fun onPlaybackStateChanged(state: Int) {
                if (player !== p || state != Player.STATE_READY) return
                // A message in place of the film, or another cut of it: the moments wouldn't be the same.
                if (!ready) { if (abs(p.duration / 1000.0 - length) > 2.5 && files.isNotEmpty()) return next(); ready = true }
                g.postDelayed({ if (player === p) arrived() }, 50)
            }
            override fun onVideoSizeChanged(v: VideoSize) { if (v.width > 0 && v.height > 0) g.layoutParams = g.layoutParams.apply { height = (c.dp(224) * v.height / (v.width * v.pixelWidthHeightRatio)).toInt().coerceIn(c.dp(60), c.dp(224)) } }
            override fun onPlayerError(e: PlaybackException) { if (player === p) next() }
        })
        p.setMediaSource(film(c, s), ((want ?: 0.0) * 1000).toLong().coerceAtLeast(1)); asked = want ?: 0.0; want = null
        p.playWhenReady = false; p.prepare()
    }
    private fun arrived() {
        val g = glass ?: return
        if (scouting) {
            scouting = false; val at = (player?.currentPosition ?: 0) / 1000.0
            seen?.let { f -> if (g.isAvailable && g.width > 0) runCatching { g.getBitmap(48, 27) }.getOrNull()?.let { f(at, it) } }
            busy = false; return go()
        }
        if (g.isAvailable && g.width > 0) runCatching { g.getBitmap(g.width, g.height) }.getOrNull()?.let { b ->
            if (kept.size > 90) kept.clear()
            kept[(asked / 10).toInt()] = b; shown()
        }
        busy = false; go()
    }
    private var latest = 0.0
    private var looking = false
    fun rest() { looking = false; want = null }
    fun picture(place: Int): Bitmap? = kept[place]
    /** One jump at a time; what was passed over meanwhile is skipped. */
    fun look(at: Double) {
        latest = at; val place = (at / 10).toInt(); looking = true
        if (kept[place] == null) want = at
        go()
    }
    private fun go() {
        val p = player ?: return
        if (busy || !ready) return
        // The one that is looked at, and then those beside it.
        val to = want ?: (if (looking) listOf(0, 1, -1, 2, -2, 3, -3).map { (latest / 10).toInt() + it }.firstOrNull { it >= 0 && it * 10.0 < length && kept[it] == null }?.let { it * 10.0 + 0.5 } else null) ?: return
        want = null; busy = true; asked = to; p.seekTo((to * 1000).toLong())
    }
    private fun stop() { player?.release(); player = null; glass?.let { stage.removeView(it) }; glass = null; busy = false; ready = false; scouting = false; file = null }
    fun close() { files = emptyList(); stop(); kept.clear(); want = null }
}
