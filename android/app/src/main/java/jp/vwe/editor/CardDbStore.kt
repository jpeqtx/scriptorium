package jp.vwe.editor

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Card-type database storage (Fullfree-informed; the SCRIPTORIUM
 * data policy applies: the canonical form is a plain CSV file,
 * with a small JSON schema beside it — never a binary database).
 *
 * Layout, in a CardDB folder inside the SCRIPTORIUM container
 * (app folder when no folder is granted):
 *   carddb.json          registry: [{id, name, format}]
 *   db_<id>.csv          the records in CSV (header = field names)
 *   db_<id>.json         the records in JSON (array of objects,
 *                        keys = field names) — each database uses
 *                        ONE of the two, chosen at creation and
 *                        convertible later
 *   db_<id>.schema.json  [{name, type, options}] per field
 *
 * Field types: text / number / date / choice / multiline /
 * formula / link / ref.
 */
object CardDbStore {

    const val FOLDER = "CardDB"
    private const val REGISTRY = "carddb.json"

    /** Backups are kept for files up to this size. */
    private const val BAK_MAX_BYTES = 4 * 1024 * 1024

    data class DbInfo(
        val id: String, val name: String, val format: String = "csv",
        val shape: String = "records"
    )

    data class Field(
        var name: String,
        var type: String, // text | number | date | choice | multiline | formula | link | ref
        val options: MutableList<String> = mutableListOf(),
        var formula: String = "",
        // link: which database this field links to, and which of
        // its fields is the key whose value the cell stores.
        var linkDb: String = "",
        var linkKeyField: Int = 0,
        // ref: follow the named link field of this database and
        // show this field index of the linked record (live).
        var refLinkField: String = "",
        var refField: Int = 0,
        // Name anchors (item 132): the indices above
        // shift when the target database's fields are
        // moved, so resolution prefers the field NAME
        // and falls back to the index for schemas
        // written before the anchors existed.
        var linkKeyName: String = "",
        var refFieldName: String = ""
    )

    fun useTree(context: Context): Boolean = Storage.docsTreeUri(context) != null

    private fun appDir(context: Context): File =
        File(Storage.docsDir(context), "carddb").apply { mkdirs() }

    // ---- generic file access over the two backends ----

    private fun readNamed(context: Context, name: String): ByteArray? {
        return if (useTree(context)) {
            Storage.readControlBytes(context, FOLDER, name)
        } else {
            val f = File(appDir(context), name)
            if (f.exists()) try { f.readBytes() } catch (e: Exception) { null } else null
        }
    }

    private fun writeNamed(context: Context, name: String, bytes: ByteArray): Boolean {
        // One-generation backup (item 132): the
        // previous content is kept as <name>.bak, so a
        // write cut short (crash, power loss — the
        // tree backend writes in place) cannot take
        // the only copy with it. Readers fall back to
        // the backup when the main file no longer
        // parses (see readBest).
        if (!name.endsWith(".bak")) {
            val prev = readNamed(context, name)
            // Very large files skip the backup copy: a
            // dictionary-sized records file (tens of MB)
            // would be read and rewritten whole on every
            // save, doubling both the storage and the
            // save time for a fallback the atomic write
            // already covers (audit 2026-11-28).
            if (prev != null && prev.size <= BAK_MAX_BYTES &&
                !prev.contentEquals(bytes)
            ) {
                writeRaw(context, "$name.bak", prev)
            }
        }
        return writeRaw(context, name, bytes)
    }

    /** Read the main file, or its .bak when the main
     *  file is missing or fails the parse check. */
    private fun readBest(
        context: Context, name: String,
        parseable: (ByteArray) -> Boolean
    ): ByteArray? {
        val primary = readNamed(context, name)
        if (primary != null && parseable(primary)) return primary
        val bak = readNamed(context, "$name.bak")
        if (bak != null && parseable(bak)) return bak
        return primary
    }

    private fun writeRaw(context: Context, name: String, bytes: ByteArray): Boolean {
        return if (useTree(context)) {
            Storage.writeControlBytes(context, FOLDER, name, bytes)
        } else {
            try {
                val dir = appDir(context)
                val tmp = File(dir, "$name.tmp")
                tmp.writeBytes(bytes)
                val target = File(dir, name)
                if (!tmp.renameTo(target)) {
                    target.writeBytes(bytes)
                    tmp.delete()
                }
                true
            } catch (e: Exception) {
                false
            }
        }
    }

    private fun deleteNamed(context: Context, name: String) {
        if (useTree(context)) {
            Storage.deleteControlBytes(context, FOLDER, name)
        } else {
            try { File(appDir(context), name).delete() } catch (e: Exception) { }
        }
    }

    // ---- registry ----

    fun loadRegistry(context: Context): MutableList<DbInfo> {
        val bytes = readBest(context, REGISTRY) { b ->
            try {
                JSONObject(String(b, Charsets.UTF_8)).has("dbs")
            } catch (e: Exception) {
                false
            }
        } ?: return mutableListOf()
        return try {
            val root = JSONObject(String(bytes, Charsets.UTF_8))
            val arr = root.optJSONArray("dbs") ?: return mutableListOf()
            val out = mutableListOf<DbInfo>()
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                out.add(
                    DbInfo(
                        o.optString("id"), o.optString("name"),
                        o.optString("format", "csv"),
                        o.optString("shape", "records")
                    )
                )
            }
            out
        } catch (e: Exception) {
            mutableListOf()
        }
    }

    fun saveRegistry(context: Context, dbs: List<DbInfo>): Boolean {
        val root = JSONObject()
        val arr = JSONArray()
        for (d in dbs) {
            val o = JSONObject()
            o.put("id", d.id)
            o.put("name", d.name)
            o.put("format", d.format)
            o.put("shape", d.shape)
            arr.put(o)
        }
        root.put("dbs", arr)
        return writeNamed(context, REGISTRY, root.toString().toByteArray(Charsets.UTF_8))
    }

    fun newId(): String = java.util.UUID.randomUUID().toString().substring(0, 8)

    fun csvName(id: String) = "db_$id.csv"
    fun jsonName(id: String) = "db_$id.json"
    fun schemaName(id: String) = "db_$id.schema.json"

    fun recordsName(id: String, format: String) =
        if (format == "json") jsonName(id) else csvName(id)

    fun formatOf(context: Context, id: String): String =
        loadRegistry(context).firstOrNull { it.id == id }?.format ?: "csv"

    // ---- schema ----

    private val schemaParseable: (ByteArray) -> Boolean = { b ->
        try {
            JSONObject(String(b, Charsets.UTF_8)); true
        } catch (e: Exception) {
            false
        }
    }

    fun loadSchema(context: Context, id: String): MutableList<Field> {
        val parsed = parseSchema(readBest(context, schemaName(id), schemaParseable))
        if (parsed.isNotEmpty()) return parsed
        // Self-heal (item 126): a database whose schema
        // file is missing or unreadable used to open
        // with no fields at all, and saving in that
        // state overwrote its records with empty rows.
        // The records file itself carries the field
        // names (the CSV header row, the JSON object
        // keys), so rebuild the schema from it and
        // persist it. Recovered fields are plain text:
        // types, formulas and links live only in the
        // schema file.
        val recovered = recoverSchema(context, id)
        if (recovered.isNotEmpty()) saveSchema(context, id, recovered)
        return recovered
    }

    private fun parseSchema(bytes: ByteArray?): MutableList<Field> {
        if (bytes == null) return mutableListOf()
        return try {
            val root = JSONObject(String(bytes, Charsets.UTF_8))
            val arr = root.optJSONArray("fields") ?: return mutableListOf()
            val out = mutableListOf<Field>()
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val options = mutableListOf<String>()
                val oa = o.optJSONArray("options")
                if (oa != null) for (j in 0 until oa.length()) options.add(oa.optString(j))
                out.add(
                    Field(
                        o.optString("name"), o.optString("type", "text"), options,
                        o.optString("formula", ""),
                        o.optString("linkDb", ""), o.optInt("linkKeyField", 0),
                        o.optString("refLinkField", ""), o.optInt("refField", 0),
                        o.optString("linkKeyName", ""), o.optString("refFieldName", "")
                    )
                )
            }
            out
        } catch (e: Exception) {
            mutableListOf()
        }
    }

    /** The schema exactly as stored, without the
     *  self-heal: opening a database needs to know
     *  whether the file itself is missing so it can
     *  send the user to the setup wizard (item 130). */
    fun schemaFromFile(context: Context, id: String): MutableList<Field> =
        parseSchema(readBest(context, schemaName(id), schemaParseable))

    /** Field names recovered from the records file
     *  itself (item 126). */
    fun recoverSchema(context: Context, id: String): MutableList<Field> {
        val format = formatOf(context, id)
        val bytes = readBest(context, recordsName(id, format), recordsParseable(format))
            ?: return mutableListOf()
        return try {
            if (format == "json") {
                val arr = JSONArray(String(bytes, Charsets.UTF_8))
                // The union of keys over ALL records, in
                // first-appearance order: recovering from the
                // first object alone dropped every other key's
                // values into "" (audit 2026-11-28).
                val names = mutableListOf<String>()
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    val keys = obj.keys()
                    while (keys.hasNext()) {
                        val k = keys.next()
                        if (k !in names) names.add(k)
                    }
                }
                if (names.isEmpty()) return mutableListOf()
                names.map { Field(it, "text") }.toMutableList()
            } else {
                val rows = Csv.parse(Encodings.decode(bytes).text)
                val header = rows.firstOrNull() ?: return mutableListOf()
                if (header.all { it.isEmpty() }) return mutableListOf()
                header.map {
                    Field(it.ifEmpty { "項目" }, "text")
                }.toMutableList()
            }
        } catch (e: Exception) {
            mutableListOf()
        }
    }

    fun saveSchema(context: Context, id: String, fields: List<Field>): Boolean {
        val root = JSONObject()
        val arr = JSONArray()
        for (f in fields) {
            val o = JSONObject()
            o.put("name", f.name)
            o.put("type", f.type)
            val oa = JSONArray()
            for (op in f.options) oa.put(op)
            o.put("options", oa)
            if (f.formula.isNotEmpty()) o.put("formula", f.formula)
            if (f.linkDb.isNotEmpty()) {
                o.put("linkDb", f.linkDb)
                o.put("linkKeyField", f.linkKeyField)
                if (f.linkKeyName.isNotEmpty()) o.put("linkKeyName", f.linkKeyName)
            }
            if (f.refLinkField.isNotEmpty()) {
                o.put("refLinkField", f.refLinkField)
                o.put("refField", f.refField)
                if (f.refFieldName.isNotEmpty()) o.put("refFieldName", f.refFieldName)
            }
            arr.put(o)
        }
        root.put("fields", arr)
        return writeNamed(context, schemaName(id), root.toString().toByteArray(Charsets.UTF_8))
    }

    // ---- records (CSV or JSON, per database) ----
    // The JSON form mirrors tests/carddb_json.py (battery
    // passing): an array of objects keyed by field name, with
    // duplicate names disambiguated as "名前 (2)", "名前 (3)".

    fun keyFor(fields: List<Field>, index: Int): String {
        val name = fields[index].name
        var occurrence = 0
        for (i in 0..index) if (fields[i].name == name) occurrence++
        return if (occurrence == 1) name else "$name ($occurrence)"
    }

    fun recordsToJson(fields: List<Field>, records: List<List<String>>): String {
        val arr = JSONArray()
        for (row in records) {
            val o = JSONObject()
            for (i in fields.indices) {
                o.put(keyFor(fields, i), if (i < row.size) row[i] else "")
            }
            arr.put(o)
        }
        return arr.toString(1)
    }

    fun recordsFromJson(fields: List<Field>, text: String): MutableList<MutableList<String>> {
        val out = mutableListOf<MutableList<String>>()
        val arr = JSONArray(text)
        for (r in 0 until arr.length()) {
            val o = arr.optJSONObject(r) ?: continue
            val row = mutableListOf<String>()
            for (i in fields.indices) {
                val v = o.opt(keyFor(fields, i))
                row.add(
                    when (v) {
                        null, JSONObject.NULL -> ""
                        is String -> v
                        else -> v.toString()
                    }
                )
            }
            out.add(row)
        }
        return out
    }

    /** Parse a JSON file being taken in as a new database:
     *  field names are the union of keys in first-appearance
     *  order; values are stringified (null as empty). */
    fun parseImportJson(text: String): Pair<MutableList<Field>, MutableList<MutableList<String>>> {
        val arr = JSONArray(text)
        val names = mutableListOf<String>()
        for (r in 0 until arr.length()) {
            val o = arr.optJSONObject(r) ?: continue
            val keys = o.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                if (k !in names) names.add(k)
            }
        }
        val fields = names.map { Field(it, "text") }.toMutableList()
        val records = mutableListOf<MutableList<String>>()
        for (r in 0 until arr.length()) {
            val o = arr.optJSONObject(r) ?: continue
            val row = mutableListOf<String>()
            for (name in names) {
                row.add(stringifyImportValue(o.opt(name)))
            }
            records.add(row)
        }
        return fields to records
    }

    /** How an imported value becomes cell text: arrays
     *  are joined with 、 (recursively), so list-valued
     *  fields (a dictionary's definitions, synonyms)
     *  land as readable text instead of raw JSON. */
    fun stringifyImportValue(v: Any?): String = when (v) {
        null, JSONObject.NULL -> ""
        is String -> v
        is JSONArray -> (0 until v.length()).joinToString("、") {
            stringifyImportValue(v.opt(it))
        }
        else -> v.toString()
    }

    /** A top-level JSON object taken in as a database
     *  (item 136): a settings file (one object of
     *  scalars) or a dictionary file (an object of
     *  objects), the shapes JPEQ keeps its config and
     *  its translation dictionary in. */
    class ObjectImport(
        val shape: String,
        val fields: MutableList<Field>,
        val records: MutableList<MutableList<String>>
    )

    val VALUE_TYPES = listOf("文字列", "数値", "真偽", "null", "配列", "オブジェクト")

    private fun importCell(v: Any?): Pair<String, String> = when (v) {
        null, JSONObject.NULL -> "" to "null"
        is String -> v to "文字列"
        is Boolean -> v.toString() to "真偽"
        is Number -> v.toString() to "数値"
        is JSONArray -> v.toString() to "配列"
        is JSONObject -> v.toString() to "オブジェクト"
        else -> v.toString() to "文字列"
    }

    /** Parse a single top-level JSON object into a
     *  table; null when the text is not one object
     *  (a JSON Lines file, for instance) or the
     *  object is empty. The value's JSON type is
     *  kept in a type column so the file can be
     *  written back in its original shape. */
    fun parseImportJsonObject(text: String): ObjectImport? {
        val root = try {
            JSONObject(text)
        } catch (e: Exception) {
            return null
        }
        val topKeys = mutableListOf<String>()
        val kit = root.keys()
        while (kit.hasNext()) topKeys.add(kit.next())
        if (topKeys.isEmpty()) return null
        val sections = topKeys.any { root.opt(it) is JSONObject }
        return if (!sections) {
            val fields = mutableListOf(
                Field("キー", "text"),
                Field("値", "multiline"),
                Field("型", "choice", VALUE_TYPES.toMutableList())
            )
            val records = topKeys.map { k ->
                val (value, type) = importCell(root.opt(k))
                mutableListOf(k, value, type)
            }.toMutableList()
            ObjectImport("object", fields, records)
        } else {
            val fields = mutableListOf(
                Field("分類", "text"),
                Field("キー", "text"),
                Field("値", "multiline"),
                Field("型", "choice", VALUE_TYPES.toMutableList())
            )
            val records = mutableListOf<MutableList<String>>()
            for (k in topKeys) {
                val v = root.opt(k)
                if (v is JSONObject) {
                    if (v.length() == 0) {
                        // An empty section still has
                        // to survive the round trip:
                        // one row holding the empty
                        // object itself.
                        records.add(mutableListOf(k, "", "{}", "オブジェクト"))
                        continue
                    }
                    val sub = mutableListOf<String>()
                    val sit = v.keys()
                    while (sit.hasNext()) sub.add(sit.next())
                    for (sk in sub) {
                        val (value, type) = importCell(v.opt(sk))
                        records.add(mutableListOf(k, sk, value, type))
                    }
                } else {
                    val (value, type) = importCell(v)
                    records.add(mutableListOf(k, "", value, type))
                }
            }
            ObjectImport("sections", fields, records)
        }
    }

    /** The JSON value a cell goes back as, by its
     *  type column (item 136). A value that no
     *  longer parses as its type falls back to a
     *  string. */
    fun jsonValueOf(value: String, type: String): Any = when (type) {
        "数値" -> value.toLongOrNull() ?: value.toDoubleOrNull() ?: value
        "真偽" -> value.equals("true", ignoreCase = true)
        "null" -> JSONObject.NULL
        "配列" -> try { JSONArray(value) } catch (e: Exception) { value }
        "オブジェクト" -> try { JSONObject(value) } catch (e: Exception) { value }
        else -> value
    }

    /** Write an object-shaped database back as a
     *  top-level JSON object (item 136). Columns
     *  are found by name, falling back to position,
     *  so a renamed column does not break the
     *  export. Within a section, a lone row with an
     *  empty key stands for the section's own
     *  scalar value. Duplicate keys: the last row
     *  wins, as in JSON itself. */
    fun buildObjectJson(
        fields: List<Field>, records: List<List<String>>, shape: String
    ): String {
        fun col(name: String, pos: Int): Int {
            val byName = fields.indexOfFirst { it.name == name }
            return if (byName >= 0) byName else pos
        }
        val root = JSONObject()
        if (shape == "sections") {
            val secC = col("分類", 0)
            val keyC = col("キー", 1)
            val valC = col("値", 2)
            val typeC = col("型", 3)
            val order = mutableListOf<String>()
            for (r in records) {
                val s = r.getOrElse(secC) { "" }
                if (s !in order) order.add(s)
            }
            for (s in order) {
                val rows = records.filter { it.getOrElse(secC) { "" } == s }
                if (rows.size == 1 && rows[0].getOrElse(keyC) { "" }.isEmpty()) {
                    root.put(s, jsonValueOf(
                        rows[0].getOrElse(valC) { "" },
                        rows[0].getOrElse(typeC) { "" }
                    ))
                } else {
                    val sub = JSONObject()
                    for (r in rows) {
                        val k = r.getOrElse(keyC) { "" }
                        if (k.isEmpty()) continue
                        sub.put(k, jsonValueOf(
                            r.getOrElse(valC) { "" },
                            r.getOrElse(typeC) { "" }
                        ))
                    }
                    root.put(s, sub)
                }
            }
        } else {
            val keyC = col("キー", 0)
            val valC = col("値", 1)
            val typeC = col("型", 2)
            for (r in records) {
                val k = r.getOrElse(keyC) { "" }
                if (k.isEmpty()) continue
                root.put(k, jsonValueOf(
                    r.getOrElse(valC) { "" },
                    r.getOrElse(typeC) { "" }
                ))
            }
        }
        return root.toString(2)
    }

    /** Parse a JSON Lines file (one object per line)
     *  being taken in as a new database (item 119).
     *  The field set is the key set most lines share,
     *  so a stray header or license line is skipped
     *  instead of polluting the schema; lines that do
     *  not parse are skipped too. Mirrors
     *  tests/carddb_jsonl_test.py. */
    fun parseImportJsonLines(
        text: String
    ): Pair<MutableList<Field>, MutableList<MutableList<String>>> {
        val objs = mutableListOf<JSONObject>()
        for (line in text.lineSequence()) {
            val t = line.trim()
            if (t.isEmpty()) continue
            try {
                objs.add(JSONObject(t))
            } catch (e: Exception) {
            }
        }
        if (objs.isEmpty()) return mutableListOf<Field>() to mutableListOf()
        fun keysOf(o: JSONObject): MutableList<String> {
            val keys = mutableListOf<String>()
            val it = o.keys()
            while (it.hasNext()) keys.add(it.next())
            return keys
        }
        fun sigOf(keys: List<String>): String = keys.sorted().joinToString("")
        val counts = HashMap<String, Int>()
        var modalKeys: List<String> = emptyList()
        var modalCount = -1
        for (o in objs) {
            val keys = keysOf(o)
            val c = (counts[sigOf(keys)] ?: 0) + 1
            counts[sigOf(keys)] = c
            if (c > modalCount) {
                modalCount = c
                modalKeys = keys
            }
        }
        val modalSig = sigOf(modalKeys)
        val fields = modalKeys.map { Field(it, "text") }.toMutableList()
        val records = mutableListOf<MutableList<String>>()
        for (o in objs) {
            if (sigOf(keysOf(o)) != modalSig) continue
            val row = mutableListOf<String>()
            for (name in modalKeys) row.add(stringifyImportValue(o.opt(name)))
            records.add(row)
        }
        return fields to records
    }

    /** How many lines of a JSON Lines text parse as objects:
     *  together with the imported record count, the wizard can
     *  say how many lines it skipped (audit 2026-11-28). */
    fun jsonLineObjectCount(text: String): Int {
        var n = 0
        for (line in text.lineSequence()) {
            val t = line.trim()
            if (t.isEmpty()) continue
            try {
                JSONObject(t)
                n++
            } catch (e: Exception) {
            }
        }
        return n
    }

    /** Whether a records file looks complete: JSON
     *  must parse; a CSV written by this app always
     *  ends with a newline, so one that does not is
     *  treated as cut short (item 132). */
    fun recordsParseable(format: String): (ByteArray) -> Boolean = { b ->
        if (format == "json") {
            try {
                JSONArray(String(b, Charsets.UTF_8)); true
            } catch (e: Exception) {
                false
            }
        } else {
            val t = Encodings.decode(b).text
            t.isEmpty() || t.endsWith("\n")
        }
    }

    fun loadRecords(context: Context, id: String): MutableList<MutableList<String>> {
        val format = formatOf(context, id)
        val bytes = readBest(context, recordsName(id, format), recordsParseable(format))
            ?: return mutableListOf()
        if (format == "json") {
            return try {
                // Through the encoding detection, like the
                // CSV path beside it: the JSON path alone
                // read UTF-8-fixed (audit 2026-11-29).
                recordsFromJson(loadSchema(context, id), Encodings.decode(bytes).text)
            } catch (e: Exception) {
                mutableListOf()
            }
        }
        val rows = Csv.parse(Encodings.decode(bytes).text)
        if (rows.isEmpty()) return mutableListOf()
        // First row is the header; records are the rest.
        return rows.drop(1).map { it.toMutableList() }.toMutableList()
    }

    fun saveRecords(context: Context, id: String, fields: List<Field>, records: List<List<String>>): Boolean =
        saveRecordsAs(context, id, formatOf(context, id), fields, records)

    fun saveRecordsAs(
        context: Context, id: String, format: String,
        fields: List<Field>, records: List<List<String>>
    ): Boolean {
        val text = if (format == "json") {
            recordsToJson(fields, records)
        } else {
            val sb = StringBuilder()
            sb.append(Csv.writeRow(fields.map { it.name }))
            for (r in records) sb.append(Csv.writeRow(r))
            sb.toString()
        }
        return writeNamed(context, recordsName(id, format), text.toByteArray(Charsets.UTF_8))
    }

    /** Rewrite the records file in the other format and update
     *  the registry. Returns the new format, or null on failure. */
    fun convertFormat(context: Context, id: String, newFormat: String): String? {
        val oldFormat = formatOf(context, id)
        if (oldFormat == newFormat) return newFormat
        val fields = loadSchema(context, id)
        val records = loadRecords(context, id)
        val dbs = loadRegistry(context)
        val idx = dbs.indexOfFirst { it.id == id }
        if (idx < 0) return null
        // Write the new file BEFORE flipping the
        // registry (item 132): dying between the two
        // used to leave the registry pointing at a
        // file that did not exist, and the database
        // opened empty. Now the worst case is an
        // orphaned new file beside the intact old one.
        if (!saveRecordsAs(context, id, newFormat, fields, records)) return null
        dbs[idx] = dbs[idx].copy(format = newFormat)
        if (!saveRegistry(context, dbs)) return null
        if (formatOf(context, id) != newFormat) return null
        deleteNamed(context, recordsName(id, oldFormat))
        return newFormat
    }

    fun deleteDb(context: Context, id: String) {
        deleteNamed(context, csvName(id))
        deleteNamed(context, jsonName(id))
        deleteNamed(context, schemaName(id))
        deleteNamed(context, csvName(id) + ".bak")
        deleteNamed(context, jsonName(id) + ".bak")
        deleteNamed(context, schemaName(id) + ".bak")
    }
}

/**
 * Minimal RFC-4180-style CSV: fields containing a comma, quote,
 * or newline are quoted; quotes inside are doubled. The parser
 * accepts LF and CRLF, quoted newlines, and a final row without
 * a trailing newline. The same algorithm is fuzz-tested for
 * round-trip identity in tests/csv_roundtrip.py.
 */
object Csv {

    fun writeRow(fields: List<String>): String {
        val sb = StringBuilder()
        fields.forEachIndexed { i, f ->
            if (i > 0) sb.append(',')
            if (f.any { it == ',' || it == '"' || it == '\n' || it == '\r' }) {
                sb.append('"')
                for (c in f) {
                    if (c == '"') sb.append("\"\"") else sb.append(c)
                }
                sb.append('"')
            } else {
                sb.append(f)
            }
        }
        sb.append('\n')
        return sb.toString()
    }

    fun parse(text: String, delimiter: Char = ','): List<List<String>> {
        val rows = mutableListOf<List<String>>()
        var row = mutableListOf<String>()
        val field = StringBuilder()
        var inQuotes = false
        var fieldStarted = false
        var i = 0
        fun endField() {
            row.add(field.toString())
            field.setLength(0)
            fieldStarted = false
        }
        fun endRow() {
            endField()
            rows.add(row)
            row = mutableListOf()
        }
        while (i < text.length) {
            val c = text[i]
            if (inQuotes) {
                if (c == '"') {
                    if (i + 1 < text.length && text[i + 1] == '"') {
                        field.append('"')
                        i++
                    } else {
                        inQuotes = false
                    }
                } else {
                    field.append(c)
                }
            } else {
                when (c) {
                    '"' -> {
                        if (!fieldStarted && field.isEmpty()) {
                            inQuotes = true
                            fieldStarted = true
                        } else {
                            field.append(c)
                        }
                    }
                    delimiter -> endField()
                    '\n' -> endRow()
                    '\r' -> {
                        // Part of a CRLF pair: skip. A lone CR is
                        // data and survives the round trip (audit
                        // 2026-11-28).
                        if (i + 1 >= text.length || text[i + 1] != '\n') {
                            field.append(c)
                            fieldStarted = true
                        }
                    }
                    else -> {
                        field.append(c)
                        fieldStarted = true
                    }
                }
            }
            i++
        }
        // A final row not terminated by a newline.
        if (fieldStarted || field.isNotEmpty() || row.isNotEmpty()) {
            endRow()
        }
        return rows
    }
}
