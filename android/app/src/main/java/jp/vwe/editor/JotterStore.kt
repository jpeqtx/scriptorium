package jp.vwe.editor

import android.content.Context
import java.io.File

/**
 * The jotter (spec section 24): a first-class writing
 * apparatus. Fragments stack up with timestamps in ONE
 * dedicated plain-text file (jotter.txt in a Jotter folder
 * inside the SCRIPTORIUM container, app-folder fallback),
 * autosaved, separate from manuscripts but of the same rank.
 * Format and logic mirror tests/jotter_test.py (battery
 * passing): a fragment is a `# yyyy-MM-dd HH:mm` header line
 * plus its body; fragments are stored chronologically.
 */
object JotterStore {

    data class Jot(val timestamp: String, val body: String)

    private const val FOLDER = "Jotter"
    private const val FILE_NAME = "jotter.txt"

    private val headerPattern = Regex("""^# (\d{4}-\d{2}-\d{2} \d{2}:\d{2})$""")

    private fun useTree(context: Context): Boolean =
        Storage.docsTreeUri(context) != null

    private fun appFile(context: Context): File =
        File(File(Storage.docsDir(context), "jotter").apply { mkdirs() }, FILE_NAME)

    fun readText(context: Context): String {
        return if (useTree(context)) {
            val bytes = Storage.readControlBytes(context, FOLDER, FILE_NAME) ?: return ""
            Encodings.decode(bytes).text
        } else {
            val f = appFile(context)
            if (f.exists()) {
                try {
                    Encodings.decode(f.readBytes()).text
                } catch (e: Exception) {
                    ""
                }
            } else ""
        }
    }

    fun writeText(context: Context, text: String): Boolean {
        val bytes = text.toByteArray(Charsets.UTF_8)
        if (useTree(context)) {
            return Storage.writeControlBytes(context, FOLDER, FILE_NAME, bytes)
        } else {
            return try {
                val f = appFile(context)
                val tmp = File(f.parentFile, "$FILE_NAME.tmp")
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
    }

    fun parse(text: String): MutableList<Jot> {
        val fragments = ArrayList<Jot>()
        var currentTime = ""
        var currentLines: MutableList<String>? = null

        fun flush() {
            val lines = currentLines ?: return
            val body = lines.joinToString("\n").trim('\n')
            if (body.isNotEmpty() || currentTime.isNotEmpty()) {
                fragments.add(Jot(currentTime, body))
            }
        }
        // A header counts only at the start or right after a
        // blank line — serialize() always separates fragments
        // with a blank line, so a header-shaped line inside a
        // fragment's body no longer cuts the fragment in two.
        // A trailing CR (a CRLF file from another editor) is
        // stripped per line, or no header would ever match.
        var prevBlank = true
        for (rawLine in text.split("\n")) {
            val line = rawLine.trimEnd('\r')
            val m = headerPattern.matchEntire(line)
            if (m != null && prevBlank) {
                flush()
                currentTime = m.groupValues[1]
                currentLines = ArrayList()
            } else {
                if (currentLines == null) currentLines = ArrayList()
                currentLines!!.add(line)
            }
            prevBlank = line.isBlank()
        }
        flush()
        return fragments.filter { it.body.isNotEmpty() || it.timestamp.isNotEmpty() }
            .toMutableList()
    }

    fun serialize(fragments: List<Jot>): String {
        if (fragments.isEmpty()) return ""
        val parts = fragments.map { jot ->
            if (jot.timestamp.isNotEmpty()) "# ${jot.timestamp}\n${jot.body}" else jot.body
        }
        return parts.joinToString("\n\n") + "\n"
    }

    fun load(context: Context): MutableList<Jot> = parse(readText(context))

    /** Boolean, like every other store's save: this one
     *  alone returned Unit, so its callers structurally
     *  could not report a failure (audit 2026-11-29). */
    fun save(context: Context, fragments: List<Jot>): Boolean =
        writeText(context, serialize(fragments))

    fun bundle(fragments: List<Jot>, indices: Collection<Int>): String {
        return indices.sorted()
            .mapNotNull { fragments.getOrNull(it) }
            .joinToString("\n\n") { it.body }
    }

    fun searchIndices(fragments: List<Jot>, query: String): List<Int> {
        if (query.isEmpty()) return fragments.indices.toList()
        val q = query.lowercase()
        return fragments.indices.filter { fragments[it].body.lowercase().contains(q) }
    }
}
