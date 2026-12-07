package jp.vwe.editor

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Project （作品） management (spec-v0.8 §19, items 74-75).
 *
 * A project binds existing manuscripts in order (the
 * chapters) and carries its own materials （資料）. The
 * manuscripts themselves are referenced, never moved or
 * copied, so the one-folder storage principle stands. The
 * index is one JSON file in a Projects folder — in the
 * SCRIPTORIUM container when a folder is granted, in the
 * app folder otherwise (mirrors tests/projects_test.py).
 */
object ProjectStore {

    const val FOLDER = "Projects"
    private const val INDEX_NAME = "projects.json"

    /** One bound manuscript: a scene of the project.
     *  The heading （柱）, synopsis and status are the
     *  binder's card for the scene (item 148). */
    data class Item(
        var key: String, var name: String,
        var heading: String = "",
        var synopsis: String = "",
        var status: String = ""
    )
    data class Material(var id: String, var title: String, var body: String)

    /** A character of the work (item 148): the facts a
     *  scenario writer keeps at hand — background,
     *  gender, personality — beside the scenes. */
    data class Character(
        var id: String, var name: String,
        var gender: String = "",
        var background: String = "",
        var personality: String = "",
        var memo: String = ""
    )
    data class Project(
        var id: String,
        var title: String,
        var memo: String,
        val items: MutableList<Item> = mutableListOf(),
        val materials: MutableList<Material> = mutableListOf(),
        val characters: MutableList<Character> = mutableListOf(),
        var targetChars: Int = 0
    )

    /** The scene states the binder offers. */
    val STATUSES = listOf("未着手", "執筆中", "推敲中", "完成")
    data class Data(val projects: MutableList<Project> = mutableListOf())

    /** A manuscript the editor can open: an app-folder file
     *  name, or a tree document Uri string. */
    data class ManuscriptRef(val key: String, val name: String) {
        val isUri: Boolean get() = key.startsWith("content://")
    }

    fun newId(): String =
        java.util.UUID.randomUUID().toString().substring(0, 8)

    /** The project a manuscript belongs to, by its item key
     *  (item 155). Mirrors tests/projects_test.py. */
    fun projectIdOf(data: Data, key: String): String? {
        for (p in data.projects) {
            if (p.items.any { it.key == key }) return p.id
        }
        return null
    }

    fun useTree(context: Context): Boolean = Storage.docsTreeUri(context) != null

    private fun appDir(context: Context): File =
        File(Storage.docsDir(context), "projects").apply { mkdirs() }

    // ---- index ----

    fun load(context: Context): Data {
        clearCharCountCache()
        val bytes = readIndexBytes(context) ?: return Data()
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
        return Data()
    }

    /** Throws on an unreadable index: load()'s backup
     *  fallback depends on hearing about it. This used to
     *  catch everything and return empty, which made the
     *  fallback dead code — a corrupt index read as "no
     *  projects" and the next save overwrote the backup
     *  too (audit 2026-11-29; DiaryStore's parse has
     *  always thrown, which is why its fallback works). */
    private fun parseData(bytes: ByteArray): Data {
        run {
            val root = JSONObject(String(bytes, Charsets.UTF_8))
            val projects = mutableListOf<Project>()
            val pa = root.optJSONArray("projects")
            if (pa != null) {
                for (i in 0 until pa.length()) {
                    val o = pa.optJSONObject(i) ?: continue
                    val items = mutableListOf<Item>()
                    val ia = o.optJSONArray("items")
                    if (ia != null) {
                        for (j in 0 until ia.length()) {
                            val io = ia.optJSONObject(j) ?: continue
                            items.add(
                                Item(
                                    io.optString("key"), io.optString("name"),
                                    io.optString("heading"),
                                    io.optString("synopsis"),
                                    io.optString("status")
                                )
                            )
                        }
                    }
                    val materials = mutableListOf<Material>()
                    val ma = o.optJSONArray("materials")
                    if (ma != null) {
                        for (j in 0 until ma.length()) {
                            val mo = ma.optJSONObject(j) ?: continue
                            materials.add(
                                Material(
                                    mo.optString("id"), mo.optString("title"),
                                    mo.optString("body")
                                )
                            )
                        }
                    }
                    val characters = mutableListOf<Character>()
                    val ca = o.optJSONArray("characters")
                    if (ca != null) {
                        for (j in 0 until ca.length()) {
                            val co = ca.optJSONObject(j) ?: continue
                            characters.add(
                                Character(
                                    co.optString("id"), co.optString("name"),
                                    co.optString("gender"),
                                    co.optString("background"),
                                    co.optString("personality"),
                                    co.optString("memo")
                                )
                            )
                        }
                    }
                    projects.add(
                        Project(
                            o.optString("id").ifEmpty { newId() },
                            o.optString("title"),
                            o.optString("memo"), items, materials,
                            characters, o.optInt("targetChars", 0)
                        )
                    )
                }
            }
            return Data(projects)
        }
    }

    fun save(context: Context, data: Data): Boolean {
        val root = JSONObject()
        val pa = JSONArray()
        for (p in data.projects) {
            val o = JSONObject()
            o.put("id", p.id)
            o.put("title", p.title)
            o.put("memo", p.memo)
            val ia = JSONArray()
            for (item in p.items) {
                val io = JSONObject()
                io.put("key", item.key)
                io.put("name", item.name)
                io.put("heading", item.heading)
                io.put("synopsis", item.synopsis)
                io.put("status", item.status)
                ia.put(io)
            }
            o.put("items", ia)
            val ma = JSONArray()
            for (m in p.materials) {
                val mo = JSONObject()
                mo.put("id", m.id)
                mo.put("title", m.title)
                mo.put("body", m.body)
                ma.put(mo)
            }
            o.put("materials", ma)
            val ca = JSONArray()
            for (ch in p.characters) {
                val co = JSONObject()
                co.put("id", ch.id)
                co.put("name", ch.name)
                co.put("gender", ch.gender)
                co.put("background", ch.background)
                co.put("personality", ch.personality)
                co.put("memo", ch.memo)
                ca.put(co)
            }
            o.put("characters", ca)
            o.put("targetChars", p.targetChars)
            pa.put(o)
        }
        root.put("projects", pa)
        return writeIndexBytes(context, root.toString().toByteArray(Charsets.UTF_8))
    }

    /** Parse an index file's bytes (the import path).
     *  Throws on unreadable input, like parseData: an
     *  import must fail loudly, never as "no projects". */
    fun parseIndex(bytes: ByteArray): Data = parseData(bytes)

    /** Merge an imported index into [into] (item 204):
     *  projects whose id is already present are SKIPPED —
     *  an import never replaces, overwrites or duplicates
     *  what the device already holds, so taking in a
     *  package can never make an existing project vanish.
     *  Returns (added, skipped). Mirrors
     *  tests/projects_test.py. */
    fun merge(into: Data, imported: Data): Pair<Int, Int> {
        val known = into.projects.map { it.id }.toHashSet()
        var added = 0
        var skipped = 0
        for (p in imported.projects) {
            if (p.id in known) {
                skipped++
                continue
            }
            into.projects.add(p)
            known.add(p.id)
            added++
        }
        return added to skipped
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
        val dir = appDir(context)
        val f = File(dir, INDEX_NAME)
        return try {
            val tmp = File(dir, "$INDEX_NAME.tmp")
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

    // Character counts are recomputed from the manuscript bytes
    // on every binder render otherwise — a full read and decode
    // per scene per render. The cache lives for one binder
    // session; ProjectActivity clears it whenever it reloads.
    private val charCountCache = HashMap<String, Int>()

    fun clearCharCountCache() {
        charCountCache.clear()
    }

    fun charCountCached(context: Context, key: String): Int {
        charCountCache[key]?.let { return it }
        val n = charCount(context, key)
        if (n >= 0) charCountCache[key] = n
        return n
    }

    // ---- ordering (mirrors the battery) ----

    fun addItem(project: Project, key: String, name: String): Boolean {
        if (project.items.any { it.key == key }) return false
        project.items.add(Item(key, name))
        return true
    }

    fun moveItem(project: Project, index: Int, delta: Int): Boolean {
        val j = index + delta
        if (index !in project.items.indices || j !in project.items.indices) return false
        val tmp = project.items[index]
        project.items[index] = project.items[j]
        project.items[j] = tmp
        return true
    }

    /** Create a fresh manuscript for a new scene and
     *  return its reference (item 148). With a heading,
     *  the file is named after it and the heading line
     *  becomes its first line, in the scenario notation
     *  （○ …) the editor's scenario mode reads. */
    fun createSceneManuscript(context: Context, heading: String): ManuscriptRef? {
        val clean = heading.map { c ->
            if ("/\\:*?\"<>|".contains(c) || c < ' ') ' ' else c
        }.joinToString("").trim()
        val base = clean.ifEmpty { "場面" }
        val firstLine = if (clean.isNotEmpty()) "○ $clean\n" else ""
        return if (useTree(context)) {
            val name = Storage.uniqueTreeName(context, Storage.FOLDER_AUTO, base)
            val uri = Storage.createTreeDoc(
                context, Storage.FOLDER_AUTO, name,
                firstLine.toByteArray(Charsets.UTF_8)
            ) ?: return null
            ManuscriptRef(uri.toString(), name)
        } else {
            val f = Storage.uniqueNewFile(context, base)
            try {
                f.writeText(firstLine, Charsets.UTF_8)
            } catch (e: Exception) {
                try { f.delete() } catch (e2: Exception) { }
                return null
            }
            ManuscriptRef(f.name, f.name)
        }
    }

    // ---- manuscripts ----

    /** Every manuscript the project screen can bind: the
     *  app-folder manuscripts and the tree Autosave folder. */
    fun catalogue(context: Context): List<ManuscriptRef> {
        val out = mutableListOf<ManuscriptRef>()
        for (f in Storage.listManuscripts(context)) {
            out.add(ManuscriptRef(f.name, f.name))
        }
        if (useTree(context)) {
            for (doc in Storage.listTreeDocs(context, Storage.FOLDER_AUTO)) {
                if (doc.name.endsWith(".txt") || doc.name.endsWith(".md")) {
                    out.add(ManuscriptRef(doc.uri.toString(), doc.name))
                }
            }
        }
        return out
    }

    /** Character count (whitespace excluded) of one bound
     *  manuscript, or -1 when it cannot be read any more. */
    fun charCount(context: Context, key: String): Int {
        val bytes = if (key.startsWith("content://")) {
            Storage.readTreeDoc(context, android.net.Uri.parse(key))
        } else {
            val f = Storage.resolveManuscriptFile(context, key)
            if (f.exists()) try { f.readBytes() } catch (e: Exception) { null } else null
        } ?: return -1
        if (bytes.size > 10_000_000) return -1
        val text = Encodings.decode(bytes).text
        return text.count { !it.isWhitespace() }
    }
}
