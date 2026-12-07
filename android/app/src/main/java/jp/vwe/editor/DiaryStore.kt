package jp.vwe.editor

import android.content.Context
import android.net.Uri
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Diary / research journal storage (spec item B8).
 *
 * Entries are plain-text files (Markdown as written) in a Diary
 * folder — inside the SCRIPTORIUM container when a folder is
 * granted (so the one-folder device move carries the diary), in
 * the app folder otherwise. A small diary.json in the same folder
 * holds the index: date, time, title, and tags per entry. The
 * entry texts themselves stay ordinary files the editor opens in
 * place, in vertical writing like everything else.
 */
object DiaryStore {

    const val FOLDER = "Diary"
    private const val INDEX_NAME = "diary.json"

    data class Journal(
        val id: String,
        var name: String            // 〇〇研究日誌 / 〇〇日記 — free naming
    )

    data class Entry(
        val id: String,
        var date: String,           // yyyy-MM-dd
        var time: String,           // HH:mm
        var title: String,
        val tags: MutableList<String>,
        var file: String,           // file name inside the Diary folder
        var journal: String = DEFAULT_JOURNAL,
        /** The content:// Uri the entry file was created with
         *  (tree mode). On the user's phone a created document
         *  can never be found by name again, so the entry keeps
         *  the one certain handle it has (item 156). */
        var uri: String = ""
    )

    const val DEFAULT_JOURNAL = "default"

    data class Data(
        val journals: MutableList<Journal>,
        val entries: MutableList<Entry>
    )

    fun useTree(context: Context): Boolean = Storage.docsTreeUri(context) != null

    private fun appDiaryDir(context: Context): File =
        File(Storage.docsDir(context), "diary").apply { mkdirs() }

    // ---- index ----

    /** Load journals + entries. Pre-journal indexes (no journals
     *  array) migrate in place: every entry joins the default
     *  journal named 日記. Entry files stay flat in the Diary
     *  folder — a journal is a grouping over ordinary files,
     *  like a notebook over its notes. */
    fun loadData(context: Context): Data {
        val bytes = readIndexBytes(context)
            ?: return Data(mutableListOf(Journal(DEFAULT_JOURNAL, "日記")), mutableListOf())
        try {
            return parseData(bytes)
        } catch (e: Exception) {
            // fall through to the one-generation backup
        }
        if (useTree(context)) {
            val bak = Storage.readControlBytes(context, FOLDER, "$INDEX_NAME.bak")
            if (bak != null) {
                try {
                    return parseData(bak)
                } catch (e: Exception) {
                    // both copies unreadable
                }
            }
        }
        return Data(mutableListOf(Journal(DEFAULT_JOURNAL, "日記")), mutableListOf())
    }

    private fun parseData(bytes: ByteArray): Data {
        val root = JSONObject(String(bytes, Charsets.UTF_8))
        val journals = mutableListOf<Journal>()
        val ja = root.optJSONArray("journals")
        if (ja != null) {
            for (i in 0 until ja.length()) {
                val o = ja.optJSONObject(i) ?: continue
                journals.add(Journal(o.optString("id"), o.optString("name")))
            }
        }
        if (journals.isEmpty()) {
            journals.add(Journal(DEFAULT_JOURNAL, "日記"))
        }
        val entries = parseEntries(root)
        for (e in entries) {
            if (journals.none { it.id == e.journal }) e.journal = journals[0].id
        }
        return Data(journals, entries)
    }

    fun saveData(context: Context, data: Data): Boolean {
        val root = JSONObject()
        val ja = JSONArray()
        for (j in data.journals) {
            val o = JSONObject()
            o.put("id", j.id)
            o.put("name", j.name)
            ja.put(o)
        }
        root.put("journals", ja)
        val arr = JSONArray()
        for (e in data.entries) {
            val o = JSONObject()
            o.put("id", e.id)
            o.put("date", e.date)
            o.put("time", e.time)
            o.put("title", e.title)
            val tags = JSONArray()
            for (t in e.tags) tags.put(t)
            o.put("tags", tags)
            o.put("file", e.file)
            o.put("journal", e.journal)
            if (e.uri.isNotEmpty()) o.put("uri", e.uri)
            arr.put(o)
        }
        root.put("entries", arr)
        return writeIndexBytes(context, root.toString().toByteArray(Charsets.UTF_8))
    }

    fun newJournal(name: String): Journal =
        Journal(java.util.UUID.randomUUID().toString().substring(0, 8), name)

    private fun parseEntries(root: JSONObject): MutableList<Entry> {
        val out = mutableListOf<Entry>()
        val arr = root.optJSONArray("entries") ?: return out
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val tags = mutableListOf<String>()
            val ta = o.optJSONArray("tags")
            if (ta != null) for (j in 0 until ta.length()) tags.add(ta.optString(j))
            out.add(
                Entry(
                    o.optString("id"), o.optString("date"), o.optString("time"),
                    o.optString("title"), tags, o.optString("file"),
                    o.optString("journal", DEFAULT_JOURNAL),
                    o.optString("uri")
                )
            )
        }
        return out
    }

    private fun readIndexBytes(context: Context): ByteArray? {
        return if (useTree(context)) {
            Storage.readControlBytes(context, FOLDER, INDEX_NAME)
        } else {
            val f = File(appDiaryDir(context), INDEX_NAME)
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
        val f = File(appDiaryDir(context), INDEX_NAME)
        return try {
            val tmp = File(appDiaryDir(context), "$INDEX_NAME.tmp")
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

    // ---- entry files ----

    /** The Uri (tree) or absolute path (app folder) for an entry. */
    fun entryUri(context: Context, entry: Entry): Uri? {
        if (entry.uri.isNotEmpty()) {
            try {
                return Uri.parse(entry.uri)
            } catch (e: Exception) {
                // fall through to the name lookup
            }
        }
        Storage.findTreeDoc(context, FOLDER, entry.file)?.let { return it.uri }
        return Storage.listTreeDocs(context, FOLDER)
            .firstOrNull { it.name == entry.file }?.uri
    }

    fun entryFile(context: Context, entry: Entry): File =
        File(appDiaryDir(context), entry.file)

    fun entryExists(context: Context, entry: Entry): Boolean {
        return if (useTree(context)) {
            entryUri(context, entry) != null
        } else {
            entryFile(context, entry).exists()
        }
    }

    fun readEntryBytes(context: Context, entry: Entry): ByteArray? {
        return if (useTree(context)) {
            val uri = entryUri(context, entry) ?: return null
            Storage.readTreeDoc(context, uri)
        } else {
            val f = entryFile(context, entry)
            if (f.exists()) try { f.readBytes() } catch (e: Exception) { null } else null
        }
    }

    /** Write an entry's body bytes; returns success. */
    fun writeEntryBytes(context: Context, entry: Entry, bytes: ByteArray): Boolean {
        return if (useTree(context)) {
            val uri = entryUri(context, entry) ?: return false
            Storage.writeTreeDoc(context, uri, bytes)
        } else {
            try {
                entryFile(context, entry).writeBytes(bytes)
                true
            } catch (e: Exception) {
                false
            }
        }
    }

    /** Append text to today's entry of the default journal,
     *  creating the entry when today has none (the jotter's
     *  今日の日記へ送る, nav audit 2026-11-28). The title is
     *  set from the text when the entry is new or was empty. */
    fun appendToToday(context: Context, text: String): Boolean {
        val data = loadData(context)
        val today = java.time.LocalDate.now().toString()
        val now = java.time.LocalTime.now()
        val time = "%02d:%02d".format(now.hour, now.minute)
        val existing = data.entries
            .filter { it.journal == DEFAULT_JOURNAL && it.date == today }
            .maxWithOrNull(compareBy { it.time })
        if (existing != null) {
            val cur = readEntryBytes(context, existing)
                ?.let { Encodings.decode(it).text } ?: ""
            val merged = if (cur.isBlank()) text else cur.trimEnd() + "\n\n" + text
            if (!writeEntryBytes(context, existing, merged.toByteArray(Charsets.UTF_8))) {
                return false
            }
            if (cur.isBlank()) {
                existing.title = titleFromText(text)
                return saveData(context, data)
            }
            return true
        }
        val e = newEntry(today, time, DEFAULT_JOURNAL)
        if (!createEntryFile(context, e)) return false
        if (!writeEntryBytes(context, e, text.toByteArray(Charsets.UTF_8))) {
            deleteEntryFile(context, e)
            return false
        }
        e.title = titleFromText(text)
        data.entries.add(e)
        return saveData(context, data)
    }

    /** Create the entry's file with empty content; returns success. */
    fun createEntryFile(context: Context, entry: Entry): Boolean {
        return if (useTree(context)) {
            val uri = Storage.createTreeDoc(context, FOLDER, entry.file, ByteArray(0))
            if (uri != null) {
                entry.uri = uri.toString()
                true
            } else {
                false
            }
        } else {
            try {
                entryFile(context, entry).writeBytes(ByteArray(0))
                true
            } catch (e: Exception) {
                false
            }
        }
    }

    fun deleteEntryFile(context: Context, entry: Entry) {
        if (useTree(context)) {
            val uri = entryUri(context, entry) ?: return
            try {
                android.provider.DocumentsContract.deleteDocument(
                    context.contentResolver, uri
                )
            } catch (e: Exception) {
                // Index removal still proceeds; a leftover file is
                // an ordinary text file, not a ghost entry.
            }
        } else {
            try { entryFile(context, entry).delete() } catch (e: Exception) {}
        }
    }

    fun newEntry(date: String, time: String, journal: String = DEFAULT_JOURNAL): Entry {
        val id = java.util.UUID.randomUUID().toString().substring(0, 8)
        val stamp = time.replace(":", "")
        return Entry(id, date, time, "（無題）", mutableListOf(), "${date}_${stamp}_$id.txt", journal)
    }

    /** Title from the entry text: its first non-blank line.
     *  Only a Markdown heading prefix ("# ") is stripped — a
     *  title that IS a hashtag keeps its #. */
    fun titleFromText(text: String): String {
        for (line in text.split("\n")) {
            var t = line.trim()
            if (t.startsWith("# ") || t.startsWith("＃ ")) t = t.substring(2).trim()
            if (t.isNotEmpty()) return t.take(40)
        }
        return "（無題）"
    }
}
