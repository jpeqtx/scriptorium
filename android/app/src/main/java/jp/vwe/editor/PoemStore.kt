package jp.vwe.editor

import android.content.Context
import java.io.File

/**
 * Tanka / haiku / senryu storage (spec item 20).
 *
 * One poem is one plain-text file in a Poems folder — in the
 * SCRIPTORIUM container when a folder is granted, in the app
 * folder otherwise. The file holds the phrases, one per line,
 * then a separator and the metadata （種別・作成日・作成場所・
 * 季語・タグ・自註） as readable text, so the file stands on its
 * own outside the app. There is no separate index: the folder is
 * scanned and each file parsed (mirrors tests/mora_test.py).
 */
object PoemStore {

    /** The poem list's sort options (value to label),
     *  shared by the poem screen and the settings screen:
     *  the two used to keep a verbatim copy each (audit
     *  2026-11-29). */
    val SORT_OPTIONS: List<Pair<String, String>> = listOf(
        "updated" to "更新順（最近直したものから）",
        "created_desc" to "作成日順（新しいものから）",
        "created_asc" to "作成日順（古いものから）"
    )

    const val FOLDER = "Poems"
    const val SEP = "――"

    val KINDS = listOf("短歌", "俳句", "川柳")
    val PATTERNS = mapOf(
        "短歌" to listOf(5, 7, 5, 7, 7),
        "俳句" to listOf(5, 7, 5),
        "川柳" to listOf(5, 7, 5)
    )

    data class Poem(
        var fileName: String,
        var kind: String = "短歌",
        val phrases: MutableList<String> = mutableListOf(),
        /** Kana reading per phrase, parallel to [phrases]
         *  (spec item 71). When present, the mora count is
         *  exact; without it the count is a guide. */
        val readings: MutableList<String> = mutableListOf(),
        var date: String = "",
        /** Last-saved stamp, written by savePoem
         *  (spec item 105). The creation date never
         *  changes after creation. */
        var updated: String = "",
        var author: String = "",
        var place: String = "",
        var kigo: String = "",
        val tags: MutableList<String> = mutableListOf(),
        var note: String = "",
        /** Appreciation layout, per poem (spec item 101):
         *  where the 上の句 ends (1..4, tanka), the column
         *  index of each phrase (empty = the default for
         *  the split), and whether the column heads align
         *  instead of staggering. */
        var layoutSplit: Int = 3,
        val layoutCols: MutableList<Int> = mutableListOf(),
        var layoutAlign: Boolean = false,
        /** Per-poem typeface for the appreciation view
         *  (spec item 102): a font spec as in
         *  PoemPreviewActivity, empty = the all-poems
         *  default. */
        var fontSpec: String = "",
        /** Revision candidates (item 172): parallel
         *  drafts of the phrases and their readings, kept
         *  with the poem. The body is always the finished
         *  text; a candidate is swapped with it in the
         *  edit form, never overwritten silently. */
        val candidates: MutableList<Candidate> = mutableListOf()
    )

    /** One revision candidate: a full parallel set of
     *  phrases and readings (item 172). */
    class Candidate(
        val phrases: MutableList<String> = mutableListOf(),
        val readings: MutableList<String> = mutableListOf()
    )

    /** The default column grouping for a split: the
     *  first phrase alone, the rest of the 上の句, then
     *  the 下の句 — compressed so no column is empty. */
    fun defaultCols(split: Int, count: Int): List<Int> {
        val raw = (0 until count).map { i ->
            when {
                i == 0 -> 0
                i < split -> 1
                else -> 2
            }
        }
        val used = raw.distinct().sorted()
        return raw.map { used.indexOf(it) }
    }

    /** The columns in force for a poem. */
    fun effectiveCols(poem: Poem): List<Int> =
        if (poem.layoutCols.size == poem.phrases.size) poem.layoutCols.toList()
        else defaultCols(poem.layoutSplit, poem.phrases.size)

    /** The professional name of a phrase (spec item
     *  104): tanka 初句・二句・三句・四句・結句； haiku and
     *  senryu 上五・中七・下五 (the haiku convention). */
    fun phraseName(kind: String, index: Int, count: Int): String {
        if (kind != "短歌" && count == 3) {
            return listOf("上五", "中七", "下五").getOrElse(index) { "第${index + 1}句" }
        }
        if (index == 0) return "初句"
        if (index == count - 1 && count >= 3) return "結句"
        val kanji = listOf("", "一", "二", "三", "四", "五")
        return (kanji.getOrElse(index + 1) { "${index + 1}" }) + "句"
    }

    /** How poems of a kind are counted: tanka in 首,
     *  haiku and senryu in 句. */
    fun counterUnit(kind: String): String = if (kind == "短歌") "首" else "句"

    /** A collection of a kind: 歌集 for tanka, 句集
     *  for haiku and senryu. */
    fun anthologyName(kind: String): String = if (kind == "短歌") "歌集" else "句集"

    fun useTree(context: Context): Boolean = Storage.docsTreeUri(context) != null

    private fun appDir(context: Context): File =
        File(Storage.docsDir(context), "poems").apply { mkdirs() }

    fun newFileName(kind: String): String {
        val id = java.util.UUID.randomUUID().toString().substring(0, 8)
        val stamp = java.time.LocalDateTime.now()
            .format(java.time.format.DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss"))
        return "${kind}_${stamp}_$id.txt"
    }

    // ---- mora counting (mirrors tests/mora_test.py) ----

    private val SMALL = "ぁぃぅぇぉゃゅょゎゕゖァィゥェォャュョヮ".toSet()
    private val SKIP = " 　、。・／/".toSet()

    /** Mora （音数） of a phrase. Small kana merge with the
     *  preceding kana; っ and ー count; kanji count 1 each (a
     *  guide — the reading of a kanji is not known). */
    fun countMora(s: String): Int {
        var n = 0
        for (ch in s) {
            if (ch in SKIP) continue
            if (ch in SMALL) continue
            n++
        }
        return n
    }

    // ---- break notation (item 134) ----

    /** A lone slash in a phrase is a break marker:
     *  the appreciation view starts a new column (or
     *  line) there. Both the fullwidth and the
     *  halfwidth slash count (item 149): a physical
     *  keyboard produces only the halfwidth one, so a
     *  marker that accepted only the fullwidth slash
     *  silently did nothing for keyboard writers. A
     *  doubled slash is an escaped, literal slash. A
     *  poem with no marker is composed as the fixed
     *  form, exactly as before; a poem with a marker
     *  is composed by its segments, for every kind —
     *  the free-form layout, whose breaks exist only
     *  where the author put them. */
    private fun isSlash(c: Char): Boolean = c == '／' || c == '/'

    fun hasBreak(s: String): Boolean {
        var i = 0
        while (i < s.length) {
            if (isSlash(s[i])) {
                if (i + 1 < s.length && s[i + 1] == s[i]) {
                    i += 2
                    continue
                }
                return true
            }
            i++
        }
        return false
    }

    /** Split one phrase into its segments at break
     *  markers, unescaping the doubled slash and
     *  dropping empty segments. */
    fun splitSegments(s: String): List<String> {
        val out = mutableListOf<String>()
        val cur = StringBuilder()
        var i = 0
        while (i < s.length) {
            if (isSlash(s[i])) {
                if (i + 1 < s.length && s[i + 1] == s[i]) {
                    cur.append(s[i])
                    i += 2
                    continue
                }
                out.add(cur.toString())
                cur.setLength(0)
                i++
                continue
            }
            cur.append(s[i])
            i++
        }
        out.add(cur.toString())
        return out.filter { it.isNotEmpty() }
    }

    /** Every segment of a poem, in order. */
    fun segmentsOf(phrases: List<String>): List<String> =
        phrases.flatMap { splitSegments(it) }

    /** Whether the poem's layout is driven by its
     *  break markers rather than the fixed form. */
    fun markerDriven(phrases: List<String>): Boolean =
        phrases.any { hasBreak(it) }

    /** The phrase as continuous text: markers
     *  removed, escapes unescaped (for search). */
    fun stripBreaks(s: String): String =
        splitSegments(s).joinToString("")

    /** The phrase for flat text (anthologies):
     *  breaks become a space, escapes unescaped. */
    fun flattenBreaks(s: String): String =
        splitSegments(s).joinToString(" ").trim()

    /** The count that judges a phrase: the reading's count
     *  when a reading is given (exact), otherwise the phrase's
     *  own count (kanji as 1 — a guide). */
    fun effectiveCount(phrase: String, reading: String): Int =
        if (reading.isNotBlank()) countMora(reading) else countMora(phrase)

    fun effectiveCount(poem: Poem, index: Int): Int = effectiveCount(
        poem.phrases.getOrElse(index) { "" },
        poem.readings.getOrElse(index) { "" }
    )

    /** 定型 / 字足らず−n / 字余り＋n for one phrase. A count
     *  taken from the bare phrase (no reading) is marked
     *  目安, because a kanji's mora are not known from its
     *  shape. */
    fun phraseState(kind: String, index: Int, phrase: String, reading: String = ""): String {
        val target = PATTERNS[kind]?.getOrNull(index) ?: return ""
        val count = effectiveCount(phrase, reading)
        val guide = reading.isBlank() && phrase.isNotBlank()
        val suffix = if (guide) "・目安" else ""
        return when {
            count == target -> "$count（定型$suffix）"
            count < target -> "$count（字足らず −${target - count}$suffix）"
            else -> "$count（字余り ＋${count - target}$suffix）"
        }
    }

    private val CANDIDATE_KEY = Regex("^候補([0-9]+)(句|読)([0-9]+)$")

    // ---- share text (item 172) ----

    /** The SNS share text: the poem itself (break
     *  markers become line breaks, item 175; a poem
     *  without markers joins its phrases with spaces),
     *  then the note
     *  （自註）, then the tags as hashtags, with the
     *  kind's own tags first — the arrangement YNGMT
     *  specified from the 57577 posting style. */
    fun shareText(poem: Poem, scriptoriumTag: Boolean = true): String {
        val sb = StringBuilder()
        val live = poem.phrases.filter { it.isNotBlank() }
        if (markerDriven(live)) {
            // Item 175: the author's own break markers
            // become line breaks in the post, mirroring
            // the layout the author composed.
            sb.append(segmentsOf(live).joinToString("\n"))
        } else {
            sb.append(live.joinToString(" ") { flattenBreaks(it) })
        }
        if (poem.note.isNotBlank()) sb.append("\n").append(poem.note)
        val tags = mutableListOf<String>()
        when (poem.kind) {
            "短歌" -> tags += listOf("tanka", "短歌")
            "俳句" -> tags += listOf("haiku", "俳句")
            "川柳" -> tags += listOf("senryu", "川柳")
        }
        tags += poem.tags
        if (scriptoriumTag) tags += "SCRIPTORIUM"
        if (tags.isNotEmpty()) {
            sb.append("\n").append(tags.joinToString(" ") { "#$it" })
        }
        return sb.toString()
    }

    /** X's weighted character count: most characters
     *  weigh 2, the light ranges weigh 1; the posting
     *  limit is 280. The image never counts. */
    fun xWeightedLength(s: String): Int {
        var n = 0
        var i = 0
        while (i < s.length) {
            val cp = s.codePointAt(i)
            n += if (cp <= 0x10FF ||
                cp in 0x2000..0x200D ||
                cp in 0x2010..0x201F ||
                cp in 0x2032..0x2037
            ) 1 else 2
            i += Character.charCount(cp)
        }
        return n
    }

    // ---- file format ----

    /** A metadata value lives on one "key: value" line, so a
     *  newline smuggled in (a paste into a meta field) would
     *  break the file format; flatten it at the store door
     *  (audit 2026-11-28). The note （自註） is the one
     *  multi-line value and is written as-is. */
    private fun oneLine(s: String): String =
        s.replace("\r", "").replace("\n", " ")

    fun serialize(poem: Poem): String {
        val lines = mutableListOf<String>()
        lines.addAll(poem.phrases)
        lines.add("")
        lines.add(SEP)
        lines.add("種別: ${oneLine(poem.kind)}")
        lines.add("作成日: ${oneLine(poem.date)}")
        if (poem.updated.isNotEmpty()) lines.add("更新日: ${oneLine(poem.updated)}")
        if (poem.author.isNotEmpty()) lines.add("作者: ${oneLine(poem.author)}")
        for (i in poem.readings.indices) {
            val r = poem.readings[i]
            if (r.isNotEmpty()) lines.add("読み${i + 1}: ${oneLine(r)}")
        }
        if (poem.place.isNotEmpty()) lines.add("作成場所: ${oneLine(poem.place)}")
        if (poem.kigo.isNotEmpty()) lines.add("季語: ${oneLine(poem.kigo)}")
        if (poem.tags.isNotEmpty()) {
            lines.add("タグ: ${poem.tags.map { oneLine(it) }.joinToString(", ")}")
        }
        for ((ci, cand) in poem.candidates.withIndex()) {
            for (j in cand.phrases.indices) {
                lines.add("候補${ci + 1}句${j + 1}: ${oneLine(cand.phrases[j])}")
            }
            for (j in cand.readings.indices) {
                val r = cand.readings[j]
                if (r.isNotEmpty()) lines.add("候補${ci + 1}読${j + 1}: ${oneLine(r)}")
            }
        }
        if (poem.note.isNotEmpty()) lines.add("自註: ${poem.note}")
        if (poem.layoutCols.isNotEmpty() || poem.layoutSplit != 3 || poem.layoutAlign) {
            lines.add(
                "配置: ${poem.layoutSplit};" +
                    poem.layoutCols.joinToString(",") + ";" +
                    if (poem.layoutAlign) "1" else "0"
            )
        }
        if (poem.fontSpec.isNotEmpty()) lines.add("書体: ${oneLine(poem.fontSpec)}")
        return lines.joinToString("\n") + "\n"
    }

    fun parse(fileName: String, text: String): Poem {
        val poem = Poem(fileName)
        val numberedReadings = HashMap<Int, String>()
        val candPhrases = HashMap<Int, HashMap<Int, String>>()
        val candReadings = HashMap<Int, HashMap<Int, String>>()
        var inMeta = false
        var noteStarted = false
        for (raw in text.replace("\r\n", "\n").split("\n")) {
            val line = raw
            if (line.trim() == SEP) {
                inMeta = true
                continue
            }
            if (inMeta) {
                val normalized = line.replace('：', ':')
                // "key: value" and the spaceless "key:value"
                // (a hand-written file) both count. Once the
                // note （自註） has begun, every later line is
                // note text — a "季語: …" line inside a note
                // used to overwrite the poem's real kigo — except
                // the two app lines serialize() writes after the
                // note （配置 / 書体）.
                val idx = normalized.indexOf(':')
                val key = if (idx > 0) normalized.substring(0, idx).trim() else ""
                if (idx > 0 && (!noteStarted || key == "配置" || key == "書体" ||
                        key.startsWith("候補"))) {
                    val value = normalized.substring(idx + 1).trim()
                    when (key) {
                        "種別" -> poem.kind = value
                        "作成日" -> poem.date = value
                        "更新日" -> poem.updated = value
                        "作者" -> poem.author = value
                        "作成場所" -> poem.place = value
                        "季語" -> poem.kigo = value
                        "タグ" -> {
                            poem.tags.clear()
                            poem.tags.addAll(
                                value.split(",", "、").map { it.trim() }
                                    .filter { it.isNotEmpty() }
                            )
                        }
                        "自註", "思い" -> {
                            poem.note = value
                            noteStarted = true
                        }
                        "配置" -> {
                            val parts = value.split(";")
                            parts.getOrNull(0)?.toIntOrNull()?.let {
                                poem.layoutSplit = it.coerceIn(1, 4)
                            }
                            parts.getOrNull(1)?.let { colsText ->
                                poem.layoutCols.clear()
                                if (colsText.isNotBlank()) {
                                    poem.layoutCols.addAll(
                                        colsText.split(",").mapNotNull {
                                            it.trim().toIntOrNull()?.coerceIn(0, 4)
                                        }
                                    )
                                }
                            }
                            poem.layoutAlign = parts.getOrNull(2) == "1"
                        }
                        "書体" -> poem.fontSpec = value
                        else -> {
                            if (key.startsWith("読み")) {
                                key.substring(2).toIntOrNull()?.let {
                                    numberedReadings[it] = value
                                }
                            } else if (key.startsWith("候補")) {
                                val m = CANDIDATE_KEY.matchEntire(key)
                                if (m != null) {
                                    val ci = m.groupValues[1].toInt()
                                    val pi = m.groupValues[3].toInt()
                                    val map = if (m.groupValues[2] == "読") {
                                        candReadings.getOrPut(ci) { HashMap() }
                                    } else {
                                        candPhrases.getOrPut(ci) { HashMap() }
                                    }
                                    map[pi] = value
                                }
                            }
                        }
                    }
                } else if (line.isNotBlank() && noteStarted) {
                    poem.note += "\n" + line
                }
            } else {
                if (line.isBlank()) continue
                poem.phrases.add(line)
            }
        }
        // Readings are parallel to phrases; a reading numbered
        // past the last phrase is dropped, not carried as a
        // phantom tail (audit 2026-11-28).
        val rSize = poem.phrases.size
        for (i in 1..rSize) poem.readings.add(numberedReadings[i] ?: "")
        // Candidates (item 172), in their written order;
        // readings parallel to each candidate's phrases,
        // gaps filled with empty strings.
        for (ci in candPhrases.keys.sorted()) {
            val pm = candPhrases.getValue(ci)
            val count = pm.keys.maxOrNull() ?: 0
            if (count == 0) continue
            val cand = Candidate()
            val rm = candReadings[ci]
            for (j in 1..count) {
                cand.phrases.add(pm[j] ?: "")
                cand.readings.add(rm?.get(j) ?: "")
            }
            poem.candidates.add(cand)
        }
        if (poem.kind !in KINDS) poem.kind = "短歌"
        return poem
    }

    // ---- storage ----

    fun listPoems(context: Context): List<Poem> {
        val out = mutableListOf<Poem>()
        if (useTree(context)) {
            // Canonical copies first (item 156); container
            // documents not yet imported are read by Uri from
            // the folder enumeration, which works on the
            // user's phone even where the name lookup does
            // not.
            val seen = HashSet<String>()
            for (name in Storage.listControlNames(context, FOLDER)) {
                if (!name.endsWith(".txt")) continue
                val bytes = Storage.readControlBytes(context, FOLDER, name) ?: continue
                seen.add(name)
                out.add(parse(name, Encodings.decode(bytes).text))
            }
            for (doc in Storage.listTreeDocs(context, FOLDER)) {
                if (!doc.name.endsWith(".txt")) continue
                if (doc.name in seen) continue
                val bytes = Storage.readTreeDoc(context, doc.uri) ?: continue
                out.add(parse(doc.name, Encodings.decode(bytes).text))
            }
        } else {
            val files = appDir(context).listFiles()
                ?.filter { it.isFile && it.name.endsWith(".txt") }
                ?.sortedBy { it.name } ?: emptyList()
            for (f in files) {
                val text = try { Encodings.decode(f.readBytes()).text } catch (e: Exception) { continue }
                out.add(parse(f.name, text))
            }
        }
        // Sort order is a setting (spec item 105):
        // updated (newest edit first), created_desc,
        // created_asc. The default is created_desc, so
        // revising a poem never moves it.
        val sort = Prefs.get(context)
            .getString("poem_sort", "created_desc") ?: "created_desc"
        return when (sort) {
            "updated" -> out.sortedWith(
                compareByDescending<Poem> { it.updated.ifEmpty { it.date } }
                    .thenByDescending { it.fileName }
            )
            "created_asc" -> out.sortedWith(
                compareBy<Poem> { it.date }.thenBy { it.fileName }
            )
            else -> out.sortedWith(
                compareByDescending<Poem> { it.date }.thenByDescending { it.fileName }
            )
        }
    }

    fun savePoem(context: Context, poem: Poem): Boolean {
        poem.updated = java.time.LocalDateTime.now().format(
            java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")
        )
        val bytes = serialize(poem).toByteArray(Charsets.UTF_8)
        return if (useTree(context)) {
            Storage.writeControlBytes(context, FOLDER, poem.fileName, bytes)
        } else {
            try {
                val dir = appDir(context)
                val target = File(dir, poem.fileName)
                val tmp = File(dir, poem.fileName + ".tmp")
                tmp.writeBytes(bytes)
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

    /** One poem by file name (item 156): the preview and the
     *  collection reader used to scan and parse every poem in
     *  the folder just to show one or a few. */
    fun loadPoem(context: Context, fileName: String): Poem? {
        if (useTree(context)) {
            val bytes = Storage.readControlBytes(context, FOLDER, fileName)
            if (bytes != null) return parse(fileName, Encodings.decode(bytes).text)
            val doc = Storage.listTreeDocs(context, FOLDER)
                .firstOrNull { it.name == fileName } ?: return null
            val b2 = Storage.readTreeDoc(context, doc.uri) ?: return null
            return parse(fileName, Encodings.decode(b2).text)
        }
        val f = File(appDir(context), fileName)
        if (!f.exists()) return null
        val bytes = try { f.readBytes() } catch (e: Exception) { return null }
        return parse(fileName, Encodings.decode(bytes).text)
    }

    // ---- edit draft (spec item 112) ----
    // The poem being written is kept as a draft in the
    // app's private storage whenever the editor is left
    // with unsaved changes, so reading a saijiki in
    // another app — or the system killing the activity
    // on a low-memory device — can never lose a
    // half-written poem. The draft is not a poem file
    // and never appears in the list.

    private fun draftFile(context: Context): File =
        File(context.filesDir, "poem_draft.txt")

    fun saveDraft(context: Context, poem: Poem, isNew: Boolean) {
        try {
            val head = "下書きファイル名: ${poem.fileName}\n" +
                "下書き新規: ${if (isNew) 1 else 0}\n"
            Storage.writeStateBytes(
                context, "poem_draft.txt",
                (head + serialize(poem)).toByteArray(Charsets.UTF_8)
            )
        } catch (e: Exception) {
        }
    }

    /** The saved draft and its is-new flag, or null. */
    fun loadDraft(context: Context): Pair<Poem, Boolean>? {
        return try {
            val bytes = Storage.stateBytesMigrating(context, "poem_draft.txt", draftFile(context))
                ?: return null
            val lines = bytes.toString(Charsets.UTF_8).split("\n")
            if (lines.size < 2 ||
                !lines[0].startsWith("下書きファイル名:") ||
                !lines[1].startsWith("下書き新規:")
            ) {
                return null
            }
            val fileName = lines[0].substringAfter(":").trim()
            if (fileName.isEmpty()) return null
            val isNew = lines[1].substringAfter(":").trim() == "1"
            parse(fileName, lines.drop(2).joinToString("\n")) to isNew
        } catch (e: Exception) {
            null
        }
    }

    fun clearDraft(context: Context) {
        // Both copies: the State file and the pre-113
        // private file, so a cleared draft cannot be
        // resurrected by the upgrade migration.
        Storage.deleteStateBytes(context, "poem_draft.txt")
        try {
            draftFile(context).delete()
        } catch (e: Exception) {
        }
    }

    /** Delete a poem everywhere it may live; true when
     *  something was actually deleted. In tree mode the
     *  container copies — including duplicates an older
     *  version created on every save — go by enumeration,
     *  not by the name lookup that never finds them
     *  (item 156). */
    fun deletePoem(context: Context, poem: Poem): Boolean {
        var gone = false
        if (useTree(context)) {
            val had = Storage.readControlBytes(context, FOLDER, poem.fileName) != null
            Storage.deleteControlBytes(context, FOLDER, poem.fileName)
            gone = had
            for (doc in Storage.listTreeDocs(context, FOLDER)) {
                if (doc.name != poem.fileName) continue
                try {
                    android.provider.DocumentsContract.deleteDocument(
                        context.contentResolver, doc.uri
                    )
                    gone = true
                } catch (e: Exception) {
                }
            }
        } else {
            try {
                gone = File(appDir(context), poem.fileName).delete()
            } catch (e: Exception) {
            }
        }
        return gone
    }
}
