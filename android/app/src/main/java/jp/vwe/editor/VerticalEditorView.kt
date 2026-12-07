package jp.vwe.editor

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Canvas
import android.graphics.Rect
import android.os.Handler
import android.os.Looper
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.text.Editable
import android.text.InputType
import android.text.Selection
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.view.GestureDetector
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.VelocityTracker
import android.view.ViewConfiguration
import android.widget.OverScroller
import android.widget.PopupMenu
import android.view.inputmethod.BaseInputConnection
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.view.inputmethod.ExtractedText
import android.view.inputmethod.ExtractedTextRequest
import android.view.inputmethod.InputMethodManager
import java.io.File

/**
 * Vertical-writing editor (v0.1).
 * Text is held in a SpannableStringBuilder shared with a BaseInputConnection,
 * so hardware keyboards and software IMEs both edit the same buffer.
 * Layout is computed here: columns run right to left, characters top to bottom,
 * with basic kinsoku (no-start characters hang, no-end characters move on).
 */
class VerticalEditorView(context: Context) : View(context) {

    val editable: Editable = SpannableStringBuilder()

    var onTextChanged: (() -> Unit)? = null
    var onSelectionChanged: (() -> Unit)? = null

    /** The last edit reported through noteEdit, as (position,
     *  removed text, inserted text): the activity's undo recorder
     *  consumes it instead of diffing the whole document on every
     *  keystroke. Null after a whole-buffer operation. */
    var lastDelta: Triple<Int, String, String>? = null
        private set

    /** Set the selection from outside (search jumps, the aux row). */
    fun setSelectionRange(s0: Int, e0: Int) {
        val a = s0.coerceIn(0, editable.length)
        val b = e0.coerceIn(0, editable.length)
        Selection.setSelection(editable, a, b)
        selectionAnchor = a
        ensureVisible(b)
        startBlink()
        invalidate()
        pushCursorAnchorInfo()
        onSelectionChanged?.invoke()
    }

    /** Feed a key into the editor as if the hardware keyboard sent it
     *  (the auxiliary key row uses this). */
    fun keyMove(keyCode: Int) {
        onKeyDown(keyCode, KeyEvent(KeyEvent.ACTION_DOWN, keyCode))
    }

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.SERIF
        color = Color.BLACK
    }
    private val caretPaint = Paint().apply { color = Color.BLACK }
    private val selPaint = Paint().apply { color = Color.rgb(205, 205, 205) }
    private val composePaint = Paint().apply { color = Color.BLACK; strokeWidth = 3f }

    companion object {
        /** Line pitch as a multiple of the font size, used by BOTH the
         *  vertical column pitch and the horizontal line spacing so the
         *  two modes feel the same. */
        const val LINE_PITCH = 1.7f

        /** Small kana (拗音・促音・小書き). In vertical drawing
         *  these are centred along the column and right-aligned
         *  across it, by their measured ink (YNGMT 2026-11-29);
         *  the poem drawing uses the same set and the same rule,
         *  so the two vertical surfaces place them identically. */
        val SMALL_KANA: Set<Char> =
            "ぁぃぅぇぉっゃゅょゎゕゖァィゥェォッャュョヮヵヶ".toSet()
    }

    var textSizePx: Float = 64f

        set(value) {
            field = value
            paint.textSize = value
            syncRubyPaint()
            relayout()
            requestLayout(); invalidate()
        }

    /** Manuscript-paper grid behind the text (vertical only). */
    var showGrid: Boolean = false
        set(value) {
            field = value
            invalidate()
        }

    /** Column numbers at the head of each visible
     *  column (item 167), drawn in the top strip in
     *  the manner of the Pomera's line numbers. They
     *  live outside the text area, so toggling them
     *  never moves the text. Set by the activity from
     *  the display settings. */
    var showColumnNumbers: Boolean = true
        set(value) { field = value; invalidate() }

    private val numPaint = Paint().apply {
        color = Color.rgb(0x77, 0x77, 0x77)
        isAntiAlias = true
    }

    private val gridPaint = Paint().apply {
        // The grid must read on colour e-paper, the
        // primary device: the old hairline (gray 187,
        // 1 px) has almost no contrast there and was
        // invisible on the Bigme (item 163). A darker
        // gray and a 2 px line stay clearly below the
        // black text in weight while remaining visible
        // on e-paper and in dark mode alike.
        color = Color.rgb(0x77, 0x77, 0x77)
        strokeWidth = 2f
    }

    /** Scenario band (item 165): while the manuscript
     *  is in scenario mode, a band above the text shows
     *  each visible column's governing label — the
     *  speaker of a dialogue block that starts in the
     *  column, or the scene heading — in vertical
     *  writing over its own column, after the Pomera
     *  DM250's name area. Display only; the text is
     *  never touched. Set by the activity. */
    var scenarioBand: Boolean = false
        set(value) {
            if (field == value) return
            field = value
            relayout()
            invalidate()
        }

    private val bandPaint = Paint().apply {
        color = Color.BLACK
        isAntiAlias = true
    }

    /** The caret-sync highlight behind the governing
     *  band label (item 166). */
    private val bandHiPaint = Paint().apply {
        color = Color.rgb(0xDD, 0xDD, 0xDD)
    }

    /** How many label characters fit in the band. */
    private val bandCapacity: Int
        get() = (bandHeight / (textSizePx * 0.78f * 1.12f))
            .toInt().coerceAtLeast(1)

    /** The visible column whose band label governs the
     *  caret (item 166): the last labelled line, among
     *  the visible columns, that starts at or before
     *  the caret. Null when no visible label governs it
     *  (the Pomera highlights the same governing heading
     *  in its name area). */
    private fun governingBandColumn(
        first: Int, last: Int, caretPos: Int
    ): Int? {
        var gov: Int? = null
        for (ci in first until last) {
            val start = columnStarts.getOrNull(ci) ?: break
            if (start > caretPos) break
            val line = bandLineFor(ci) ?: continue
            if (line.first <= caretPos) gov = ci
        }
        return gov
    }

    private fun takeCodePoints(s: String, n: Int): String {
        var count = 0
        var i = 0
        while (i < s.length && count < n) {
            i += Character.charCount(s.codePointAt(i))
            count++
        }
        return s.substring(0, i)
    }

    /** The band label for a column: the first dialogue,
     *  character or scene line that STARTS inside the
     *  column lends its speaker name or scene text;
     *  a column where no such line starts stays blank. */
    private fun bandLabelFor(columnIndex: Int): String? =
        bandLineFor(columnIndex)?.second

    /** (line start offset, label) of a column's band
     *  line, or null when the column has none. */
    private fun bandLineFor(columnIndex: Int): Pair<Int, String>? {
        val start = columnStarts.getOrNull(columnIndex) ?: return null
        val end = columnStarts.getOrNull(columnIndex + 1)
            ?: editable.length
        if (start >= end || start >= editable.length) return null
        var ls = if (start == 0 || editable[start - 1] == '\n') start else -1
        var scan = start
        while (true) {
            if (ls < 0) {
                var q = scan
                while (q < end && q < editable.length && editable[q] != '\n') q++
                if (q >= end || q >= editable.length) return null
                ls = q + 1
                if (ls >= end) return null
                scan = ls
            }
            var le = ls
            while (le < editable.length && editable[le] != '\n') le++
            val line = editable.substring(ls, le)
            val label = when (ScenarioMode.classify(line)) {
                ScenarioMode.DIALOGUE -> ScenarioMode.coreOf(line).second
                ScenarioMode.CHARACTER, ScenarioMode.SCENE ->
                    ScenarioMode.coreOf(line).first
                else -> null
            }
            if (!label.isNullOrEmpty()) {
                return ls to takeCodePoints(label, bandCapacity)
            }
            scan = le
            ls = -1
        }
    }

    /** Typeface used for the manuscript; set from the font choice. */
    var fontTypeface: Typeface = Typeface.SERIF
        set(value) {
            field = value
            paint.typeface = value
            syncRubyPaint()
            invalidate()
        }

    /** The item-169 fallback face (the bundled Noto
     *  serif or gothic, by the chosen font's class), set
     *  from the font choice together with [fontTypeface].
     *  A character the chosen font lacks is drawn with
     *  the fallback paint instead of as tofu. */
    var fontFallbackTypeface: Typeface = Typeface.SERIF
        set(value) {
            field = value
            invalidate()
        }

    private val fallbackPaint = Paint().apply { color = Color.BLACK }

    /** The paint for one character: the manuscript paint
     *  when it has the glyph, the fallback paint — kept
     *  in step with the manuscript paint's size and flags
     *  — when it does not (item 169, per character,
     *  vertical writing included). */
    private fun paintFor(s: String): Paint {
        if (paint.hasGlyph(s)) return paint
        fallbackPaint.set(paint)
        fallbackPaint.typeface = fontFallbackTypeface
        return fallbackPaint
    }

    /** Half-width letters rotate 90 degrees clockwise in
     *  vertical writing, like the bracket class (item
     *  170, YNGMT 2026-11-30; the Pomera DM250 does the
     *  same). Digit pairs and !? pairs keep their
     *  tate-chu-yoko cells and never reach this test. */
    private fun isRotated(ch: Char): Boolean =
        rotateChars.contains(ch) || ch in 'a'..'z' || ch in 'A'..'Z'

    /** Paint-level synthetic bold, set together with the font so the
     *  vertical weight always matches the horizontal editor's (the
     *  same flag is set on its paint in applyFont). */
    var fakeBold: Boolean = false
        set(value) {
            field = value
            paint.isFakeBoldText = value
            rubyPaint.isFakeBoldText = value
            invalidate()
        }

    /** Character advance as a multiple of the font size (display setting). */
    var charSpacingFactor: Float = 1.12f
        set(value) { field = value; relayout(); invalidate() }
    /** Column pitch as a multiple of the font size (display setting);
     *  LINE_PITCH is only the default. Shared with horizontal mode. */
    var linePitchFactor: Float = LINE_PITCH
        set(value) { field = value; syncRubyPaint(); relayout(); invalidate() }

    private val charAdvance: Float get() = textSizePx * charSpacingFactor
    private val columnPitch: Float get() = textSizePx * linePitchFactor
    private val padBase = 40f
    /** Top of the text area: the base padding, plus
     *  the scenario band's height while the band shows
     *  (item 165). Every draw and touch computation
     *  reads padTop, so the whole text area moves down
     *  as one and the layout height follows. */
    private val padTop: Float
        get() = padBase + if (scenarioBand) bandHeight else 0f
    /** The scenario band's height: room for a label of
     *  about five characters over its column. */
    private val bandHeight: Float get() = textSizePx * 4.6f
    private val padRight = 48f
    private val padLeft = 48f

    /** columns[i] = char indices of column i (0 = rightmost). */
    private var columns: MutableList<MutableList<Int>> = mutableListOf()
    /** columnUnits[i] = the rows of column i; each row is one char, or
     *  two for a tate-chu-yoko pair (half-width digit pairs, !? pairs)
     *  set side by side in a single cell. */
    private var columnUnits: MutableList<MutableList<MutableList<Int>>> = mutableListOf()
    /** columnStarts[i] = text position where column i begins. */
    private var columnStarts: MutableList<Int> = mutableListOf()

    /** Ruby spans over the whole text (Aozora notation, spec
     *  item 69). The notation marks and the ruby characters are
     *  hidden in the layout: they take no row. Parsed in full on
     *  setText, maintained incrementally on edits. */
    private var rubySpans: List<RubySpan> = emptyList()
    /** Text length the span list was built for; a mismatch at
     *  a full re-layout means an edit bypassed the incremental
     *  maintenance, so the spans are reparsed wholesale. */
    private var rubyParsedLength = -1
    /** Ruby segments per laid-out column, for drawing. */
    private var columnRuby: List<List<RubyDraw>> = emptyList()
    private val rubyPaint = Paint().apply { color = Color.BLACK }

    private class RubyDraw(
        val span: RubySpan,
        val firstRow: Int,
        val lastRow: Int,
        val baseBefore: Int,
        val baseInSeg: Int,
        val baseTotal: Int
    )

    private val dotPaint = Paint().apply { color = Color.BLACK }

    private fun syncRubyPaint() {
        rubyPaint.typeface = fontTypeface
        rubyPaint.isFakeBoldText = fakeBold
        rubyPaint.textSize = textSizePx *
            minOf(0.5f, maxOf(0.3f, (linePitchFactor - 1f) * 0.85f))
    }

    /** The span covering [pos], when [pos] lies within its full
     *  extent (base included). */
    private fun rubySpanCovering(pos: Int): RubySpan? {
        if (rubySpans.isEmpty() || pos < 0) return null
        var lo = 0
        var hi = rubySpans.size - 1
        var cand: RubySpan? = null
        while (lo <= hi) {
            val mid = (lo + hi) / 2
            if (rubySpans[mid].spanStart <= pos) {
                cand = rubySpans[mid]; lo = mid + 1
            } else {
                hi = mid - 1
            }
        }
        val sp = cand ?: return null
        return if (pos <= sp.rubyEnd) sp else null
    }

    /** True when [pos] is a ruby notation mark or a ruby
     *  character: present in the text, absent from the layout. */
    private fun isRubyHidden(pos: Int): Boolean {
        val sp = rubySpanCovering(pos) ?: return false
        return (pos >= sp.spanStart && pos < sp.baseStart) ||
            (pos >= sp.baseEnd && pos <= sp.rubyEnd)
    }

    private fun nextVisibleRuby(i: Int): Int {
        var j = i
        while (j < editable.length && isRubyHidden(j)) j++
        return j
    }

    /** Incremental span maintenance after an edit (called from
     *  the localised re-layout, which has already verified the
     *  edit record). Spans away from the edit are kept or
     *  shifted; a window around the edit is rescanned. A span
     *  touching the window's edge is not trusted (its base may
     *  reach past the window) unless the edit itself crosses
     *  it; a full parse on the next setText heals any loss. */
    private fun updateRubySpans(from: Int, removed: Int, insertedLen: Int) {
        if (rubySpans.isEmpty() && insertedLen == 0) return
        val delta = insertedLen - removed
        val zoneStart = from - 128
        val zoneEnd = from + removed + 128
        val byStart = HashMap<Int, RubySpan>()
        for (sp in rubySpans) {
            when {
                sp.rubyEnd < zoneStart -> byStart[sp.spanStart] = sp
                sp.spanStart > zoneEnd -> {
                    val sh = sp.shifted(delta)
                    byStart[sh.spanStart] = sh
                }
                else -> Unit // dropped; rescanned below
            }
        }
        val winStart = maxOf(0, from - 256)
        val winEnd = minOf(editable.length, from + insertedLen + 256)
        if (winEnd > winStart) {
            val sub = editable.subSequence(winStart, winEnd).toString()
            for (sp in Ruby.parse(sub)) {
                val abs = sp.shifted(winStart)
                val touchesEdge = abs.spanStart <= winStart || abs.rubyEnd >= winEnd - 1
                val hitsEdit = abs.rubyEnd >= from && abs.spanStart <= from + insertedLen
                if (!touchesEdge || hitsEdit) byStart[abs.spanStart] = abs
            }
        }
        rubySpans = byStart.values.sortedBy { it.baseStart }
        rubyParsedLength = editable.length
    }

    /** Attach each span to the laid-out columns holding its
     *  base, recording the row range and the base offset of
     *  each segment (a long base can span two columns; the
     *  ruby is distributed over the whole base). */
    private fun rebuildColumnRuby() {
        if (rubySpans.isEmpty()) {
            columnRuby = List(columns.size) { emptyList() }
            return
        }
        val out = ArrayList<MutableList<RubyDraw>>(columns.size)
        repeat(columns.size) { out.add(mutableListOf()) }
        var ci = 0
        for (span in rubySpans) {
            while (ci < columns.size &&
                (columns[ci].isEmpty() || columns[ci].last() < span.baseStart)
            ) ci++
            var baseBefore = 0
            var remaining = span.baseEnd - span.baseStart
            var cj = ci
            while (cj < columns.size && remaining > 0) {
                val col = columns[cj]
                if (col.isEmpty()) { cj++; continue }
                if (col.first() > span.baseEnd - 1) break
                val units = columnUnits.getOrElse(cj) { mutableListOf() }
                var firstRow = -1
                var lastRow = -1
                var cnt = 0
                for ((row, unit) in units.withIndex()) {
                    val hits = unit.count { it in span.baseStart until span.baseEnd }
                    if (hits > 0) {
                        if (firstRow < 0) firstRow = row
                        lastRow = row
                        cnt += hits
                    }
                }
                if (cnt > 0) {
                    out[cj].add(
                        RubyDraw(span, firstRow, lastRow, baseBefore, cnt,
                            span.baseEnd - span.baseStart)
                    )
                    baseBefore += cnt
                    remaining -= cnt
                }
                cj++
            }
        }
        columnRuby = out
    }
    /** First visible column (its right edge is at the view's right). */
    private var firstVisibleColumn = 0

    // ---- Item 195: finger scroll in edit mode ----
    // Character-by-character caret movement belongs to
    // the software keyboard (YNGMT's decision); the
    // finger moves columns. A drag scrolls with the
    // text following the finger 1:1; a fast release
    // flings with the platform's own physics
    // (OverScroller), so the travel distance is the
    // release speed's, as in a browser. Selection is
    // the long press's job, with a longer wait than
    // the platform's 500 ms (800 ms), and moving past
    // the touch slop first cancels selection for that
    // touch — the scroll/selection race exactly as
    // Android and iOS run it (2026-12-01 survey of
    // other products). On e-paper the app cannot drive
    // the panel waveform, so it borrows KOReader's
    // on-release model: drag redraws are throttled and
    // a fling is rendered as a few large steps to the
    // distance the spline computed, then one aligned
    // redraw when stopped.
    /** Sub-column displacement (px) from a finger
     *  scroll: positive pulls the paper rightward
     *  (forward, the settled direction). Kept folded
     *  into ±one column pitch by applyVirtualScroll. */
    private var scrollShiftPx = 0f
    private val scrollHandler = Handler(Looper.getMainLooper())
    private var flingScroller: OverScroller? = null
    private var velTracker: VelocityTracker? = null
    private var touchScrolling = false
    private var touchLastX = 0f
    private var scrollGestureStartPx = 0f
    private var lastScrollInvalidateMs = 0L
    private var longPressTimer: Runnable? = null
    private var einkStepRunnable: Runnable? = null
    private var lastTapUpMs = 0L
    private var lastTapX = 0f
    private var lastTapY = 0f
    private var doubleTapConsumed = false

    /** Scroll position in px from the document start:
     *  whole columns plus the sub-column shift. */
    private fun virtualScrollPx(): Float =
        firstVisibleColumn * columnPitch + scrollShiftPx

    private fun maxVirtualScrollPx(): Float =
        maxOf(0, columns.size - visibleColumnCount()) * columnPitch

    /** Apply an absolute finger-scroll position. Near
     *  the typeset frontier the window is extended
     *  first, as pageForward does, so a long drag never
     *  stalls at the edge of what happens to be built. */
    private fun applyVirtualScroll(px: Float) {
        var v = px.coerceAtLeast(0f)
        while (!layoutComplete) {
            val targetCol = (v / columnPitch).toInt() + visibleColumnCount()
            if (targetCol < columns.size) break
            val before = columns.size
            extendLayout()
            if (columns.size == before) break
        }
        v = v.coerceAtMost(maxVirtualScrollPx())
        val col = (v / columnPitch).toInt()
        firstVisibleColumn = col
        scrollShiftPx = v - col * columnPitch
        invalidateForScroll()
    }

    private fun invalidateForScroll(force: Boolean = false) {
        if (!force && EInk.isEnabled(context)) {
            val now = android.os.SystemClock.uptimeMillis()
            if (now - lastScrollInvalidateMs < 120) return
            lastScrollInvalidateMs = now
        }
        invalidate()
    }

    /** End a scroll: rest column-aligned (crisp text,
     *  and every caret calculation assumes alignment
     *  at rest), one clean redraw, and the E-Ink
     *  partial counter hears about it when the scroll
     *  actually travelled. */
    private fun finishScroll() {
        val v = virtualScrollPx()
        val snapped = Math.round(v / columnPitch) * columnPitch
        applyVirtualScroll(snapped)
        invalidate()
        if (Math.abs(snapped - scrollGestureStartPx) >= columnPitch) {
            onPageTurned?.invoke()
        }
    }

    private fun stopScrollMotion() {
        flingScroller?.forceFinished(true)
        flingScroller = null
        einkStepRunnable?.let { scrollHandler.removeCallbacks(it) }
        einkStepRunnable = null
    }

    private fun startFling(velocityX: Float) {
        val start = virtualScrollPx()
        scrollGestureStartPx = start
        val maxV = maxVirtualScrollPx()
        if (maxV <= start && velocityX > 0) { finishScroll(); return }
        if (EInk.isEnabled(context)) {
            val sc = OverScroller(context)
            sc.fling(start.toInt(), 0, velocityX.toInt(), 0, 0, maxV.toInt(), 0, 0)
            val target = sc.finalX.toFloat()
            sc.forceFinished(true)
            // Honour the fling's distance, render it as
            // a few large steps instead of an animation.
            val steps = minOf(
                4, maxOf(1, (Math.abs(target - start) / (columnPitch * 2)).toInt())
            )
            var i = 0
            val step = object : Runnable {
                override fun run() {
                    i++
                    applyVirtualScroll(start + (target - start) * i / steps)
                    if (i < steps) {
                        scrollHandler.postDelayed(this, 130)
                    } else {
                        einkStepRunnable = null
                        finishScroll()
                    }
                }
            }
            einkStepRunnable = step
            scrollHandler.post(step)
        } else {
            val sc = OverScroller(context)
            flingScroller = sc
            sc.fling(start.toInt(), 0, velocityX.toInt(), 0, 0, maxV.toInt(), 0, 0)
            invalidate()
        }
    }

    override fun computeScroll() {
        val sc = flingScroller ?: return
        if (sc.computeScrollOffset()) {
            applyVirtualScroll(sc.currX.toFloat())
            invalidate()
        } else {
            flingScroller = null
            finishScroll()
        }
    }

    private fun armLongPress(idx: Int) {
        cancelLongPressTimer()
        val r = Runnable {
            longPressTimer = null
            if (touchScrolling || doubleTapConsumed || draggingHandle >= 0) return@Runnable
            // The standard editor pattern, at YNGMT's
            // longer wait: select the run under the
            // finger, then offer the menu.
            longPressHandled = true
            selectRunAt(idx)
            onSelectionChanged?.invoke()
            showEditMenu()
        }
        longPressTimer = r
        scrollHandler.postDelayed(r, 800L)
    }

    private fun cancelLongPressTimer() {
        longPressTimer?.let { scrollHandler.removeCallbacks(it) }
        longPressTimer = null
    }

    private val noStart = "、。，．！？：；）」』】〉》ー…‥っゃゅょぁぃぅぇぉゎッャュョァィゥェォヵヶ・〜"
    private val noEnd = "（「『【〈《"
    // Glyphs drawn rotated 90 degrees clockwise in vertical
    // writing (JLREQ's rotated class): brackets, quotes, the
    // long-vowel mark, ellipses, colon/semicolon, dashes, and
    // arrows and math/comparison symbols, whose direction must
    // follow the reading flow (a right arrow reads as a down
    // arrow). Rotation happens only here, at draw time: the
    // stored text and the layout never change.
    private val rotateChars = "（）「」『』【】〈〉《》〔〕｛｝［］‘’“”ー…‥：；―—–‐－〜" +
        "←↑→↓↔↕↖↗↘↙⇐⇑⇒⇓⇔⇕⟵⟶⟷" +
        "＝≠≒＜＞≦≧／＼"

    init {
        isFocusable = true
        isFocusableInTouchMode = true
        paint.textSize = textSizePx
    }

    /**
     * Every IME entry point runs inside this guard: an unexpected error in
     * our IME handling is recorded and swallowed, never allowed to stop
     * the app. Frequent crashes made debugging impossible; this build's
     * first job is that the editor cannot die from an IME call.
     */
    fun <T> imeGuard(name: String, fallback: T, block: () -> T): T {
        return try {
            block()
        } catch (t: Throwable) {
            try {
                logIme("error in $name: ${t.javaClass.simpleName}")
                recordCrash(context, t)
            } catch (e: Exception) {
                // Recording must never break typing either.
            }
            fallback
        }
    }

    // Caret blinking: the horizontal editor blinks natively, but this
    // custom view drew a static caret. Blink at the usual rhythm while
    // focused; every edit restarts the cycle from the visible phase so
    // the caret never seems to lag behind typing.
    private var caretBlinkOn = true
    private val blinkHandler = Handler(Looper.getMainLooper())
    private val blinkRunnable = object : Runnable {
        override fun run() {
            caretBlinkOn = !caretBlinkOn
            invalidate()
            blinkHandler.postDelayed(this, 530)
        }
    }

    private fun startBlink() {
        blinkHandler.removeCallbacks(blinkRunnable)
        caretBlinkOn = true
        if (isFocused) blinkHandler.postDelayed(blinkRunnable, 530)
    }

    private fun stopBlink() {
        blinkHandler.removeCallbacks(blinkRunnable)
        caretBlinkOn = true
    }

    override fun onFocusChanged(gainFocus: Boolean, direction: Int, previouslyFocusedRect: Rect?) {
        super.onFocusChanged(gainFocus, direction, previouslyFocusedRect)
        if (gainFocus) startBlink() else stopBlink()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (isFocused) startBlink()
    }

    override fun onDetachedFromWindow() {
        stopBlink()
        super.onDetachedFromWindow()
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        if (visibility == VISIBLE && isFocused) startBlink() else stopBlink()
    }

    /** Called by the input connection after every edit.
     *  [textChanged] is false for composing-display-only updates
     *  (finishComposingText, setComposingRegion): the text did not
     *  change, so neither the layout nor the character count is
     *  touched. */
    fun notifyChanged(textChanged: Boolean = true) {
        if (Selection.getSelectionStart(editable) == Selection.getSelectionEnd(editable)) {
            selectionAnchor = getCaret()
        }
        // Localised re-typesetting when the edit's location is
        // known and consistent; a full rebuild otherwise (spec
        // item 28: at the 1M-character target, a full rebuild per
        // keystroke — including every keystroke of an IME
        // conversion — is the difference between writing and
        // waiting). A change that arrived without a noteEdit (a
        // whole-document operation from the activity) also
        // invalidates the delta character count.
        if (textChanged) {
            if (editFrom < 0) docCountValid = false
            if (!relayoutIncremental()) relayout()
            editFrom = -1
            // An edit applied programmatically (undo/redo) can sit
            // past the windowed frontier; cover the caret so it is
            // never left off-layout.
            if (!layoutComplete) ensureLayoutThrough(getCaret())
        }
        pushCursorAnchorInfo()
        if (textChanged) {
            ensureCaretVisible()
            onTextChanged?.invoke()
        }
        startBlink()
        invalidate()
    }

    fun setText(text: String, caret: Int) {
        lastDelta = null
        editable.replace(0, editable.length, text)
        rubySpans = Ruby.parse(editable)
        rubyParsedLength = editable.length
        docCharCount = Counts.count(text)
        docCountValid = true
        val c = caret.coerceIn(0, editable.length)
        Selection.setSelection(editable, c)
        selectionAnchor = c
        firstVisibleColumn = 0
        // Layout first (windowed: only the head is typeset), then
        // bring the restored caret into view — ensureVisible
        // extends the layout up to it when it sits deep inside a
        // huge document.
        relayout()
        ensureCaretVisible()
        // When the text is set before the view has a size —
        // every open funnels through here during onCreate —
        // relayout() is a no-op and ensureCaretVisible has no
        // columns to work with, so the caret was restored but
        // the view stayed on the first column: the manuscript
        // "opened at the first line" every time (item 161).
        // Remember the debt and pay it when the size arrives.
        caretRestorePending = height == 0
        invalidate()
    }

    /** A caret restore setText() could not show yet
     *  because the view had no size (item 161). */
    private var caretRestorePending = false

    // ---- Cursor anchor reporting (IME candidate-window tracking) --

    private var cursorUpdateMode = 0

    /** The (column, row) cell of a caret position, following the
     *  same rules as the caret drawing: inside a unit, or one past
     *  the last row when the caret ends a column. */
    private fun caretCellOf(caret: Int): Pair<Int, Int>? {
        if (isRubyHidden(caret)) {
            // A caret inside the notation or the ruby has no
            // cell of its own: show it just past the base.
            val span = rubySpanCovering(caret)
            if (span != null) {
                val lastBase = span.baseEnd - 1
                for (ci in columns.indices) {
                    if (ci >= columnUnits.size) continue
                    val row = columnUnits[ci].indexOfFirst { it.contains(lastBase) }
                    if (row >= 0) return ci to row + 1
                }
            }
        }
        for (ci in columns.indices) {
            if (ci >= columnUnits.size) continue
            val units = columnUnits[ci]
            val row = units.indexOfFirst { it.contains(caret) }
            if (row >= 0) return ci to row
            val colStartPos = columnStarts.getOrElse(ci) { 0 }
            if (caret == colStartPos + columns[ci].size &&
                (caret == editable.length ||
                    (caret < editable.length && editable[caret] == '\n'))) {
                return ci to units.size
            }
        }
        return null
    }

    /** Report the caret's on-screen position to the IME so its
     *  candidate window follows the caret, as it does for the
     *  horizontal EditText. Only while the IME asks for updates. */
    fun pushCursorAnchorInfo() {
        if (cursorUpdateMode == 0) return
        try {
            val (ci, row) = caretCellOf(getCaret()) ?: return
            val right = columnRightX(ci)
            val top = padTop + row * charAdvance
            val builder = android.view.inputmethod.CursorAnchorInfo.Builder()
            val (ss, se) = viewSelRange()
            builder.setSelectionRange(ss, se)
            composingRange()?.let { r ->
                builder.setComposingText(r.first, editable.subSequence(r.first, r.last + 1))
            }
            builder.setInsertionMarkerLocation(
                right - textSizePx / 2f, top, top + charAdvance * 0.82f, top + charAdvance,
                android.view.inputmethod.CursorAnchorInfo.FLAG_HAS_VISIBLE_REGION)
            val imm = context.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
            imm.updateCursorAnchorInfo(this, builder.build())
        } catch (e: Exception) {
            // Anchor info is a courtesy to the IME; never break typing.
        }
    }

    fun getCaret(): Int = Selection.getSelectionStart(editable).coerceAtLeast(0)

    /** Marker span class for the composing region we manage ourselves. */
    private class ComposingMark

    /** True while an IME composition session is open (setComposingText
     *  seen, finishComposingText not yet). Bracket auto-completion
     *  must not fire inside a session: an IME that feeds conversion
     *  candidates one character at a time would otherwise trigger
     *  the assist on the session's first character, before any
     *  composing span exists to check. The horizontal editor's guard
     *  is "a composing span exists"; this is the equivalent here. */
    private var imeSessionOpen = false

    private fun myComposingRange(): IntRange? {
        if (editable.length == 0) return null
        val spans = editable.getSpans(0, editable.length, ComposingMark::class.java)
        if (spans.isEmpty()) return null
        val st = editable.getSpanStart(spans[0])
        val en = editable.getSpanEnd(spans[0])
        return if (st >= 0 && en > st) st until en else null
    }

    private fun setMyComposing(start: Int, end: Int) {
        clearMyComposing()
        if (end > start && start >= 0 && end <= editable.length) {
            editable.setSpan(ComposingMark(), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
    }

    private fun clearMyComposing() {
        if (editable.length == 0) return
        for (span in editable.getSpans(0, editable.length, ComposingMark::class.java)) {
            editable.removeSpan(span)
        }
    }

    /** Remove SPAN_COMPOSING spans without deleting their text. */
    fun clearComposingSpansKeepingText() {
        clearMyComposing()
        if (editable.length == 0) return
        for (span in editable.getSpans(0, editable.length, Any::class.java)) {
            if (editable.getSpanFlags(span) and Spanned.SPAN_COMPOSING != 0) {
                editable.removeSpan(span)
            }
        }
    }

    /** Insert a newline at the caret, replacing any selection. The
     *  new line inherits the current line's indent (spaces, tabs and
     *  outline hyphens), as in other Japanese editors' auto-indent;
     *  pressing Enter on a line that is only indent starts fresh. */
    fun insertNewlineAtCaret() {
        val start = Selection.getSelectionStart(editable).coerceAtLeast(0)
        val end = Selection.getSelectionEnd(editable).coerceAtLeast(0)
        val s = minOf(start, end); val e = maxOf(start, end)
        var lineStart = s
        while (lineStart > 0 && editable[lineStart - 1] != '\n') lineStart--
        val indent = StringBuilder()
        var j = lineStart
        while (j < s && (editable[j] == ' ' || editable[j] == '　' ||
                editable[j] == '\t' || editable[j] == '-')) {
            indent.append(editable[j]); j++
        }
        val ins = if (j == s && indent.isNotEmpty()) "\n" else "\n" + indent.toString()
        noteEdit(s, e - s, ins.length, ins)
        editable.replace(s, e, ins)
        Selection.setSelection(editable, s + ins.length)
        selectionAnchor = s + ins.length
    }

    /** Delete the selection, or the code point before the caret. */
    fun deleteBeforeCaret() {
        val start = Selection.getSelectionStart(editable).coerceAtLeast(0)
        val end = Selection.getSelectionEnd(editable).coerceAtLeast(0)
        if (start != end) {
            noteEdit(minOf(start, end), maxOf(start, end) - minOf(start, end), 0, "")
            editable.delete(minOf(start, end), maxOf(start, end))
            Selection.setSelection(editable, minOf(start, end))
        } else if (start > 0) {
            val len = Character.charCount(Character.codePointBefore(editable, start))
            noteEdit(start - len, len, 0, "")
            editable.delete(start - len, start)
            Selection.setSelection(editable, start - len)
        }
    }

    /**
     * IME call log (v0.1.3 diagnostic): method names, lengths and cursor
     * ranges only — never the text itself. Kept in the vwe documents
     * folder as ime-log.txt, capped at roughly 200 lines, so a repeated
     * conversion bug can be diagnosed from what the keyboard actually sent.
     */
    private var imeLogFile: File? = null

    fun logIme(msg: String) {
        try {
            val f = imeLogFile ?: File(Storage.logsDir(context), "ime-log.txt").also { imeLogFile = it }
            if (f.length() > 64 * 1024) {
                val lines = f.readLines(Charsets.UTF_8)
                f.writeText(lines.takeLast(200).joinToString("\n") + "\n", Charsets.UTF_8)
            }
            val stamp = java.text.SimpleDateFormat(
                "yyyy-MM-dd HH:mm:ss", java.util.Locale.ROOT
            ).format(java.util.Date())
            f.appendText("$stamp $msg\n", Charsets.UTF_8)
        } catch (e: Exception) {
            // Logging must never break typing.
        }
    }

    /**
     * Length of the typesetting unit starting at i: 2 when a pair is
     * set as tate-chu-yoko (horizontal-in-vertical), else 1. Digit pairs
     * align to the digit run, so 2025 sets as (20)(25) and 123 as
     * (12)(3). Half-width ! and ? pair with each other (!!, !?, ?!, ??).
     */
    private fun unitLengthAt(i: Int): Int {
        if (i + 1 >= editable.length) return 1
        val ch = editable[i]
        val nx = editable[i + 1]
        if (ch in '0'..'9' && nx in '0'..'9') {
            var run = 0
            var j = i - 1
            while (j >= 0 && editable[j] in '0'..'9') { run++; j-- }
            return if (run % 2 == 0) 2 else 1
        }
        if ((ch == '!' || ch == '?') && (nx == '!' || nx == '?')) return 2
        return 1
    }

    private fun usableHeight(): Float = height - padTop - padBase

    private class LayoutResult(
        val cols: MutableList<MutableList<Int>>,
        val units: MutableList<MutableList<MutableList<Int>>>,
        val starts: MutableList<Int>
    )

    /** Typeset from [from] to the end of the text. When [resyncAt]
     *  is given, it is consulted at each clean column boundary past
     *  [from]: returning an old column index stops typesetting
     *  there, and the caller splices the old layout's tail in
     *  (localised re-typesetting, spec item 28). */
    /** Typeset starting at the column that starts at [from].
     *  Returns the built columns, the resync column index when
     *  [resyncAt] matched an old column (the caller then splices
     *  the old tail on), and the stop position when the [limit] on
     *  built columns stopped the run at a clean boundary (the
     *  windowed layout of spec item 28-4; a later call resuming at
     *  that position continues exactly where this one stopped). */
    private fun layoutFrom(
        from: Int,
        maxChars: Int,
        resyncAt: ((Int) -> Int?)?,
        limit: Int = Int.MAX_VALUE
    ): Triple<LayoutResult, Int?, Int?> {
        val cols = mutableListOf<MutableList<Int>>()
        val allUnits = mutableListOf<MutableList<MutableList<Int>>>()
        val starts = mutableListOf<Int>()
        var col = mutableListOf<Int>()
        var units = mutableListOf<MutableList<Int>>()
        var colStart = from
        var i = from
        val n = editable.length
        var resyncIndex: Int? = null
        var stoppedAt: Int? = null
        fun closeColumn() {
            cols.add(col); allUnits.add(units); starts.add(colStart)
            col = mutableListOf(); units = mutableListOf()
        }
        while (i < n) {
            if (isRubyHidden(i)) { i++; continue }
            if (i > from && col.isEmpty() && units.isEmpty()) {
                // A clean column boundary (never mid-column, and
                // never right after a noEnd unit was moved into a
                // fresh column — that column is not empty).
                if (resyncAt != null) {
                    resyncIndex = resyncAt(i)
                    if (resyncIndex != null) break
                }
                if (cols.size >= limit) {
                    stoppedAt = i
                    break
                }
            }
            val ch = editable[i]
            if (ch == '\n') {
                closeColumn()
                i++; colStart = nextVisibleRuby(i)
                continue
            }
            if (units.size >= maxChars) {
                if (unitLengthAt(i) == 1 && noStart.contains(ch)) {
                    // Hanging punctuation: keep in this column.
                    col.add(i); units.add(mutableListOf(i)); i++
                    closeColumn(); colStart = nextVisibleRuby(i)
                    continue
                }
                if (col.isNotEmpty() && noEnd.contains(editable[col.last()])) {
                    // Move the last unit into the next column. A noEnd
                    // char is always a single-char unit, so a pair is
                    // never split by this.
                    val moved = units.removeAt(units.lastIndex)
                    repeat(moved.size) { col.removeAt(col.lastIndex) }
                    closeColumn()
                    col = moved.toMutableList()
                    units = mutableListOf(moved)
                    colStart = moved.first()
                    continue
                }
                closeColumn(); colStart = nextVisibleRuby(i)
                continue
            }
            val ulen = unitLengthAt(i)
            val unit = (i until i + ulen).toMutableList()
            col.addAll(unit); units.add(unit)
            i += ulen
        }
        if (resyncIndex == null && stoppedAt == null) closeColumn()
        return Triple(LayoutResult(cols, allUnits, starts), resyncIndex, stoppedAt)
    }

    private fun clampFirstVisible() {
        // A resize (the keyboard opening or closing) rebuilds the columns
        // with a different count. A firstVisibleColumn left over from the
        // old layout can then point past the last column, and the draw
        // loop renders nothing at all — the manuscript "disappears" when
        // the keyboard is hidden and the view grows taller. Clamp it.
        val maxFirst = maxOf(0, columns.size - visibleColumnCount())
        if (firstVisibleColumn > maxFirst) firstVisibleColumn = maxFirst
        if (firstVisibleColumn < 0) firstVisibleColumn = 0
    }

    private fun relayout() {
        if (height == 0) return
        if (editable.length != rubyParsedLength) {
            rubySpans = Ruby.parse(editable)
            rubyParsedLength = editable.length
        }
        val maxChars = maxOf(1, (usableHeight() / charAdvance).toInt())
        val (res, _, stoppedAt) = layoutFrom(0, maxChars, null, windowColumnLimit())
        columns = res.cols
        columnUnits = res.units
        columnStarts = res.starts
        rebuildColumnRuby()
        layoutTextLength = editable.length
        layoutMaxChars = maxChars
        if (stoppedAt == null) {
            layoutComplete = true
            layoutFrontier = editable.length
        } else {
            layoutComplete = false
            layoutFrontier = stoppedAt
        }
        clampFirstVisible()
    }

    // ---- Windowed layout (spec item 28-4) -------------------------
    // After opening a huge document the columns cover only a prefix
    // of the text; the rest is typeset as the reader approaches it
    // (paging, jumps, search). The built prefix is always identical
    // to the head of a full typeset, and resuming at the frontier
    // continues seamlessly — both verified against a full typeset
    // over thousands of random documents and edits
    // (tests/layout_equiv.py, windowed cases).

    private var layoutComplete = true
    private var layoutFrontier = 0

    private fun windowColumnLimit(): Int = visibleColumnCount() * 4 + 8

    /** Typeset the next window of columns from the frontier. */
    private fun extendLayout() {
        if (layoutComplete || height == 0 || layoutMaxChars < 0) return
        val (res, _, stoppedAt) = layoutFrom(
            layoutFrontier, layoutMaxChars, null, windowColumnLimit()
        )
        columns.addAll(res.cols)
        columnUnits.addAll(res.units)
        columnStarts.addAll(res.starts)
        rebuildColumnRuby()
        if (stoppedAt == null) {
            layoutComplete = true
            layoutFrontier = editable.length
        } else {
            layoutFrontier = stoppedAt
        }
    }

    /** Make sure the layout covers [pos] (a caret, a search hit, a
     *  jump target) before anything tries to show it. */
    fun ensureLayoutThrough(pos: Int) {
        var guard = 0
        while (!layoutComplete && layoutFrontier <= pos && guard++ < 100000) {
            val before = layoutFrontier
            extendLayout()
            if (layoutFrontier == before) break // no progress (no height yet)
        }
    }

    // ---- Localised re-typesetting --------------------------------
    // The layout the current columns were built for, and the last
    // edit's location. An edit only forces the columns from its own
    // column onward to be re-typeset, until a fresh column start
    // coincides with an old one past the edited region — from
    // there the old layout is reused verbatim (shifted).

    private var layoutTextLength = -1
    private var layoutMaxChars = -1
    private var editFrom = -1
    private var editRemoved = 0
    private var editInserted = 0

    /** Record an edit for localised re-typesetting: [from] is where
     *  the change begins in the current text, [removed] its old
     *  length, [insertedLen] the length about to replace it, and
     *  [insertedText] that text (null when the caller adjusted the
     *  character count itself, for non-contiguous deletions).
     *  Called by the editing paths BEFORE the mutation and before
     *  notifyChanged; an unrecorded change simply falls back to a
     *  full rebuild (the recorded delta will not match). Also keeps
     *  the running character count exact (delta counting, spec
     *  item 28), so the status bar never rescans the document. */
    fun noteEdit(from: Int, removed: Int, insertedLen: Int, insertedText: CharSequence?) {
        lastDelta = if (insertedText != null && from >= 0 &&
            from + removed <= editable.length) {
            Triple(
                from,
                editable.subSequence(from, from + removed).toString(),
                insertedText.toString()
            )
        } else {
            null
        }
        editFrom = from
        editRemoved = removed
        editInserted = insertedLen
        if (docCountValid && insertedText != null) {
            docCharCount -= countNonNewline(editable, from, from + removed)
            docCharCount += countNonNewline(insertedText, 0, insertedText.length)
        }
    }

    /** Code points excluding CR/LF — the same rule as Counts. */
    private fun countNonNewline(s: CharSequence, from: Int, to: Int): Int {
        var n = 0
        var i = from
        val end = minOf(to, s.length)
        while (i < end) {
            val c = s[i]
            if (c != '\r' && c != '\n') n++
            i += Character.charCount(Character.codePointAt(s, i))
        }
        return n
    }

    // The document's character count, maintained by edit deltas.
    // Invalidated by any change that arrives without a noteEdit
    // (whole-document operations from the activity), in which case
    // the caller falls back to a full count once.
    private var docCharCount = 0
    private var docCountValid = false

    /** The exact character count when the delta counter is valid,
     *  or null when a full count is needed. */
    fun countedChars(): Int? = if (docCountValid) docCharCount else null

    private fun relayoutIncremental(): Boolean {
        if (height == 0) return false
        val maxChars = maxOf(1, (usableHeight() / charAdvance).toInt())
        if (maxChars != layoutMaxChars) return false
        val from = editFrom
        if (from < 0) return false
        val oldCols = columns
        val oldUnits = columnUnits
        val oldStarts = columnStarts
        if (oldStarts.isEmpty()) return false
        val delta = editable.length - layoutTextLength
        if (delta != editInserted - editRemoved) return false
        updateRubySpans(from, editRemoved, editInserted)
        var restartIdx = oldStarts.indexOfLast { it <= from }
        if (restartIdx < 0) restartIdx = 0
        // One column further back: a column's closing decision reads
        // one character past its end (hanging punctuation), so the
        // column BEFORE the one holding the edit can also change
        // when the edited character is its hanging candidate.
        // (Verified against a full typeset over ~9,800 random edits:
        // tests/layout_equiv.py.)
        if (restartIdx > 0) restartIdx--
        val restartStart = oldStarts[restartIdx]
        val oldStartSet = HashMap<Int, Int>()
        for (idx in oldStarts.indices) oldStartSet[oldStarts[idx]] = idx
        val editOldEnd = from + editRemoved
        val n = editable.length
        val resyncAt: (Int) -> Int? = { pos ->
            val oldPos = pos - delta
            when {
                oldPos < editOldEnd -> null
                // A digit or !? run crossing the boundary would make
                // the old tail's tate-chu-yoko pairing stale (its
                // parity counts the run before the boundary, which
                // the edit may have changed). Keep typesetting until
                // the run has ended.
                pos > 0 && pos < n && runCrosses(editable[pos - 1], editable[pos]) -> null
                else -> oldStartSet[oldPos]
            }
        }
        val oldComplete = layoutComplete
        val oldFrontier = layoutFrontier
        // The segment gets a column budget around the old built
        // count, so an edit on a windowed (partial) layout stays
        // windowed instead of typesetting the whole document.
        val (seg, resyncIdx, stoppedAt) = layoutFrom(
            restartStart, maxChars, resyncAt, oldStarts.size + 4
        )
        val newCols = mutableListOf<MutableList<Int>>()
        val newUnits = mutableListOf<MutableList<MutableList<Int>>>()
        val newStarts = mutableListOf<Int>()
        for (k in 0 until restartIdx) {
            newCols.add(oldCols[k]); newUnits.add(oldUnits[k]); newStarts.add(oldStarts[k])
        }
        newCols.addAll(seg.cols); newUnits.addAll(seg.units); newStarts.addAll(seg.starts)
        if (resyncIdx != null) {
            for (k in resyncIdx until oldCols.size) {
                newCols.add(oldCols[k].map { it + delta }.toMutableList())
                newUnits.add(oldUnits[k].map { u -> u.map { it + delta }.toMutableList() }.toMutableList())
                newStarts.add(oldStarts[k] + delta)
            }
        }
        columns = newCols
        columnUnits = newUnits
        columnStarts = newStarts
        rebuildColumnRuby()
        layoutTextLength = editable.length
        when {
            resyncIdx != null -> {
                layoutComplete = oldComplete
                layoutFrontier = if (oldComplete) editable.length else oldFrontier + delta
            }
            stoppedAt != null -> {
                layoutComplete = false
                layoutFrontier = stoppedAt
            }
            else -> {
                layoutComplete = true
                layoutFrontier = editable.length
            }
        }
        clampFirstVisible()
        return true
    }

    /** True when a tate-chu-yoko run (digits, or !/? pairs) crosses
     *  the boundary between two characters. */
    private fun runCrosses(a: Char, b: Char): Boolean =
        (a in '0'..'9' && b in '0'..'9') ||
            ((a == '!' || a == '?') && (b == '!' || b == '?'))

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        // The typesetting is height-bound: a resize —
        // the software keyboard opening or closing
        // (the activity is adjustResize), a fold —
        // re-wraps every column, and a bare
        // firstVisibleColumn carried into the new
        // wrapping points at different text: the
        // screen "shifted" by the change in display
        // area (item 162; YNGMT's own hypothesis,
        // confirmed in the code). Anchor by character,
        // not by column index: remember the first
        // visible column's first character and, after
        // the re-wrap, return to the column that now
        // holds it. The caret is pulled back in only
        // when it was on screen before the resize and
        // the re-wrap pushed it out.
        val anchorChar = columnStarts.getOrNull(firstVisibleColumn)
        val caret = getCaret()
        val caretColBefore = columns.indexOfFirst { it.contains(caret) }
        val caretWasVisible = caretColBefore >= firstVisibleColumn &&
            caretColBefore < firstVisibleColumn + visibleColumnCount()
        relayout()
        if (caretRestorePending && h > 0) {
            caretRestorePending = false
            ensureCaretVisible()
            return
        }
        if (anchorChar != null && columns.isNotEmpty()) {
            ensureLayoutThrough(anchorChar)
            var idx = columns.indexOfFirst { it.contains(anchorChar) }
            if (idx < 0) {
                idx = columns.indexOfLast { col -> col.any { it < anchorChar } }
            }
            if (idx >= 0) firstVisibleColumn = idx
            scrollShiftPx = 0f
            clampFirstVisible()
            if (caretWasVisible) ensureVisible(caret)
            invalidate()
        }
    }

    private fun columnRightX(colIndex: Int): Float {
        val rel = colIndex - firstVisibleColumn
        // Item 195: the finger-scroll shift displaces every
        // column together; all drawing (text, caret,
        // selection, band, grid) derives its x from here,
        // so the whole page follows the finger as one.
        return width - padRight - rel * columnPitch + scrollShiftPx
    }

    private fun visibleColumnCount(): Int =
        maxOf(1, ((width - padLeft - padRight) / columnPitch).toInt() + 1)

    /** The fixed end of the current selection. Every collapse of the
     *  selection (tap, plain arrow, edit) re-anchors here; extending a
     *  selection always grows from this point. Without an explicit
     *  anchor, repeated Shift+arrows collapsed back to one character. */
    private var selectionAnchor = 0

    /** The end of the selection that moves: the end that is not the anchor. */
    private fun activeEnd(): Int {
        val st = Selection.getSelectionStart(editable).coerceAtLeast(0)
        val en = Selection.getSelectionEnd(editable).coerceAtLeast(0)
        return if (st == en) st else if (st == selectionAnchor) en else st
    }

    private fun viewSelRange(): Pair<Int, Int> {
        val st = Selection.getSelectionStart(editable).coerceAtLeast(0)
        val en = Selection.getSelectionEnd(editable).coerceAtLeast(0)
        return minOf(st, en) to maxOf(st, en)
    }

    fun ensureCaretVisible() = ensureVisible(getCaret())

    fun ensureVisible(pos: Int) {
        // On a windowed layout, typeset up to the target first —
        // a jump or a search hit can sit far past the frontier.
        ensureLayoutThrough(pos)
        if (columns.isEmpty()) return
        // A programmatic jump re-aligns to whole columns:
        // the finger-scroll shift belongs to the gesture
        // that made it (item 195).
        scrollShiftPx = 0f
        val caret = pos
        var colIdx = columns.indexOfFirst { it.contains(caret) }
        if (colIdx < 0) {
            // Caret at end of text or on a newline: attach to the last column that has chars before it.
            colIdx = columns.indexOfLast { col -> col.any { it < caret } }
            if (colIdx < 0) colIdx = 0
        }
        if (colIdx < firstVisibleColumn) firstVisibleColumn = colIdx
        val vis = visibleColumnCount()
        if (colIdx >= firstVisibleColumn + vis) firstVisibleColumn = colIdx - vis + 1
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        canvas.drawColor(Color.WHITE)
        if (columns.isEmpty()) relayout()
        val caret = getCaret()
        val selEnd = Selection.getSelectionEnd(editable).coerceAtLeast(0)
        val selLo = minOf(caret, selEnd)
        val selHi = maxOf(caret, selEnd)
        val composing = composingRange()
        val maxFirstDraw = maxOf(0, columns.size - visibleColumnCount())
        if (firstVisibleColumn > maxFirstDraw) firstVisibleColumn = maxFirstDraw
        // Item 195: mid-drag the page sits between columns,
        // so one extra column peeks in on the side the
        // finger is pulling from; draw it too.
        val drawFrom = if (scrollShiftPx < 0f) maxOf(0, firstVisibleColumn - 1) else firstVisibleColumn
        val lastCol = minOf(
            columns.size,
            firstVisibleColumn + visibleColumnCount() + if (scrollShiftPx > 0f) 1 else 0
        )
        if (scenarioBand) {
            // The scenario band (item 165): labels over
            // the visible columns, in the strip above
            // the text, with a rule under the strip.
            bandPaint.typeface = paint.typeface
            bandPaint.textSize = textSizePx * 0.78f
            bandPaint.isFakeBoldText = paint.isFakeBoldText
            val step = textSizePx * 0.78f * 1.12f
            canvas.drawLine(
                padLeft, padTop - 3f,
                (width - padRight).toFloat(), padTop - 3f,
                gridPaint
            )
            val gov = governingBandColumn(
                drawFrom, lastCol, caret
            )
            if (gov != null) {
                canvas.drawRect(
                    columnRightX(gov) - textSizePx, padBase,
                    columnRightX(gov), padTop - 4f,
                    bandHiPaint
                )
            }
            for (ci in drawFrom until lastCol) {
                val label = bandLabelFor(ci) ?: continue
                val cx = columnRightX(ci) - textSizePx / 2f
                var y = padBase + step * 0.82f
                var i = 0
                while (i < label.length) {
                    val cp = label.codePointAt(i)
                    val g = String(Character.toChars(cp))
                    canvas.drawText(
                        g, cx - bandPaint.measureText(g) / 2f, y,
                        bandPaint
                    )
                    y += step
                    i += Character.charCount(cp)
                }
            }
        }
        if (showColumnNumbers) {
            numPaint.textSize = textSizePx * 0.5f
            numPaint.typeface = paint.typeface
            for (ci in drawFrom until lastCol) {
                val num = (ci + 1).toString()
                val cx = columnRightX(ci) - textSizePx / 2f
                canvas.drawText(
                    num, cx - numPaint.measureText(num) / 2f,
                    padBase * 0.74f, numPaint
                )
            }
        }
        if (showGrid) {
            // Manuscript paper is a full sheet of cells
            // (item 173): the grid covers every visible
            // column slot and the full height, whether or
            // not any text stands there — an empty line
            // (an empty column) and the blank area past
            // the end of the text are cells too.
            val rowsMax = maxOf(1, (usableHeight() / charAdvance).toInt())
            val bottom = padTop + rowsMax * charAdvance
            val lastGridCol = firstVisibleColumn + visibleColumnCount() +
                if (scrollShiftPx > 0f) 1 else 0
            for (ci in drawFrom until lastGridCol) {
                val rightX = columnRightX(ci)
                val leftX = rightX - textSizePx
                canvas.drawLine(rightX, padTop.toFloat(), rightX, bottom, gridPaint)
                canvas.drawLine(leftX, padTop.toFloat(), leftX, bottom, gridPaint)
                for (r in 0..rowsMax) {
                    val y = padTop + r * charAdvance
                    canvas.drawLine(leftX, y, rightX, y, gridPaint)
                }
            }
        }
        for (ci in drawFrom until lastCol) {
            val col = columns[ci]
            val colUnits = columnUnits.getOrElse(ci) { col.map { mutableListOf(it) }.toMutableList() }
            val rightX = columnRightX(ci)
            val cellLeft = rightX - textSizePx
            for ((row, unit) in colUnits.withIndex()) {
                val y = padTop + row * charAdvance
                if (unit.size == 2) {
                    for ((k, charIdx) in unit.withIndex()) {
                        if (charIdx in selLo until selHi) {
                            val hx = if (k == 0) cellLeft else cellLeft + textSizePx / 2f
                            canvas.drawRect(hx, y, hx + textSizePx / 2f, y + charAdvance, selPaint)
                        }
                    }
                    drawPair(canvas, editable[unit[0]], editable[unit[1]], cellLeft, y)
                    if (composing != null && unit.any { it in composing }) {
                        canvas.drawLine(rightX + 6f, y, rightX + 6f, y + charAdvance, composePaint)
                    }
                } else {
                    val charIdx = unit[0]
                    val ch = editable[charIdx]
                    if (charIdx in selLo until selHi) {
                        canvas.drawRect(cellLeft, y, rightX, y + charAdvance, selPaint)
                    }
                    drawChar(canvas, ch, cellLeft, y)
                    if (composing != null && charIdx in composing) {
                        canvas.drawLine(rightX + 6f, y, rightX + 6f, y + charAdvance, composePaint)
                    }
                }
            }
            // Caret in this column? Either inside one of its rows, or
            // just past its last character when a newline (or the end of
            // the text) follows — the latter is where the caret sits
            // right after an Enter, including in a trailing empty column.
            val colStartPos = columnStarts.getOrElse(ci) { 0 }
            val caretRow = when {
                colUnits.any { it.contains(caret) } -> colUnits.indexOfFirst { it.contains(caret) }
                isRubyHidden(caret) -> {
                    // No cell of its own: just past the base.
                    val sp = rubySpanCovering(caret)
                    if (sp != null && colUnits.any { it.contains(sp.baseEnd - 1) }) {
                        colUnits.indexOfFirst { it.contains(sp.baseEnd - 1) } + 1
                    } else -1
                }
                caret == colStartPos + col.size &&
                    (caret == editable.length ||
                        (caret < editable.length && editable[caret] == '\n')) -> colUnits.size
                else -> -1
            }
            if (caretRow >= 0 && selEnd == caret && caretBlinkOn && !readingMode) {
                val y = padTop + caretRow * charAdvance
                // Inside a tate-chu-yoko pair, the caret bar covers
                // only the half it precedes, so the position between
                // the two glyphs is distinguishable from the start.
                var caretLeft = cellLeft
                var caretRight = rightX
                if (caretRow < colUnits.size) {
                    val unit = colUnits[caretRow]
                    if (unit.size == 2) {
                        if (caret == unit[1]) caretLeft = cellLeft + textSizePx / 2f
                        else if (caret == unit[0]) caretRight = cellLeft + textSizePx / 2f
                    }
                }
                canvas.drawRect(caretLeft, y - 6f, caretRight, y - 1f, caretPaint)
            }
            // Ruby lane: this column's ruby segments, in the
            // gap on the column's right, distributed over the
            // base segment they belong to.
            val draws = columnRuby.getOrElse(ci) { emptyList() }
            for (d in draws) {
                val sp = d.span
                if (sp.baseEnd >= editable.length || sp.rubyEnd >= editable.length) continue
                val laneCentre = rightX + (columnPitch - textSizePx) / 2f
                if (sp.kind == RubySpan.KIND_BOUTEN) {
                    // Dots beside each base row of the segment.
                    if (sp.spanStart < 0) continue
                    if (editable[sp.spanStart] != '《' ||
                        editable[sp.baseStart - 1] != '《' ||
                        editable[sp.baseEnd] != '》' ||
                        editable[sp.rubyEnd] != '》'
                    ) continue
                    for (row in d.firstRow..d.lastRow) {
                        val cy = padTop + row * charAdvance + charAdvance / 2f
                        canvas.drawCircle(
                            laneCentre, cy, textSizePx * 0.085f, dotPaint
                        )
                    }
                    continue
                }
                if (editable[sp.baseEnd] != '《' || editable[sp.rubyEnd] != '》') continue
                val rTotal = sp.rubyEnd - sp.rubyStart
                if (rTotal <= 0 || d.baseTotal <= 0) continue
                val r0 = d.baseBefore * rTotal / d.baseTotal
                var r1 = (d.baseBefore + d.baseInSeg) * rTotal / d.baseTotal
                if (r1 <= r0) r1 = minOf(rTotal, r0 + 1)
                if (r0 >= rTotal) continue
                val segRows = (d.lastRow - d.firstRow + 1).toFloat()
                val cnt = r1 - r0
                for (j in 0 until cnt) {
                    val rch = editable[sp.rubyStart + r0 + j].toString()
                    val centreRow = d.firstRow + (j + 0.5f) * segRows / cnt
                    val baseline = padTop + centreRow * charAdvance +
                        rubyPaint.textSize * 0.35f
                    val w = rubyPaint.measureText(rch)
                    canvas.drawText(rch, laneCentre - w / 2f, baseline, rubyPaint)
                }
            }
        }
        drawSelectionHandles(canvas, selLo, selHi)
    }

    private val handlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.BLACK }
    private val handleRingPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        style = Paint.Style.STROKE
        strokeWidth = 3f
    }

    /** The cell rect (left, top, right, bottom) of a character, or
     *  null when its column is off-screen. */
    private fun cellRectOfChar(charIdx: Int): FloatArray? {
        val ci = columns.indexOfFirst { it.contains(charIdx) }
        if (ci < 0) return null
        if (ci < firstVisibleColumn || ci >= firstVisibleColumn + visibleColumnCount()) return null
        val units = columnUnits.getOrElse(ci) { return null }
        val row = units.indexOfFirst { it.contains(charIdx) }
        if (row < 0) return null
        val right = columnRightX(ci)
        val top = padTop + row * charAdvance
        return floatArrayOf(right - textSizePx, top, right, top + charAdvance)
    }

    /** Anchor point of the selection-start handle: the top centre
     *  of the first selected character's cell. */
    private fun selStartAnchor(selLo: Int): FloatArray? {
        val r = cellRectOfChar(selLo) ?: return null
        return floatArrayOf((r[0] + r[2]) / 2f, r[1])
    }

    /** Anchor point of the selection-end handle: the bottom centre
     *  of the last selected character's cell. */
    private fun selEndAnchor(selHi: Int): FloatArray? {
        if (selHi <= 0) return null
        val r = cellRectOfChar(selHi - 1) ?: return null
        return floatArrayOf((r[0] + r[2]) / 2f, r[3])
    }

    /** Selection handles: draggable knobs at both ends of the
     *  selection, the standard editor's way to adjust an end
     *  precisely. Drawn only for a live selection on screen. */
    private fun drawSelectionHandles(canvas: Canvas, selLo: Int, selHi: Int) {
        if (readingMode || selLo >= selHi) return
        val radius = 10f * resources.displayMetrics.density
        for (anchor in listOf(selStartAnchor(selLo), selEndAnchor(selHi))) {
            if (anchor == null) continue
            canvas.drawCircle(anchor[0], anchor[1], radius, handlePaint)
            canvas.drawCircle(anchor[0], anchor[1], radius, handleRingPaint)
        }
    }

    /** A tate-chu-yoko pair: two half-width glyphs side by side in
     *  one cell, each centred in its half. */
    private fun drawPair(canvas: Canvas, c1: Char, c2: Char, cellLeft: Float, y: Float) {
        val s1 = c1.toString()
        val s2 = c2.toString()
        val p1 = paintFor(s1)
        val p2 = paintFor(s2)
        val w1 = p1.measureText(s1)
        val w2 = p2.measureText(s2)
        canvas.drawText(s1, cellLeft + textSizePx * 0.25f - w1 / 2f, y + textSizePx * 0.82f, p1)
        canvas.drawText(s2, cellLeft + textSizePx * 0.75f - w2 / 2f, y + textSizePx * 0.82f, p2)
    }

    private fun composingRange(): IntRange? {
        myComposingRange()?.let { return it }
        if (editable.length == 0) return null
        val spans = editable.getSpans(0, editable.length, Any::class.java)
        // BaseInputConnection marks composing text with ComposingText spans;
        // find them via the span flags used by android.text.
        var start = -1; var end = -1
        for (span in spans) {
            val flags = editable.getSpanFlags(span)
            if (flags and android.text.Spanned.SPAN_COMPOSING != 0) {
                start = editable.getSpanStart(span); end = editable.getSpanEnd(span)
            }
        }
        return if (start >= 0 && end > start) start until end else null
    }

    private fun drawChar(canvas: Canvas, ch: Char, cellLeft: Float, y: Float) {
        val s = ch.toString()
        // Item 174: EVERY branch must draw with p, never
        // with paint — drawing with paint lets the device
        // fallback chain (gothic) render a glyph the chosen
        // font lacks, silently bypassing the item-169
        // bundled-Noto fallback paint.
        val p = paintFor(s)
        when {
            ch == '、' || ch == '。' -> {
                // Fully right-and-top aligned in the cell (YNGMT): the
                // glyph's measured ink box goes flush with the cell's
                // right edge and top. A fixed shift of the advance box
                // was tried first (0.48em, then more), but the ink sits
                // at the lower-left of the advance for these marks, so
                // only measuring the ink itself lands it exactly.
                val bounds = Rect()
                p.getTextBounds(s, 0, s.length, bounds)
                canvas.drawText(s, cellLeft + textSizePx - bounds.right, y - bounds.top, p)
            }
            SMALL_KANA.contains(ch) -> {
                // Small kana: centred in the cell along the
                // column, right-aligned across it, both by the
                // measured ink box (the 、/。 method above).
                // At the font's own placement the glyph rides
                // low in its cell and floats at the centre of
                // the column's width, off the line the full-size
                // characters make (YNGMT 2026-11-29).
                val bounds = Rect()
                p.getTextBounds(s, 0, s.length, bounds)
                val inkH = (bounds.bottom - bounds.top).toFloat()
                val baseY = y + (charAdvance - inkH) / 2f - bounds.top
                canvas.drawText(s, cellLeft + textSizePx - bounds.right, baseY, p)
            }
            isRotated(ch) -> {
                // Rotated glyphs follow the same em-box
                // rule as ordinary glyphs (item 164): in
                // the rotated frame the advance midpoint
                // sits on the cell centre and the em box
                // (ascent to descent) is centred along the
                // column. Item 160's ink centring here was
                // withdrawn with the rest of that rule.
                val adv = p.measureText(s)
                val fm = p.fontMetrics
                canvas.save()
                canvas.translate(cellLeft + textSizePx / 2f, y + charAdvance / 2f)
                canvas.rotate(90f)
                canvas.drawText(
                    s,
                    -adv / 2f,
                    -(fm.ascent + fm.descent) / 2f,
                    p
                )
                canvas.restore()
            }
            else -> {
                // Ordinary glyphs are centred across the
                // column by their ADVANCE — the em box —
                // never by their ink (item 164; YNGMT's
                // decision after the survey of JLReq /
                // HarfBuzz / FreeType practice: every
                // professional system places the em box
                // and trusts the font designer's face,
                // while item 160's ink centring moved the
                // origin per glyph and broke the column's
                // rhythm — the "not aligned" look). Along
                // the column the ink stays centred in the
                // cell, the same inline treatment as
                // HarfBuzz's fallback for fonts without
                // vertical metrics.
                val bounds = Rect()
                p.getTextBounds(s, 0, s.length, bounds)
                val inkH = (bounds.bottom - bounds.top).toFloat()
                val adv = p.measureText(s)
                canvas.drawText(
                    s,
                    cellLeft + (textSizePx - adv) / 2f,
                    y + (charAdvance - inkH) / 2f - bounds.top,
                    p
                )
            }
        }
    }

    // ---- Standard editor operations -------------------------------------
    // The set every full editor ships: clipboard, select all, forward
    // delete, and the Ctrl shortcuts. The horizontal editor gets these
    // from EditText itself; this custom view must provide its own.

    var onUndoRequest: (() -> Unit)? = null
    /** Scenario mode: Tab cycles the line's element instead of
     *  inserting a tab. Returns true when it handled the key. */
    var scenarioTabHandler: ((Boolean) -> Boolean)? = null
    /** Scenario mode: Enter at the end of a character line opens
     *  its dialogue line (implemented by the activity; the
     *  horizontal editor has the same assist). Returns true when
     *  it handled the key. */
    var scenarioEnterHandler: (() -> Boolean)? = null
    var onRedoRequest: (() -> Unit)? = null

    private fun clipboard(): ClipboardManager =
        context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager

    fun copySelection(): Boolean {
        val (s0, e0) = viewSelRange()
        if (s0 == e0) return false
        clipboard().setPrimaryClip(
            ClipData.newPlainText("SCRIPTORIUM", editable.subSequence(s0, e0)))
        return true
    }

    fun cutSelection(): Boolean {
        val (s0, e0) = viewSelRange()
        if (s0 == e0) return false
        copySelection()
        noteEdit(s0, e0 - s0, 0, "")
        editable.delete(s0, e0)
        Selection.setSelection(editable, s0)
        selectionAnchor = s0
        notifyChanged()
        return true
    }

    fun pasteFromClipboard(): Boolean {
        val clip = clipboard().primaryClip ?: return false
        if (clip.itemCount == 0) return false
        val text = clip.getItemAt(0).coerceToText(context)?.toString() ?: return false
        val (s0, e0) = viewSelRange()
        noteEdit(s0, e0 - s0, text.length, text)
        editable.replace(s0, e0, text)
        Selection.setSelection(editable, s0 + text.length)
        selectionAnchor = s0 + text.length
        notifyChanged()
        return true
    }

    fun selectAll() {
        Selection.setSelection(editable, 0, editable.length)
        selectionAnchor = 0
        startBlink()
        invalidate()
        onSelectionChanged?.invoke()
    }

    /** Delete the selection, or the code point after the caret. */
    fun deleteAfterCaret() {
        val (s0, e0) = viewSelRange()
        if (s0 != e0) {
            noteEdit(s0, e0 - s0, 0, "")
            editable.delete(s0, e0)
            Selection.setSelection(editable, s0)
            selectionAnchor = s0
        } else if (s0 < editable.length) {
            val len = Character.charCount(Character.codePointAt(editable, s0))
            noteEdit(s0, len, 0, "")
            editable.delete(s0, s0 + len)
        }
    }

    fun handleShortcut(event: KeyEvent): Boolean {
        if (!event.isCtrlPressed) return false
        return when (event.keyCode) {
            KeyEvent.KEYCODE_A -> { selectAll(); true }
            KeyEvent.KEYCODE_C -> copySelection()
            KeyEvent.KEYCODE_X -> cutSelection()
            KeyEvent.KEYCODE_V -> pasteFromClipboard()
            KeyEvent.KEYCODE_Z -> {
                if (event.isShiftPressed) onRedoRequest?.invoke() else onUndoRequest?.invoke()
                true
            }
            KeyEvent.KEYCODE_Y -> { onRedoRequest?.invoke(); true }
            else -> false
        }
    }

    /** Bracket auto-completion (an input assist, toggleable in the
     *  display settings): typing an opening bracket inserts its pair
     *  with the caret between them, and typing a closing bracket over
     *  an identical one just steps over it. Returns true when the
     *  character was fully handled here. Only ever called for a
     *  single typed character with a collapsed selection, never for
     *  an IME conversion result. */
    var bracketAssist: Boolean = true

    private val bracketPairs = mapOf(
        '「' to '」', '（' to '）', '『' to '』', '【' to '】',
        '〈' to '〉', '《' to '》', '｛' to '｝', '［' to '］'
    )

    fun typeSingleChar(ch: Char): Boolean {
        val (s0, e0) = viewSelRange()
        if (s0 != e0) return false
        if (!bracketAssist) return false
        if (bracketPairs.values.contains(ch) && s0 < editable.length && editable[s0] == ch) {
            Selection.setSelection(editable, s0 + 1)
            selectionAnchor = s0 + 1
            return true
        }
        val close = bracketPairs[ch] ?: return false
        noteEdit(s0, 0, 2, "$ch$close")
        editable.insert(s0, "$ch$close")
        Selection.setSelection(editable, s0 + 1)
        selectionAnchor = s0 + 1
        return true
    }

    /** Ctrl+Backspace / Ctrl+forward-delete: delete to the
     *  word boundary the Ctrl+arrow keys jump to (movement had
     *  word jumps; deletion did not — an asymmetry). */
    private fun deleteWordAtCaret(forward: Boolean) {
        val (s0, e0) = viewSelRange()
        if (s0 != e0) {
            noteEdit(s0, e0 - s0, 0, "")
            editable.delete(s0, e0)
            Selection.setSelection(editable, s0)
            selectionAnchor = s0
            return
        }
        val target = snapOutOfRuby(
            wordTarget(s0, if (forward) 1 else -1), if (forward) 1 else -1
        )
        val from = minOf(s0, target)
        val to = maxOf(s0, target)
        if (from == to) return
        noteEdit(from, to - from, 0, "")
        editable.delete(from, to)
        Selection.setSelection(editable, from)
        selectionAnchor = from
    }

    /** Start positions of paragraphs (blocks separated by blank lines). */
    private fun paragraphStarts(): List<Int> {
        val res = ArrayList<Int>()
        res.add(0)
        for (i in 0 until editable.length) {
            if (editable[i] == '\n') {
                val s0 = i + 1
                if (s0 < editable.length && editable[s0] != '\n' &&
                    (s0 == 1 || editable[s0 - 2] == '\n')) res.add(s0)
            }
        }
        return res
    }

    private fun paragraphTarget(from: Int, dir: Int): Int {
        val starts = paragraphStarts()
        return if (dir < 0) starts.lastOrNull { it < from } ?: 0
        else starts.firstOrNull { it > from } ?: editable.length
    }

    /** If [pos] sits strictly inside a ruby's hidden notation
     *  (the ｜ mark, the 《…》 or the ruby characters), move it to
     *  the nearest visible edge in the direction of travel:
     *  character and word movement must not spend key presses
     *  walking through characters the reader cannot see. */
    private fun snapOutOfRuby(pos: Int, dir: Int): Int {
        for (span in rubySpans) {
            if (pos <= span.spanStart) break
            val end = span.rubyEnd + 1
            if (pos >= end) continue
            if (pos in span.baseStart..span.baseEnd) return pos
            return if (pos < span.baseStart) {
                if (dir < 0) span.spanStart else span.baseStart
            } else {
                if (dir < 0) span.baseEnd else end
            }
        }
        return pos
    }

    /** Word jump target: the start of the next (dir>0) or previous
     *  run of like characters, skipping whitespace — the same
     *  character classes as double-tap selection. */
    private fun wordTarget(from: Int, dir: Int): Int {
        val n = editable.length
        if (n == 0) return 0
        if (dir > 0) {
            var i = from.coerceIn(0, n)
            if (i < n) {
                val cls = charClass(editable[i])
                while (i < n && charClass(editable[i]) == cls) i++
                while (i < n && charClass(editable[i]) == 0) i++
            }
            return i
        }
        var i = from.coerceIn(0, n)
        while (i > 0 && charClass(editable[i - 1]) == 0) i--
        if (i > 0) {
            val cls = charClass(editable[i - 1])
            while (i > 0 && charClass(editable[i - 1]) == cls) i--
        }
        return i
    }

    /** The column whose [start, start+size] range holds pos — for
     *  positions (on a newline, just past a column's last char)
     *  that no column's character list contains. */
    private fun columnIndexOf(pos: Int): Int {
        for (ci in columns.indices) {
            val st = columnStarts.getOrElse(ci) { 0 }
            if (pos in st..columnEnd(ci)) return ci
        }
        return -1
    }

    /** The text end of column [ci]: the next column's start,
     *  because a column's visible-character count excludes the
     *  ruby notation hidden inside it — measuring by the count
     *  alone put positions after ruby outside their own column,
     *  killing the column keys and stopping Home/End mid-column.
     *  A trailing newline belongs to the column it ends, so the
     *  end is the newline's own position when there is one. */
    private fun columnEnd(ci: Int): Int {
        val st = columnStarts.getOrElse(ci) { 0 }
        val raw = when {
            ci + 1 < columnStarts.size -> columnStarts[ci + 1]
            layoutComplete -> editable.length
            else -> return st + columns.getOrElse(ci) { emptyList() }.size
        }
        return if (raw > st && raw <= editable.length &&
            editable[raw - 1] == '\n') raw - 1 else raw
    }

    /** The caret position in the adjacent column (dir>0 = the next
     *  column, dir<0 = the previous) at the same row, or null when
     *  there is no usable adjacent column. A caret on a newline or
     *  at a column's end belongs to the column it ends, past its
     *  last row, and lands at the adjacent column's end. */
    private fun adjacentColumnTarget(active: Int, dir: Int): Int? {
        // Item 154: the layout is windowed, so the caret's column
        // — or the next one — may not be typeset yet. Extend
        // before looking anything up; a lookup against a partial
        // layout misses, and the caller used to degrade the key
        // into a character move on every miss.
        ensureLayoutThrough(active)
        var colIdx = columns.indexOfFirst { it.contains(active) }
        var row: Int
        var atEnd = false
        if (colIdx >= 0) {
            val units = columnUnits.getOrElse(colIdx) { return null }
            row = units.indexOfFirst { it.contains(active) }
            if (row < 0) {
                row = units.lastIndex
                atEnd = true
            }
        } else {
            colIdx = columnIndexOf(active)
            if (colIdx < 0) return null
            row = columnUnits[colIdx].size
            atEnd = true
        }
        if (dir > 0 && colIdx == columns.lastIndex && !layoutComplete) {
            // One more segment, so the next column exists.
            ensureLayoutThrough(layoutFrontier)
            if (colIdx == columns.lastIndex && !layoutComplete) return null
        }
        val targetIdx = colIdx + dir
        if (targetIdx !in columns.indices) return null
        val targetUnits = columnUnits.getOrElse(targetIdx) { return null }
        if (targetUnits.isEmpty()) {
            // An empty column (a blank line) is still a column:
            // horizontal Up/Down land on blank lines, so the
            // column keys cross them too, landing on the blank
            // line's own position.
            return columnStarts.getOrElse(targetIdx) { return null }
        }
        val target = targetUnits[minOf(row, targetUnits.lastIndex)]
        // Leaving an empty column (row 0, atEnd) lands at the
        // adjacent column's first row start, not behind its
        // first character.
        return if (atEnd && row > 0) target.last() + 1 else target.first()
    }

    /** Start and end of the column (the vertical "line") holding pos. */
    private fun columnBounds(pos: Int): Pair<Int, Int> {
        for (ci in columns.indices) {
            val st = columnStarts.getOrElse(ci) { 0 }
            val en = columnEnd(ci)
            if (pos in st..en) return st to en
        }
        var st = pos
        while (st > 0 && editable[st - 1] != '\n') st--
        var en = pos
        while (en < editable.length && editable[en] != '\n') en++
        return st to en
    }

    /** Reading mode: no caret moves and no keyboard; the left edge of
     *  the screen turns to the next page and the right edge goes back
     *  (vertical books read right to left), and a double tap asks the
     *  activity to show the keyboard. In Zen mode (zenStyle) there are
     *  no on-screen buttons: a two-finger tap or a long press asks the
     *  activity for the pulldown menu instead. */
    var readingMode: Boolean = false
    var onShowKeyboardRequest: (() -> Unit)? = null
    var onZenMenuRequest: (() -> Unit)? = null
    /** Set while a hardware keyboard is present (or reading): touches
     *  must not summon the software keyboard. */
    var keyboardSuppressed: Boolean = false

    private val gestureDetector = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDoubleTap(e: MotionEvent): Boolean {
            onShowKeyboardRequest?.invoke()
            return true
        }
        override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
            when {
                e.x < width * 0.22f -> pageForward()
                e.x > width * 0.78f -> pageBack()
            }
            return true
        }
        override fun onFling(e1: MotionEvent?, e2: MotionEvent, velocityX: Float, velocityY: Float): Boolean {
            if (e1 == null) return false
            val dx = e2.x - e1.x
            val dy = e2.y - e1.y
            if (kotlin.math.abs(dx) > 60f * resources.displayMetrics.density &&
                kotlin.math.abs(dx) > kotlin.math.abs(dy) * 1.5f) {
                // Swiping right goes forward: the columns read right
                // to left, so the paper is pulled rightward to reveal
                // what comes next (direction settled with YNGMT).
                if (dx > 0) pageForward() else pageBack()
                return true
            }
            return false
        }
    })

    /** Set by the activity: notified on every page turn so the
     *  E-Ink layer can count partial refreshes (B11). */
    var onPageTurned: (() -> Unit)? = null

    fun pageForward() {
        scrollShiftPx = 0f
        // On a windowed layout, paging toward the frontier
        // typesets the next window first, so paging never stalls
        // at the edge of what happens to be built.
        val target = firstVisibleColumn + visibleColumnCount()
        while (!layoutComplete && target >= columns.size) {
            val before = columns.size
            extendLayout()
            if (columns.size == before) break
        }
        firstVisibleColumn = minOf(
            target,
            maxOf(0, columns.size - visibleColumnCount())
        )
        invalidate()
        pushCursorAnchorInfo()
        onPageTurned?.invoke()
    }

    fun pageBack() {
        scrollShiftPx = 0f
        firstVisibleColumn = maxOf(0, firstVisibleColumn - visibleColumnCount())
        invalidate()
        pushCursorAnchorInfo()
        onPageTurned?.invoke()
    }

    /** Recompute the layout after a display-setting change. */
    fun refreshLayout() {
        relayout()
        invalidate()
    }

    fun hideKeyboard() {
        val imm = context.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
        imm.hideSoftInputFromWindow(windowToken, 0)
    }

    /** Mouse wheel: page through the manuscript, as the horizontal
     *  editor scrolls. External-keyboard + mouse is a primary way
     *  this app is used (a Pomera-like desk setup). */
    override fun onGenericMotionEvent(event: MotionEvent): Boolean {
        if (event.action == MotionEvent.ACTION_SCROLL) {
            val v = event.getAxisValue(MotionEvent.AXIS_VSCROLL)
            val d = if (v != 0f) v else event.getAxisValue(MotionEvent.AXIS_HSCROLL)
            if (d > 0) {
                pageForward()
                return true
            }
            if (d < 0) {
                pageBack()
                return true
            }
        }
        return super.onGenericMotionEvent(event)
    }

    /** Explicit request (a double tap): shows the keyboard even when
     *  touches normally would not. */
    fun requestShowKeyboard() {
        requestFocus()
        val imm = context.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
        imm.showSoftInput(this, InputMethodManager.SHOW_IMPLICIT)
    }

    /** Text position nearest to a touch point. */
    private fun hitPosition(x: Float, y: Float): Int {
        if (columns.isEmpty()) return editable.length
        val rel = ((width - padRight - x + scrollShiftPx) / columnPitch).toInt().coerceAtLeast(0)
        val ci = firstVisibleColumn + rel
        if (ci !in columns.indices) {
            // Past the typeset frontier: the end of the last
            // typeset column, not the document end (a tap near
            // the frontier used to throw the caret to the very
            // end of the manuscript). The last column can be
            // EMPTY — a trailing newline, a blank line, an
            // empty document — and .last() on it threw
            // NoSuchElementException, crashing the app on a
            // tap (device crash log 2026-11-28 and again
            // 2026-12-02, three times). Walk back to the last
            // column that actually holds characters.
            val lastCol = columns.lastOrNull { it.isNotEmpty() }
                ?: return editable.length
            return minOf(lastCol.last() + 1, editable.length)
        }
        val units = columnUnits.getOrElse(ci) { return editable.length }
        if (units.isEmpty()) return columnStarts.getOrElse(ci) { editable.length }
        val rowF = (y - padTop) / charAdvance
        val row = rowF.toInt().coerceIn(0, units.size)
        if (row >= units.size) {
            // Same empty-column guard as the frontier case
            // above: never call .last() on a column that
            // holds no characters.
            val col = columns[ci]
            return if (col.isEmpty()) {
                columnStarts.getOrElse(ci) { editable.length }
            } else {
                minOf(col.last() + 1, editable.length)
            }
        }
        val unit = units[row]
        if (unit.size == 2) {
            // Each half of the cell holds one of the paired glyphs.
            val rx = columnRightX(ci)
            return if (x < rx - textSizePx / 2f) unit[0] else unit[1]
        }
        // The lower half of a cell means "after this character",
        // as a tap in a horizontal editor does.
        if (rowF - row >= 0.5f) {
            return if (row + 1 < units.size) {
                units[row + 1][0]
            } else {
                minOf(unit.last() + 1, editable.length)
            }
        }
        return unit[0]
    }

    private fun charClass(ch: Char): Int = when {
        ch == '\n' || ch == ' ' || ch == '　' || ch == '\t' -> 0
        ch in 'ぁ'..'ゖ' -> 1
        ch in 'ァ'..'ヶ' || ch == 'ー' -> 2
        ch in '\u4E00'..'\u9FFF' || ch in '\u3400'..'\u4DBF' ||
            ch == '々' || ch in 'ゝ'..'ゞ' || ch in '\u3031'..'\u3035' -> 3
        ch.isLetterOrDigit() -> 4
        else -> 5
    }

    /** Double tap in edit mode selects the run of like characters
     *  (hiragana, katakana, kanji, alphanumerics) around the point —
     *  the dictionary-free equivalent of word selection for Japanese. */
    private fun selectRunAt(pos: Int) {
        if (editable.isEmpty()) return
        val p0 = pos.coerceIn(0, editable.length - 1)
        val cls = charClass(editable[p0])
        if (cls == 0) return
        var s0 = p0
        while (s0 > 0 && charClass(editable[s0 - 1]) == cls) s0--
        var e0 = p0 + 1
        while (e0 < editable.length && charClass(editable[e0]) == cls) e0++
        Selection.setSelection(editable, s0, e0)
        selectionAnchor = s0
        ensureVisible(e0)
        invalidate()
    }

    /** In Zen mode a double tap toggles the keyboard instead of
     *  selecting (set by the activity); everywhere else it selects. */
    var zenStyle: Boolean = false

    private fun showEditMenu() {
        val (s0, e0) = viewSelRange()
        val hasSel = s0 != e0
        val cm = clipboard()
        val hasClip = cm.hasPrimaryClip() && (cm.primaryClip?.itemCount ?: 0) > 0
        val menu = PopupMenu(context, this)
        menu.menu.add(0, 1, 0, "コピー").isEnabled = hasSel
        menu.menu.add(0, 2, 0, "切り取り").isEnabled = hasSel
        menu.menu.add(0, 3, 0, "貼り付け").isEnabled = hasClip
        menu.menu.add(0, 4, 0, "全選択").isEnabled = editable.isNotEmpty()
        menu.setOnMenuItemClickListener { item ->
            when (item.itemId) {
                1 -> copySelection()
                2 -> cutSelection()
                3 -> pasteFromClipboard()
                4 -> selectAll()
            }
            true
        }
        menu.show()
    }

    private var longPressHandled = false

    private val editGestures = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDoubleTap(e: MotionEvent): Boolean {
            if (zenStyle) {
                onShowKeyboardRequest?.invoke()
            } else {
                selectRunAt(hitPosition(e.x, e.y))
            }
            return true
        }

        override fun onLongPress(e: MotionEvent) {
            if (zenStyle) {
                // Zen has no buttons: a long press (or a held mouse
                // click) asks for the pulldown menu instead.
                onZenMenuRequest?.invoke()
                return
            }
            longPressHandled = true
            // The standard editor pattern: a long press first
            // selects the word under the finger, then offers the
            // menu — so copy/cut are live when the menu opens.
            selectRunAt(hitPosition(e.x, e.y))
            onSelectionChanged?.invoke()
            showEditMenu()
        }
    })

    private var touchAnchor = 0
    private var touchDragging = false
    private var downX = 0f
    private var downY = 0f
    private var downTime = 0L
    private var selEngaged = false
    private var selBeforeDown = 0 to 0
    // Selection-handle dragging: which end is held (0 = start,
    // 1 = end, -1 = none) and the position of the fixed end.
    private var draggingHandle = -1
    private var handleFixed = 0
    // Flick-vs-selection disambiguation: a gesture in which the
    // finger rested at any point is a selection, never a page flick.
    private var lastMoveTime = 0L
    private var lastMoveX = 0f
    private var lastMoveY = 0f
    private var hadPause = false
    // Selection past the screen edge: while a selection drag is held
    // in an edge zone, the view pages and the selection end follows
    // into the newly revealed columns, so a selection can span pages
    // (without this it stopped at whatever was on screen).
    private val edgeHandler = Handler(Looper.getMainLooper())
    private var edgeDir = 0
    private var edgeY = 0f
    private val edgeRunnable = object : Runnable {
        override fun run() {
            if (edgeDir == 0 || !touchDragging) return
            val before = firstVisibleColumn
            if (edgeDir > 0) pageForward() else pageBack()
            val idx = hitPosition(if (edgeDir > 0) 1f else width - 1f, edgeY)
            Selection.setSelection(editable, touchAnchor, idx)
            selectionAnchor = touchAnchor
            invalidate()
            onSelectionChanged?.invoke()
            if (firstVisibleColumn != before) {
                edgeHandler.postDelayed(this, 320)
            } else {
                edgeDir = 0
            }
        }
    }

    private fun updateEdgePaging(x: Float, y: Float) {
        val zone = width * 0.09f
        val dir = when {
            x < zone -> 1
            x > width - zone -> -1
            else -> 0
        }
        edgeY = y
        if (dir != edgeDir) {
            edgeDir = dir
            edgeHandler.removeCallbacks(edgeRunnable)
            if (dir != 0) edgeHandler.postDelayed(edgeRunnable, 320)
        }
    }

    private fun stopEdgePaging() {
        edgeDir = 0
        edgeHandler.removeCallbacks(edgeRunnable)
    }
    // Zen menu gestures: two-finger tap (and mouse right click).
    private var twoFingerDownTime = -1L
    private var twoFingerFired = false

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (readingMode) {
            gestureDetector.onTouchEvent(event)
            return true
        }
        val isMouse = event.getToolType(0) == MotionEvent.TOOL_TYPE_MOUSE
        // Item 195: the finger/stylus gesture model lives
        // in handleEditTouch below. The GestureDetector
        // keeps serving Zen (its menu gestures) and the
        // mouse (held click = menu, double click =
        // select the run); neither changes.
        if (zenStyle || isMouse) editGestures.onTouchEvent(event)
        if (zenStyle) {
            // Zen shows nothing on screen: a two-finger tap, or a mouse
            // right click, asks the activity for the pulldown menu.
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    twoFingerFired = false
                    twoFingerDownTime = -1L
                    if (event.buttonState and MotionEvent.BUTTON_SECONDARY != 0) {
                        onZenMenuRequest?.invoke()
                        twoFingerFired = true
                        return true
                    }
                }
                MotionEvent.ACTION_POINTER_DOWN -> {
                    if (event.pointerCount == 2) twoFingerDownTime = event.eventTime
                }
                MotionEvent.ACTION_MOVE -> {
                    if (twoFingerDownTime >= 0 &&
                        kotlin.math.hypot(event.x - downX, event.y - downY) >
                        24f * resources.displayMetrics.density) {
                        twoFingerDownTime = -1L
                    }
                }
                MotionEvent.ACTION_POINTER_UP, MotionEvent.ACTION_UP -> {
                    if (twoFingerDownTime >= 0 && event.eventTime - twoFingerDownTime < 300) {
                        onZenMenuRequest?.invoke()
                        twoFingerFired = true
                    }
                    twoFingerDownTime = -1L
                }
                MotionEvent.ACTION_CANCEL -> twoFingerDownTime = -1L
            }
        }
        if (!zenStyle && event.actionMasked == MotionEvent.ACTION_DOWN &&
            (event.buttonState and MotionEvent.BUTTON_SECONDARY) != 0) {
            // A mouse right click opens the same menu a long
            // press does (Zen's right click is handled above).
            showEditMenu()
            return true
        }
        if (!zenStyle && !isMouse) {
            return handleEditTouch(event)
        }
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                requestFocus()
                // A tap settles any open composition first: the
                // commit path prefers the composing range over the
                // selection, so typing after tapping elsewhere
                // used to land at the old conversion position.
                clearComposingSpansKeepingText()
                startBlink()
                showKeyboard()
                downX = event.x; downY = event.y; downTime = event.eventTime
                lastMoveTime = event.eventTime; lastMoveX = event.x; lastMoveY = event.y
                hadPause = false
                draggingHandle = -1
                selEngaged = false
                longPressHandled = false
                selBeforeDown = viewSelRange()
                // Grabbing a selection handle adjusts that end; it
                // must not collapse the selection first.
                if (selBeforeDown.first < selBeforeDown.second) {
                    val grab = 30f * resources.displayMetrics.density
                    val startA = selStartAnchor(selBeforeDown.first)
                    val endA = selEndAnchor(selBeforeDown.second)
                    val dStart = if (startA != null)
                        kotlin.math.hypot(event.x - startA[0], event.y - startA[1]) else Float.MAX_VALUE
                    val dEnd = if (endA != null)
                        kotlin.math.hypot(event.x - endA[0], event.y - endA[1]) else Float.MAX_VALUE
                    if (dStart <= grab || dEnd <= grab) {
                        draggingHandle = if (dStart <= dEnd) 0 else 1
                        handleFixed = if (draggingHandle == 0) selBeforeDown.second else selBeforeDown.first
                        touchDragging = true
                        return true
                    }
                }
                val idx = hitPosition(event.x, event.y)
                touchAnchor = idx
                touchDragging = false
                Selection.setSelection(editable, idx)
                selectionAnchor = idx
                ensureVisible(idx)
                invalidate()
                onSelectionChanged?.invoke()
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                if (longPressHandled) return true
                if (draggingHandle >= 0) {
                    val idx = hitPosition(event.x, event.y)
                    if (draggingHandle == 0) {
                        Selection.setSelection(editable, idx, handleFixed)
                    } else {
                        Selection.setSelection(editable, handleFixed, idx)
                    }
                    selectionAnchor = handleFixed
                    ensureVisible(idx)
                    invalidate()
                    onSelectionChanged?.invoke()
                    updateEdgePaging(event.x, event.y)
                    return true
                }
                // A finger that rested mid-gesture is selecting, not
                // flicking: remember any pause for the release check.
                val slopPx = ViewConfiguration.get(context).scaledTouchSlop
                if (event.eventTime - lastMoveTime > 150 &&
                    kotlin.math.hypot(event.x - lastMoveX, event.y - lastMoveY) < slopPx) {
                    hadPause = true
                }
                lastMoveTime = event.eventTime; lastMoveX = event.x; lastMoveY = event.y
                if (!selEngaged) {
                    // Selection starts as soon as the drag does, as
                    // in every standard editor. A quick flick can
                    // still turn the page — that is decided at
                    // release, from the gesture's speed and whether
                    // the finger ever rested.
                    val dist = kotlin.math.hypot(event.x - downX, event.y - downY)
                    if (dist > slopPx) {
                        selEngaged = true
                    } else {
                        return true
                    }
                }
                val idx = hitPosition(event.x, event.y)
                if (idx != touchAnchor) touchDragging = true
                if (touchDragging) {
                    Selection.setSelection(editable, touchAnchor, idx)
                    selectionAnchor = touchAnchor
                    ensureVisible(idx)
                    invalidate()
                    onSelectionChanged?.invoke()
                    updateEdgePaging(event.x, event.y)
                }
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                stopEdgePaging()
                if (draggingHandle >= 0) {
                    draggingHandle = -1
                    touchDragging = false
                    return true
                }
                if (!hadPause && !longPressHandled && !twoFingerFired && event.actionMasked == MotionEvent.ACTION_UP) {
                    val dx = event.x - downX
                    val dy = event.y - downY
                    val dt = event.eventTime - downTime
                    val minSwipe = 60f * resources.displayMetrics.density
                    if (dt < 400 && kotlin.math.abs(dx) > minSwipe &&
                        kotlin.math.abs(dx) > kotlin.math.abs(dy) * 1.5f) {
                        // A page-turn swipe is not an edit: put the
                        // caret back where it was before the touch.
                        Selection.setSelection(editable, selBeforeDown.first, selBeforeDown.second)
                        selectionAnchor = selBeforeDown.first
                        if (dx > 0) pageForward() else pageBack()
                        invalidate()
                    }
                }
                touchDragging = false
                selEngaged = false
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    /** Item 195: the edit-mode finger/stylus gesture
     *  model. DOWN settles any open composition (as the
     *  old DOWN did, so a scroll can never break a
     *  conversion) but places no caret yet: a tap puts
     *  the caret down at release, a drag past the touch
     *  slop becomes a scroll with the text following
     *  the finger, a fast release flings, and only
     *  resting in place for the long-press wait selects
     *  the run under the finger and opens the menu.
     *  Selection handles keep their existing behaviour,
     *  edge paging included. */
    private fun handleEditTouch(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                // Catch any running fling where it stands.
                if (flingScroller != null || einkStepRunnable != null) {
                    stopScrollMotion()
                    finishScroll()
                }
                requestFocus()
                // A tap settles any open composition first:
                // the commit path prefers the composing
                // range over the selection, so typing after
                // tapping elsewhere used to land at the old
                // conversion position.
                clearComposingSpansKeepingText()
                startBlink()
                showKeyboard()
                downX = event.x; downY = event.y; downTime = event.eventTime
                touchLastX = event.x
                touchScrolling = false
                doubleTapConsumed = false
                longPressHandled = false
                draggingHandle = -1
                selEngaged = false
                selBeforeDown = viewSelRange()
                // Grabbing a selection handle adjusts that
                // end; it must not collapse the selection
                // first.
                if (selBeforeDown.first < selBeforeDown.second) {
                    val grab = 30f * resources.displayMetrics.density
                    val startA = selStartAnchor(selBeforeDown.first)
                    val endA = selEndAnchor(selBeforeDown.second)
                    val dStart = if (startA != null)
                        kotlin.math.hypot(event.x - startA[0], event.y - startA[1]) else Float.MAX_VALUE
                    val dEnd = if (endA != null)
                        kotlin.math.hypot(event.x - endA[0], event.y - endA[1]) else Float.MAX_VALUE
                    if (dStart <= grab || dEnd <= grab) {
                        draggingHandle = if (dStart <= dEnd) 0 else 1
                        handleFixed = if (draggingHandle == 0) selBeforeDown.second else selBeforeDown.first
                        // Edge paging extends from the
                        // fixed end: keep its anchor in
                        // step (a stale anchor from an
                        // earlier gesture would otherwise
                        // reset the selection mid-drag).
                        touchAnchor = handleFixed
                        touchDragging = true
                        return true
                    }
                }
                val idx = hitPosition(event.x, event.y)
                touchAnchor = idx
                touchDragging = false
                // A double tap selects the run, as the
                // GestureDetector did before.
                val slop = ViewConfiguration.get(context).scaledTouchSlop
                if (event.eventTime - lastTapUpMs < 300 &&
                    kotlin.math.hypot(event.x - lastTapX, event.y - lastTapY) < slop * 2) {
                    doubleTapConsumed = true
                    selectRunAt(idx)
                    onSelectionChanged?.invoke()
                    return true
                }
                velTracker?.recycle()
                velTracker = VelocityTracker.obtain()
                velTracker?.addMovement(event)
                armLongPress(idx)
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                if (draggingHandle >= 0) {
                    val idx = hitPosition(event.x, event.y)
                    if (draggingHandle == 0) {
                        Selection.setSelection(editable, idx, handleFixed)
                    } else {
                        Selection.setSelection(editable, handleFixed, idx)
                    }
                    selectionAnchor = handleFixed
                    ensureVisible(idx)
                    invalidate()
                    onSelectionChanged?.invoke()
                    updateEdgePaging(event.x, event.y)
                    return true
                }
                if (longPressHandled || doubleTapConsumed) return true
                velTracker?.addMovement(event)
                if (!touchScrolling) {
                    val dist = kotlin.math.hypot(event.x - downX, event.y - downY)
                    if (dist > ViewConfiguration.get(context).scaledTouchSlop) {
                        // Past the slop first: this touch
                        // is a scroll, and selection is
                        // cancelled for it (the platform
                        // race).
                        touchScrolling = true
                        cancelLongPressTimer()
                        scrollGestureStartPx = virtualScrollPx()
                        touchLastX = event.x
                    }
                    return true
                }
                val dx = event.x - touchLastX
                touchLastX = event.x
                if (dx != 0f) applyVirtualScroll(virtualScrollPx() + dx)
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                stopEdgePaging()
                cancelLongPressTimer()
                if (draggingHandle >= 0) {
                    draggingHandle = -1
                    touchDragging = false
                    velTracker?.recycle(); velTracker = null
                    return true
                }
                if (doubleTapConsumed) {
                    doubleTapConsumed = false
                    velTracker?.recycle(); velTracker = null
                    return true
                }
                if (touchScrolling) {
                    touchScrolling = false
                    var flung = false
                    if (event.actionMasked == MotionEvent.ACTION_UP) {
                        velTracker?.addMovement(event)
                        velTracker?.computeCurrentVelocity(1000)
                        val vx = velTracker?.xVelocity ?: 0f
                        if (Math.abs(vx) >
                            ViewConfiguration.get(context).scaledMinimumFlingVelocity) {
                            startFling(vx)
                            flung = true
                        }
                    }
                    velTracker?.recycle(); velTracker = null
                    if (!flung) finishScroll()
                    return true
                }
                velTracker?.recycle(); velTracker = null
                if (event.actionMasked == MotionEvent.ACTION_UP) {
                    // A plain tap: the caret goes where
                    // the finger is, at release, so a
                    // scroll never moved it.
                    val idx = hitPosition(event.x, event.y)
                    touchAnchor = idx
                    Selection.setSelection(editable, idx)
                    selectionAnchor = idx
                    ensureVisible(idx)
                    invalidate()
                    onSelectionChanged?.invoke()
                    lastTapUpMs = event.eventTime
                    lastTapX = event.x; lastTapY = event.y
                }
                return true
            }
        }
        return true
    }

    private fun showKeyboard() {
        if (keyboardSuppressed) return
        val imm = context.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
        imm.showSoftInput(this, InputMethodManager.SHOW_IMPLICIT)
    }

    override fun onCheckIsTextEditor(): Boolean = true

    override fun onCreateInputConnection(outAttrs: EditorInfo): InputConnection {
        outAttrs.inputType = InputType.TYPE_CLASS_TEXT or
            InputType.TYPE_TEXT_FLAG_MULTI_LINE or
            InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
        outAttrs.imeOptions = EditorInfo.IME_FLAG_NO_FULLSCREEN
        outAttrs.initialSelStart = Selection.getSelectionStart(editable).coerceAtLeast(0)
        outAttrs.initialSelEnd = Selection.getSelectionEnd(editable).coerceAtLeast(0)
        return object : BaseInputConnection(this, false) {
            // Every editing operation is implemented directly on the
            // editable. The BaseInputConnection dummy-mode implementations
            // of commitText / finishComposingText / setComposingText route
            // through sendCurrentText(), which clears the whole buffer and
            // re-sends it as key events; answering those key events with
            // more edits made the text double each cycle until the process
            // ran out of memory (crash records, 2026-11-24). So no super
            // editing method is ever called here.
            override fun getEditable(): Editable = this@VerticalEditorView.editable

            private fun selRange(): Pair<Int, Int> {
                val ss = Selection.getSelectionStart(editable).coerceAtLeast(0)
                val se = Selection.getSelectionEnd(editable).coerceAtLeast(0)
                return minOf(ss, se) to maxOf(ss, se)
            }

            private fun caretAfter(from: Int, inserted: Int, newCursorPosition: Int): Int {
                val c = if (newCursorPosition > 0) {
                    from + inserted + (newCursorPosition - 1)
                } else {
                    from + newCursorPosition
                }
                return c.coerceIn(0, editable.length)
            }

            override fun getExtractedText(request: ExtractedTextRequest?, flags: Int): ExtractedText =
                imeGuard("getExtractedText", ExtractedText().apply { text = ""; startOffset = 0; partialStartOffset = -1; partialEndOffset = -1 }) {
                    val et = ExtractedText()
                    et.text = editable.toString()
                    et.startOffset = 0
                    et.partialStartOffset = -1
                    et.partialEndOffset = -1
                    et.selectionStart = Selection.getSelectionStart(editable).coerceAtLeast(0)
                    et.selectionEnd = Selection.getSelectionEnd(editable).coerceAtLeast(0)
                    et
                }

            override fun getTextBeforeCursor(n: Int, flags: Int): CharSequence =
                imeGuard("getTextBeforeCursor", "") {
                    val start = Selection.getSelectionStart(editable).coerceAtLeast(0)
                    val from = maxOf(0, start - n)
                    editable.subSequence(from, start).toString()
                }

            override fun getTextAfterCursor(n: Int, flags: Int): CharSequence =
                imeGuard("getTextAfterCursor", "") {
                    val end = Selection.getSelectionEnd(editable).coerceAtLeast(0)
                    val to = minOf(editable.length, end + n)
                    editable.subSequence(end, to).toString()
                }

            override fun getSelectedText(flags: Int): CharSequence? =
                imeGuard("getSelectedText", null) {
                    val (from, to) = selRange()
                    if (from == to) null else editable.subSequence(from, to).toString()
                }

            override fun getCursorCapsMode(reqModes: Int): Int =
                android.text.TextUtils.getCapsMode(editable, getCaret(), reqModes)

            override fun commitText(text: CharSequence?, newCursorPosition: Int): Boolean =
                imeGuard("commitText", false) {
                    logIme("commitText len=${text?.length} cursor=$newCursorPosition composing=${composingRange()} sel=${getCaret()} total=${editable.length}")
                    if (this@VerticalEditorView.readingMode) {
                        true
                    } else if (text == null) {
                        true
                    } else if (myComposingRange() == null && !this@VerticalEditorView.imeSessionOpen &&
                        text.length == 1 &&
                        this@VerticalEditorView.typeSingleChar(text[0])) {
                        notifyChanged()
                        true
                    } else {
                        val comp = myComposingRange()
                        val (from, to) = if (comp != null) {
                            comp.first to (comp.last + 1)
                        } else {
                            selRange()
                        }
                        noteEdit(from, to - from, text.length, text)
                        editable.replace(from, to, text.toString())
                        clearComposingSpansKeepingText()
                        Selection.setSelection(editable, caretAfter(from, text.length, newCursorPosition))
                        notifyChanged()
                        true
                    }
                }

            override fun setComposingText(text: CharSequence?, newCursorPosition: Int): Boolean =
                imeGuard("setComposingText", false) {
                    logIme("setComposingText len=${text?.length} cursor=$newCursorPosition sel=${getCaret()}")
                    // Any setComposingText call opens (or continues) a
                    // composition session; the bracket assist checks
                    // the session flag and stays out of it entirely.
                    val sessionWasOpen = this@VerticalEditorView.imeSessionOpen
                    this@VerticalEditorView.imeSessionOpen = true
                    if (this@VerticalEditorView.readingMode) {
                        true
                    } else if (text == null) {
                        true
                    } else if (myComposingRange() == null && !sessionWasOpen &&
                        text.length == 1 &&
                        this@VerticalEditorView.typeSingleChar(text[0])) {
                        notifyChanged()
                        true
                    } else {
                        val comp = myComposingRange()
                        val (from, to) = if (comp != null) {
                            comp.first to (comp.last + 1)
                        } else {
                            selRange()
                        }
                        noteEdit(from, to - from, text.length, text)
                        editable.replace(from, to, text.toString())
                        setMyComposing(from, from + text.length)
                        Selection.setSelection(editable, caretAfter(from, text.length, newCursorPosition))
                        notifyChanged()
                        true
                    }
                }

            override fun setComposingRegion(start: Int, end: Int): Boolean =
                imeGuard("setComposingRegion", false) {
                    logIme("setComposingRegion $start..$end total=${editable.length} sel=${getCaret()}")
                    val s0 = start.coerceIn(0, editable.length)
                    val e0 = end.coerceIn(0, editable.length)
                    setMyComposing(minOf(s0, e0), maxOf(s0, e0))
                    notifyChanged(textChanged = false)
                    true
                }

            override fun finishComposingText(): Boolean =
                imeGuard("finishComposingText", true) {
                    logIme("finishComposingText composing=${composingRange()} sel=${getCaret()}")
                    this@VerticalEditorView.imeSessionOpen = false
                    clearComposingSpansKeepingText()
                    notifyChanged(textChanged = false)
                    true
                }

            override fun setSelection(start: Int, end: Int): Boolean =
                imeGuard("setSelection", false) {
                    val s0 = start.coerceIn(0, editable.length)
                    val e0 = end.coerceIn(0, editable.length)
                    Selection.setSelection(editable, s0, e0)
                    // A range re-anchors too: otherwise a following
                    // Shift+arrow extends from a stale anchor and
                    // the selection jumps.
                    this@VerticalEditorView.selectionAnchor = s0
                    invalidate()
                    true
                }

            override fun deleteSurroundingText(beforeLength: Int, afterLength: Int): Boolean =
                imeGuard("deleteSurroundingText", false) {
                    logIme("deleteSurroundingText before=$beforeLength after=$afterLength sel=${getCaret()} total=${editable.length}")
                    if (this@VerticalEditorView.readingMode) return@imeGuard true
                    val (from, to) = selRange()
                    val delFrom = maxOf(0, from - beforeLength)
                    val delTo = minOf(editable.length, to + afterLength)
                    if (this@VerticalEditorView.docCountValid) {
                        this@VerticalEditorView.docCharCount -=
                            this@VerticalEditorView.countNonNewline(editable, delFrom, from) +
                            this@VerticalEditorView.countNonNewline(editable, to, delTo)
                    }
                    noteEdit(delFrom, delTo - delFrom, to - from, null)
                    if (delTo > to) editable.delete(to, delTo)
                    if (from > delFrom) editable.delete(delFrom, from)
                    Selection.setSelection(editable, delFrom)
                    notifyChanged()
                    true
                }

            override fun deleteSurroundingTextInCodePoints(beforeLength: Int, afterLength: Int): Boolean =
                imeGuard("deleteSurroundingTextInCodePoints", false) {
                    logIme("deleteSurroundingTextInCodePoints before=$beforeLength after=$afterLength sel=${getCaret()} total=${editable.length}")
                    if (this@VerticalEditorView.readingMode) return@imeGuard true
                    val (from, to) = selRange()
                    var delFrom = from
                    var count = 0
                    while (delFrom > 0 && count < beforeLength) {
                        delFrom -= Character.charCount(Character.codePointBefore(editable, delFrom))
                        count++
                    }
                    var delTo = to
                    count = 0
                    while (delTo < editable.length && count < afterLength) {
                        delTo += Character.charCount(Character.codePointAt(editable, delTo))
                        count++
                    }
                    if (this@VerticalEditorView.docCountValid) {
                        this@VerticalEditorView.docCharCount -=
                            this@VerticalEditorView.countNonNewline(editable, delFrom, from) +
                            this@VerticalEditorView.countNonNewline(editable, to, delTo)
                    }
                    noteEdit(delFrom, delTo - delFrom, to - from, null)
                    if (delTo > to) editable.delete(to, delTo)
                    if (from > delFrom) editable.delete(delFrom, from)
                    Selection.setSelection(editable, delFrom)
                    notifyChanged()
                    true
                }

            override fun requestCursorUpdates(cursorUpdateMode: Int): Boolean {
                this@VerticalEditorView.cursorUpdateMode = cursorUpdateMode
                if (cursorUpdateMode != 0) this@VerticalEditorView.pushCursorAnchorInfo()
                return true
            }

            override fun beginBatchEdit(): Boolean = true
            override fun endBatchEdit(): Boolean = true
            override fun clearMetaKeyStates(states: Int): Boolean = true
            override fun reportFullscreenMode(enabled: Boolean): Boolean = false
            override fun performEditorAction(actionCode: Int): Boolean = true
            override fun performContextMenuAction(id: Int): Boolean =
                imeGuard("performContextMenuAction", false) {
                    when (id) {
                        android.R.id.selectAll -> { this@VerticalEditorView.selectAll(); true }
                        android.R.id.copy -> this@VerticalEditorView.copySelection()
                        android.R.id.cut ->
                            if (this@VerticalEditorView.readingMode) false
                            else this@VerticalEditorView.cutSelection()
                        android.R.id.paste ->
                            if (this@VerticalEditorView.readingMode) false
                            else this@VerticalEditorView.pasteFromClipboard()
                        else -> false
                    }
                }

            override fun sendKeyEvent(event: KeyEvent): Boolean =
                imeGuard("sendKeyEvent", false) {
                    logIme("sendKeyEvent ${event.keyCode} action=${event.action} composing=${composingRange()} sel=${getCaret()}")
                    if (this@VerticalEditorView.readingMode) return@imeGuard true
                    if (event.action == KeyEvent.ACTION_DOWN && event.isCtrlPressed &&
                        this@VerticalEditorView.handleShortcut(event)) {
                        return@imeGuard true
                    }
                    when {
                        event.action == KeyEvent.ACTION_MULTIPLE -> {
                            val chars = event.characters
                            logIme("sendKeyEvent ACTION_MULTIPLE charsLen=${chars?.length}")
                            if (!chars.isNullOrEmpty()) {
                                commitText(chars, 1)
                            }
                            true
                        }
                        event.keyCode == KeyEvent.KEYCODE_ENTER -> {
                            if (event.action == KeyEvent.ACTION_DOWN) {
                                clearComposingSpansKeepingText()
                                insertNewlineAtCaret()
                                notifyChanged()
                            }
                            true
                        }
                        event.keyCode == KeyEvent.KEYCODE_DEL -> {
                            if (event.action == KeyEvent.ACTION_DOWN) {
                                clearComposingSpansKeepingText()
                                deleteBeforeCaret()
                                notifyChanged()
                            }
                            true
                        }
                        event.keyCode == KeyEvent.KEYCODE_FORWARD_DEL -> {
                            if (event.action == KeyEvent.ACTION_DOWN) {
                                clearComposingSpansKeepingText()
                                deleteAfterCaret()
                                notifyChanged()
                            }
                            true
                        }
                        event.keyCode == KeyEvent.KEYCODE_TAB -> {
                            if (event.action == KeyEvent.ACTION_DOWN) {
                                this@VerticalEditorView.onKeyDown(event.keyCode, event)
                            }
                            true
                        }
                        event.keyCode == KeyEvent.KEYCODE_DPAD_UP ||
                            event.keyCode == KeyEvent.KEYCODE_DPAD_DOWN ||
                            event.keyCode == KeyEvent.KEYCODE_DPAD_LEFT ||
                            event.keyCode == KeyEvent.KEYCODE_DPAD_RIGHT ||
                            event.keyCode == KeyEvent.KEYCODE_PAGE_UP ||
                            event.keyCode == KeyEvent.KEYCODE_PAGE_DOWN ||
                            event.keyCode == KeyEvent.KEYCODE_MOVE_HOME ||
                            event.keyCode == KeyEvent.KEYCODE_MOVE_END -> {
                            if (event.action == KeyEvent.ACTION_DOWN) {
                                this@VerticalEditorView.onKeyDown(event.keyCode, event)
                            }
                            true
                        }
                        event.action == KeyEvent.ACTION_DOWN &&
                            (event.unicodeChar and android.view.KeyCharacterMap.COMBINING_ACCENT) != 0 ->
                            // A dead key: leave it to the IME to
                            // compose with the next character
                            // (Character.toChars throws on the
                            // flagged value, and the guard used to
                            // swallow the accent entirely).
                            false
                        event.action == KeyEvent.ACTION_DOWN && event.unicodeChar != 0 -> {
                            clearComposingSpansKeepingText()
                            val str = String(Character.toChars(event.unicodeChar))
                            if (str.length == 1 && this@VerticalEditorView.typeSingleChar(str[0])) {
                                notifyChanged()
                            } else {
                                val (from, to) = selRange()
                                noteEdit(from, to - from, str.length, str)
                                editable.replace(from, to, str)
                                Selection.setSelection(editable, from + str.length)
                                notifyChanged()
                            }
                            true
                        }
                        else -> true
                    }
                }
        }
    }

    /** After a page key, the caret follows the page: otherwise
     *  the next keystroke's ensureCaretVisible drags the screen
     *  back to the old caret position. Lands on the start of the
     *  first visible column (forward) or the last (back). */
    private fun moveCaretToVisibleEdge(forward: Boolean, extend: Boolean) {
        val ci = if (forward) {
            firstVisibleColumn
        } else {
            minOf(
                firstVisibleColumn + visibleColumnCount() - 1,
                columns.lastIndex
            )
        }
        if (ci !in columns.indices) return
        val pos = columnStarts.getOrElse(ci) { return }
        if (extend) {
            Selection.setSelection(editable, selectionAnchor, pos)
        } else {
            Selection.setSelection(editable, pos)
            selectionAnchor = pos
        }
        ensureVisible(pos)
        pushCursorAnchorInfo()
        onSelectionChanged?.invoke()
        invalidate()
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        if (readingMode) {
            // Reading mode is read-only for keys too: only paging is
            // allowed. (The horizontal editor is made unfocusable in
            // reading mode by the activity; this view must guard
            // itself, or a hardware keyboard could edit while the
            // writer believes the text is locked.)
            return when (keyCode) {
                KeyEvent.KEYCODE_PAGE_DOWN -> { pageForward(); true }
                KeyEvent.KEYCODE_PAGE_UP -> { pageBack(); true }
                // Vertical books turn forward to the LEFT.
                KeyEvent.KEYCODE_DPAD_LEFT -> { pageForward(); true }
                KeyEvent.KEYCODE_DPAD_RIGHT -> { pageBack(); true }
                else -> true
            }
        }
        if (event.isCtrlPressed && handleShortcut(event)) return true
        val active = activeEnd()
        val extend = event.isShiftPressed
        fun moveTo(pos: Int) {
            val p = pos.coerceIn(0, editable.length)
            if (extend) {
                Selection.setSelection(editable, selectionAnchor, p)
            } else {
                Selection.setSelection(editable, p)
                selectionAnchor = p
            }
            ensureVisible(p)
            startBlink()
            pushCursorAnchorInfo()
            onSelectionChanged?.invoke()
            invalidate()
        }
        // A plain arrow over an existing selection collapses it to the
        // end in the direction of travel, as in every other editor.
        if (!extend) {
            val (selS, selE) = viewSelRange()
            if (selS != selE) {
                when (keyCode) {
                    KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_DPAD_LEFT -> { moveTo(selE); return true }
                    KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_RIGHT -> { moveTo(selS); return true }
                }
            }
        }
        // Vertical mapping: Up/Down move within the column, Left moves forward
        // (to the next column on the left), Right moves back. Ctrl+Up/Down
        // jump by paragraph; Home/End go to the column's ends, and with
        // Ctrl to the document's ends. Ctrl+Left/Right jump by word
        // (a run of like characters), as in the horizontal editor.
        when (keyCode) {
            KeyEvent.KEYCODE_DPAD_UP -> {
                moveTo(
                    if (event.isCtrlPressed) {
                        paragraphTarget(active, -1)
                    } else {
                        snapOutOfRuby(
                            Character.offsetByCodePoints(editable, active, -1)
                                .coerceAtLeast(0), -1
                        )
                    }
                )
                return true
            }
            KeyEvent.KEYCODE_DPAD_DOWN -> {
                moveTo(
                    if (event.isCtrlPressed) {
                        paragraphTarget(active, 1)
                    } else {
                        snapOutOfRuby(
                            Character.offsetByCodePoints(editable, active, 1)
                                .coerceAtMost(editable.length), 1
                        )
                    }
                )
                return true
            }
            KeyEvent.KEYCODE_DPAD_LEFT -> {
                if (event.isCtrlPressed) {
                    moveTo(snapOutOfRuby(wordTarget(active, 1), 1))
                    return true
                }
                // Item 154: a column key never degrades into a
                // character key. With no adjacent column the
                // caret stays where it is.
                val t = adjacentColumnTarget(active, 1)
                logIme("dpad LEFT active=$active target=$t")
                if (t != null) moveTo(t)
                return true
            }
            KeyEvent.KEYCODE_DPAD_RIGHT -> {
                if (event.isCtrlPressed) {
                    moveTo(snapOutOfRuby(wordTarget(active, -1), -1))
                    return true
                }
                val t = adjacentColumnTarget(active, -1)
                logIme("dpad RIGHT active=$active target=$t")
                if (t != null) moveTo(t)
                return true
            }
            KeyEvent.KEYCODE_MOVE_HOME -> {
                moveTo(if (event.isCtrlPressed) 0 else columnBounds(active).first)
                return true
            }
            KeyEvent.KEYCODE_MOVE_END -> {
                moveTo(if (event.isCtrlPressed) editable.length else columnBounds(active).second)
                return true
            }
            KeyEvent.KEYCODE_FORWARD_DEL -> {
                clearComposingSpansKeepingText()
                if (event.isCtrlPressed) deleteWordAtCaret(forward = true)
                else deleteAfterCaret()
                notifyChanged()
                return true
            }
            KeyEvent.KEYCODE_TAB -> {
                clearComposingSpansKeepingText()
                val handler = scenarioTabHandler
                if (handler != null && handler(event.isShiftPressed)) {
                    return true
                }
                if (event.isShiftPressed) {
                    // Outdent: drop one indent unit from the caret's line.
                    var ls = active
                    while (ls > 0 && editable[ls - 1] != '\n') ls--
                    if (ls < editable.length &&
                        (editable[ls] == '\t' || editable[ls] == ' ' || editable[ls] == '　')) {
                        noteEdit(ls, 1, 0, "")
                        editable.delete(ls, ls + 1)
                        val na = if (active > ls) active - 1 else active
                        Selection.setSelection(editable, na)
                        selectionAnchor = na
                    }
                } else {
                    val (s0, e0) = viewSelRange()
                    noteEdit(s0, e0 - s0, 1, "\t")
                    editable.replace(s0, e0, "\t")
                    Selection.setSelection(editable, s0 + 1)
                    selectionAnchor = s0 + 1
                }
                notifyChanged()
                return true
            }
            KeyEvent.KEYCODE_ENTER -> {
                // Hardware keyboards (and IMEs forwarding the key event):
                // keep any composing text, then insert the newline ourselves.
                // The default View handling drops ENTER, so without this a
                // hardware Enter does nothing at all in the vertical editor.
                clearComposingSpansKeepingText()
                val enterHandler = scenarioEnterHandler
                if (enterHandler == null || !enterHandler()) {
                    insertNewlineAtCaret()
                    notifyChanged()
                }
                return true
            }
            KeyEvent.KEYCODE_DEL -> {
                // Same gap as ENTER: a hardware Backspace otherwise does nothing.
                clearComposingSpansKeepingText()
                if (event.isCtrlPressed) deleteWordAtCaret(forward = false)
                else deleteBeforeCaret()
                notifyChanged()
                return true
            }
            KeyEvent.KEYCODE_PAGE_DOWN -> {
                pageForward()
                moveCaretToVisibleEdge(forward = true, extend = extend)
                return true
            }
            KeyEvent.KEYCODE_PAGE_UP -> {
                pageBack()
                moveCaretToVisibleEdge(forward = false, extend = extend)
                return true
            }
        }
        return super.onKeyDown(keyCode, event)
    }
}
