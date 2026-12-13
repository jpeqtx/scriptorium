package jp.vwe.editor

import android.util.Base64
import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserFactory
import java.io.ByteArrayInputStream
import java.io.File
import java.util.zip.ZipFile

/**
 * The e-book reader opens the various e-book files, not
 * only EPUB (item 223): EPUB, PDF, MOBI/AZW, FB2, DOCX,
 * HTML, Markdown, plain text, and archives that bundle
 * text with images — in which the images appear at the
 * places the text refers to them (item 224). Comic
 * archives (CBZ/ZIP of images) open as image pages.
 *
 * Everything text-like is converted to XHTML and typeset
 * by the shared reader surface; PDF and image archives
 * are paged as images.
 */
object EbookFormats {

    sealed interface Opened {
        class Web(val book: ReaderBook) : Opened
        class Images(
            val title: String,
            val zip: ZipFile,
            val entries: List<String>
        ) : Opened
        class Pdf(val title: String, val file: File) : Opened
        class Failed(val message: String) : Opened
    }

    val EXTENSIONS = listOf(
        "epub", "pdf", "mobi", "azw", "azw3", "prc", "fb2",
        "docx", "html", "htm", "xhtml", "md", "markdown",
        "txt", "text", "cbz", "zip"
    )

    fun open(file: File): Opened {
        val ext = file.extension.lowercase()
        return try {
            when (ext) {
                "epub" -> {
                    val r = EpubBook.open(file)
                    if (r.book != null) Opened.Web(r.book)
                    else Opened.Failed(r.error ?: "EPUBを開けませんでした。")
                }
                "pdf" -> Opened.Pdf(file.nameWithoutExtension, file)
                "mobi", "azw", "azw3", "prc" -> openMobi(file)
                "fb2" -> Opened.Web(openFb2(file.readBytes(), file.nameWithoutExtension))
                "docx" -> openDocx(file)
                "html", "htm", "xhtml" -> Opened.Web(
                    singleDoc(
                        titleOfHtml(file), "",
                        Encodings.decode(file.readBytes()).text,
                        vertical = false
                    )
                )
                "md", "markdown" -> Opened.Web(
                    singleDoc(
                        file.nameWithoutExtension, "",
                        markdownToHtml(Encodings.decode(file.readBytes()).text),
                        vertical = false
                    )
                )
                "txt", "text" -> Opened.Web(
                    singleDoc(
                        file.nameWithoutExtension, "",
                        textToHtml(Encodings.decode(file.readBytes()).text),
                        vertical = true
                    )
                )
                "cbz" -> openImageArchive(file)
                "zip" -> openZip(file)
                else -> Opened.Failed("この形式のファイルは開けません: .${ext}")
            }
        } catch (e: Exception) {
            Opened.Failed("ファイルを開けませんでした: ${e.message}")
        }
    }

    /** Cover image bytes for the shelf (YNGMT,
     *  2026-12-14): the book's named cover where the
     *  format has one, else the first image. PDF covers
     *  are rendered by the activity. Null when there is
     *  no cover to show. */
    fun coverBytes(file: File): ByteArray? {
        return try {
            when (file.extension.lowercase()) {
                "epub" -> EpubBook.coverBytes(file)
                "cbz", "zip" -> zipCover(file)
                "docx" -> docxCover(file)
                "fb2" -> fb2Cover(file)
                "mobi", "azw", "azw3", "prc" -> mobiCover(file)
                else -> null
            }
        } catch (e: Exception) {
            null
        }
    }

    private fun zipEntryBytes(zip: ZipFile, name: String): ByteArray? {
        val entry = zip.getEntry(name) ?: return null
        return zip.getInputStream(entry).use { it.readBytes() }
    }

    private fun zipCover(file: File): ByteArray? {
        val zip = ZipFile(file)
        try {
            val names = zip.entries().asSequence()
                .filter { !it.isDirectory }
                .map { it.name }
                .toList()
            // A bundled EPUB inside the zip names its own
            // cover; otherwise the first image stands.
            val images = names.filter {
                it.substringAfterLast('.').lowercase() in imageExts
            }.sortedWith(naturalOrder)
            val coverNamed = images.firstOrNull {
                it.substringAfterLast('/').substringBeforeLast('.')
                    .lowercase().contains("cover")
            }
            val pick = coverNamed ?: images.firstOrNull() ?: return null
            return zipEntryBytes(zip, pick)
        } finally {
            try { zip.close() } catch (e: Exception) { }
        }
    }

    private fun docxCover(file: File): ByteArray? {
        val zip = ZipFile(file)
        try {
            zipEntryBytes(zip, "docProps/thumbnail.jpeg")?.let { return it }
            val media = zip.entries().asSequence()
                .filter {
                    !it.isDirectory && it.name.startsWith("word/media/") &&
                        it.name.substringAfterLast('.').lowercase() in imageExts
                }
                .map { it.name }
                .sortedWith(naturalOrder)
                .toList()
            val pick = media.firstOrNull() ?: return null
            return zipEntryBytes(zip, pick)
        } finally {
            try { zip.close() } catch (e: Exception) { }
        }
    }

    private fun fb2Cover(file: File): ByteArray? {
        val text = String(file.readBytes(), Charsets.UTF_8)
        val coverId = Regex(
            "(?is)<coverpage>.*?<image[^>]+(?:href|xlink:href)=\"#([^\"]+)\""
        ).find(text)?.groupValues?.get(1) ?: return null
        val binary = Regex(
            "(?is)<binary[^>]+id=\"" + Regex.escape(coverId) +
                "\"[^>]*>(.*?)</binary>"
        ).find(text)?.groupValues?.get(1) ?: return null
        return Base64.decode(binary.replace(Regex("\\s"), ""), Base64.DEFAULT)
    }

    private fun mobiCover(file: File): ByteArray? {
        val data = file.readBytes()
        if (data.size < 78) return null
        fun u16(off: Int): Int =
            ((data[off].toInt() and 0xFF) shl 8) or (data[off + 1].toInt() and 0xFF)
        fun u32(off: Int): Long =
            ((data[off].toLong() and 0xFF) shl 24) or
                ((data[off + 1].toLong() and 0xFF) shl 16) or
                ((data[off + 2].toLong() and 0xFF) shl 8) or
                (data[off + 3].toLong() and 0xFF)
        val recordCount = u16(76)
        if (recordCount < 2 || 78 + recordCount * 8 > data.size) return null
        val offsets = (0 until recordCount).map { u32(78 + it * 8).toInt() }
        fun record(n: Int): ByteArray {
            if (n !in 0 until recordCount) return ByteArray(0)
            val start = offsets[n]
            val end = if (n + 1 < recordCount) offsets[n + 1] else data.size
            if (start < 0 || start >= data.size || end < start) return ByteArray(0)
            return data.copyOfRange(start, minOf(end, data.size))
        }
        val rec0 = record(0)
        if (rec0.size < 132 ||
            String(rec0, 16, 4, Charsets.US_ASCII) != "MOBI"
        ) return null
        fun r32(off: Int): Long =
            ((rec0[off].toLong() and 0xFF) shl 24) or
                ((rec0[off + 1].toLong() and 0xFF) shl 16) or
                ((rec0[off + 2].toLong() and 0xFF) shl 8) or
                (rec0[off + 3].toLong() and 0xFF)
        val firstImage = r32(108).toInt()
        // EXTH 201 is the cover image index among the
        // image records; without it the first image stands.
        var coverIndex = 0
        val exthFlags = r32(128).toInt()
        val mobiHeaderLength = r32(20).toInt()
        if (exthFlags and 0x40 != 0) {
            val exthStart = 16 + mobiHeaderLength
            if (exthStart + 12 <= rec0.size &&
                String(rec0, exthStart, 4, Charsets.US_ASCII) == "EXTH"
            ) {
                val count = r32(exthStart + 8).toInt()
                var pos = exthStart + 12
                repeat(count) {
                    if (pos + 8 > rec0.size) return@repeat
                    val type = r32(pos).toInt()
                    val len = r32(pos + 4).toInt()
                    if (len < 8 || pos + len > rec0.size) return@repeat
                    if (type == 201 && len >= 12) {
                        coverIndex = r32(pos + 8).toInt()
                    }
                    pos += len
                }
            }
        }
        if (firstImage !in 1 until recordCount) return null
        val rec = record(firstImage + coverIndex)
        return if (rec.size > 4) rec else null
    }

    private fun titleOfHtml(file: File): String {
        val text = try {
            String(file.readBytes().take(8192).toByteArray(), Charsets.UTF_8)
        } catch (e: Exception) {
            ""
        }
        val m = Regex("(?is)<title[^>]*>(.*?)</title>").find(text)
        return m?.groupValues?.get(1)?.trim()?.ifEmpty { null }
            ?: file.nameWithoutExtension
    }

    class SingleDocBook(
        override val title: String,
        override val author: String,
        private val html: String,
        override val toc: List<TocEntry> = emptyList(),
        override val defaultVertical: Boolean = true,
        private val zip: ZipFile? = null,
        private val binaries: Map<String, ByteArray> = emptyMap()
    ) : ReaderBook {
        override val docCount: Int = 1
        override val fixedLayout: Boolean = false
        override fun docPath(index: Int): String = "index.html"
        override fun docHtml(index: Int): String = html
        override fun resource(path: String): Pair<ByteArray, String>? {
            val clean = EpubBook.normalize(path)
            binaries[clean]?.let { return it to ReaderCss.mimeFor(clean) }
            binaries[clean.substringAfterLast('/')]
                ?.let { return it to ReaderCss.mimeFor(clean) }
            if (zip != null) {
                val entry = zip.getEntry(clean) ?: zip.entries().asSequence()
                    .firstOrNull {
                        !it.isDirectory && it.name.substringAfterLast('/')
                            .equals(clean.substringAfterLast('/'), ignoreCase = true)
                    }
                if (entry != null) {
                    val bytes = try {
                        zip.getInputStream(entry).use { it.readBytes() }
                    } catch (e: Exception) {
                        null
                    }
                    if (bytes != null) return bytes to ReaderCss.mimeFor(entry.name)
                }
            }
            return null
        }
        override fun close() {
            try { zip?.close() } catch (e: Exception) { }
        }
    }

    private fun singleDoc(
        title: String, author: String, html: String, vertical: Boolean
    ): ReaderBook = SingleDocBook(title, author, html, defaultVertical = vertical)

    fun textToHtml(text: String): String {
        val sb = StringBuilder("<html><head><title></title></head><body>")
        for (para in text.replace("\r\n", "\n").split(Regex("\n\\s*\n"))) {
            val p = para.trim()
            if (p.isEmpty()) continue
            sb.append("<p>")
                .append(ReaderCss.escapeHtml(p).replace("\n", "<br>"))
                .append("</p>")
        }
        sb.append("</body></html>")
        return sb.toString()
    }

    /** A reading-grade Markdown conversion: headings,
     *  paragraphs, lists, quotes, code, emphasis, links
     *  and images at their places. */
    fun markdownToHtml(md: String): String {
        val sb = StringBuilder("<html><head><title></title></head><body>")
        val lines = md.replace("\r\n", "\n").split('\n')
        var i = 0
        var inCode = false
        val code = StringBuilder()
        fun inlineMd(s: String): String {
            var out = ReaderCss.escapeHtml(s)
            out = out.replace(Regex("!\\[([^]]*)]\\(([^)]+)\\)")) {
                "<figure><img src=\"${it.groupValues[2]}\" alt=\"${it.groupValues[1]}\"></figure>"
            }
            out = out.replace(Regex("\\[([^]]+)]\\(([^)]+)\\)")) {
                "<a href=\"${it.groupValues[2]}\">${it.groupValues[1]}</a>"
            }
            out = out.replace(Regex("\\*\\*([^*]+)\\*\\*"), "<strong>$1</strong>")
            out = out.replace(Regex("__([^_]+)__"), "<strong>$1</strong>")
            out = out.replace(Regex("(?<!\\*)\\*([^*]+)\\*(?!\\*)"), "<em>$1</em>")
            out = out.replace(Regex("`([^`]+)`"), "<code>$1</code>")
            out = out.replace(Regex("~~([^~]+)~~"), "<del>$1</del>")
            return out
        }
        while (i < lines.size) {
            val line = lines[i]
            i++
            if (line.trimStart().startsWith("```")) {
                if (inCode) {
                    sb.append("<pre>").append(ReaderCss.escapeHtml(code.toString()))
                        .append("</pre>")
                    code.clear()
                    inCode = false
                } else {
                    inCode = true
                }
                continue
            }
            if (inCode) {
                code.append(line).append('\n')
                continue
            }
            val trimmed = line.trim()
            when {
                trimmed.isEmpty() -> Unit
                trimmed.matches(Regex("#{1,6} .*")) -> {
                    val level = trimmed.takeWhile { it == '#' }.length
                    sb.append("<h").append(level).append(">")
                        .append(inlineMd(trimmed.drop(level).trim()))
                        .append("</h").append(level).append(">")
                }
                trimmed.matches(Regex("(-{3,}|\\*{3,}|_{3,})")) ->
                    sb.append("<hr>")
                trimmed.startsWith(">") ->
                    sb.append("<blockquote><p class=\"no-indent\">")
                        .append(inlineMd(trimmed.removePrefix(">").trim()))
                        .append("</p></blockquote>")
                trimmed.matches(Regex("[-*+] .*")) -> {
                    sb.append("<ul>")
                    var item: String? = trimmed
                    while (item != null) {
                        sb.append("<li>")
                            .append(inlineMd(item.replace(Regex("^[-*+] "), "")))
                            .append("</li>")
                        item = if (i < lines.size &&
                            lines[i].trim().matches(Regex("[-*+] .*"))
                        ) lines[i++].trim() else null
                    }
                    sb.append("</ul>")
                }
                trimmed.matches(Regex("[0-9]+[.)] .*")) -> {
                    sb.append("<ol>")
                    var item: String? = trimmed
                    while (item != null) {
                        sb.append("<li>")
                            .append(inlineMd(item.replace(Regex("^[0-9]+[.)] "), "")))
                            .append("</li>")
                        item = if (i < lines.size &&
                            lines[i].trim().matches(Regex("[0-9]+[.)] .*"))
                        ) lines[i++].trim() else null
                    }
                    sb.append("</ol>")
                }
                else -> sb.append("<p>").append(inlineMd(trimmed)).append("</p>")
            }
        }
        if (inCode) {
            sb.append("<pre>").append(ReaderCss.escapeHtml(code.toString()))
                .append("</pre>")
        }
        sb.append("</body></html>")
        return sb.toString()
    }

    // ---- ZIP bundles and comic archives --------------------

    private val imageExts = setOf("jpg", "jpeg", "png", "gif", "webp", "bmp")

    private fun openImageArchive(file: File): Opened {
        val zip = ZipFile(file)
        val images = zip.entries().asSequence()
            .filter { !it.isDirectory && it.name.substringAfterLast('.').lowercase() in imageExts }
            .map { it.name }
            .sortedWith(naturalOrder)
            .toList()
        if (images.isEmpty()) {
            zip.close()
            return Opened.Failed("画像が入っていません。")
        }
        return Opened.Images(file.nameWithoutExtension, zip, images)
    }

    private val naturalOrder = Comparator<String> { a, b ->
        val pa = a.split(Regex("(?<=\\D)(?=\\d)|(?<=\\d)(?=\\D)"))
        val pb = b.split(Regex("(?<=\\D)(?=\\d)|(?<=\\d)(?=\\D)"))
        var r = 0
        for (k in 0 until minOf(pa.size, pb.size)) {
            val na = pa[k].toLongOrNull()
            val nb = pb[k].toLongOrNull()
            r = if (na != null && nb != null) na.compareTo(nb)
            else pa[k].compareTo(pb[k], ignoreCase = true)
            if (r != 0) break
        }
        if (r != 0) r else a.compareTo(b, ignoreCase = true)
    }

    /** A zip bundling a document with its images: the
     *  document is typeset and the images are served from
     *  the archive at the places referred to (item 224).
     *  A zip of images only opens as image pages. */
    private fun openZip(file: File): Opened {
        val zip = ZipFile(file)
        val names = zip.entries().asSequence()
            .filter { !it.isDirectory }
            .map { it.name }
            .toList()
        fun read(name: String): ByteArray? {
            val e = zip.getEntry(name) ?: return null
            return try {
                zip.getInputStream(e).use { it.readBytes() }
            } catch (ex: Exception) {
                null
            }
        }
        val docs = names.filter {
            it.substringAfterLast('.').lowercase() in
                setOf("html", "htm", "xhtml", "md", "markdown", "txt", "fb2")
        }
        if (docs.isEmpty()) {
            val images = names.filter {
                it.substringAfterLast('.').lowercase() in imageExts
            }.sortedWith(naturalOrder)
            if (images.isNotEmpty()) {
                return Opened.Images(file.nameWithoutExtension, zip, images)
            }
            zip.close()
            return Opened.Failed("開ける文書が入っていません。")
        }
        val main = docs.firstOrNull {
            it.substringAfterLast('/').lowercase() in
                setOf("index.html", "index.htm", "index.xhtml")
        } ?: docs.sortedWith(
            compareBy<String> {
                when (it.substringAfterLast('.').lowercase()) {
                    "html", "htm", "xhtml" -> 0
                    "md", "markdown" -> 1
                    "fb2" -> 2
                    else -> 3
                }
            }.thenBy { it.count { c -> c == '/' } }
        ).first()
        val bytes = read(main)
        if (bytes == null) {
            zip.close()
            return Opened.Failed("文書を読み取れませんでした。")
        }
        val ext = main.substringAfterLast('.').lowercase()
        val html = when (ext) {
            "md", "markdown" -> markdownToHtml(Encodings.decode(bytes).text)
            "txt" -> textToHtml(Encodings.decode(bytes).text)
            "fb2" -> return Opened.Web(
                openFb2(bytes, file.nameWithoutExtension, zip)
            )
            else -> Encodings.decode(bytes).text
        }
        // Relative references in the document resolve
        // against its folder inside the archive: rewrite
        // them to archive-root paths.
        val dir = main.substringBeforeLast('/', "")
        val based = if (dir.isEmpty()) html else html.replace(
            Regex("(?i)(src|href)=\"(?!https?:|data:|#|/)([^\"]+)\"")
        ) { m ->
            val target = EpubBook.normalize("$dir/${m.groupValues[2]}")
            "${m.groupValues[1]}=\"/book/$target\""
        }
        return Opened.Web(
            SingleDocBook(
                file.nameWithoutExtension, "", based,
                defaultVertical = ext == "txt", zip = zip
            )
        )
    }

    // ---- FB2 ------------------------------------------------

    fun openFb2(
        bytes: ByteArray, fallbackTitle: String, zip: ZipFile? = null
    ): ReaderBook {
        var title = ""
        var author = ""
        val binaries = mutableMapOf<String, ByteArray>()
        val body = StringBuilder()
        val toc = mutableListOf<TocEntry>()
        var headingSeq = 0
        val p = xmlParser(bytes)
        var event = p.eventType
        var inBody = false
        var inTitleInfo = false
        var inBinary = false
        var binaryId = ""
        val binaryText = StringBuilder()
        var skipDepth = 0
        while (event != XmlPullParser.END_DOCUMENT) {
            when (event) {
                XmlPullParser.START_TAG -> {
                    val tag = p.name.substringAfter(':')
                    when {
                        tag == "binary" -> {
                            inBinary = true
                            binaryId = p.getAttributeValue(null, "id") ?: ""
                            binaryText.clear()
                        }
                        tag == "body" -> inBody = true
                        tag == "title-info" -> inTitleInfo = true
                        inBinary -> Unit
                        inBody -> {
                            when (tag) {
                                "section" -> body.append("<section>")
                                "title" -> {
                                    val id = "fb2-h-${headingSeq++}"
                                    body.append("<h2 id=\"").append(id).append("\">")
                                    // Label filled from the text
                                    // that follows; recorded below
                                    // by a marker replaced later.
                                    body.append("\u0001").append(id).append("\u0002")
                                }
                                "p" -> body.append("<p>")
                                "emphasis" -> body.append("<em>")
                                "strong" -> body.append("<strong>")
                                "strikethrough" -> body.append("<del>")
                                "sub" -> body.append("<sub>")
                                "sup" -> body.append("<sup>")
                                "empty-line" -> body.append("<p><br></p>")
                                "image" -> {
                                    val href = (0 until p.attributeCount)
                                        .map { p.getAttributeName(it) to p.getAttributeValue(it) }
                                        .firstOrNull { it.first.endsWith("href") }
                                        ?.second?.removePrefix("#") ?: ""
                                    body.append("<figure><img src=\"")
                                        .append(ReaderCss.escapeHtml(href))
                                        .append("\"></figure>")
                                }
                                "a" -> {
                                    val href = (0 until p.attributeCount)
                                        .map { p.getAttributeName(it) to p.getAttributeValue(it) }
                                        .firstOrNull { it.first.endsWith("href") }
                                        ?.second ?: "#"
                                    body.append("<a href=\"")
                                        .append(ReaderCss.escapeHtml(href))
                                        .append("\">")
                                }
                                "poem", "stanza", "cite", "epigraph" ->
                                    body.append("<blockquote>")
                                "v" -> body.append("<p class=\"no-indent\">")
                                "text-author" -> body.append("<p class=\"sreader-chitsuki\">")
                                "subtitle" -> body.append("<h3>")
                                else -> skipDepth++
                            }
                        }
                        else -> Unit
                    }
                }
                XmlPullParser.TEXT -> {
                    val text = p.text.orEmpty()
                    when {
                        inBinary -> binaryText.append(text)
                        inBody -> body.append(ReaderCss.escapeHtml(text))
                        inTitleInfo -> Unit // read below by tag pass
                        else -> Unit
                    }
                }
                XmlPullParser.END_TAG -> {
                    val tag = p.name.substringAfter(':')
                    when {
                        tag == "binary" -> {
                            inBinary = false
                            try {
                                binaries[binaryId] = Base64.decode(
                                    binaryText.toString(), Base64.DEFAULT
                                )
                            } catch (e: Exception) {
                                // A broken binary is skipped; the
                                // text still reads.
                            }
                        }
                        tag == "body" -> inBody = false
                        tag == "title-info" -> inTitleInfo = false
                        inBody -> {
                            when (tag) {
                                "section" -> body.append("</section>")
                                "title" -> body.append("</h2>")
                                "p" -> body.append("</p>")
                                "emphasis" -> body.append("</em>")
                                "strong" -> body.append("</strong>")
                                "strikethrough" -> body.append("</del>")
                                "sub" -> body.append("</sub>")
                                "sup" -> body.append("</sup>")
                                "a" -> body.append("</a>")
                                "poem", "stanza", "cite", "epigraph" ->
                                    body.append("</blockquote>")
                                "v", "text-author" -> body.append("</p>")
                                "subtitle" -> body.append("</h3>")
                                else -> if (skipDepth > 0) skipDepth--
                            }
                        }
                    }
                }
            }
            event = p.next()
        }
        // Title and author from the description.
        val desc = Regex("(?is)<book-title[^>]*>(.*?)</book-title>")
            .find(String(bytes, Charsets.UTF_8))
        if (desc != null) title = desc.groupValues[1].trim()
        val authorMatch = Regex(
            "(?is)<author>.*?<first-name[^>]*>(.*?)</first-name>.*?<last-name[^>]*>(.*?)</last-name>"
        ).find(String(bytes, Charsets.UTF_8))
        if (authorMatch != null) {
            author = (authorMatch.groupValues[1].trim() + " " +
                authorMatch.groupValues[2].trim()).trim()
        }
        // Heading labels for the table of contents.
        var html = body.toString()
        val markerRe = Regex("\u0001(fb2-h-[0-9]+)\u0002(.*?)</h2>", RegexOption.DOT_MATCHES_ALL)
        html = markerRe.replace(html) { m ->
            val label = m.groupValues[2].replace(Regex("<[^>]+>"), "").trim()
            if (label.isNotEmpty()) toc.add(TocEntry(label, 0, m.groupValues[1]))
            m.groupValues[2] + "</h2>"
        }
        val full = "<html><head><title>${ReaderCss.escapeHtml(title)}</title></head>" +
            "<body>$html</body></html>"
        return SingleDocBook(
            title.ifEmpty { fallbackTitle }, author, full,
            toc = toc, defaultVertical = false, zip = zip,
            binaries = binaries
        )
    }

    // ---- DOCX -----------------------------------------------

    private fun openDocx(file: File): Opened {
        val zip = ZipFile(file)
        fun read(name: String): ByteArray? {
            val e = zip.getEntry(name) ?: return null
            return try {
                zip.getInputStream(e).use { it.readBytes() }
            } catch (ex: Exception) {
                null
            }
        }
        val document = read("word/document.xml")
            ?: run {
                zip.close()
                return Opened.Failed("DOCXの本文がありません。")
            }
        val rels = mutableMapOf<String, String>()
        read("word/_rels/document.xml.rels")?.let { relBytes ->
            val p = xmlParser(relBytes)
            var event = p.eventType
            while (event != XmlPullParser.END_DOCUMENT) {
                if (event == XmlPullParser.START_TAG &&
                    p.name.substringAfter(':') == "Relationship"
                ) {
                    val id = p.getAttributeValue(null, "Id")
                    val target = p.getAttributeValue(null, "Target")
                    if (id != null && target != null) {
                        rels[id] = EpubBook.normalize(
                            if (target.startsWith("/")) target.removePrefix("/")
                            else "word/$target"
                        )
                    }
                }
                event = p.next()
            }
        }
        val body = StringBuilder()
        val toc = mutableListOf<TocEntry>()
        var headingSeq = 0
        val p = xmlParser(document)
        var event = p.eventType
        var inParagraph = false
        var paraStyle = ""
        var paraText = StringBuilder()
        var runBold = false
        var runItalic = false
        var inRunProps = false
        var inTable = false
        fun flushParagraph() {
            val content = paraText.toString()
            paraText = StringBuilder()
            if (content.isBlank()) return
            val level = Regex("Heading([1-6])").find(paraStyle)
                ?.groupValues?.get(1)?.toIntOrNull()
            when {
                level != null -> {
                    val id = "docx-h-${headingSeq++}"
                    val label = content.replace(Regex("<[^>]+>"), "").trim()
                    if (label.isNotEmpty()) toc.add(TocEntry(label, 0, id))
                    body.append("<h").append(level)
                        .append(" id=\"").append(id).append("\">")
                        .append(content)
                        .append("</h").append(level).append(">")
                }
                inTable -> body.append(content)
                else -> body.append("<p>").append(content).append("</p>")
            }
            paraStyle = ""
        }
        while (event != XmlPullParser.END_DOCUMENT) {
            when (event) {
                XmlPullParser.START_TAG -> {
                    when (p.name.substringAfter(':')) {
                        "p" -> {
                            inParagraph = true
                            paraText = StringBuilder()
                        }
                        "pStyle" -> paraStyle =
                            p.getAttributeValue(null, "val") ?: paraStyle
                        "rPr" -> inRunProps = true
                        "b" -> if (inRunProps) runBold = true
                        "i" -> if (inRunProps) runItalic = true
                        "tbl" -> {
                            inTable = true
                            body.append("<table>")
                        }
                        "tr" -> body.append("<tr>")
                        "tc" -> body.append("<td>")
                        "br", "cr" -> paraText.append("<br>")
                        "tab" -> paraText.append("　")
                        "blip" -> {
                            val embed = (0 until p.attributeCount)
                                .map { p.getAttributeName(it) to p.getAttributeValue(it) }
                                .firstOrNull { it.first.endsWith("embed") }
                                ?.second
                            val target = embed?.let { rels[it] }
                            if (target != null) {
                                paraText.append("<figure><img src=\"/book/")
                                    .append(ReaderCss.escapeHtml(target))
                                    .append("\"></figure>")
                            }
                        }
                    }
                }
                XmlPullParser.TEXT -> {
                    if (inParagraph) {
                        val text = ReaderCss.escapeHtml(p.text.orEmpty())
                        if (text.isNotEmpty()) {
                            if (runBold) paraText.append("<strong>")
                            if (runItalic) paraText.append("<em>")
                            paraText.append(text)
                            if (runItalic) paraText.append("</em>")
                            if (runBold) paraText.append("</strong>")
                        }
                    }
                }
                XmlPullParser.END_TAG -> {
                    when (p.name.substringAfter(':')) {
                        "p" -> {
                            flushParagraph()
                            inParagraph = false
                        }
                        "rPr" -> inRunProps = false
                        "r" -> {
                            runBold = false
                            runItalic = false
                        }
                        "tbl" -> {
                            inTable = false
                            body.append("</table>")
                        }
                        "tr" -> body.append("</tr>")
                        "tc" -> body.append("</td>")
                    }
                }
            }
            event = p.next()
        }
        val html = "<html><head><title></title></head><body>$body</body></html>"
        return Opened.Web(
            SingleDocBook(
                file.nameWithoutExtension, "", html,
                toc = toc, defaultVertical = false, zip = zip
            )
        )
    }

    // ---- MOBI / AZW ------------------------------------------

    private fun openMobi(file: File): Opened {
        val data = file.readBytes()
        if (data.size < 78) return Opened.Failed("MOBIとして開けませんでした。")
        fun u16(off: Int): Int =
            ((data[off].toInt() and 0xFF) shl 8) or (data[off + 1].toInt() and 0xFF)
        fun u32(off: Int): Long =
            ((data[off].toLong() and 0xFF) shl 24) or
                ((data[off + 1].toLong() and 0xFF) shl 16) or
                ((data[off + 2].toLong() and 0xFF) shl 8) or
                (data[off + 3].toLong() and 0xFF)
        val recordCount = u16(76)
        if (recordCount < 2 || 78 + recordCount * 8 > data.size) {
            return Opened.Failed("MOBIとして開けませんでした。")
        }
        val offsets = (0 until recordCount).map { u32(78 + it * 8).toInt() }
        fun record(n: Int): ByteArray {
            val start = offsets[n]
            val end = if (n + 1 < recordCount) offsets[n + 1] else data.size
            if (start < 0 || start >= data.size || end < start) return ByteArray(0)
            return data.copyOfRange(start, minOf(end, data.size))
        }
        val rec0 = record(0)
        if (rec0.size < 132 || String(rec0, 16, 4, Charsets.US_ASCII) != "MOBI") {
            return Opened.Failed("MOBIとして開けませんでした。")
        }
        fun r16(off: Int): Int =
            ((rec0[off].toInt() and 0xFF) shl 8) or (rec0[off + 1].toInt() and 0xFF)
        fun r32(off: Int): Long =
            ((rec0[off].toLong() and 0xFF) shl 24) or
                ((rec0[off + 1].toLong() and 0xFF) shl 16) or
                ((rec0[off + 2].toLong() and 0xFF) shl 8) or
                (rec0[off + 3].toLong() and 0xFF)
        val compression = r16(0)
        if (compression == 17480) {
            return Opened.Failed(
                "このMOBIはHuffCDIC圧縮のため開けません。" +
                    "EPUBへ変換したものをお試しください。"
            )
        }
        val textRecords = r16(8)
        val encoding = r32(16 + 12).toInt()
        val charset = if (encoding == 65001) Charsets.UTF_8
        else try {
            java.nio.charset.Charset.forName("windows-1252")
        } catch (e: Exception) {
            Charsets.UTF_8
        }
        val nameOffset = r32(84).toInt()
        val nameLength = r32(88).toInt()
        var title = if (nameOffset in rec0.indices && nameLength > 0 &&
            nameOffset + nameLength <= rec0.size
        ) {
            String(rec0, nameOffset, nameLength, charset).trim()
        } else ""
        val firstImage = r32(108).toInt()
        // Extra data flags: trailing bytes per record.
        val extraFlags = if (rec0.size > 0xF3) r16(0xF2) else 0
        fun stripTrailing(rec: ByteArray): ByteArray {
            if (extraFlags == 0 || rec.isEmpty()) return rec
            var size = rec.size
            var flags = extraFlags shr 1
            while (flags != 0) {
                if (flags and 1 != 0) {
                    // Variable-length size from the end.
                    var num = 0
                    var shift = 0
                    var pos = size - 1
                    while (pos >= 0 && shift < 28) {
                        val b = rec[pos].toInt() and 0xFF
                        num = num or ((b and 0x7F) shl shift)
                        shift += 7
                        pos--
                        if (b and 0x80 != 0) break
                    }
                    size -= num
                    if (size < 0) return ByteArray(0)
                }
                flags = flags shr 1
            }
            if (extraFlags and 1 != 0 && size > 0) {
                size -= (rec[size - 1].toInt() and 0x3) + 1
            }
            return if (size in 0..rec.size) rec.copyOf(size) else rec
        }
        val textBytes = java.io.ByteArrayOutputStream()
        for (n in 1..textRecords) {
            if (n >= recordCount) break
            val rec = stripTrailing(record(n))
            val plain = when (compression) {
                2 -> palmDocDecompress(rec)
                else -> rec
            }
            textBytes.write(plain)
        }
        var html = String(textBytes.toByteArray(), charset)
        // MOBI markup to HTML: page breaks, image records.
        html = html.replace(Regex("(?i)<mbp:pagebreak[^>]*>"),
            "<div class=\"sreader-pagebreak\"></div>")
        html = html.replace(Regex("(?is)<mbp:[^>]*>"), "")
        html = html.replace(Regex("(?i)\\s+aid=\"[^\"]*\""), "")
        html = html.replace(Regex("(?i)recindex=\"([0-9]+)\"")) { m ->
            "src=\"mobi-image-${m.groupValues[1]}\""
        }
        if (!html.contains("<html", ignoreCase = true)) {
            html = "<html><head><title></title></head><body>$html</body></html>"
        }
        // EXTH author / updated title.
        var author = ""
        val exthFlags = r32(128).toInt()
        val mobiHeaderLength = r32(20).toInt()
        if (exthFlags and 0x40 != 0) {
            val exthStart = 16 + mobiHeaderLength
            if (exthStart + 12 <= rec0.size &&
                String(rec0, exthStart, 4, Charsets.US_ASCII) == "EXTH"
            ) {
                val count = r32(exthStart + 8).toInt()
                var pos = exthStart + 12
                repeat(count) {
                    if (pos + 8 > rec0.size) return@repeat
                    val type = r32(pos).toInt()
                    val len = r32(pos + 4).toInt()
                    if (len < 8 || pos + len > rec0.size) return@repeat
                    val value = String(rec0, pos + 8, len - 8, charset).trim()
                    when (type) {
                        100 -> if (author.isEmpty()) author = value
                        503 -> if (value.isNotEmpty()) title = value
                    }
                    pos += len
                }
            }
        }
        val binaries = mutableMapOf<String, ByteArray>()
        if (firstImage in 1 until recordCount) {
            var imgNo = 1
            for (n in firstImage until recordCount) {
                val rec = record(n)
                if (rec.size > 4) {
                    binaries["mobi-image-$imgNo"] = rec
                    imgNo++
                }
                if (imgNo > 2000) break
            }
        }
        return Opened.Web(
            SingleDocBook(
                title.ifEmpty { file.nameWithoutExtension }, author, html,
                defaultVertical = false, binaries = binaries
            )
        )
    }

    /** PalmDOC LZ77 decompression. */
    fun palmDocDecompress(data: ByteArray): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        var i = 0
        while (i < data.size) {
            val b = data[i].toInt() and 0xFF
            i++
            when {
                b == 0 -> out.write(0)
                b in 1..8 -> {
                    val n = minOf(b, data.size - i)
                    out.write(data, i, n)
                    i += n
                }
                b <= 0x7F -> out.write(b)
                b <= 0xBF -> {
                    if (i >= data.size) break
                    val b2 = data[i].toInt() and 0xFF
                    i++
                    val distance = ((b shl 8) or b2) shr 3 and 0x7FF
                    val length = (b2 and 0x7) + 3
                    val current = out.toByteArray()
                    if (distance == 0 || distance > current.size) continue
                    var from = current.size - distance
                    repeat(length) {
                        val bytes = out.toByteArray()
                        out.write(bytes[from].toInt())
                        from++
                    }
                }
                else -> {
                    out.write(' '.code)
                    out.write(b xor 0x80)
                }
            }
        }
        return out.toByteArray()
    }

    private fun xmlParser(bytes: ByteArray): XmlPullParser {
        val factory = XmlPullParserFactory.newInstance()
        factory.isNamespaceAware = false
        val p = factory.newPullParser()
        p.setInput(ByteArrayInputStream(bytes), null)
        return p
    }
}
