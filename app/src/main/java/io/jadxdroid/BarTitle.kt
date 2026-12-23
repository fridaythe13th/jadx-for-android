package io.jadxdroid

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.text.TextUtils
import android.widget.TextView

/** Title of the toolbar. Reads from bottom to top while the toolbar stands on the side of the screen. */
@SuppressLint("AppCompatCustomView")
class BarTitle(ctx: Context) : TextView(ctx) {
    var vertical = false
        set(v) {
            if (field == v) return
            field = v
            requestLayout()
            invalidate()
        }

    override fun onMeasure(w: Int, h: Int) {
        if (!vertical) return super.onMeasure(w, h)
        super.onMeasure(h, w)
        setMeasuredDimension(measuredHeight, measuredWidth)
    }

    override fun onDraw(c: Canvas) {
        if (!vertical) return super.onDraw(c)
        // drawn by hand: the layout of a single-line TextView is made for the width of the view, not its height
        val s = TextUtils.ellipsize(text, paint, height - 2f * pad, TextUtils.TruncateAt.MIDDLE)
        paint.color = currentTextColor
        c.save()
        c.translate(scrollX.toFloat(), scrollY.toFloat())
        c.rotate(-90f)
        // the end of the text is next to the menu button
        c.drawText(s, 0, s.length, -pad - paint.measureText(s, 0, s.length), (width - paint.ascent() - paint.descent()) / 2, paint)
        c.restore()
    }

    private val pad = ctx.dp(8).toFloat()
}
