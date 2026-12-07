package jp.vwe.editor

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID

/**
 * The term dictionary (spec item B15): terms with a reading and
 * a definition, kept as one JSON file in a Glossary folder
 * inside the SCRIPTORIUM container (app-folder fallback), so it
 * travels with the manuscripts on a device change.
 */
object GlossaryStore {

    data class Entry(
        val id: String,
        var term: String,
        var reading: String,
        var definition: String
    )

    private const val FOLDER = "Glossary"
    private const val INDEX_NAME = "glossary.json"

    fun newId(): String = UUID.randomUUID().toString().take(8)

    private fun useTree(context: Context): Boolean =
        Storage.docsTreeUri(context) != null

    private fun appDir(context: Context): File =
        File(Storage.docsDir(context), "glossary").apply { mkdirs() }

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
        return try {
            val f = File(appDir(context), INDEX_NAME)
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

    fun load(context: Context): MutableList<Entry> {
        val bytes = readIndexBytes(context) ?: return ArrayList()
        var filledId = false
        fun parse(b: ByteArray): MutableList<Entry> {
            val out = ArrayList<Entry>()
            val root = JSONObject(String(b, Charsets.UTF_8))
            val arr = root.optJSONArray("entries") ?: return out
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                // An entry without an id used to be handed a
                // fresh one on EVERY load, so its identity
                // changed until something saved; fill it once
                // and persist (below).
                var id = o.optString("id")
                if (id.isEmpty()) {
                    id = newId()
                    filledId = true
                }
                out.add(
                    Entry(
                        id,
                        o.optString("term"),
                        o.optString("reading"),
                        o.optString("definition")
                    )
                )
            }
            return out
        }
        // The one-generation backup, as in the diary and
        // the biblio: this store wrote a .bak on every save
        // but never fell back to it, and a corrupt index
        // read as whatever partial list had accumulated
        // (audit 2026-11-29).
        val result = try {
            parse(bytes)
        } catch (e: Exception) {
            if (useTree(context)) {
                val bak = Storage.readControlBytes(context, FOLDER, "$INDEX_NAME.bak")
                if (bak != null) {
                    try {
                        parse(bak)
                    } catch (e2: Exception) {
                        null
                    }
                } else null
            } else null
        } ?: return ArrayList()
        if (filledId) save(context, result)
        return result
    }

    fun save(context: Context, entries: List<Entry>): Boolean {
        try {
            val root = JSONObject()
            val arr = JSONArray()
            for (e in entries) {
                val o = JSONObject()
                o.put("id", e.id)
                o.put("term", e.term)
                o.put("reading", e.reading)
                o.put("definition", e.definition)
                arr.put(o)
            }
            root.put("entries", arr)
            return writeIndexBytes(context, root.toString().toByteArray(Charsets.UTF_8))
        } catch (e: Exception) {
            return false
        }
    }
}
