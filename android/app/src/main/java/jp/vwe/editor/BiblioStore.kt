package jp.vwe.editor

import android.content.Context
import android.net.Uri
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Literature management storage (spec item B9).
 *
 * Bibliographic entries live in a biblio.json index inside a
 * Biblio folder — in the SCRIPTORIUM container when a folder is
 * granted, in the app folder otherwise. Each entry can carry a
 * reading note: an ordinary plain-text file next to the index,
 * opened in the editor like any manuscript. BibTeX import/export
 * follows the tolerant subset verified in tests/bibtex_test.py.
 */
object BiblioStore {

    const val FOLDER = "Biblio"
    private const val INDEX_NAME = "biblio.json"

    val TYPES = listOf("book", "article", "web", "other")
    val TYPE_NAMES = mapOf(
        "book" to "書籍", "article" to "論文・記事",
        "web" to "Web", "other" to "その他"
    )
    val STATUSES = listOf("未読", "読書中", "読了")

    data class Entry(
        val id: String,
        var type: String = "book",
        var title: String = "",
        var authors: String = "",
        var year: String = "",
        var publisher: String = "",
        var journal: String = "",
        var volume: String = "",
        var pages: String = "",
        var isbn: String = "",
        var doi: String = "",
        var url: String = "",
        var status: String = "未読",
        val tags: MutableList<String> = mutableListOf(),
        var noteFile: String = "",
        /** The content:// Uri the note file was created with
         *  (tree mode): on the user's phone the note could
         *  never be found by name again, so a note could
         *  never be opened at all (item 156). */
        var noteUri: String = ""
    )

    fun useTree(context: Context): Boolean = Storage.docsTreeUri(context) != null

    private fun appDir(context: Context): File =
        File(Storage.docsDir(context), "biblio").apply { mkdirs() }

    fun newEntry(): Entry {
        val id = java.util.UUID.randomUUID().toString().substring(0, 8)
        return Entry(id = id, noteFile = "note_$id.txt")
    }

    // ---- index ----

    fun load(context: Context): MutableList<Entry> {
        val bytes = readIndexBytes(context) ?: return mutableListOf()
        try {
            return parseEntries(bytes)
        } catch (e: Exception) {
            // fall through to the one-generation backup
        }
        if (useTree(context)) {
            val bak = Storage.readControlBytes(context, FOLDER, "$INDEX_NAME.bak")
            if (bak != null) {
                try {
                    return parseEntries(bak)
                } catch (e: Exception) {
                    // both copies unreadable
                }
            }
        }
        return mutableListOf()
    }

    private fun parseEntries(bytes: ByteArray): MutableList<Entry> {
        return try {
            val root = JSONObject(String(bytes, Charsets.UTF_8))
            val arr = root.optJSONArray("entries") ?: return mutableListOf()
            val out = mutableListOf<Entry>()
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val tags = mutableListOf<String>()
                val ta = o.optJSONArray("tags")
                if (ta != null) for (j in 0 until ta.length()) tags.add(ta.optString(j))
                out.add(
                    Entry(
                        id = o.optString("id"),
                        type = o.optString("type", "book"),
                        title = o.optString("title"),
                        authors = o.optString("authors"),
                        year = o.optString("year"),
                        publisher = o.optString("publisher"),
                        journal = o.optString("journal"),
                        volume = o.optString("volume"),
                        pages = o.optString("pages"),
                        isbn = o.optString("isbn"),
                        doi = o.optString("doi"),
                        url = o.optString("url"),
                        status = o.optString("status", "未読"),
                        tags = tags,
                        noteFile = o.optString("noteFile"),
                        noteUri = o.optString("noteUri")
                    )
                )
            }
            out
        } catch (e: Exception) {
            mutableListOf()
        }
    }

    fun save(context: Context, entries: List<Entry>): Boolean {
        val root = JSONObject()
        val arr = JSONArray()
        for (e in entries) {
            val o = JSONObject()
            o.put("id", e.id)
            o.put("type", e.type)
            o.put("title", e.title)
            o.put("authors", e.authors)
            o.put("year", e.year)
            o.put("publisher", e.publisher)
            o.put("journal", e.journal)
            o.put("volume", e.volume)
            o.put("pages", e.pages)
            o.put("isbn", e.isbn)
            o.put("doi", e.doi)
            o.put("url", e.url)
            o.put("status", e.status)
            val tags = JSONArray()
            for (t in e.tags) tags.put(t)
            o.put("tags", tags)
            o.put("noteFile", e.noteFile)
            if (e.noteUri.isNotEmpty()) o.put("noteUri", e.noteUri)
            arr.put(o)
        }
        root.put("entries", arr)
        return writeIndexBytes(context, root.toString().toByteArray(Charsets.UTF_8))
    }

    private fun readIndexBytes(context: Context): ByteArray? {
        return if (useTree(context)) {
            Storage.readControlBytes(context, FOLDER, INDEX_NAME)
        } else {
            val f = File(appDir(context), INDEX_NAME)
            if (f.exists()) try { f.readBytes() } catch (e: Exception) { null } else null
        }
    }

    private fun writeIndexBytes(context: Context, bytes: ByteArray): Boolean {
        if (useTree(context)) {
            val old = Storage.readControlBytes(context, FOLDER, INDEX_NAME)
            if (old != null && !old.contentEquals(bytes)) {
                Storage.writeControlBytes(context, FOLDER, "$INDEX_NAME.bak", old)
            }
            return Storage.writeControlBytes(context, FOLDER, INDEX_NAME, bytes)
        }
        val f = File(appDir(context), INDEX_NAME)
        return try {
            val tmp = File(appDir(context), "$INDEX_NAME.tmp")
            tmp.writeBytes(bytes)
            if (!tmp.renameTo(f)) {
                f.writeBytes(bytes)
                tmp.delete()
            }
            true
        } catch (e: Exception) {
            false
        }
    }

    // ---- note files ----

    fun noteUri(context: Context, entry: Entry): Uri? {
        if (entry.noteUri.isNotEmpty()) {
            try {
                return Uri.parse(entry.noteUri)
            } catch (e: Exception) {
                // fall through to the name lookup
            }
        }
        return Storage.findTreeDoc(context, FOLDER, entry.noteFile)?.uri
    }

    fun noteFile(context: Context, entry: Entry): File =
        File(appDir(context), entry.noteFile)

    fun noteExists(context: Context, entry: Entry): Boolean {
        return if (useTree(context)) noteUri(context, entry) != null
        else noteFile(context, entry).exists()
    }

    fun createNote(context: Context, entry: Entry): Boolean {
        return if (useTree(context)) {
            val uri = Storage.createTreeDoc(context, FOLDER, entry.noteFile, ByteArray(0))
            if (uri != null) {
                entry.noteUri = uri.toString()
                true
            } else {
                false
            }
        } else {
            try {
                noteFile(context, entry).writeBytes(ByteArray(0))
                true
            } catch (e: Exception) {
                false
            }
        }
    }

    fun deleteNote(context: Context, entry: Entry) {
        if (useTree(context)) {
            val uri = noteUri(context, entry) ?: return
            try {
                android.provider.DocumentsContract.deleteDocument(context.contentResolver, uri)
            } catch (e: Exception) {
            }
        } else {
            try { noteFile(context, entry).delete() } catch (e: Exception) {}
        }
    }

    // ---- citation ----

    /** Japanese academic citation form, from the parts present. */
    fun citation(e: Entry): String {
        val sb = StringBuilder()
        if (e.authors.isNotBlank()) sb.append(e.authors)
        if (e.year.isNotBlank()) sb.append("（").append(e.year).append("）")
        when (e.type) {
            "book" -> {
                if (e.title.isNotBlank()) sb.append("『").append(e.title).append("』")
                if (e.publisher.isNotBlank()) sb.append(e.publisher)
            }
            "article" -> {
                if (e.title.isNotBlank()) sb.append("「").append(e.title).append("」")
                if (e.journal.isNotBlank()) sb.append("『").append(e.journal).append("』")
                if (e.volume.isNotBlank()) sb.append(e.volume)
                if (e.pages.isNotBlank()) sb.append(", pp.").append(e.pages)
            }
            else -> {
                if (e.title.isNotBlank()) sb.append("「").append(e.title).append("」")
                if (e.url.isNotBlank()) sb.append(e.url)
            }
        }
        return sb.toString()
    }

    // ---- BibTeX ----

    fun toBibtex(entries: List<Entry>): String {
        val order = listOf(
            "author", "title", "publisher", "journal", "year",
            "volume", "pages", "isbn", "doi", "url"
        )
        val out = StringBuilder()
        for (e in entries) {
            val type = when (e.type) {
                "book" -> "book"
                "article" -> "article"
                else -> "misc"
            }
            val fields = linkedMapOf<String, String>()
            if (e.authors.isNotBlank()) fields["author"] = e.authors
            if (e.title.isNotBlank()) fields["title"] = e.title
            if (e.publisher.isNotBlank()) fields["publisher"] = e.publisher
            if (e.journal.isNotBlank()) fields["journal"] = e.journal
            if (e.year.isNotBlank()) fields["year"] = e.year
            if (e.volume.isNotBlank()) fields["volume"] = e.volume
            if (e.pages.isNotBlank()) fields["pages"] = e.pages
            if (e.isbn.isNotBlank()) fields["isbn"] = e.isbn
            if (e.doi.isNotBlank()) fields["doi"] = e.doi
            if (e.url.isNotBlank()) fields["url"] = e.url
            val keys = order.filter { fields.containsKey(it) }
            out.append("@").append(type).append("{ref_").append(e.id).append(",\n")
            keys.forEachIndexed { i, k ->
                out.append("  ").append(k).append(" = {").append(fields[k]).append("}")
                if (i < keys.size - 1) out.append(",")
                out.append("\n")
            }
            out.append("}\n\n")
        }
        return out.toString()
    }

    // ---- RIS ----

    private val TY_OUT = mapOf(
        "book" to "BOOK", "article" to "JOUR",
        "web" to "ELEC", "other" to "GEN"
    )
    private val TY_IN = mapOf(
        "BOOK" to "book", "JOUR" to "article", "JFULL" to "article",
        "ELEC" to "web", "GEN" to "other", "CHAP" to "book"
    )

    // Split on 、, ， and " and " only: an ASCII comma is the
    // BibTeX inverted-name form ("Smith, John"), and splitting
    // there manufactured two authors out of one (audit
    // 2026-11-28).
    private fun splitAuthors(authors: String): List<String> =
        authors.split(Regex("[、，]|\\s+and\\s+"))
            .map { it.trim() }.filter { it.isNotEmpty() }

    fun toRis(entries: List<Entry>): String {
        val out = StringBuilder()
        fun line(tag: String, value: String) {
            out.append(tag).append("  - ").append(value).append("\n")
        }
        for (e in entries) {
            line("TY", TY_OUT[e.type] ?: "GEN")
            if (e.title.isNotBlank()) line("TI", e.title)
            for (a in splitAuthors(e.authors)) line("AU", a)
            if (e.year.isNotBlank()) line("PY", e.year)
            if (e.publisher.isNotBlank()) line("PB", e.publisher)
            if (e.journal.isNotBlank()) line("JO", e.journal)
            if (e.volume.isNotBlank()) line("VL", e.volume)
            if (e.pages.isNotBlank()) {
                // The edit screen itself suggests "45--61"; the
                // old single-dash split cut at the FIRST dash
                // and produced EP=-61 (audit 2026-11-28).
                val m = Regex("^(.+?)\\s*[-–—]+\\s*(.+)$").find(
                    e.pages.trim().replace("--", "-")
                )
                if (m != null) {
                    line("SP", m.groupValues[1])
                    line("EP", m.groupValues[2])
                } else {
                    line("SP", e.pages)
                }
            }
            if (e.isbn.isNotBlank()) line("SN", e.isbn)
            if (e.doi.isNotBlank()) line("DO", e.doi)
            if (e.url.isNotBlank()) line("UR", e.url)
            for (t in e.tags) line("KW", t)
            out.append("ER  - \n")
        }
        return out.toString()
    }

    /** Tolerant RIS parser (mirrors tests/ris_test.py). */
    fun parseRis(text: String): List<Entry> {
        val lineRe = Regex("^([A-Z0-9]{2})\\s+-\\s?(.*)$")
        val raw = mutableListOf<MutableMap<String, MutableList<String>>>()
        var cur: MutableMap<String, MutableList<String>>? = null
        fun flush() {
            cur?.let { raw.add(it) }
            cur = null
        }
        for (line in text.replace("\r\n", "\n").split("\n")) {
            val m = lineRe.find(line) ?: continue
            val tag = m.groupValues[1]
            val value = m.groupValues[2].trim()
            if (tag == "TY") {
                flush()
                val map = mutableMapOf<String, MutableList<String>>()
                map["type"] = mutableListOf(TY_IN[value] ?: "other")
                cur = map
                continue
            }
            val c = cur ?: continue
            if (tag == "ER") {
                flush()
                continue
            }
            c.getOrPut(tag) { mutableListOf() }.add(value)
        }
        flush()
        val out = mutableListOf<Entry>()
        for (c in raw) {
            val e = newEntry()
            fun first(tag: String): String = c[tag]?.firstOrNull() ?: ""
            e.type = first("type").ifEmpty { "other" }
            e.title = first("TI")
            e.authors = (c["AU"] ?: emptyList()).joinToString("、")
            val yearRaw = first("PY").ifEmpty { first("Y1") }
            e.year = Regex("\\d{4}").find(yearRaw)?.value ?: ""
            e.publisher = first("PB")
            e.journal = first("JO").ifEmpty { first("T2") }
            e.volume = first("VL")
            val sp = first("SP")
            val ep = first("EP")
            e.pages = if (ep.isNotEmpty()) "$sp-$ep" else sp
            e.isbn = first("SN")
            e.doi = first("DO")
            e.url = first("UR")
            e.tags.clear()
            e.tags.addAll(c["KW"] ?: emptyList())
            out.add(e)
        }
        return out
    }

    /** Tolerant BibTeX parser (mirrors tests/bibtex_test.py). */
    fun parseBibtex(text: String): List<Entry> {
        val out = mutableListOf<Entry>()
        var i = 0
        val entryRe = Regex("""@\s*([A-Za-z]+)\s*\{""")
        while (true) {
            val m = entryRe.find(text, i) ?: break
            val type = m.groupValues[1].lowercase()
            var depth = 1
            var j = m.range.last + 1
            while (j < text.length && depth > 0) {
                when (text[j]) {
                    '{' -> depth++
                    '}' -> depth--
                }
                j++
            }
            val body = text.substring(m.range.last + 1, j - 1)
            i = j
            if (type in listOf("comment", "preamble", "string")) continue
            val parts = splitTopLevel(body)
            if (parts.isEmpty()) continue
            val fields = mutableMapOf<String, String>()
            for (part in parts.drop(1)) {
                val eq = part.indexOf('=')
                if (eq < 0) continue
                val name = part.substring(0, eq).trim().lowercase()
                var value = part.substring(eq + 1).trim()
                if (value.length >= 2 && value.startsWith("{") && value.endsWith("}")) {
                    value = value.substring(1, value.length - 1)
                } else if (value.length >= 2 && value.startsWith("\"") && value.endsWith("\"")) {
                    value = value.substring(1, value.length - 1)
                }
                value = value.replace("{", "").replace("}", "")
                    .replace(Regex("""\s+"""), " ").trim()
                fields[name] = value
            }
            val e = newEntry()
            e.type = when (type) {
                "book" -> "book"
                "article" -> "article"
                else -> if (fields["url"] != null) "web" else "other"
            }
            e.title = fields["title"] ?: ""
            e.authors = fields["author"] ?: ""
            e.year = fields["year"] ?: ""
            e.publisher = fields["publisher"] ?: ""
            e.journal = fields["journal"] ?: ""
            e.volume = fields["volume"] ?: ""
            e.pages = fields["pages"] ?: ""
            e.isbn = fields["isbn"] ?: ""
            e.doi = fields["doi"] ?: ""
            e.url = fields["url"] ?: ""
            out.add(e)
        }
        return out
    }

    private fun splitTopLevel(body: String): List<String> {
        val parts = mutableListOf<String>()
        val cur = StringBuilder()
        var depth = 0
        var inStr = false
        for (ch in body) {
            if (ch == '"' && (cur.isEmpty() || cur.last() != '\\')) inStr = !inStr
            if (!inStr) {
                when (ch) {
                    '{' -> depth++
                    '}' -> depth--
                    ',' -> if (depth == 0) {
                        parts.add(cur.toString())
                        cur.clear()
                        continue
                    }
                }
            }
            cur.append(ch)
        }
        if (cur.isNotEmpty()) parts.add(cur.toString())
        return parts
    }
}
