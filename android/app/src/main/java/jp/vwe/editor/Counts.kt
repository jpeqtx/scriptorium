package jp.vwe.editor

/** Character count via the Rust core; if the native library ever fails
 *  to load, fall back to the same draft rule locally instead of crashing. */
object Counts {
    fun count(text: String): Int {
        return try {
            uniffi.vwe.countChars(text).toInt()
        } catch (t: Throwable) {
            var n = 0
            var i = 0
            while (i < text.length) {
                val c = text[i]
                if (c != '\r' && c != '\n') n++
                i += Character.charCount(text.codePointAt(i))
            }
            n
        }
    }
}
