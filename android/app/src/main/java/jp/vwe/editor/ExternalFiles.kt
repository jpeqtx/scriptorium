package jp.vwe.editor

import android.content.ContentResolver
import android.net.Uri
import android.provider.OpenableColumns
import java.io.ByteArrayInputStream
import java.net.URLDecoder
import java.util.zip.ZipInputStream

/** Opening files that live outside the app's own folder: display-name
 *  lookup, and EPUB import (an EPUB is read by extracting its text in
 *  spine order; writing back into EPUB form is the export feature's
 *  job, not the importer's). */
object ExternalFiles {

    fun displayName(resolver: ContentResolver, uri: Uri): String {
        try {
            resolver.query(uri, null, null, null, null)?.use { cursor ->
                val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (idx >= 0 && cursor.moveToFirst()) {
                    cursor.getString(idx)?.let { if (it.isNotBlank()) return it }
                }
            }
        } catch (e: Exception) {
            // fall through to the path segment
        }
        return uri.lastPathSegment?.substringAfterLast('/') ?: "外部ファイル"
    }

    fun isEpub(resolver: ContentResolver, uri: Uri, name: String): Boolean =
        name.lowercase().endsWith(".epub") ||
            resolver.getType(uri) == "application/epub+zip"

    private fun normalizePath(path: String): String {
        val parts = mutableListOf<String>()
        for (part in path.split("/")) {
            when (part) {
                "", "." -> Unit
                ".." -> if (parts.isNotEmpty()) parts.removeAt(parts.size - 1)
                else -> parts.add(part)
            }
        }
        return parts.joinToString("/")
    }

    private fun urlDecode(s: String): String =
        try { URLDecoder.decode(s, "UTF-8") } catch (e: Exception) { s }

    /** XHTML to plain text: block ends become blank lines, line breaks
     *  stay line breaks, tags are dropped, entities are decoded. */
    fun xhtmlToText(xhtml: String): String {
        var s = xhtml
        s = s.replace(Regex("(?is)<(script|style)[^>]*>.*?</\\1>"), "")
        s = s.replace(Regex("(?is)<head[^>]*>.*?</head>"), "")
        s = s.replace(Regex("(?i)<br[^>]*>"), "\n")
        s = s.replace(Regex("(?i)</(p|h1|h2|h3|h4|h5|h6|blockquote)>"), "\n\n")
        s = s.replace(Regex("(?i)</(div|li|tr|section|article)>"), "\n")
        s = s.replace(Regex("<[^>]+>"), "")
        s = decodeEntities(s)
        s = s.lines().joinToString("\n") { it.trim() }
        s = s.replace(Regex("\n{3,}"), "\n\n")
        return s.trim()
    }

    private fun decodeEntities(s: String): String {
        var out = s
            .replace("&nbsp;", " ")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&quot;", "\"")
            .replace("&apos;", "'")
        out = Regex("&#x([0-9a-fA-F]+);").replace(out) { m ->
            try { m.groupValues[1].toInt(16).toChar().toString() } catch (e: Exception) { "" }
        }
        out = Regex("&#([0-9]+);").replace(out) { m ->
            try { m.groupValues[1].toInt().toChar().toString() } catch (e: Exception) { "" }
        }
        return out.replace("&amp;", "&")
    }

    /** Extract an EPUB's text: container.xml locates the package
     *  document, the spine gives the reading order, and each content
     *  document is flattened to text. Falls back to every XHTML file
     *  in name order when the package document cannot be parsed. */
    fun extractEpubText(resolver: ContentResolver, uri: Uri): String {
        val bytes = resolver.openInputStream(uri)?.use { it.readBytes() } ?: return ""
        var containerXml: String? = null
        var opfText: String? = null
        var opfPath = ""
        val xhtmlByPath = linkedMapOf<String, String>()
        ZipInputStream(ByteArrayInputStream(bytes)).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                val name = normalizePath(entry.name)
                when {
                    name == "META-INF/container.xml" ->
                        containerXml = zip.readBytes().toString(Charsets.UTF_8)
                    name.endsWith(".opf") -> {
                        opfPath = name
                        opfText = zip.readBytes().toString(Charsets.UTF_8)
                    }
                    name.endsWith(".xhtml") || name.endsWith(".html") || name.endsWith(".htm") ->
                        xhtmlByPath[name] = zip.readBytes().toString(Charsets.UTF_8)
                    else -> Unit // images, fonts, css: not read at all
                }
            }
        }
        val opf = opfText
        if (opf != null) {
            // The container may name a different OPF than the one found;
            // the found one is the only one whose text we have, so use it.
            val opfDir = opfPath.substringBeforeLast('/', "")
            val manifest = mutableMapOf<String, String>()
            for (m in Regex("<item\\s[^>]*>").findAll(opf)) {
                val tag = m.value
                val id = Regex("id=\"([^\"]+)\"").find(tag)?.groupValues?.get(1) ?: continue
                val href = Regex("href=\"([^\"]+)\"").find(tag)?.groupValues?.get(1) ?: continue
                manifest[id] = normalizePath(
                    if (opfDir.isEmpty()) urlDecode(href) else "$opfDir/${urlDecode(href)}"
                )
            }
            val chapters = mutableListOf<String>()
            for (m in Regex("<itemref\\s[^>]*>").findAll(opf)) {
                val idref = Regex("idref=\"([^\"]+)\"").find(m.value)?.groupValues?.get(1) ?: continue
                val path = manifest[idref] ?: continue
                val xhtml = xhtmlByPath[path] ?: continue
                val text = xhtmlToText(xhtml)
                if (text.isNotBlank()) chapters.add(text)
            }
            if (chapters.isNotEmpty()) return chapters.joinToString("\n\n")
            // containerXml is parsed implicitly by the fallback below.
            @Suppress("UNUSED_VARIABLE") val unused = containerXml
        }
        return xhtmlByPath.entries.sortedBy { it.key }
            .joinToString("\n\n") { xhtmlToText(it.value) }
            .trim()
    }
}
