package jp.vwe.editor

import java.io.OutputStream
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** EPUB 3.3 export, written against the W3C Recommendation
 *  (https://www.w3.org/TR/epub-33/):
 *  - the `mimetype` file is the first entry of the container, stored
 *    uncompressed, contains exactly "application/epub+zip" in US-ASCII
 *    with no padding, and carries no ZIP extra field (sec. 4.3);
 *  - META-INF/container.xml points at the package document;
 *  - the package document carries the required metadata dc:title,
 *    dc:identifier, dc:language and exactly one dcterms:modified
 *    property (sec. 5.5);
 *  - the manifest lists every resource, including the navigation
 *    document with properties="nav"; the navigation document holds
 *    exactly one toc nav whose links resolve to content documents
 *    (sec. 7);
 *  - content documents are well-formed XHTML; vertical Japanese books
 *    get writing-mode: vertical-rl and page-progression-direction="rtl".
 *
 *  This object is pure JVM (no Android APIs) so the exact code that
 *  ships can be exercised and validated off-device. */
object EpubExport {

    data class Section(val heading: String?, val paragraphs: List<String>)

    private val chapterLine = Regex("^第[0-9０-９一二三四五六七八九十百千]+[章話節回].{0,30}$")

    /** Split a plain-text manuscript into sections. A new section starts
     *  at a Markdown heading line (# or ##) or at a short chapter line
     *  such as 第一章 …; text before the first heading forms a section
     *  of its own. Paragraphs are blocks separated by blank lines; the
     *  lines inside a block are kept as separate lines. */
    fun splitSections(text: String): List<Section> {
        val sections = mutableListOf<Section>()
        var heading: String? = null
        var body = StringBuilder()
        fun flush() {
            val paragraphs = body.toString()
                .split(Regex("\n[ \t]*\n"))
                .map { block -> block.trim('\n', ' ', '\t', '　') }
                .filter { it.isNotBlank() }
            if (paragraphs.isNotEmpty() || heading != null) {
                sections.add(Section(heading, paragraphs))
            }
            body = StringBuilder()
        }
        for (rawLine in text.split("\n")) {
            val line = rawLine.trimEnd()
            val trimmed = line.trim()
            val md = when {
                trimmed.startsWith("## ") -> trimmed.removePrefix("## ").trim()
                trimmed.startsWith("# ") -> trimmed.removePrefix("# ").trim()
                else -> null
            }
            when {
                md != null -> { flush(); heading = md }
                trimmed.isNotEmpty() && chapterLine.matches(trimmed) -> { flush(); heading = trimmed }
                else -> body.append(line).append('\n')
            }
        }
        flush()
        return sections.ifEmpty { listOf(Section(null, emptyList())) }
    }

    fun esc(s: String): String = s
        .replace("&", "&amp;")
        .replace("<", "&lt;")
        .replace(">", "&gt;")
        .replace("\"", "&quot;")

    private val BOUTEN = Regex("《《([^《》\n]{1,50})》》")
    private val RUBY_EXPLICIT = Regex("｜([^《｜\n]{1,50})《([^》\n]{1,50})》")
    private val RUBY_IMPLICIT = Regex("([一-龯々]+)《([^》\n]{1,50})》")

    /** Aozora ruby in an already-escaped line becomes HTML
     *  ruby, as in the Markdown preview (the same regexes
     *  as PreviewActivity.rubyTransform and
     *  tests/ruby_html.py). EPUB output used to print the
     *  raw ｜漢字《かんじ》 notation as literal text (audit
     *  2026-11-28). Escaping first is safe: esc() leaves
     *  ｜《》 untouched, and the captured base/reading are
     *  already escaped when the tags are wrapped around
     *  them. */
    private fun inlineRuby(escapedLine: String): String {
        var out = BOUTEN.replace(escapedLine) {
            "<span style=\"text-emphasis: filled dot; " +
                "-webkit-text-emphasis: filled dot;\">" +
                it.groupValues[1] + "</span>"
        }
        out = RUBY_EXPLICIT.replace(out) {
            "<ruby>${it.groupValues[1]}<rt>${it.groupValues[2]}</rt></ruby>"
        }
        out = RUBY_IMPLICIT.replace(out) {
            "<ruby>${it.groupValues[1]}<rt>${it.groupValues[2]}</rt></ruby>"
        }
        return out
    }

    private fun sectionXhtml(section: Section, title: String, cssHref: String): String {
        val sb = StringBuilder()
        sb.append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n")
        sb.append("<!DOCTYPE html>\n")
        sb.append("<html xmlns=\"http://www.w3.org/1999/xhtml\" xmlns:epub=\"http://www.idpf.org/2007/ops\" xml:lang=\"ja\" lang=\"ja\">\n")
        sb.append("<head><title>").append(esc(section.heading ?: title)).append("</title>")
        sb.append("<link rel=\"stylesheet\" type=\"text/css\" href=\"").append(cssHref).append("\"/></head>\n")
        sb.append("<body>\n")
        if (section.heading != null) {
            sb.append("<h1>").append(inlineRuby(esc(section.heading))).append("</h1>\n")
        }
        for (paragraph in section.paragraphs) {
            sb.append("<p>")
            sb.append(paragraph.split("\n").joinToString("<br/>") { inlineRuby(esc(it)) })
            sb.append("</p>\n")
        }
        sb.append("</body>\n</html>\n")
        return sb.toString()
    }

    private fun css(vertical: Boolean): String =
        if (vertical) """
            html { writing-mode: vertical-rl; -epub-writing-mode: vertical-rl; }
            body { margin: 5%; line-height: 1.9; font-family: serif; }
            h1 { font-size: 1.35em; font-weight: bold; margin: 0 0 1.5em 0; }
            p { margin: 0; text-indent: 1em; }
        """.trimIndent() + "\n"
        else """
            body { margin: 5%; line-height: 1.9; font-family: serif; }
            h1 { font-size: 1.35em; font-weight: bold; margin: 0 0 1em 0; }
            p { margin: 0; text-indent: 1em; }
        """.trimIndent() + "\n"

    /** Build a complete EPUB publication into [out]. [modifiedUtc] must
     *  be an EPUB-valid timestamp (yyyy-MM-ddThh:mm:ssZ) and
     *  [identifier] a unique identifier string (a URN is customary). */
    fun build(
        text: String,
        title: String,
        author: String?,
        vertical: Boolean,
        modifiedUtc: String,
        identifier: String,
        out: OutputStream
    ) {
        val sections = splitSections(text)
        val fileNames = sections.indices.map { "text/chapter-%03d.xhtml".format(it + 1) }

        val containerXml = """<?xml version="1.0" encoding="UTF-8"?>
<container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container">
  <rootfiles>
    <rootfile full-path="OEBPS/content.opf" media-type="application/oebps-package+xml"/>
  </rootfiles>
</container>
"""

        val opf = StringBuilder()
        opf.append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n")
        opf.append("<package xmlns=\"http://www.idpf.org/2007/opf\" version=\"3.0\" unique-identifier=\"bookid\" xml:lang=\"ja\">\n")
        opf.append("<metadata xmlns:dc=\"http://purl.org/dc/elements/1.1/\">\n")
        opf.append("<dc:identifier id=\"bookid\">").append(esc(identifier)).append("</dc:identifier>\n")
        opf.append("<dc:title>").append(esc(title)).append("</dc:title>\n")
        opf.append("<dc:language>ja</dc:language>\n")
        if (!author.isNullOrBlank()) {
            opf.append("<dc:creator>").append(esc(author)).append("</dc:creator>\n")
        }
        opf.append("<meta property=\"dcterms:modified\">").append(modifiedUtc).append("</meta>\n")
        opf.append("</metadata>\n<manifest>\n")
        opf.append("<item id=\"nav\" href=\"nav.xhtml\" media-type=\"application/xhtml+xml\" properties=\"nav\"/>\n")
        opf.append("<item id=\"css\" href=\"style.css\" media-type=\"text/css\"/>\n")
        fileNames.forEachIndexed { i, name ->
            opf.append("<item id=\"ch").append(i + 1).append("\" href=\"").append(name)
                .append("\" media-type=\"application/xhtml+xml\"/>\n")
        }
        opf.append("</manifest>\n")
        opf.append("<spine page-progression-direction=\"").append(if (vertical) "rtl" else "ltr").append("\">\n")
        fileNames.forEachIndexed { i, _ ->
            opf.append("<itemref idref=\"ch").append(i + 1).append("\"/>\n")
        }
        opf.append("</spine>\n</package>\n")

        val nav = StringBuilder()
        nav.append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n<!DOCTYPE html>\n")
        nav.append("<html xmlns=\"http://www.w3.org/1999/xhtml\" xmlns:epub=\"http://www.idpf.org/2007/ops\" xml:lang=\"ja\" lang=\"ja\">\n")
        nav.append("<head><title>目次</title></head>\n<body>\n")
        nav.append("<nav epub:type=\"toc\" id=\"toc\"><h1>目次</h1><ol>\n")
        sections.forEachIndexed { i, section ->
            nav.append("<li><a href=\"").append(fileNames[i]).append("\">")
                .append(esc(section.heading ?: title)).append("</a></li>\n")
        }
        nav.append("</ol></nav>\n</body>\n</html>\n")

        ZipOutputStream(out).use { zip ->
            // OCF: mimetype first, stored, no extra field.
            val mimeBytes = "application/epub+zip".toByteArray(Charsets.US_ASCII)
            val mimeEntry = ZipEntry("mimetype")
            mimeEntry.method = ZipEntry.STORED
            mimeEntry.size = mimeBytes.size.toLong()
            val crc = CRC32()
            crc.update(mimeBytes)
            mimeEntry.crc = crc.value
            zip.putNextEntry(mimeEntry)
            zip.write(mimeBytes)
            zip.closeEntry()

            fun add(name: String, content: String) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(content.toByteArray(Charsets.UTF_8))
                zip.closeEntry()
            }
            add("META-INF/container.xml", containerXml)
            add("OEBPS/content.opf", opf.toString())
            add("OEBPS/nav.xhtml", nav.toString())
            add("OEBPS/style.css", css(vertical))
            sections.forEachIndexed { i, section ->
                add("OEBPS/" + fileNames[i], sectionXhtml(section, title, "../style.css"))
            }
        }
    }
}
