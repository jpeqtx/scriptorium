package jp.vwe.editor

import android.content.Context
import android.provider.DocumentsContract
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Bullet Journal data (spec item B5). The canonical store is one
 * JSON file — plain, portable, inspectable outside the app, per
 * the project's file-based data policy (never SQLite).
 *
 * Rapid Logging signs (• / ○ / ― / × / ＞) live ONLY in the display
 * layer (BulletActivity.signOf); entries keep kind and status IDs,
 * so changing a sign never changes what a past log means.
 *
 * The working file lives in the app folder for speed and offline
 * certainty; on every save it is mirrored into the SCRIPTORIUM
 * container (bullet.json at its root) when a folder is granted, so
 * the one-folder device move carries the journal too. On a fresh
 * install with no working file, the container copy is adopted.
 */
object BulletStore {

    const val KIND_TASK = "task"
    const val KIND_EVENT = "event"
    const val KIND_NOTE = "note"

    const val STATUS_OPEN = "open"
    const val STATUS_DONE = "done"
    const val STATUS_MIGRATED = "migrated"
    const val STATUS_CANCELLED = "cancelled"

    const val SCOPE_DAILY = "daily"
    const val SCOPE_FUTURE = "future"
    const val SCOPE_COLLECTION = "collection"

    data class HistoryRec(
        val action: String,       // "created" | "migrated"
        val from: String,         // human label of the source place
        val to: String,           // human label of the destination
        val reason: String,
        val at: Long
    )

    data class Entry(
        val id: String,
        var kind: String,
        var text: String,
        var status: String,
        var scope: String,
        var date: String,         // yyyy-MM-dd, for SCOPE_DAILY
        var month: String,        // yyyy-MM, for SCOPE_FUTURE
        var collection: String,   // name, for SCOPE_COLLECTION
        val created: Long,
        val history: MutableList<HistoryRec> = mutableListOf()
    )

    data class Data(
        val entries: MutableList<Entry> = mutableListOf(),
        val collections: MutableList<String> = mutableListOf()
    )

    private fun appFile(context: Context): File = File(Storage.docsDir(context), "bullet.json")

    fun load(context: Context): Data {
        val f = appFile(context)
        if (f.exists()) {
            try {
                return parse(JSONObject(f.readText(Charsets.UTF_8)))
            } catch (e: Exception) {
                // A damaged journal must not take the tool down:
                // start empty rather than crash; the mirror may
                // still hold a good copy and is tried next. The
                // damaged file is set aside, not overwritten, so
                // the evidence survives (audit 2026-11-28).
                try {
                    f.renameTo(File(f.parentFile, "bullet.json.corrupt"))
                } catch (e2: Exception) {
                }
            }
        }
        // Adopt the container copy (fresh install / new device).
        val mirrored = readContainerCopy(context)
        if (mirrored != null) {
            try {
                val data = parse(JSONObject(mirrored))
                save(context, data)
                return data
            } catch (e: Exception) {
                // fall through to an empty journal
            }
        }
        return Data()
    }

    fun save(context: Context, data: Data): Boolean {
        val text = toJson(data).toString()
        val f = appFile(context)
        var ok = true
        try {
            val tmp = File(f.parentFile, "bullet.json.tmp")
            tmp.writeText(text, Charsets.UTF_8)
            if (!tmp.renameTo(f)) {
                f.writeText(text, Charsets.UTF_8)
                tmp.delete()
            }
        } catch (e: Exception) {
            // A failed local write keeps the in-memory data;
            // the caller now hears about it and can say so.
            ok = false
        }
        writeContainerCopy(context, text)
        return ok
    }

    /** Eight characters, like every other store's ids:
     *  this one alone used the full UUID, so a single
     *  bullet.json mixed both lengths (audit 2026-11-29). */
    fun newId(): String = java.util.UUID.randomUUID().toString().substring(0, 8)

    // ---- JSON ----

    private fun toJson(data: Data): JSONObject {
        val root = JSONObject()
        root.put("version", 1)
        val cols = JSONArray()
        for (c in data.collections) cols.put(c)
        root.put("collections", cols)
        val arr = JSONArray()
        for (e in data.entries) {
            val o = JSONObject()
            o.put("id", e.id)
            o.put("kind", e.kind)
            o.put("text", e.text)
            o.put("status", e.status)
            o.put("scope", e.scope)
            o.put("date", e.date)
            o.put("month", e.month)
            o.put("collection", e.collection)
            o.put("created", e.created)
            val h = JSONArray()
            for (r in e.history) {
                val ho = JSONObject()
                ho.put("action", r.action)
                ho.put("from", r.from)
                ho.put("to", r.to)
                ho.put("reason", r.reason)
                ho.put("at", r.at)
                h.put(ho)
            }
            o.put("history", h)
            arr.put(o)
        }
        root.put("entries", arr)
        return root
    }

    private fun parse(root: JSONObject): Data {
        val data = Data()
        val cols = root.optJSONArray("collections")
        if (cols != null) {
            for (i in 0 until cols.length()) data.collections.add(cols.optString(i))
        }
        val arr = root.optJSONArray("entries")
        if (arr != null) {
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val history = mutableListOf<HistoryRec>()
                val h = o.optJSONArray("history")
                if (h != null) {
                    for (j in 0 until h.length()) {
                        val ho = h.optJSONObject(j) ?: continue
                        history.add(
                            HistoryRec(
                                ho.optString("action"),
                                ho.optString("from"),
                                ho.optString("to"),
                                ho.optString("reason"),
                                ho.optLong("at")
                            )
                        )
                    }
                }
                data.entries.add(
                    Entry(
                        o.optString("id"),
                        o.optString("kind", KIND_TASK),
                        o.optString("text"),
                        o.optString("status", STATUS_OPEN),
                        o.optString("scope", SCOPE_DAILY),
                        o.optString("date"),
                        o.optString("month"),
                        o.optString("collection"),
                        o.optLong("created"),
                        history
                    )
                )
            }
        }
        return data
    }

    // ---- SCRIPTORIUM container mirror ----

    private fun containerBulletDocId(context: Context): String? {
        val container = Storage.containerId(context, create = false) ?: return null
        try {
            val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(
                Storage.docsTreeUri(context) ?: return null, container
            )
            context.contentResolver.query(
                childrenUri,
                arrayOf(
                    DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                    DocumentsContract.Document.COLUMN_DISPLAY_NAME
                ),
                null, null, null
            )?.use { cursor ->
                while (cursor.moveToNext()) {
                    if (cursor.getString(1) == "bullet.json") return cursor.getString(0)
                }
            }
        } catch (e: Exception) {
            return null
        }
        return null
    }

    private var mirrorDocId: String? = null

    private fun readContainerCopy(context: Context): String? {
        val docId = mirrorDocId
            ?: Prefs.get(context).getString("bullet_mirror_doc_id", null)
            ?: containerBulletDocId(context) ?: return null
        return try {
            val uri = DocumentsContract.buildDocumentUriUsingTree(
                Storage.docsTreeUri(context) ?: return null, docId
            )
            context.contentResolver.openInputStream(uri)?.use {
                String(it.readBytes(), Charsets.UTF_8)
            }
        } catch (e: Exception) {
            null
        }
    }

    private fun writeContainerCopy(context: Context, text: String) {
        try {
            val tree = Storage.docsTreeUri(context) ?: return
            var docId = mirrorDocId
                ?: Prefs.get(context).getString("bullet_mirror_doc_id", null)
                ?: containerBulletDocId(context)
            if (docId == null) {
                val container = Storage.containerId(context, create = true) ?: return
                val created = DocumentsContract.createDocument(
                    context.contentResolver,
                    DocumentsContract.buildDocumentUriUsingTree(tree, container),
                    "application/json",
                    "bullet.json"
                ) ?: return
                docId = DocumentsContract.getDocumentId(created)
            }
            val uri = DocumentsContract.buildDocumentUriUsingTree(tree, docId)
            var wrote = false
            context.contentResolver.openOutputStream(uri, "wt")?.use {
                it.write(text.toByteArray(Charsets.UTF_8))
                wrote = true
            }
            // No stream, no write: do not record the mirror
            // as written when nothing was (audit 2026-11-29).
            if (!wrote) return
            // Remember the document, so the next save writes
            // into the SAME mirror instead of searching by name
            // again — a search that, on the user's phone,
            // manufactures a duplicate per save (audit
            // 2026-11-28).
            mirrorDocId = docId
            Prefs.get(context).edit()
                .putString("bullet_mirror_doc_id", docId).apply()
        } catch (e: Exception) {
            // The mirror is best-effort: the working file is safe.
            mirrorDocId = null
            try {
                Prefs.get(context).edit().remove("bullet_mirror_doc_id").apply()
            } catch (e2: Exception) {
            }
        }
    }
}
