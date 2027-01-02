package com.ozan.popcorn

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.os.SystemClock
import android.view.View
import androidx.core.graphics.PathParser
import kotlin.math.max
import kotlin.math.min

/** The bucket in a line, while something loads: the three kernels jump out of it one after the other, and only what is above the rim is seen. */
class PopcornLine(c: Context) : View(c) {
    private val box = PathParser.createPathFromPathData("M2.5 9.5H21.5L19 20.5Q18.7 22 17 22H7Q5.3 22 5 20.5ZM8.5 10L9.6 21.5M15.5 10L14.4 21.5")
    private val kernel = PathParser.createPathFromPathData("M-2.8 0C-3.7 -1.3 -2.6 -2.9 -1.2 -2.6C0.3 -4.6 3 -3 2.6 -1.3C4 0.4 2.3 2.5 0.4 2.1C-1.1 3 -3.3 2 -2.8 0Z")
    private val at = floatArrayOf(5.9f, 8.2f, 12f, 6.7f, 18.1f, 8.2f)
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 1.9f; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND; color = CORN; setShadowLayer(3f, 0f, 0f, 0x99000000.toInt()) }

    override fun onDraw(k: Canvas) {
        // The bucket stands at the foot, and the room over it is for the jumps.
        val s = width / 24f; val now = (SystemClock.uptimeMillis() % 1350) / 1350f
        k.translate(0f, height - 24 * s); k.scale(s, s)
        k.save(); k.clipRect(-2f, -20f, 26f, 9.5f)
        for (i in 0..2) {
            val p = min(1f, max(0f, ((now - i * 0.2f + 1) % 1) / 0.52f)); val up = 4 * p * (1 - p)
            k.save(); k.translate(at[i * 2], at[i * 2 + 1] - up * (if (i == 1) 8.5f else 6.5f)); k.rotate((if (i == 1) -1 else 1) * 180f * p * (if (up > 0) 1 else 0)); k.drawPath(kernel, line); k.restore()
        }
        k.restore(); k.drawPath(box, line)
        if (isShown) postInvalidateOnAnimation()
    }
    override fun onVisibilityChanged(v: View, now: Int) { super.onVisibilityChanged(v, now); if (now == VISIBLE) invalidate() }
}
