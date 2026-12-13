package jp.vwe.editor

/**
 * Aozora Bunko notation to XHTML, for the Aozora reader
 * (items 216, 218, 220, 224). The construction follows
 * the existing parsers' common shape — decode, tokenise,
 * resolve forward-reference annotations into ranges, then
 * emit semantic XHTML — and the result is typeset by the
 * same WebView surface as the e-book reader, so fonts,
 * bold, spacing, ruby and page turning behave the same
 * in both modes. The UI is SCRIPTORIUM's; the notation
 * handling imitates the other Aozora apps, as YNGMT
 * allowed.
 *
 * Priority notations: ruby, page breaks, indent and
 * bottom alignment, headings (which also make the table
 * of contents), bouten and underline, bold and italic,
 * tate-chu-yoko, character size, images at the place
 * referred to, and gaiji with a Unicode code. Unknown
 * annotations are dropped and the text stands, so an old
 * or provisional notation never breaks the page.
 */
object AozoraConvert {

    class Result(
        val title: String,
        val author: String,
        val html: String,
        val toc: List<TocEntry>
    )

    private val annotationRe = Regex("［＃([^］]*)］")
    private val rubyRe = Regex("｜([^《｜]+)《([^》]+)》")
    private val boutenRe = Regex("《《([^》]+)》》")

    fun convert(text: String): Result {
        val lines = text.replace("\r\n", "\n").replace('\r', '\n').split('\n')
        // A header exists only when the symbol explanation
        // or its dashed rule follows near the top; a plain
        // text without one must not lose its first lines
        // to a supposed title and author.
        val hasHeader = lines.take(14).any {
            it.trim().startsWith("---") ||
                it.contains("【テキスト中に現れる記号")
        }
        var i = 0
        // Header: title and author, then the symbol
        // explanation between dashed rules.
        val header = mutableListOf<String>()
        while (hasHeader && i < lines.size) {
            val line = lines[i].trim()
            if (line.startsWith("---") || line.startsWith("【テキスト中に現れる記号")) break
            if (line.isNotEmpty()) header.add(line)
            i++
            if (header.size >= 2 && line.isEmpty()) break
            if (i > 12) break
        }
        // Skip the symbol explanation block.
        if (i < lines.size && (lines[i].trim().startsWith("---") ||
                lines[i].contains("【テキスト中に現れる記号"))
        ) {
            var dashes = 0
            while (i < lines.size) {
                val line = lines[i].trim()
                if (line.startsWith("---")) {
                    dashes++
                    i++
                    if (dashes >= 2) break
                    continue
                }
                i++
            }
        }
        val title = header.getOrElse(0) { "" }
        val author = header.getOrElse(1) { "" }

        // Tail: bibliographic information from 底本： on.
        var bodyEnd = lines.size
        for (j in i until lines.size) {
            if (lines[j].trimStart().startsWith("底本：") ||
                lines[j].trimStart().startsWith("底本:")
            ) {
                bodyEnd = j
                break
            }
        }

        val toc = mutableListOf<TocEntry>()
        val out = StringBuilder()
        out.append("<html><head><title>")
            .append(ReaderCss.escapeHtml(title))
            .append("</title></head><body>")
        if (title.isNotEmpty()) {
            out.append("<h1 class=\"sreader-center\">")
                .append(ReaderCss.escapeHtml(title)).append("</h1>")
        }
        if (author.isNotEmpty()) {
            out.append("<p class=\"sreader-center\">")
                .append(ReaderCss.escapeHtml(author)).append("</p>")
        }

        // Block contexts: indent / bottom / bold / italic /
        // size / heading level, opened and closed by
        // ここから… / ここで…終わり annotations.
        val blocks = mutableListOf<String>()
        var headingSeq = 0

        fun blockOpenTags(): String = blocks.joinToString("") { ctx ->
            when {
                ctx.startsWith("jisage:") -> {
                    val n = ctx.removePrefix("jisage:")
                    "<div class=\"sreader-jisage\" style=\"margin-inline-start:${n}em\">"
                }
                ctx == "chitsuki" -> "<div class=\"sreader-chitsuki\">"
                ctx == "bold" -> "<div style=\"font-weight:700\">"
                ctx == "italic" -> "<div style=\"font-style:italic\">"
                ctx == "large" -> "<div class=\"sreader-large\">"
                ctx == "small" -> "<div class=\"sreader-small\">"
                else -> "<div>"
            }
        }
        fun blockCloseTags(): String = "</div>".repeat(blocks.size)

        var paragraph = StringBuilder()
        fun flushParagraph() {
            val raw = paragraph.toString().trim()
            paragraph = StringBuilder()
            if (raw.isEmpty()) return
            // A whole-line forward heading:
            // 見出し文［＃「見出し文」は大見出し］
            val headingMatch = Regex(
                "^(.+?)［＃「(.+?)」は(大|中|小)見出し］$"
            ).find(raw)
            if (headingMatch != null &&
                headingMatch.groupValues[1].trim() ==
                headingMatch.groupValues[2].trim()
            ) {
                val level = when (headingMatch.groupValues[3]) {
                    "大" -> 1
                    "中" -> 2
                    else -> 3
                }
                val label = headingMatch.groupValues[1].trim()
                val id = "aozora-h-${headingSeq++}"
                toc.add(TocEntry(label, 0, id))
                out.append(blockOpenTags())
                    .append("<h").append(level)
                    .append(" id=\"").append(id).append("\">")
                    .append(inline(label))
                    .append("</h").append(level).append(">")
                    .append(blockCloseTags())
                return
            }
            // Heading block context.
            val headingCtx = blocks.lastOrNull { it.startsWith("heading:") }
            if (headingCtx != null) {
                val level = headingCtx.removePrefix("heading:").toIntOrNull() ?: 2
                val id = "aozora-h-${headingSeq++}"
                val label = stripNotation(raw)
                toc.add(TocEntry(label, 0, id))
                out.append("<h").append(level)
                    .append(" id=\"").append(id).append("\">")
                    .append(inline(raw))
                    .append("</h").append(level).append(">")
                return
            }
            // Line-level indent / bottom alignment.
            var text2 = raw
            var style = ""
            var cls = ""
            val jisage = Regex("^［＃([0-9０-９]+)字下げ］").find(text2)
            if (jisage != null) {
                val n = zenkakuDigits(jisage.groupValues[1])
                style = "margin-inline-start:${n}em"
                text2 = text2.removePrefix(jisage.value)
            }
            val chitsuki = Regex("［＃地付き］$").find(text2)
            val chiage = Regex("［＃地から([0-9０-９]+)字上げ］$").find(text2)
            if (chitsuki != null) {
                cls = "sreader-chitsuki"
                text2 = text2.removeSuffix(chitsuki.value)
            } else if (chiage != null) {
                val n = zenkakuDigits(chiage.groupValues[1])
                cls = "sreader-chitsuki"
                style = (if (style.isEmpty()) "" else "$style;") +
                    "margin-inline-end:${n}em"
                text2 = text2.removeSuffix(chiage.value)
            }
            out.append(blockOpenTags())
            out.append("<p")
            if (cls.isNotEmpty()) out.append(" class=\"").append(cls).append("\"")
            if (style.isNotEmpty()) out.append(" style=\"").append(style).append("\"")
            out.append(">").append(inline(text2.trim())).append("</p>")
            out.append(blockCloseTags())
        }

        var idx = i
        while (idx < bodyEnd) {
            val line = lines[idx]
            val trimmed = line.trim()
            idx++
            if (trimmed.isEmpty()) {
                flushParagraph()
                continue
            }
            // Block open/close and page-break lines stand
            // alone; anything else joins the paragraph.
            val solo = annotationRe.matchEntire(trimmed)
            if (solo != null) {
                val note = solo.groupValues[1]
                when {
                    note == "改ページ" || note == "改丁" || note == "改段" -> {
                        flushParagraph()
                        out.append("<div class=\"sreader-pagebreak\"></div>")
                    }
                    note.startsWith("ここから") -> {
                        flushParagraph()
                        blockContext(note.removePrefix("ここから"))
                            ?.let { blocks.add(it) }
                    }
                    note.startsWith("ここで") && note.endsWith("終わり") -> {
                        flushParagraph()
                        val what = note.removePrefix("ここで")
                            .removeSuffix("終わり")
                        val ctx = blockContext(what)
                        if (ctx != null) {
                            val at = blocks.lastIndexOf(ctx)
                            if (at >= 0) blocks.removeAt(at)
                        } else if (blocks.isNotEmpty()) {
                            blocks.removeAt(blocks.lastIndex)
                        }
                    }
                    else -> {
                        // A lone annotation line of another
                        // kind (image, etc.) goes through the
                        // inline path as its own paragraph.
                        flushParagraph()
                        paragraph.append(trimmed)
                        flushParagraph()
                    }
                }
                continue
            }
            if (paragraph.isNotEmpty()) paragraph.append('\n')
            paragraph.append(line.trimStart('　', ' '))
        }
        flushParagraph()

        if (bodyEnd < lines.size) {
            out.append("<div class=\"sreader-pagebreak\"></div>")
            out.append("<h2>書誌情報</h2>")
            for (j in bodyEnd until lines.size) {
                val line = lines[j].trim()
                if (line.isEmpty()) continue
                out.append("<p class=\"no-indent\">")
                    .append(inline(line)).append("</p>")
            }
        }
        out.append("</body></html>")
        return Result(title, author, out.toString(), toc)
    }

    private fun blockContext(what: String): String? = when {
        what.matches(Regex("[0-9０-９]+字下げ")) ->
            "jisage:" + zenkakuDigits(what.removeSuffix("字下げ"))
        what == "地付き" || what == "地寄せ" -> "chitsuki"
        what == "太字" -> "bold"
        what == "斜体" -> "italic"
        what == "大きな文字" -> "large"
        what == "小さな文字" -> "small"
        what == "大見出し" -> "heading:1"
        what == "中見出し" -> "heading:2"
        what == "小見出し" -> "heading:3"
        what == "字下げ" -> "jisage:1"
        else -> null
    }

    private fun zenkakuDigits(s: String): Int =
        s.map { c -> if (c in '０'..'９') '0' + (c - '０') else c }
            .joinToString("").toIntOrNull() ?: 1

    private fun stripNotation(raw: String): String =
        annotationRe.replace(raw, "")
            .replace(rubyRe, "$1")
            .replace("｜", "")
            .trim()

    /**
     * Inline conversion of one paragraph: forward-reference
     * ranges first, then ruby, bouten, gaiji, images and
     * the remaining annotations.
     */
    fun inline(rawIn: String): String {
        var raw = rawIn
        // Forward-reference annotations:
        // 言葉［＃「言葉」に傍点］ / ［＃「言葉」は太字］
        data class Range(val start: Int, val end: Int, val open: String, val close: String)
        val ranges = mutableListOf<Range>()
        val forwardRe = Regex("［＃「([^」]+)」(に|は)([^］]+)］")
        while (true) {
            val m = forwardRe.find(raw) ?: break
            val target = m.groupValues[1]
            val kind = m.groupValues[3]
            val style = forwardStyle(kind)
            val before = raw.substring(0, m.range.first)
            val at = before.lastIndexOf(target)
            raw = before + raw.substring(m.range.last + 1)
            if (style != null && at >= 0) {
                ranges.add(Range(at, at + target.length, style.first, style.second))
            }
        }
        // Apply ranges outermost-first by nesting segments.
        val sorted = ranges.sortedWith(
            compareBy<Range> { it.start }.thenByDescending { it.end }
        )
        val sb = StringBuilder()
        var pos = 0
        val openStack = mutableListOf<Range>()
        fun closeUntil(upto: Int) {
            while (openStack.isNotEmpty() && openStack.last().end <= upto) {
                val r = openStack.removeAt(openStack.lastIndex)
                sb.append(inlinePlain(raw.substring(pos, r.end)))
                pos = r.end
                sb.append(r.close)
            }
        }
        for (r in sorted) {
            if (r.start < pos) continue // overlapping range: keep the first
            closeUntil(r.start)
            if (r.start > pos) {
                sb.append(inlinePlain(raw.substring(pos, r.start)))
                pos = r.start
            }
            sb.append(r.open)
            openStack.add(r)
        }
        closeUntil(raw.length)
        if (pos < raw.length) sb.append(inlinePlain(raw.substring(pos)))
        return sb.toString()
    }

    private fun forwardStyle(kind: String): Pair<String, String>? = when {
        kind.contains("白ゴマ傍点") || kind.contains("白丸傍点") ->
            "<span class=\"sreader-bouten-open\">" to "</span>"
        kind.contains("傍点") ->
            "<span class=\"sreader-bouten\">" to "</span>"
        kind.contains("左に傍線") ->
            "<span style=\"text-decoration: underline; text-underline-position: left\">" to "</span>"
        kind.contains("傍線") ->
            "<span style=\"text-decoration: underline; text-underline-position: right\">" to "</span>"
        kind == "太字" -> "<strong>" to "</strong>"
        kind == "斜体" -> "<em>" to "</em>"
        kind == "縦中横" -> "<span class=\"sreader-tcy\">" to "</span>"
        kind.contains("大きな文字") ->
            "<span class=\"sreader-large\">" to "</span>"
        kind.contains("小さな文字") ->
            "<span class=\"sreader-small\">" to "</span>"
        kind.contains("見出し") -> null // handled at line level
        else -> null
    }

    /** Ruby, bouten, gaiji, images and leftover
     *  annotations in a plain segment. */
    private fun inlinePlain(segmentIn: String): String {
        var s = segmentIn
        val out = StringBuilder()
        var i = 0
        while (i < s.length) {
            val rest = s.substring(i)
            val ruby = rubyRe.find(rest)
            val bouten = boutenRe.find(rest)
            val note = annotationRe.find(rest)
            val gaiji = Regex("※［＃([^］]*)］").find(rest)
            // Implicit ruby: 漢字《かんじ》 without ｜.
            val implicit = Regex("《([^》]+)》").find(rest)
            val candidates = listOfNotNull(
                ruby?.let { it.range.first to "ruby" },
                bouten?.let { it.range.first to "bouten" },
                gaiji?.let { it.range.first to "gaiji" },
                note?.let { it.range.first to "note" },
                implicit?.let { it.range.first to "implicit" }
            ).sortedBy { it.first }
            if (candidates.isEmpty()) {
                out.append(ReaderCss.escapeHtml(rest))
                break
            }
            val (at, kind) = candidates.first()
            when (kind) {
                "ruby" -> {
                    out.append(ReaderCss.escapeHtml(rest.substring(0, at)))
                    out.append("<ruby>")
                        .append(ReaderCss.escapeHtml(ruby!!.groupValues[1]))
                        .append("<rt>")
                        .append(ReaderCss.escapeHtml(ruby.groupValues[2]))
                        .append("</rt></ruby>")
                    i += ruby.range.last + 1
                }
                "bouten" -> {
                    out.append(ReaderCss.escapeHtml(rest.substring(0, at)))
                    out.append("<span class=\"sreader-bouten\">")
                        .append(ReaderCss.escapeHtml(bouten!!.groupValues[1]))
                        .append("</span>")
                    i += bouten.range.last + 1
                }
                "gaiji" -> {
                    out.append(ReaderCss.escapeHtml(rest.substring(0, at)))
                    out.append(gaijiHtml(gaiji!!.groupValues[1]))
                    i += gaiji.range.last + 1
                }
                "note" -> {
                    out.append(ReaderCss.escapeHtml(rest.substring(0, at)))
                    out.append(noteHtml(note!!.groupValues[1]))
                    i += note.range.last + 1
                }
                else -> { // implicit ruby
                    val before = rest.substring(0, at)
                    val parent = parentRun(before)
                    if (parent.isEmpty()) {
                        out.append(ReaderCss.escapeHtml(rest.substring(0, at + 1)))
                        i += at + 1
                    } else {
                        out.append(
                            ReaderCss.escapeHtml(
                                before.substring(0, before.length - parent.length)
                            )
                        )
                        out.append("<ruby>")
                            .append(ReaderCss.escapeHtml(parent))
                            .append("<rt>")
                            .append(ReaderCss.escapeHtml(implicit!!.groupValues[1]))
                            .append("</rt></ruby>")
                        i += implicit.range.last + 1
                    }
                }
            }
        }
        return out.toString()
    }

    /** The parent text of an implicit ruby: the run of
     *  kanji (or katakana, or alphanumerics) right before
     *  the 《, per the Aozora rules. */
    private fun parentRun(before: String): String {
        if (before.isEmpty()) return ""
        fun cls(c: Char): Int = when {
            c in '一'..'鿿' || c in '㐀'..'䶿' || c == '々' || c == '〆' -> 1
            c in 'ァ'..'ヶ' || c == 'ー' -> 2
            c.isLetterOrDigit() -> 3
            else -> 0
        }
        val last = cls(before.last())
        if (last == 0) return ""
        var start = before.length
        while (start > 0 && cls(before[start - 1]) == last) start--
        return before.substring(start)
    }

    private fun gaijiHtml(note: String): String {
        val unicode = Regex("U\\+([0-9A-Fa-f]{4,6})").find(note)
        if (unicode != null) {
            val cp = unicode.groupValues[1].toIntOrNull(16)
            if (cp != null && cp in 0..0x10FFFF) {
                val ch = String(Character.toChars(cp))
                return "<span class=\"sreader-gaiji\">" +
                    ReaderCss.escapeHtml(ch) + "</span>"
            }
        }
        // 面区点 and other forms without a Unicode code:
        // show the geta mark and keep the annotation as
        // the title, rather than dropping the character.
        return "<span class=\"sreader-gaiji\" title=\"" +
            ReaderCss.escapeHtml(note) + "\">〓</span>"
    }

    private fun noteHtml(note: String): String {
        // Image: ［＃挿絵（file.png）入る］ and friends.
        val image = Regex("（([^）]+\\.(?:png|jpe?g|gif|webp|svg))）", RegexOption.IGNORE_CASE)
            .find(note)
        if (image != null && note.contains("入る")) {
            val src = image.groupValues[1]
            val caption = note.substringBefore('（').trim()
                .removePrefix("挿絵").trim()
            val sb = StringBuilder()
            sb.append("<figure><img src=\"")
                .append(ReaderCss.escapeHtml(src))
                .append("\" alt=\"")
                .append(ReaderCss.escapeHtml(caption))
                .append("\">")
            if (caption.isNotEmpty()) {
                sb.append("<figcaption>")
                    .append(ReaderCss.escapeHtml(caption))
                    .append("</figcaption>")
            }
            sb.append("</figure>")
            return sb.toString()
        }
        return when {
            note == "改ページ" || note == "改丁" || note == "改段" ->
                "<span class=\"sreader-pagebreak\"></span>"
            note == "割り注" -> "<span class=\"sreader-small\">（"
            note == "割り注終わり" -> "）</span>"
            else -> "" // unknown annotation: text stands
        }
    }
}
