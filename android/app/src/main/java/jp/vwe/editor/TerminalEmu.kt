package jp.vwe.editor

/**
 * A VT100/ANSI terminal screen model: the piece the
 * terminal needed before full-screen programs (vi,
 * less, top, tmux) could work. It consumes the decoded
 * text stream and maintains a character grid with a
 * cursor, a scroll region, an alternate screen and a
 * scrollback, where AnsiStrip only threw the control
 * sequences away. Attributes and colours are parsed and
 * ignored — the display is black on white — except the
 * cursor, whose position is reported so the screen can
 * draw it.
 *
 * Cells hold one character each as a string; a wide
 * (full-width) character occupies two cells, the second
 * holding "" so joins render it once. A combining mark
 * (width 0) is appended to the cell before the cursor.
 *
 * Mirrors tests/term_emu.py (battery passing, including
 * feeds split at every character).
 */
class TermEmu(colsIn: Int, rowsIn: Int) {

    var cols = colsIn.coerceAtLeast(4)
        private set
    var rows = rowsIn.coerceAtLeast(2)
        private set

    /** Device responses (cursor position reports, the
     *  device attributes answer) are written back to
     *  the session through here. */
    var respond: ((String) -> Unit)? = null

    private var lines: MutableList<MutableList<String>> = newLines()
    private var scrollback = ArrayDeque<String>()
    private var cx = 0
    private var cy = 0
    private var savedCx = 0
    private var savedCy = 0
    private var scrollTop = 0
    private var scrollBottom = rows - 1
    private var insertMode = false
    private var wrapPending = false
    private var cursorHidden = false
    private var altActive = false
    private var mainLines: MutableList<MutableList<String>>? = null
    private var mainCx = 0
    private var mainCy = 0

    // Escape sequence parser.
    private var state = GROUND
    private val csiParams = StringBuilder()
    private var csiPrivate = false

    private fun newLines(): MutableList<MutableList<String>> =
        MutableList(rows) { MutableList(cols) { " " } }

    // ---- the rendered text and cursor ----

    /** The visible text: scrollback lines above the
     *  screen in the normal screen, the screen alone in
     *  the alternate screen. Lines are right-trimmed;
     *  the cursor's line is padded so [cursorOffset]
     *  always names a real character. */
    fun renderText(): String {
        val out = ArrayList<String>()
        if (!altActive) out.addAll(scrollback)
        val base = out.size
        for (r in 0 until rows) out.add(renderLine(r))
        if (!cursorHidden) {
            val lineIdx = base + cy
            val rendered = out[lineIdx]
            val need = cursorStringIndex(cy, cx) + 1
            if (rendered.length < need) {
                out[lineIdx] = rendered.padEnd(need, ' ')
            }
        }
        return out.joinToString("\n")
    }

    /** Where the cursor sits in [renderText] as a
     *  character offset, or -1 while it is hidden. */
    fun cursorOffset(): Int {
        if (cursorHidden) return -1
        var off = 0
        if (!altActive) {
            for (line in scrollback) off += line.length + 1
        }
        for (r in 0 until cy) off += renderLine(r).length + 1
        return off + cursorStringIndex(cy, cx)
    }

    private fun renderLine(r: Int): String {
        val sb = StringBuilder()
        for (cell in lines[r]) sb.append(cell)
        return sb.toString().trimEnd(' ')
    }

    /** The string index of cell [x] in line [y]'s
     *  rendered form: a wide character counts once, its
     *  empty second cell not at all. A cursor resting on
     *  a wide character's second cell points at the
     *  character itself. */
    private fun cursorStringIndex(y: Int, x: Int): Int {
        var idx = 0
        var cell = 0
        val line = lines[y]
        while (cell < x && cell < cols) {
            idx += line[cell].length
            cell++
        }
        if (cell < cols && line[cell].isEmpty() && cell > 0) idx--
        return idx
    }

    // ---- input ----

    fun feed(text: String) {
        for (ch in text) step(ch)
    }

    private fun step(ch: Char) {
        when (state) {
            GROUND -> ground(ch)
            ESC_STATE -> {
                state = escDispatch(ch)
            }
            CSI -> {
                val o = ch.code
                when {
                    ch == '?' && csiParams.isEmpty() && !csiPrivate ->
                        csiPrivate = true
                    o in 0x30..0x3F -> csiParams.append(ch)
                    o in 0x20..0x2F -> state = CSI_INTER
                    o in 0x40..0x7E -> {
                        csiDispatch(ch)
                        state = GROUND
                    }
                    else -> state = GROUND // malformed; drop it
                }
            }
            CSI_INTER -> {
                val o = ch.code
                when {
                    o in 0x20..0x2F -> {
                        // intermediate characters (the
                        // space in "CSI 2 q", cursor style):
                        // consumed, the sequence's meaning
                        // is not tracked
                    }
                    o in 0x40..0x7E -> {
                        csiDispatch(ch)
                        state = GROUND
                    }
                    else -> state = GROUND
                }
            }
            STRING_OSC -> {
                if (ch == BEL) state = GROUND
                else if (ch == ESC) state = STRING_ESC_OSC
            }
            STRING_OTHER -> {
                if (ch == ESC) state = STRING_ESC_OTHER
            }
            STRING_ESC_OSC -> {
                // ST ends the string. Anything else means
                // the ESC began a new escape sequence
                // (the string is abandoned), so the
                // character is handled as one.
                state = if (ch == '\\') GROUND else escDispatch(ch)
            }
            STRING_ESC_OTHER -> {
                // DCS and its kin end only at ST; an ESC
                // followed by anything else is string
                // content and the string goes on.
                state = if (ch == '\\') GROUND else STRING_OTHER
            }
            CHARSET -> state = GROUND
            HASH -> state = GROUND
        }
    }

    /** The state after an ESC and the character [ch]:
     *  shared by a fresh escape and by an OSC string an
     *  ESC interrupted. */
    private fun escDispatch(ch: Char): Int = when (ch) {
        '[' -> {
            csiParams.setLength(0)
            csiPrivate = false
            CSI
        }
        ']' -> STRING_OSC
        'P', 'X', '^', '_' -> STRING_OTHER
        '(', ')', '*', '+' -> CHARSET
        '#' -> HASH
        else -> {
            escCommand(ch)
            GROUND
        }
    }

    private fun ground(ch: Char) {
        when (ch) {
            ESC -> state = ESC_STATE
            '\n', '\u000B', '\u000C' -> {
                wrapPending = false
                lineFeed()
            }
            '\r' -> {
                cx = 0
                wrapPending = false
            }
            '\b' -> {
                cx = maxOf(0, cx - 1)
                wrapPending = false
            }
            '\t' -> {
                cx = minOf((cx / 8 + 1) * 8, cols - 1)
                wrapPending = false
            }
            BEL, '\u0000' -> {
                // rung and dropped
            }
            else -> {
                if (ch.code >= 0x20) putChar(ch)
            }
        }
    }

    private fun escCommand(ch: Char) {
        when (ch) {
            '7' -> {
                savedCx = cx
                savedCy = cy
            }
            '8' -> {
                cx = savedCx.coerceIn(0, cols - 1)
                cy = savedCy.coerceIn(0, rows - 1)
                wrapPending = false
            }
            'D' -> {
                wrapPending = false
                lineFeed()
            }
            'E' -> {
                cx = 0
                wrapPending = false
                lineFeed()
            }
            'M' -> {
                wrapPending = false
                reverseIndex()
            }
            'c' -> reset()
            else -> {
                // =, >, H and the rest: accepted, ignored
            }
        }
    }

    private fun reset() {
        lines = newLines()
        scrollback.clear()
        cx = 0
        cy = 0
        savedCx = 0
        savedCy = 0
        scrollTop = 0
        scrollBottom = rows - 1
        insertMode = false
        wrapPending = false
        cursorHidden = false
        altActive = false
        mainLines = null
    }

    // ---- screen mechanics ----

    private fun lineFeed() {
        if (cy == scrollBottom) scrollUpRegion(1)
        else if (cy < rows - 1) cy++
    }

    private fun reverseIndex() {
        if (cy == scrollTop) scrollDownRegion(1)
        else if (cy > 0) cy--
    }

    private fun scrollUpRegion(n: Int) {
        repeat(n) {
            val gone = lines.removeAt(scrollTop)
            if (scrollTop == 0 && !altActive) {
                scrollback.addLast(renderCells(gone))
                while (scrollback.size > SCROLLBACK_MAX) {
                    scrollback.removeFirst()
                }
            }
            lines.add(scrollBottom, MutableList(cols) { " " })
        }
    }

    private fun scrollDownRegion(n: Int) {
        repeat(n) {
            lines.removeAt(scrollBottom)
            lines.add(scrollTop, MutableList(cols) { " " })
        }
    }

    private fun renderCells(line: List<String>): String {
        val sb = StringBuilder()
        for (cell in line) sb.append(cell)
        return sb.toString().trimEnd(' ')
    }

    private fun putChar(ch: Char) {
        val w = charWidth(ch)
        if (w == 0) {
            // A combining mark joins the cell before the
            // cursor (the last cell when a wrap is
            // pending); with nothing before it, it is
            // dropped.
            val tx = if (wrapPending) cols - 1 else cx - 1
            if (tx >= 0) {
                val line = lines[cy]
                var target = tx
                if (line[target].isEmpty() && target > 0) target--
                line[target] = line[target] + ch
            }
            return
        }
        if (wrapPending) {
            cx = 0
            lineFeed()
            wrapPending = false
        }
        if (w == 2 && cx == cols - 1) {
            // No room for a wide character: blank the
            // last cell and wrap first.
            lines[cy][cx] = " "
            cx = 0
            lineFeed()
        }
        if (insertMode) {
            val line = lines[cy]
            var i = cols - 1
            while (i >= cx + w) {
                line[i] = line[i - w]
                i--
            }
            for (k in 0 until w) line[cx + k] = " "
            // The shift may have split a wide character
            // at either edge; repair both.
            fixWideEdges(line)
        }
        lines[cy][cx] = ch.toString()
        if (w == 2) lines[cy][cx + 1] = ""
        cx += w
        if (cx >= cols) {
            cx = cols - 1
            wrapPending = true
        }
    }

    /** wcwidth, approximately: the ranges the mirror
     *  test pins down. 0 = combining, 2 = wide, else 1. */
    private fun charWidth(ch: Char): Int {
        val o = ch.code
        if (o < 0x20) return 0
        if (o in 0x300..0x36F || o in 0x483..0x489 ||
            o in 0x591..0x5BD || o == 0x5BF ||
            o in 0x610..0x61A || o in 0x64B..0x65F ||
            o == 0x670 || o in 0x20D0..0x20F0 ||
            o in 0xFE20..0xFE2F
        ) return 0
        if (o in 0x1100..0x115F || o in 0x2E80..0x303E ||
            o in 0x3041..0x33FF || o in 0x3400..0x4DBF ||
            o in 0x4E00..0x9FFF || o in 0xA000..0xA4CF ||
            o in 0xAC00..0xD7A3 || o in 0xF900..0xFAFF ||
            o in 0xFE30..0xFE6F || o in 0xFF00..0xFF60 ||
            o in 0xFFE0..0xFFE6
        ) return 2
        if (ch.code > 0xFFFF) return 1 // surrogate halves; see feed note
        return 1
    }

    // ---- CSI ----

    private fun csiDispatch(final: Char) {
        val raw = csiParams.toString()
        val parts = raw.split(';')
        fun p(i: Int, default: Int): Int {
            val v = parts.getOrNull(i)?.toIntOrNull()
            return if (v == null || v == 0) default else v
        }
        fun p0(i: Int): Int = parts.getOrNull(i)?.toIntOrNull() ?: 0
        when (final) {
            'A' -> {
                cy = maxOf(0, cy - p(0, 1))
                wrapPending = false
            }
            'B', 'e' -> {
                cy = minOf(rows - 1, cy + p(0, 1))
                wrapPending = false
            }
            'C', 'a' -> {
                cx = minOf(cols - 1, cx + p(0, 1))
                wrapPending = false
            }
            'D' -> {
                cx = maxOf(0, cx - p(0, 1))
                wrapPending = false
            }
            'E' -> {
                cy = minOf(rows - 1, cy + p(0, 1))
                cx = 0
                wrapPending = false
            }
            'F' -> {
                cy = maxOf(0, cy - p(0, 1))
                cx = 0
                wrapPending = false
            }
            'G', '`' -> {
                cx = (p(0, 1) - 1).coerceIn(0, cols - 1)
                wrapPending = false
            }
            'H', 'f' -> {
                cy = (p(0, 1) - 1).coerceIn(0, rows - 1)
                cx = (p(1, 1) - 1).coerceIn(0, cols - 1)
                wrapPending = false
            }
            'I' -> repeat(p(0, 1)) {
                cx = minOf((cx / 8 + 1) * 8, cols - 1)
            }
            'Z' -> repeat(p(0, 1)) {
                cx = maxOf(((cx - 1) / 8) * 8, 0)
            }
            'J' -> eraseInDisplay(p0(0))
            'K' -> eraseInLine(p0(0))
            'L' -> insertLines(p(0, 1))
            'M' -> deleteLines(p(0, 1))
            'P' -> deleteChars(p(0, 1))
            '@' -> insertChars(p(0, 1))
            'X' -> eraseChars(p(0, 1))
            'S' -> scrollUpRegion(p(0, 1))
            'T' -> scrollDownRegion(p(0, 1))
            'd' -> {
                cy = (p(0, 1) - 1).coerceIn(0, rows - 1)
                wrapPending = false
            }
            'r' -> {
                val t = p(0, 1) - 1
                val b = p(1, rows) - 1
                if (t < b) {
                    scrollTop = t.coerceIn(0, rows - 1)
                    scrollBottom = b.coerceIn(0, rows - 1)
                } else {
                    scrollTop = 0
                    scrollBottom = rows - 1
                }
                cx = 0
                cy = 0
                wrapPending = false
            }
            's' -> {
                savedCx = cx
                savedCy = cy
            }
            'u' -> {
                cx = savedCx.coerceIn(0, cols - 1)
                cy = savedCy.coerceIn(0, rows - 1)
                wrapPending = false
            }
            'h', 'l' -> setMode(final == 'h', p0(0), parts)
            'n' -> {
                when (p0(0)) {
                    5 -> respond?.invoke("\u001B[0n")
                    6 -> respond?.invoke("\u001B[${cy + 1};${cx + 1}R")
                }
            }
            'c' -> {
                if (p0(0) == 0) respond?.invoke("\u001B[?1;2c")
            }
            else -> {
                // m (attributes) and everything else:
                // parsed, accepted, not rendered.
            }
        }
    }

    private fun setMode(on: Boolean, first: Int, parts: List<String>) {
        for (part in parts) {
            val mode = part.toIntOrNull() ?: continue
            if (!csiPrivate) {
                if (mode == 4) insertMode = on
                continue
            }
            when (mode) {
                25 -> cursorHidden = !on
                1049 -> {
                    if (on) {
                        savedCx = cx
                        savedCy = cy
                        enterAlt()
                    } else {
                        exitAlt()
                        cx = savedCx.coerceIn(0, cols - 1)
                        cy = savedCy.coerceIn(0, rows - 1)
                    }
                }
                1047, 47 -> {
                    if (on) enterAlt() else exitAlt()
                }
                else -> {
                    // ?7 wrap, ?1 keys, ?6 origin, ?12,
                    // ?2004 paste and the rest: accepted.
                }
            }
        }
    }

    private fun enterAlt() {
        if (altActive) return
        mainLines = lines
        mainCx = cx
        mainCy = cy
        lines = newLines()
        cx = 0
        cy = 0
        wrapPending = false
        altActive = true
    }

    private fun exitAlt() {
        if (!altActive) return
        lines = mainLines ?: newLines()
        mainLines = null
        cx = mainCx
        cy = mainCy
        wrapPending = false
        altActive = false
    }

    private fun eraseInDisplay(mode: Int) {
        when (mode) {
            0 -> {
                eraseInLine(0)
                for (r in cy + 1 until rows) blankLine(r)
            }
            1 -> {
                eraseInLine(1)
                for (r in 0 until cy) blankLine(r)
            }
            2 -> for (r in 0 until rows) blankLine(r)
            3 -> scrollback.clear()
        }
    }

    private fun eraseInLine(mode: Int) {
        val line = lines[cy]
        when (mode) {
            0 -> for (i in cx until cols) line[i] = " "
            1 -> for (i in 0..cx) line[i] = " "
            2 -> {
                blankLine(cy)
                return
            }
        }
        // Erasing one half of a wide character erases
        // the other half too.
        fixWideEdges(line)
    }

    private fun blankLine(r: Int) {
        lines[r] = MutableList(cols) { " " }
    }

    private fun insertLines(n: Int) {
        if (cy < scrollTop || cy > scrollBottom) return
        repeat(n) {
            lines.removeAt(scrollBottom)
            lines.add(cy, MutableList(cols) { " " })
        }
        wrapPending = false
    }

    private fun deleteLines(n: Int) {
        if (cy < scrollTop || cy > scrollBottom) return
        repeat(n) {
            lines.removeAt(cy)
            lines.add(scrollBottom, MutableList(cols) { " " })
        }
        wrapPending = false
    }

    private fun deleteChars(n: Int) {
        val line = lines[cy]
        var i = cx
        while (i < cols) {
            line[i] = if (i + n < cols) line[i + n] else " "
            i++
        }
        fixWideEdges(line)
        wrapPending = false
    }

    private fun insertChars(n: Int) {
        val line = lines[cy]
        var i = cols - 1
        while (i >= cx) {
            line[i] = if (i - n >= cx) line[i - n] else " "
            i--
        }
        fixWideEdges(line)
        wrapPending = false
    }

    private fun eraseChars(n: Int) {
        val line = lines[cy]
        for (i in cx until minOf(cols, cx + n)) line[i] = " "
        fixWideEdges(line)
        wrapPending = false
    }

    /** After shifting a line's cells, a wide character
     *  may be split at either edge of the shift: blank a
     *  head whose tail vanished and a tail whose head
     *  vanished. */
    private fun fixWideEdges(line: MutableList<String>) {
        for (i in 0 until cols) {
            if (line[i].isEmpty()) {
                val headOk = i > 0 && charWidth(
                    line[i - 1].firstOrNull() ?: ' '
                ) == 2
                if (!headOk) line[i] = " "
            }
        }
        for (i in 0 until cols - 1) {
            if (line[i].length == 1 &&
                charWidth(line[i][0]) == 2 && line[i + 1] != ""
            ) {
                line[i] = " "
            }
        }
    }

    // ---- resize ----

    /** A new screen size. No reflow: lines keep their
     *  rows, cells are truncated or padded at the right,
     *  a wide character cut in half is blanked, and the
     *  scroll region resets to the full screen. The
     *  scrollback is kept. */
    fun resize(newCols: Int, newRows: Int) {
        val c = newCols.coerceAtLeast(4)
        val r = newRows.coerceAtLeast(2)
        if (c == cols && r == rows) return
        fun fit(src: MutableList<MutableList<String>>):
            MutableList<MutableList<String>> {
            val out = MutableList(r) { MutableList(c) { " " } }
            for (y in 0 until minOf(r, src.size)) {
                val line = src[y]
                for (x in 0 until minOf(c, line.size)) {
                    out[y][x] = line[x]
                }
                if (c < line.size && c > 0 && out[y][c - 1].length == 1 &&
                    charWidth(out[y][c - 1][0]) == 2
                ) {
                    out[y][c - 1] = " "
                }
                if (c < cols && out[y].getOrNull(c - 1) == " " &&
                    line.getOrNull(c)?.isEmpty() == true && c >= 2 &&
                    out[y][c - 2].length == 1 &&
                    charWidth(out[y][c - 2][0]) == 2
                ) {
                    out[y][c - 2] = " "
                }
            }
            return out
        }
        lines = fit(lines)
        mainLines = mainLines?.let { fit(it) }
        cols = c
        rows = r
        cx = cx.coerceIn(0, cols - 1)
        cy = cy.coerceIn(0, rows - 1)
        mainCx = mainCx.coerceIn(0, cols - 1)
        mainCy = mainCy.coerceIn(0, rows - 1)
        savedCx = savedCx.coerceIn(0, cols - 1)
        savedCy = savedCy.coerceIn(0, rows - 1)
        scrollTop = 0
        scrollBottom = rows - 1
        wrapPending = false
    }

    companion object {
        private const val GROUND = 0
        private const val ESC_STATE = 1
        private const val CSI = 2
        private const val STRING_OSC = 3
        private const val STRING_OTHER = 4
        private const val STRING_ESC_OSC = 5
        private const val STRING_ESC_OTHER = 6
        private const val CHARSET = 7
        private const val HASH = 8
        private const val CSI_INTER = 9

        private const val ESC = '\u001B'
        private const val BEL = '\u0007'

        private const val SCROLLBACK_MAX = 1000
    }
}
