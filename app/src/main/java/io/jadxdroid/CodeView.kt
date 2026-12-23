package io.jadxdroid

import android.annotation.SuppressLint
import android.content.Context
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.view.ActionMode
import android.view.GestureDetector
import android.view.HapticFeedbackConstants
import android.view.Menu
import android.view.MenuItem
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.view.ViewConfiguration
import android.widget.OverScroller
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/** Read-only code viewer. Only draws visible lines, so files of any size scroll smoothly. */
class CodeView(ctx: Context) : View(ctx) {
    var text = ""; private set
    private var tokens = Tokens()
    // "line" is a row on the screen everywhere in this class; without wrapping rows and source lines are the same
    private var lines = IntArray(1)
    private var lineCount = 1
    private var srcLine = IntArray(1)
    private var indent = IntArray(1)
    private var srcCount = 1
    private var hanging: ((String, Int, Int) -> Int)? = null

    /** Breaks long lines to the width of the view instead of scrolling sideways. */
    var wrap = Settings(ctx).wrap
        set(v) {
            field = v
            relayout()
            scrollPosX = 0f
            clamp()
            invalidate()
        }
    private var maxCols = 0

    var onTap: ((Int) -> Unit)? = null
    var onDoubleTap: ((Int) -> Unit)? = null
    /** Entries of the toolbar shown next to selected text. */
    var selectionActions: List<Pair<String, (String) -> Unit>> = emptyList()
    var onFontChanged: ((Float) -> Unit)? = null
    var onShown: ((Boolean) -> Unit)? = null

    override fun setVisibility(v: Int) {
        super.setVisibility(v)
        if (v != VISIBLE) clearSelection()
        onShown?.invoke(v == VISIBLE)
    }

    private val dark = resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
    private val palette = if (dark) intArrayOf(0xFFBAC4CE.toInt(), 0xFFD98A4E.toInt(), 0xFF7DAA68.toInt(), 0xFF7F8892.toInt(), 0xFF79A8D0.toInt(), 0xFFC5BC4B.toInt(), 0xFF8CC4E0.toInt(), 0xFFF0C674.toInt(), 0xFFFF7B72.toInt())
    else intArrayOf(0xFF20262C.toInt(), 0xFF0B3FA8.toInt(), 0xFF1D7A34.toInt(), 0xFF76808A.toInt(), 0xFF1750C4.toInt(), 0xFF7D6A00.toInt(), 0xFF22687F.toInt(), 0xFF7A3E9D.toInt(), 0xFFC62828.toInt())
    private val bg = if (dark) 0xFF1E2226.toInt() else 0xFFFFFFFF.toInt()
    private val gutterBg = if (dark) 0xFF262B30.toInt() else 0xFFF1F3F5.toInt()
    private val lineBg = if (dark) 0xFF2A3138.toInt() else 0xFFEEF4FA.toInt()
    private val wordBg = if (dark) 0xFF3D4C5C.toInt() else 0xFFD3E4F5.toInt()
    private val findBg = if (dark) 0xFF6B5A1E.toInt() else 0xFFFFE58A.toInt()
    private val findCurBg = if (dark) 0xFFB0761A.toInt() else 0xFFFFB347.toInt()
    private val selBg = if (dark) 0xFF2F5F8F.toInt() else 0xFFA9CDF0.toInt()

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Fonts.mono(ctx); isSubpixelText = true; fontFeatureSettings = "'liga' 0, 'calt' 0" }
    /** False if the device still forces a proportional font; every character is then drawn in its own cell. */
    private var fixedPitch = true
    private val fill = Paint()
    private var charW = 1f
    private var lineH = 1f
    private var gutter = 0f
    private var fontSp = 12f

    var scrollPosX = 0f; private set
    var scrollPosY = 0f; private set
    private val scroller = OverScroller(ctx)

    private var caretLine = -1
    private var word: String? = null
    private var selA = -1
    private var selB = -1
    private var selecting = false // a finger is changing the selection
    private var selMoved = false // that finger has moved, so this is a drag and not the start of a zoom
    private var selKeep = false // a handle was grabbed: the selection stays if a zoom starts
    private var selPointer = 0
    private var anchorA = 0 // this part always stays selected: the first word, or the end that is not dragged
    private var anchorB = 0
    private var grabX = 0f
    private var grabY = 0f
    private var pressX = 0f
    private var pressY = 0f
    private var toolbar: ActionMode? = null
    private val slop = ViewConfiguration.get(ctx).scaledTouchSlop
    private val handleR = ctx.dp(10).toFloat()
    private val handlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF3D8BD4.toInt() }
    private var multiTouch = false // a second finger came down; true until all fingers are up
    private var dragThumb = false
    private var matches = IntArray(0)
    private var matchLen = 0
    private var matchCur = -1

    init {
        isFocusable = true
        setFont(Settings(ctx).fontSp)
    }

    private fun setFont(sp: Float) {
        fontSp = sp.coerceIn(6f, 32f)
        paint.textSize = fontSp * resources.displayMetrics.scaledDensity
        charW = paint.measureText("mmmmmmmmmm") / 10
        fixedPitch = kotlin.math.abs(paint.measureText("iiiiiiiiii") / 10 - charW) < .05f
        lineH = (paint.descent() - paint.ascent()) * 1.04f
        updateGutter()
        if (wrap) layoutRows()
    }

    private fun updateGutter() {
        gutter = charW * (max(3, srcCount.toString().length) + 2f)
    }

    /** hang: column of the wrapped part of a line, by default 4 more than its indentation. */
    fun setContent(s: String, t: Tokens, hang: ((String, Int, Int) -> Int)? = null) {
        text = s
        hanging = hang
        tokens = t
        srcCount = 1
        for (c in s) if (c == '\n') srcCount++
        caretLine = -1
        word = null
        clearSelection()
        matches = IntArray(0); matchCur = -1
        scroller.forceFinished(true)
        updateGutter()
        layoutRows()
        contentDescription = if (s.isEmpty()) "Code" else "Code, $srcCount lines"
        restoreScroll(0f, 0f)
    }

    /** Computes the rows again and keeps the text at the top of the screen in place. */
    private fun relayout() {
        val top = visibleOffset()
        val part = scrollPosY % lineH
        layoutRows()
        scrollPosY = lineOf(top) * lineH + part
        clamp()
        invalidate()
    }

    private fun layoutRows() {
        val s = text
        val cols = if (wrap && width > 0) max(12, ((width - gutter - context.dp(6)) / charW).toInt()) else Int.MAX_VALUE
        var n = 0
        lines = IntArray(srcCount)
        srcLine = IntArray(srcCount)
        indent = IntArray(srcCount)
        maxCols = 0
        fun row(start: Int, src: Int, ind: Int) {
            if (n == lines.size) {
                val size = n + n / 2 + 16
                lines = lines.copyOf(size)
                srcLine = srcLine.copyOf(size)
                indent = indent.copyOf(size)
            }
            lines[n] = start
            srcLine[n] = src
            indent[n++] = ind
        }
        var from = 0
        for (src in 0 until srcCount) {
            val end = s.indexOf('\n', from).let { if (it < 0) s.length else it }
            maxCols = max(maxCols, end - from)
            row(from, src, 0)
            if (cols != Int.MAX_VALUE) {
                var ascii = true
                var lead = 0
                for (i in from until end) {
                    if (s[i].code !in 32..126) { ascii = false; break }
                }
                while (from + lead < end && s[from + lead] == ' ') lead++
                val hang = min(hanging?.invoke(s, from, end) ?: (lead + 4), cols / 2)
                var p = from
                var room = cols
                while (true) {
                    val fit = if (ascii) room else max(1, paint.breakText(s, p, end, true, room * charW, null))
                    if (end - p <= fit) break
                    var cut = p + fit
                    // prefer a break after a space or punctuation, but don't leave more than a third of the row empty
                    val low = max(p + fit * 2 / 3, if (p == from) from + lead + 1 else p + 1)
                    var i = cut
                    while (i > low && s[i - 1] !in " ,;(.{|&=+") i--
                    if (i > low) cut = i
                    if (cut > p + 1 && s[cut - 1].isHighSurrogate()) cut--
                    while (cut < end && s[cut] == ' ') cut++ // spaces stay at the end of the row
                    if (cut == end) break
                    p = cut
                    row(p, src, hang)
                    room = cols - hang
                }
            }
            from = end + 1
        }
        lineCount = n
        lines = lines.copyOf(n)
        if (wrap) maxCols = 0
    }

    /** Replaces a text that is still growing: follows the end unless the user scrolled up. Skipped while the user is busy with the view. */
    fun updateLive(s: String, t: Tokens, hang: (String, Int, Int) -> Int) {
        if (selecting || selA >= 0 || dragThumb || !scroller.isFinished) return
        val follow = scrollPosY >= maxY() - lineH * 2
        val x = scrollPosX
        val y = scrollPosY
        setContent(s, t, hang)
        restoreScroll(x, if (follow) maxY() else y)
    }

    fun scrollToEnd() = restoreScroll(0f, maxY())

    fun restoreScroll(x: Float, y: Float) {
        scrollPosX = x
        scrollPosY = y
        clamp()
        invalidate()
    }

    private fun maxX() = max(0f, (maxCols + 4) * charW - (width - gutter))
    private fun maxY() = max(0f, (lineCount + 3) * lineH - height)
    private fun clamp() {
        if (width == 0) return
        scrollPosX = scrollPosX.coerceIn(0f, maxX())
        scrollPosY = scrollPosY.coerceIn(0f, maxY())
    }

    fun lineOf(pos: Int): Int {
        val i = lines.binarySearch(pos)
        return if (i >= 0) i else -i - 2
    }

    private fun endOf(line: Int) = if (line + 1 >= lineCount) text.length else if (srcLine[line + 1] == srcLine[line]) lines[line + 1] else lines[line + 1] - 1

    /** The whole source line at the position. */
    fun lineText(pos: Int): String {
        val p = pos.coerceIn(0, text.length)
        val end = text.indexOf('\n', p).let { if (it < 0) text.length else it }
        return text.substring(if (p == 0) 0 else text.lastIndexOf('\n', p - 1) + 1, end)
    }

    fun jumpTo(pos: Int, highlight: Boolean = true) {
        val p = pos.coerceIn(0, text.length)
        if (highlight) { caretLine = srcLine[lineOf(p)]; word = wordAt(p) }
        val go = {
            val line = lineOf(p.coerceAtMost(text.length)) // not earlier: the first layout wraps the text again
            scrollPosY = (line - 4) * lineH
            val x = xOf(line, p)
            if (x < scrollPosX || x > scrollPosX + (width - gutter) * .8f) scrollPosX = max(0f, x - (width - gutter) * .3f)
            clamp()
            invalidate()
        }
        scroller.forceFinished(true)
        if (height == 0) post(go) else go()
    }

    fun visibleOffset(): Int = lines[(scrollPosY / lineH).toInt().coerceIn(0, lineCount - 1)]

    // ---- find in file ----

    /** Returns the number of matches. */
    fun find(q: String): Int {
        matches = IntArray(0)
        matchCur = -1
        matchLen = q.length
        if (q.isNotEmpty()) {
            val l = ArrayList<Int>()
            var i = text.indexOf(q, 0, true)
            while (i >= 0 && l.size < 20000) {
                l += i
                i = text.indexOf(q, i + q.length, true)
            }
            matches = l.toIntArray()
        }
        invalidate()
        return matches.size
    }

    /** Moves to the next (dir = 1) or previous match and returns its index. */
    fun findMove(dir: Int): Int {
        if (matches.isEmpty()) return -1
        matchCur = if (matchCur < 0) matches.indexOfFirst { it >= visibleOffset() }.coerceAtLeast(0)
        else (matchCur + dir + matches.size) % matches.size
        jumpTo(matches[matchCur], false)
        return matchCur
    }

    // ---- geometry ----

    private fun simple(line: Int): Boolean {
        val s = lines[line]
        val e = endOf(line)
        if (e - s > 4000) return true
        for (i in s until e) if (text[i].code !in 32..126) return false
        return true
    }

    private fun xOf(line: Int, pos: Int): Float = indent[line] * charW +
        if (simple(line)) (pos - lines[line]) * charW else paint.measureText(text, lines[line], pos.coerceIn(lines[line], endOf(line)))

    private fun offsetAt(px: Float, py: Float): Int {
        val line = ((py + scrollPosY) / lineH).toInt().coerceIn(0, lineCount - 1)
        val x = max(0f, px - gutter + scrollPosX - indent[line] * charW)
        val s = lines[line]
        val e = endOf(line)
        return if (simple(line)) min(e, s + (x / charW).toInt())
        else paint.getOffsetForAdvance(text, s, e, s, e, false, x)
    }

    fun wordStart(pos: Int): Int {
        var i = pos
        while (i > 0 && text[i - 1].isJavaIdentifierPart()) i--
        return i
    }

    fun wordAt(pos: Int): String? {
        if (pos >= text.length || !text[pos].isJavaIdentifierPart()) return null
        var e = pos
        while (e < text.length && text[e].isJavaIdentifierPart()) e++
        return text.substring(wordStart(pos), e)
    }

    // ---- drawing ----

    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) = if (wrap && w != ow) relayout() else clamp()

    private fun mark(c: Canvas, line: Int, from: Int, to: Int, y: Float, color: Int) {
        val a = max(from, lines[line])
        val b = min(to, endOf(line))
        if (b < a || (b == a && from == to)) return
        fill.color = color
        val x0 = gutter - scrollPosX
        c.drawRect(x0 + xOf(line, a), y, x0 + xOf(line, b) + if (to > endOf(line)) charW / 2 else 0f, y + lineH, fill)
    }

    override fun onDraw(c: Canvas) {
        c.drawColor(bg)
        val first = (scrollPosY / lineH).toInt().coerceIn(0, lineCount - 1)
        val last = ((scrollPosY + height) / lineH).toInt().coerceIn(0, lineCount - 1)
        val base = -paint.ascent() + lineH * .02f
        c.save()
        c.clipRect(gutter, 0f, width.toFloat(), height.toFloat())
        var tok = tokens.firstAfter(lines[first])
        for (line in first..last) {
            val y = line * lineH - scrollPosY
            val s = lines[line]
            val e = endOf(line)
            if (srcLine[line] == caretLine) { fill.color = lineBg; c.drawRect(0f, y, width.toFloat(), y + lineH, fill) }
            val simple = simple(line)
            // visible part of the line, matters for minified one-line files
            val vs = if (simple) min(e, s + (scrollPosX / charW).toInt()) else s
            val ve = if (simple) min(e, vs + ((width - gutter) / charW).toInt() + 2) else e
            word?.let { w ->
                var i = text.indexOf(w, vs)
                while (i in vs until ve) {
                    val end = i + w.length
                    if ((i == 0 || !text[i - 1].isJavaIdentifierPart()) && (end >= text.length || !text[end].isJavaIdentifierPart()))
                        mark(c, line, i, end, y, wordBg)
                    i = text.indexOf(w, end)
                }
            }
            if (matches.isNotEmpty()) {
                var m = matches.binarySearch(vs - matchLen).let { if (it < 0) -it - 1 else it }
                while (m < matches.size && matches[m] < ve) {
                    mark(c, line, matches[m], matches[m] + matchLen, y, if (m == matchCur) findCurBg else findBg)
                    m++
                }
            }
            if (selA >= 0 && selA != selB) mark(c, line, min(selA, selB), max(selA, selB), y, selBg)

            var p = vs
            var x = gutter - scrollPosX + indent[line] * charW + if (simple) (vs - s) * charW else 0f
            fun run(to: Int, type: Int) {
                if (to <= p) return
                paint.color = palette[type]
                if (simple && !fixedPitch) {
                    for (i in p until to) if (text[i] != ' ') c.drawText(text, i, i + 1, x + (i - p) * charW, y + base, paint)
                } else c.drawText(text, p, to, x, y + base, paint)
                x += if (simple) (to - p) * charW else paint.measureText(text, p, to)
                p = to
            }
            while (tok < tokens.size && tokens.end[tok] <= vs) tok++
            var k = tok
            while (k < tokens.size && tokens.start[k] < ve) {
                run(min(tokens.start[k], ve), 0)
                run(min(tokens.end[k], ve), tokens.type[k].toInt())
                k++
            }
            run(ve, 0)
        }
        c.restore()
        fill.color = gutterBg
        c.drawRect(0f, 0f, gutter - charW * .6f, height.toFloat(), fill)
        paint.color = palette[T.COMMENT]
        paint.textAlign = Paint.Align.RIGHT
        for (line in first..last) if (line == 0 || srcLine[line] != srcLine[line - 1]) c.drawText((srcLine[line] + 1).toString(), gutter - charW * 1.3f, line * lineH - scrollPosY + base, paint)
        paint.textAlign = Paint.Align.LEFT
        if (maxY() > height) {
            fill.color = if (dragThumb) 0xFF3D8BD4.toInt() else 0x80808A94.toInt()
            val w = context.dp(5)
            val t = thumbTop()
            c.drawRect(width - w.toFloat(), t, width.toFloat(), t + thumbH(), fill)
        }
        if (hasSelection) {
            drawHandle(c, true)
            drawHandle(c, false)
        }
    }

    // ---- selection ----

    val hasSelection get() = selA >= 0 && selB > selA

    fun clearSelection() {
        selA = -1; selB = -1
        selecting = false
        toolbar?.finish()
        invalidate()
    }

    private fun handleRow(start: Boolean) = lineOf(if (start) selA else selB - 1)
    private fun handleX(start: Boolean): Float {
        val row = handleRow(start)
        return gutter - scrollPosX + xOf(row, min(if (start) selA else selB, endOf(row)))
    }
    private fun handleY(start: Boolean) = (handleRow(start) + 1) * lineH - scrollPosY

    /** A drop under the end of the selection, its corner points at the text. */
    private fun drawHandle(c: Canvas, start: Boolean) {
        val x = handleX(start)
        val y = handleY(start)
        if (y < 0 || y > height || x < gutter - charW || x > width) return
        val cx = if (start) x - handleR else x + handleR
        c.drawCircle(cx, y + handleR, handleR, handlePaint)
        c.drawRect(min(cx, x), y, max(cx, x), y + handleR, handlePaint)
    }

    /** Starts dragging the handle under the finger, if there is one. */
    private fun grabHandle(e: MotionEvent): Boolean {
        if (!hasSelection) return false
        fun dist(start: Boolean) = hypot(e.x - (handleX(start) + if (start) -handleR else handleR), e.y - (handleY(start) + handleR))
        val start = dist(true) < dist(false)
        if (dist(start) > context.dp(26)) return false
        scroller.forceFinished(true)
        anchorA = if (start) selB else selA
        anchorB = anchorA
        grabX = handleX(start) + charW / 2 - e.x
        grabY = handleY(start) - lineH / 2 - e.y
        beginDrag(e, true)
        return true
    }

    private fun beginDrag(e: MotionEvent, keep: Boolean) {
        selecting = true
        selMoved = false
        selKeep = keep
        selPointer = e.getPointerId(0)
        pressX = e.x; pressY = e.y
        toolbar?.finish()
    }

    private fun dragSelection(x: Float, y: Float) {
        if (!selMoved && hypot(x - pressX, y - pressY) < slop) return
        selMoved = true
        val edge = lineH * 2
        if (y < edge) scrollPosY -= lineH else if (y > height - edge) scrollPosY += lineH
        if (x > width - charW * 3) scrollPosX += charW * 2 else if (x < gutter + charW) scrollPosX -= charW * 2
        clamp()
        val o = offsetAt(x + grabX, y + grabY)
        val a = min(o, anchorA)
        val b = max(o, anchorB)
        if (b > a) { selA = a; selB = b }
        invalidate()
    }

    private fun endDrag() {
        selecting = false
        if (hasSelection) showToolbar()
    }

    private fun showToolbar() {
        toolbar?.finish()
        toolbar = startActionMode(object : ActionMode.Callback2() {
            override fun onCreateActionMode(mode: ActionMode, menu: Menu): Boolean {
                selectionActions.forEachIndexed { i, a -> menu.add(0, i, i, a.first).setShowAsAction(MenuItem.SHOW_AS_ACTION_IF_ROOM) }
                return true
            }
            override fun onPrepareActionMode(mode: ActionMode, menu: Menu) = false
            override fun onActionItemClicked(mode: ActionMode, item: MenuItem): Boolean {
                val s = if (hasSelection) text.substring(selA, selB) else return true
                clearSelection()
                selectionActions[item.itemId].second(s)
                return true
            }
            override fun onDestroyActionMode(mode: ActionMode) { if (toolbar === mode) toolbar = null }
            override fun onGetContentRect(mode: ActionMode, view: View, out: Rect) {
                if (!hasSelection) return super.onGetContentRect(mode, view, out)
                val oneRow = handleRow(true) == handleRow(false)
                val top = (handleY(true) - lineH).toInt()
                val bottom = (handleY(false) + handleR * 2).toInt()
                out.set(if (oneRow) handleX(true).toInt() else gutter.toInt(), top, if (oneRow) handleX(false).toInt() else width, bottom)
                // a selection larger than the screen keeps its toolbar
                if (bottom > 0 && top < height) out.set(out.left.coerceIn(0, width), top.coerceIn(0, height), out.right.coerceIn(0, width), bottom.coerceIn(0, height))
            }
        }, ActionMode.TYPE_FLOATING)
    }

    override fun invalidate() {
        super.invalidate()
        @Suppress("UNNECESSARY_SAFE_CALL") // called by the constructor of View before the field exists
        toolbar?.invalidateContentRect()
    }

    private fun thumbH() = max(context.dp(44).toFloat(), height * height / (maxY() + height))
    private fun thumbTop() = if (maxY() == 0f) 0f else scrollPosY / maxY() * (height - thumbH())

    // ---- touch ----

    override fun computeScroll() {
        if (scroller.computeScrollOffset()) {
            scrollPosX = scroller.currX.toFloat()
            scrollPosY = scroller.currY.toFloat()
            clamp()
            postInvalidateOnAnimation()
        }
    }

    private val gestures = GestureDetector(ctx, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDown(e: MotionEvent): Boolean {
            scroller.forceFinished(true)
            return true
        }

        override fun onScroll(e1: MotionEvent?, e2: MotionEvent, dx: Float, dy: Float): Boolean {
            // lock to one axis unless the move is clearly diagonal
            scrollPosX += if (kotlin.math.abs(dx) > kotlin.math.abs(dy) * .6f) dx else 0f
            scrollPosY += if (kotlin.math.abs(dy) > kotlin.math.abs(dx) * .4f) dy else 0f
            clamp()
            invalidate()
            return true
        }

        override fun onFling(e1: MotionEvent?, e2: MotionEvent, vx: Float, vy: Float): Boolean {
            val h = kotlin.math.abs(vx) > kotlin.math.abs(vy)
            scroller.fling(scrollPosX.toInt(), scrollPosY.toInt(), if (h) -vx.toInt() else 0, if (h) 0 else -vy.toInt(),
                0, maxX().toInt(), 0, maxY().toInt())
            postInvalidateOnAnimation()
            return true
        }

        override fun onSingleTapUp(e: MotionEvent): Boolean {
            if (text.isEmpty()) return true
            val o = offsetAt(e.x, e.y)
            clearSelection()
            caretLine = srcLine[lineOf(o)]
            word = wordAt(o)
            invalidate()
            performClick()
            onTap?.invoke(o)
            return true
        }

        override fun onDoubleTap(e: MotionEvent): Boolean {
            onDoubleTap?.invoke(offsetAt(e.x, e.y))
            return true
        }

        override fun onLongPress(e: MotionEvent) {
            if (text.isEmpty() || dragThumb) return
            val o = offsetAt(e.x, e.y)
            val w = wordAt(o)
            selA = if (w != null) wordStart(o) else o
            selB = if (w != null) selA + w.length else min(o + 1, text.length)
            anchorA = selA; anchorB = selB
            grabX = 0f; grabY = 0f
            beginDrag(e, false)
            performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
            invalidate()
        }
    })

    private val scale = ScaleGestureDetector(ctx, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        // the text at the top of the screen stays there while the rows are laid out again
        private var top = 0

        override fun onScaleBegin(d: ScaleGestureDetector): Boolean {
            top = visibleOffset()
            return true
        }

        override fun onScale(d: ScaleGestureDetector): Boolean {
            setFont(fontSp * d.scaleFactor)
            scrollPosY = lineOf(top) * lineH
            clamp()
            invalidate()
            return true
        }

        override fun onScaleEnd(d: ScaleGestureDetector) {
            onFontChanged?.invoke(fontSp)
        }
    }).apply { isQuickScaleEnabled = false } // double tap goes to the declaration

    override fun performClick(): Boolean = super.performClick()

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (e.actionMasked == MotionEvent.ACTION_DOWN) {
            multiTouch = false
            parent.requestDisallowInterceptTouchEvent(true)
            if (grabHandle(e)) return true
            val t = thumbTop()
            dragThumb = maxY() > height && e.x > width - context.dp(26) && e.y in (t - context.dp(12))..(t + thumbH() + context.dp(12))
        }
        if (dragThumb) {
            if (e.actionMasked == MotionEvent.ACTION_MOVE) {
                scrollPosY = (e.y - thumbH() / 2) / (height - thumbH()) * maxY()
                clamp()
            }
            if (e.actionMasked == MotionEvent.ACTION_UP || e.actionMasked == MotionEvent.ACTION_CANCEL) dragThumb = false
            invalidate()
            return true
        }
        if (e.actionMasked == MotionEvent.ACTION_POINTER_DOWN && !multiTouch && !(selecting && selMoved)) {
            multiTouch = true
            // stops the long press timer of the first finger, which would select text during a zoom
            val cancel = MotionEvent.obtain(e).apply { action = MotionEvent.ACTION_CANCEL }
            gestures.onTouchEvent(cancel)
            cancel.recycle()
            if (selecting) if (selKeep) endDrag() else clearSelection()
        }
        if (multiTouch) {
            scale.onTouchEvent(e)
            return true
        }
        if (selecting) {
            // other fingers, such as the hand that holds the tablet, do not disturb a drag
            val i = e.findPointerIndex(selPointer)
            when (e.actionMasked) {
                MotionEvent.ACTION_MOVE -> if (i >= 0) dragSelection(e.getX(i), e.getY(i))
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> endDrag()
                MotionEvent.ACTION_POINTER_UP -> if (e.actionIndex == i) { endDrag(); multiTouch = true }
            }
            if (!selecting) {
                val cancel = MotionEvent.obtain(e).apply { action = MotionEvent.ACTION_CANCEL }
                gestures.onTouchEvent(cancel)
                cancel.recycle()
            }
            return true
        }
        scale.onTouchEvent(e)
        gestures.onTouchEvent(e)
        return true
    }
}
