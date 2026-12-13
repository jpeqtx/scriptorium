package jp.vwe.editor

import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserFactory
import java.io.ByteArrayInputStream
import java.io.File
import java.net.URLDecoder
import java.util.zip.ZipFile

/**
 * An EPUB opened for the e-book reader: container, OPF,
 * spine, navigation, and the archive itself as the
 * resource store, so images and stylesheets are served
 * from inside the file at the places the text refers to
 * them (items 216, 223, 224).
 *
 * DRM-protected books are refused with the reason named;
 * an encryption.xml alone is not DRM — font obfuscation
 * only — and such books open (the obfuscated font simply
 * does not render, and the reader's font stands).
 */
class EpubBook private constructor(
    private val zip: ZipFile,
    override val title: String,
    override val author: String,
    override val toc: List<TocEntry>,
    private val spinePaths: List<String>,
    override val fixedLayout: Boolean,
    override val defaultVertical: Boolean
) : ReaderBook {

    override val docCount: Int get() = spinePaths.size

    override fun docPath(index: Int): String = spinePaths[index]

    override fun docHtml(index: Int): String {
        val bytes = readEntry(spinePaths[index])
            ?: return "<html><body><p>この章を読み取れませんでした。</p></body></html>"
        return String(bytes, Charsets.UTF_8)
    }

    override fun resource(path: String): Pair<ByteArray, String>? {
        val clean = normalize(path)
        var bytes = readEntry(clean)
        if (bytes == null) {
            // Some books refer to resources by a path that
            // differs in case or leading folders from the
            // entry name; fall back to the file name.
            val name = clean.substringAfterLast('/')
            val entry = zip.entries().asSequence().firstOrNull {
                !it.isDirectory &&
                    it.name.substringAfterLast('/').equals(name, ignoreCase = true)
            }
            if (entry != null) {
                bytes = try {
                    zip.getInputStream(entry).use { it.readBytes() }
                } catch (e: Exception) {
                    null
                }
            }
        }
        bytes ?: return null
        var mime = ReaderCss.mimeFor(clean)
        var data = bytes
        if (mime == "text/css") {
            // Vendor-prefixed EPUB properties become the
            // standard ones Chromium understands.
            val css = String(data, Charsets.UTF_8)
                .replace("-epub-", "")
                .replace("-webkit-", "")
            data = css.toByteArray(Charsets.UTF_8)
        }
        if (mime == "application/octet-stream" &&
            (clean.endsWith(".xhtml") || clean.endsWith(".html"))
        ) mime = "text/html"
        return data to mime
    }

    override fun close() {
        try {
            zip.close()
        } catch (e: Exception) {
            // Already closed; nothing to do.
        }
    }

    private fun readEntry(path: String): ByteArray? {
        val entry = zip.getEntry(path) ?: zip.getEntry(normalize(path)) ?: return null
        return try {
            zip.getInputStream(entry).use { it.readBytes() }
        } catch (e: Exception) {
            null
        }
    }

    companion object {

        class OpenResult(val book: EpubBook?, val error: String?)

        fun open(file: File): OpenResult {
            val zip = try {
                ZipFile(file)
            } catch (e: Exception) {
                return OpenResult(null, "EPUBとして開けませんでした: ${e.message}")
            }
            fun fail(msg: String): OpenResult {
                try { zip.close() } catch (e: Exception) { }
                return OpenResult(null, msg)
            }
            // DRM markers: Adobe ADEPT, Readium LCP, Apple
            // FairPlay. encryption.xml alone is not in this
            // list — it also covers font obfuscation only.
            val names = zip.entries().asSequence().map { it.name }.toSet()
            val drm = when {
                "META-INF/rights.xml" in names -> "Adobe DRM"
                "META-INF/license.lcpl" in names -> "Readium LCP DRM"
                "META-INF/sinf.xml" in names -> "Apple FairPlay DRM"
                else -> null
            }
            if (drm != null) {
                return fail("このEPUBは${drm}で保護されているため開けません。")
            }
            val container = readZip(zip, "META-INF/container.xml")
                ?: return fail("EPUBのcontainer.xmlがありません。")
            val opfPath = parseContainer(container)
                ?: return fail("EPUBのOPFの場所が分かりません。")
            val opfBytes = readZip(zip, opfPath)
                ?: return fail("EPUBのOPFを読み取れませんでした。")
            val opf = parseOpf(opfBytes, opfPath)
            if (opf.spine.isEmpty()) {
                return fail("EPUBの本文（spine）が空です。")
            }
            val toc = parseToc(zip, opf)
            val vertical = opf.pageProgression == "rtl" ||
                spineDeclaresVertical(zip, opf.spine)
            return OpenResult(
                EpubBook(
                    zip,
                    opf.title.ifEmpty { file.nameWithoutExtension },
                    opf.creator,
                    toc,
                    opf.spine,
                    opf.fixedLayout,
                    vertical
                ),
                null
            )
        }

        private fun readZip(zip: ZipFile, path: String): ByteArray? {
            val entry = zip.getEntry(path) ?: return null
            return try {
                zip.getInputStream(entry).use { it.readBytes() }
            } catch (e: Exception) {
                null
            }
        }

        private fun parser(bytes: ByteArray): XmlPullParser {
            val factory = XmlPullParserFactory.newInstance()
            factory.isNamespaceAware = false
            val p = factory.newPullParser()
            p.setInput(ByteArrayInputStream(bytes), "UTF-8")
            return p
        }

        private fun parseContainer(bytes: ByteArray): String? {
            val p = parser(bytes)
            var event = p.eventType
            while (event != XmlPullParser.END_DOCUMENT) {
                if (event == XmlPullParser.START_TAG &&
                    p.name.substringAfter(':') == "rootfile"
                ) {
                    return p.getAttributeValue(null, "full-path")
                }
                event = p.next()
            }
            return null
        }

        private class Opf(
            val title: String,
            val creator: String,
            val spine: List<String>,
            val pageProgression: String?,
            val fixedLayout: Boolean,
            val navPath: String?,
            val ncxPath: String?,
            val opfDir: String,
            val coverPath: String?
        )

        private fun parseOpf(bytes: ByteArray, opfPath: String): Opf {
            val opfDir = opfPath.substringBeforeLast('/', "")
            var title = ""
            var creator = ""
            var fixed = false
            var progression: String? = null
            var coverId: String? = null
            val manifest = mutableMapOf<String, Pair<String, String>>()
            val spineIds = mutableListOf<String>()
            val p = parser(bytes)
            var event = p.eventType
            var currentTag = ""
            while (event != XmlPullParser.END_DOCUMENT) {
                when (event) {
                    XmlPullParser.START_TAG -> {
                        currentTag = p.name.substringAfter(':')
                        when (currentTag) {
                            "meta" -> {
                                val property = p.getAttributeValue(null, "property")
                                val name = p.getAttributeValue(null, "name")
                                val content = p.getAttributeValue(null, "content")
                                if ((property == "rendition:layout" ||
                                        name == "rendition:layout") &&
                                    content == "pre-paginated"
                                ) fixed = true
                                if (name == "cover" && !content.isNullOrEmpty()) {
                                    coverId = content
                                }
                            }
                            "item" -> {
                                val id = p.getAttributeValue(null, "id") ?: ""
                                val href = p.getAttributeValue(null, "href") ?: ""
                                val props = p.getAttributeValue(null, "properties") ?: ""
                                if (id.isNotEmpty()) manifest[id] = href to props
                            }
                            "spine" -> {
                                progression = p.getAttributeValue(
                                    null, "page-progression-direction"
                                )
                            }
                            "itemref" -> {
                                val idref = p.getAttributeValue(null, "idref")
                                val linear = p.getAttributeValue(null, "linear")
                                if (idref != null && linear != "no") {
                                    spineIds.add(idref)
                                }
                            }
                        }
                    }
                    XmlPullParser.TEXT -> {
                        val text = p.text?.trim().orEmpty()
                        if (text.isNotEmpty()) {
                            when (currentTag) {
                                "title" -> if (title.isEmpty()) title = text
                                "creator" -> if (creator.isEmpty()) creator = text
                            }
                        }
                    }
                    XmlPullParser.END_TAG -> currentTag = ""
                }
                event = p.next()
            }
            fun resolve(href: String): String {
                val decoded = try {
                    URLDecoder.decode(href, "UTF-8")
                } catch (e: Exception) {
                    href
                }
                return normalize(if (opfDir.isEmpty()) decoded else "$opfDir/$decoded")
            }
            val spine = spineIds.mapNotNull { manifest[it]?.first }
                .map { resolve(it) }
            var navPath: String? = null
            var ncxPath: String? = null
            var coverPath: String? = null
            for ((_, hrefProps) in manifest) {
                val (href, props) = hrefProps
                if ("nav" in props.split(' ')) navPath = resolve(href)
                if (href.endsWith(".ncx", ignoreCase = true)) ncxPath = resolve(href)
                if ("cover-image" in props.split(' ')) coverPath = resolve(href)
            }
            if (coverPath == null && coverId != null) {
                manifest[coverId]?.first?.let { coverPath = resolve(it) }
            }
            return Opf(
                title, creator, spine, progression, fixed,
                navPath, ncxPath, opfDir, coverPath
            )
        }

        /** The book's own CSS declaring vertical writing,
         *  checked on the first spine documents. */
        private fun spineDeclaresVertical(zip: ZipFile, spine: List<String>): Boolean {
            for (path in spine.take(3)) {
                val bytes = readZip(zip, path) ?: continue
                val text = String(bytes, Charsets.UTF_8)
                if (text.contains("vertical-rl")) return true
                // Linked stylesheets of the first documents.
                val hrefs = Regex("(?is)<link[^>]+href=\"([^\"]+\\.css)\"")
                    .findAll(text).map { it.groupValues[1] }.take(3)
                val dir = path.substringBeforeLast('/', "")
                for (href in hrefs) {
                    val cssPath = normalize(if (dir.isEmpty()) href else "$dir/$href")
                    val css = readZip(zip, cssPath) ?: continue
                    if (String(css, Charsets.UTF_8).contains("vertical-rl")) return true
                }
            }
            return false
        }

        private fun parseToc(zip: ZipFile, opf: Opf): List<TocEntry> {
            val spineIndex = opf.spine.withIndex().associate { it.value to it.index }
            fun entryFor(label: String, href: String, baseDir: String): TocEntry? {
                val clean = href.substringBefore('#')
                val fragment = href.substringAfter('#', "").ifEmpty { null }
                val decoded = try {
                    URLDecoder.decode(clean, "UTF-8")
                } catch (e: Exception) {
                    clean
                }
                val path = normalize(
                    if (baseDir.isEmpty()) decoded else "$baseDir/$decoded"
                )
                val doc = spineIndex[path] ?: return null
                return TocEntry(label.trim(), doc, fragment)
            }
            // EPUB 3 navigation document first.
            if (opf.navPath != null) {
                val bytes = readZip(zip, opf.navPath)
                if (bytes != null) {
                    val html = String(bytes, Charsets.UTF_8)
                    val navDir = opf.navPath.substringBeforeLast('/', "")
                    val entries = mutableListOf<TocEntry>()
                    // The toc nav only: cut from epub:type="toc"
                    // to its closing tag when present.
                    val tocStart = html.indexOf("epub:type=\"toc\"")
                    val scope = if (tocStart >= 0) {
                        val navEnd = html.indexOf("</nav>", tocStart)
                        if (navEnd > tocStart) html.substring(tocStart, navEnd)
                        else html.substring(tocStart)
                    } else html
                    val linkRe = Regex("(?is)<a\\b[^>]*href=\"([^\"]+)\"[^>]*>(.*?)</a>")
                    for (m in linkRe.findAll(scope)) {
                        val label = m.groupValues[2]
                            .replace(Regex("(?is)<[^>]+>"), "")
                            .replace("&amp;", "&").trim()
                        if (label.isEmpty()) continue
                        entryFor(label, m.groupValues[1], navDir)?.let { entries.add(it) }
                    }
                    if (entries.isNotEmpty()) return entries
                }
            }
            // EPUB 2 NCX.
            if (opf.ncxPath != null) {
                val bytes = readZip(zip, opf.ncxPath)
                if (bytes != null) {
                    val ncxDir = opf.ncxPath.substringBeforeLast('/', "")
                    val entries = mutableListOf<TocEntry>()
                    val p = parser(bytes)
                    var event = p.eventType
                    var label = ""
                    var inLabel = false
                    while (event != XmlPullParser.END_DOCUMENT) {
                        when (event) {
                            XmlPullParser.START_TAG -> {
                                when (p.name.substringAfter(':')) {
                                    "navLabel" -> inLabel = true
                                    "content" -> {
                                        val src = p.getAttributeValue(null, "src")
                                        if (src != null && label.isNotBlank()) {
                                            entryFor(label, src, ncxDir)
                                                ?.let { entries.add(it) }
                                        }
                                        label = ""
                                    }
                                }
                            }
                            XmlPullParser.TEXT -> {
                                if (inLabel) label += p.text.orEmpty()
                            }
                            XmlPullParser.END_TAG -> {
                                if (p.name.substringAfter(':') == "navLabel") {
                                    inLabel = false
                                }
                            }
                        }
                        event = p.next()
                    }
                    if (entries.isNotEmpty()) return entries
                }
            }
            return emptyList()
        }

        /** Cover image bytes for the shelf, read without
         *  opening the book; null when the book names no
         *  cover. */
        fun coverBytes(file: File): ByteArray? {
            val zip = try {
                ZipFile(file)
            } catch (e: Exception) {
                return null
            }
            return try {
                val container = readZip(zip, "META-INF/container.xml")
                    ?: return null
                val opfPath = parseContainer(container) ?: return null
                val opfBytes = readZip(zip, opfPath) ?: return null
                val opf = parseOpf(opfBytes, opfPath)
                val cover = opf.coverPath ?: return null
                readZip(zip, cover)
            } catch (e: Exception) {
                null
            } finally {
                try { zip.close() } catch (e: Exception) { }
            }
        }

        /** Resolve "." and ".." segments in an archive path. */
        fun normalize(path: String): String {
            val parts = mutableListOf<String>()
            for (part in path.replace('\\', '/').split('/')) {
                when (part) {
                    "", "." -> Unit
                    ".." -> if (parts.isNotEmpty()) parts.removeAt(parts.lastIndex)
                    else -> parts.add(part)
                }
            }
            return parts.joinToString("/")
        }
    }
}
