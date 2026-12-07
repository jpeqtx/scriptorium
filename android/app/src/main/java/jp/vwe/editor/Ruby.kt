package jp.vwe.editor

/**
 * Aozora ruby notation parsing (spec item 69), a direct port
 * of tests/ruby_parse.py (battery passing).
 *
 *   explicit  ｜base《ruby》
 *   implicit  KANJI-RUN《ruby》
 *
 * A span's base characters stay ordinary visible text; the
 * notation marks (｜《》) and the ruby characters are hidden
 * in the vertical layout (they take no row) and the ruby is
 * drawn in the lane beside its base. Malformed notation is
 * not a span at all and renders as ordinary text.
 */
data class RubySpan(
    val baseStart: Int,
    val baseEnd: Int,   // ruby: index of 《 / bouten: first 》
    val rubyStart: Int,
    val rubyEnd: Int,   // index of 》 (bouten: the second 》)
    val explicit: Boolean,
    val kind: Int = KIND_RUBY
) {
    /** First hidden index of this span. */
    val spanStart: Int
        get() = when {
            kind == KIND_BOUTEN -> baseStart - 2
            explicit -> baseStart - 1
            else -> baseStart
        }

    fun shifted(delta: Int): RubySpan = RubySpan(
        baseStart + delta, baseEnd + delta,
        rubyStart + delta, rubyEnd + delta, explicit, kind
    )

    companion object {
        const val KIND_RUBY = 0
        const val KIND_BOUTEN = 1
    }
}

object Ruby {

    private const val MAX_BASE = 50
    private const val MAX_RUBY = 50

    private fun isKanji(ch: Char): Boolean =
        (ch in '㐀'..'鿿') || ch == '々'

    fun parse(text: CharSequence): List<RubySpan> {
        val spans = ArrayList<RubySpan>()
        val n = text.length
        var i = 0
        while (i < n) {
            val ch = text[i]
            if (ch == '《' && i + 1 < n && text[i + 1] == '《') {
                // Bouten: 《《base》》 — dots beside the base.
                val close = indexOfPair(text, i + 2)
                if (close != -1) {
                    val baseLen = close - (i + 2)
                    if (baseLen in 1..MAX_BASE &&
                        !containsNewline(text, i + 2, close) &&
                        !containsChar(text, i + 2, close, '《') &&
                        !containsChar(text, i + 2, close, '》')
                    ) {
                        spans.add(
                            RubySpan(
                                i + 2, close, close, close + 1,
                                false, RubySpan.KIND_BOUTEN
                            )
                        )
                        i = close + 2
                        continue
                    }
                }
                i++
                continue
            }
            if (ch == '｜') {
                val open = indexOf(text, '《', i + 1)
                val close = indexOf(text, '》', i + 1)
                if (open != -1 && close != -1 && open < close) {
                    val baseLen = open - (i + 1)
                    val rubyLen = close - (open + 1)
                    if (baseLen in 1..MAX_BASE && rubyLen in 1..MAX_RUBY &&
                        !containsNewline(text, i + 1, open) &&
                        !containsNewline(text, open + 1, close) &&
                        !containsChar(text, open + 1, close, '《')
                    ) {
                        spans.add(RubySpan(i + 1, open, open + 1, close, true))
                        i = close + 1
                        continue
                    }
                }
                i++
                continue
            }
            if (ch == '《') {
                var j = i - 1
                while (j >= 0 && isKanji(text[j])) j--
                val baseStart = j + 1
                val close = indexOf(text, '》', i + 1)
                if (close != -1 && baseStart < i &&
                    i - baseStart <= MAX_BASE
                ) {
                    val rubyLen = close - (i + 1)
                    if (rubyLen in 1..MAX_RUBY &&
                        !containsNewline(text, i + 1, close) &&
                        !containsChar(text, i + 1, close, '《') &&
                        (spans.isEmpty() || spans.last().rubyEnd < baseStart)
                    ) {
                        spans.add(RubySpan(baseStart, i, i + 1, close, false))
                        i = close + 1
                        continue
                    }
                }
                i++
                continue
            }
            i++
        }
        return spans
    }

    private fun indexOf(text: CharSequence, ch: Char, from: Int): Int {
        var i = from
        while (i < text.length) {
            if (text[i] == ch) return i
            i++
        }
        return -1
    }

    /** Index of the 》》 pair at or after [from], or -1. */
    private fun indexOfPair(text: CharSequence, from: Int): Int {
        var i = from
        while (i + 1 < text.length) {
            if (text[i] == '》' && text[i + 1] == '》') return i
            i++
        }
        return -1
    }

    private fun containsChar(text: CharSequence, from: Int, to: Int, ch: Char): Boolean {
        var i = from
        while (i < to) {
            if (text[i] == ch) return true
            i++
        }
        return false
    }

    private fun containsNewline(text: CharSequence, from: Int, to: Int): Boolean {
        var i = from
        while (i < to) {
            if (text[i] == '\n') return true
            i++
        }
        return false
    }
}
