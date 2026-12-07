package jp.vwe.editor

import android.content.Context

/**
 * All app settings in one file — settings.txt in the
 * SCRIPTORIUM container's State folder (spec item 113) —
 * so a device move is one folder copy, settings included.
 * The one value that stays in Android's SharedPreferences
 * is the bootstrap pointer docs_tree_uri: it says WHERE
 * the folder is, so it cannot live inside the folder.
 *
 * On first use, the old SharedPreferences values are
 * imported once. Named stores (e.g. "serial_console")
 * become their own file beside settings.txt.
 */
object Prefs {

    private val stores = mutableMapOf<String, Store>()

    /** The main settings store (the old "vwe_prefs"). */
    fun get(context: Context): Store = named(context, "vwe_prefs")

    @Synchronized
    fun named(context: Context, name: String): Store {
        val app = context.applicationContext
        // Since item 152 the canonical copy is app-internal and
        // does not move with the picked folder, so the cache is
        // keyed by name alone. (Keying by the folder as well made
        // A->B->A folder switches resurrect a stale in-memory
        // store whose next persist silently rolled back the
        // settings changed under B — audit 2026-11-28.)
        stores[name]?.let { return it }
        val store = Store(app, name)
        stores[name] = store
        return store
    }

    private fun fileNameOf(name: String): String =
        if (name == "vwe_prefs") "settings.txt" else "$name.txt"

    class Store internal constructor(
        private val ctx: Context,
        private val name: String
    ) {
        // Encoded values: a one-letter type tag, a colon,
        // then the value (S/B/I/L/F/SS).
        private val map = mutableMapOf<String, String>()

        init {
            load()
        }

        private fun load() {
            val bytes = Storage.readStateBytes(ctx, fileNameOf(name))
            if (bytes != null) {
                parse(bytes.toString(Charsets.UTF_8))
                return
            }
            importFromSharedPreferences()
        }

        private fun importFromSharedPreferences() {
            try {
                val sp = ctx.getSharedPreferences(name, Context.MODE_PRIVATE)
                for ((k, v) in sp.all) {
                    if (name == "vwe_prefs" && k == "docs_tree_uri") continue
                    map[k] = encode(v) ?: continue
                }
                if (map.isNotEmpty()) persist()
            } catch (e: Exception) {
                // An empty store is a safe fallback.
            }
        }

        private fun encode(v: Any?): String? = when (v) {
            is String -> "S:" + v
            is Boolean -> "B:" + if (v) "1" else "0"
            is Int -> "I:" + v
            is Long -> "L:" + v
            is Float -> "F:" + v
            is Set<*> -> "SS:" + v.filterIsInstance<String>().joinToString(SET_SEP) { escape(it) }
            else -> null
        }

        private fun parse(text: String) {
            var v2 = false
            for (line in text.split("\n")) {
                if (line.isEmpty()) continue
                if (line == FORMAT_V2) { v2 = true; continue }
                val tab = line.indexOf('\t')
                if (tab <= 0) continue
                val k = unescape(line.substring(0, tab))
                val raw = line.substring(tab + 1)
                // Format v1 wrote values raw, so a value holding a
                // newline or a tab broke the line format and the
                // tail was silently dropped; v2 escapes values
                // exactly like keys (audit 2026-11-28).
                val v = if (v2) unescape(raw) else raw
                if (k.isNotEmpty()) map[k] = v
            }
        }

        @Synchronized
        private fun persist(): Boolean {
            val sb = StringBuilder()
            sb.append(FORMAT_V2).append('\n')
            for ((k, v) in map.toSortedMap()) {
                sb.append(escape(k)).append('\t').append(escape(v)).append('\n')
            }
            return Storage.writeStateBytes(
                ctx, fileNameOf(name), sb.toString().toByteArray(Charsets.UTF_8)
            )
        }

        @Synchronized
        fun getString(key: String, defValue: String?): String? {
            val raw = map[key] ?: return defValue
            return if (raw.startsWith("S:")) raw.substring(2) else defValue
        }

        @Synchronized
        fun getBoolean(key: String, defValue: Boolean): Boolean {
            val raw = map[key] ?: return defValue
            return if (raw.startsWith("B:")) raw.substring(2) == "1" else defValue
        }

        @Synchronized
        fun getInt(key: String, defValue: Int): Int {
            val raw = map[key] ?: return defValue
            return if (raw.startsWith("I:")) raw.substring(2).toIntOrNull() ?: defValue else defValue
        }

        @Synchronized
        fun getLong(key: String, defValue: Long): Long {
            val raw = map[key] ?: return defValue
            return if (raw.startsWith("L:")) raw.substring(2).toLongOrNull() ?: defValue else defValue
        }

        @Synchronized
        fun getFloat(key: String, defValue: Float): Float {
            val raw = map[key] ?: return defValue
            return if (raw.startsWith("F:")) raw.substring(2).toFloatOrNull() ?: defValue else defValue
        }

        @Synchronized
        fun getStringSet(key: String, defValues: Set<String>?): Set<String>? {
            val raw = map[key] ?: return defValues
            if (!raw.startsWith("SS:")) return defValues
            val body = raw.substring(3)
            if (body.isEmpty()) return emptySet()
            return body.split(SET_SEP).map { unescape(it) }.toSet()
        }

        @Synchronized
        fun contains(key: String): Boolean = map.containsKey(key)

        fun edit(): Editor = Editor()

        inner class Editor {
            private val ops = mutableListOf<(MutableMap<String, String>) -> Unit>()

            fun putString(key: String, value: String?): Editor = apply {
                ops.add { m -> if (value == null) m.remove(key) else m[key] = "S:" + value }
            }

            fun putBoolean(key: String, value: Boolean): Editor = apply {
                ops.add { m -> m[key] = "B:" + if (value) "1" else "0" }
            }

            fun putInt(key: String, value: Int): Editor = apply {
                ops.add { m -> m[key] = "I:" + value }
            }

            fun putLong(key: String, value: Long): Editor = apply {
                ops.add { m -> m[key] = "L:" + value }
            }

            fun putFloat(key: String, value: Float): Editor = apply {
                ops.add { m -> m[key] = "F:" + value }
            }

            fun putStringSet(key: String, values: Set<String>?): Editor = apply {
                ops.add { m ->
                    if (values == null) m.remove(key)
                    else m[key] = "SS:" + values.joinToString(SET_SEP) { escape(it) }
                }
            }

            fun remove(key: String): Editor = apply {
                ops.add { m -> m.remove(key) }
            }

            fun clear(): Editor = apply {
                ops.add { m -> m.clear() }
            }

            fun apply() {
                commit()
            }

            fun commit(): Boolean {
                synchronized(this@Store) {
                    for (op in ops) op(map)
                }
                return persist()
            }
        }
    }

    private const val SET_SEP = "\u0001"

    private const val FORMAT_V2 = "#v2"

    private fun escape(s: String): String {
        val sb = StringBuilder()
        for (c in s) {
            when (c) {
                '\\' -> sb.append("\\\\")
                '\t' -> sb.append("\\t")
                '\n' -> sb.append("\\n")
                '\r' -> sb.append("\\r")
                '\u0001' -> sb.append("\\u0001")
                else -> sb.append(c)
            }
        }
        return sb.toString()
    }

    private fun unescape(s: String): String {
        if (!s.contains('\\')) return s
        val sb = StringBuilder()
        var i = 0
        while (i < s.length) {
            val c = s[i]
            if (c == '\\' && i + 1 < s.length) {
                when (s[i + 1]) {
                    't' -> { sb.append('\t'); i += 2 }
                    'n' -> { sb.append('\n'); i += 2 }
                    'r' -> { sb.append('\r'); i += 2 }
                    '\\' -> { sb.append('\\'); i += 2 }
                    'u' -> {
                        if (i + 5 < s.length && s.substring(i + 2, i + 6) == "0001") {
                            sb.append('\u0001'); i += 6
                        } else {
                            sb.append(c); i++
                        }
                    }
                    else -> { sb.append(c); i++ }
                }
            } else {
                sb.append(c); i++
            }
        }
        return sb.toString()
    }
}
