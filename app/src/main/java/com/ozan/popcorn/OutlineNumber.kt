package com.ozan.popcorn

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.view.View
import androidx.core.content.res.ResourcesCompat

/** Large hollow digits in one fine white line. The view is exactly as wide as the digits, so nothing is cut off. */
class OutlineNumber(c: Context) : View(c) {
    private val line = c.resources.displayMetrics.density * 1.8f
    private val tall = c.dp(112).toFloat()
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = line; color = Color.WHITE; strokeJoin = Paint.Join.MITER }
    private val font = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 200f; typeface = ResourcesCompat.getFont(c, R.font.rubik_black) }
    private var shape = Path()
    var wide = 0; private set

    var number = 0
        set(v) {
            if (field == v) return
            field = v
            shape = Path(); var x = 0f; val box = RectF()
            for (ch in "$v") {
                val one = Path(); font.getTextPath("$ch", 0, 1, 0f, 0f, one)
                one.op(one, Path.Op.UNION)          // one outer line, nothing crossing inside
                one.computeBounds(box, true)
                one.offset(x - box.left, 0f); shape.addPath(one)
                x += box.width() + 9f
            }
            shape.computeBounds(box, true)
            val k = tall / box.height()
            shape.transform(Matrix().apply { setTranslate(-box.left, -box.top); postScale(k, k); postTranslate(line, line) })
            wide = (box.width() * k + line * 2).toInt() + 1
            requestLayout(); invalidate()
        }

    override fun onMeasure(w: Int, h: Int) = setMeasuredDimension(wide, (tall + line * 2).toInt() + 1)
    override fun onDraw(canvas: Canvas) = canvas.drawPath(shape, paint)
}
