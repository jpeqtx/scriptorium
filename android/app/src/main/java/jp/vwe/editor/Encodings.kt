package jp.vwe.editor

import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction

/**
 * Character-encoding detection and conversion for manuscript files.
 *
 * Reading a file in ANY encoding is this editor's defining feature.
 * Detection order: BOMs (UTF-8 / UTF-16 / UTF-32, unambiguous),
 * ISO-2022-JP escape sequences, UTF-32 and UTF-16 without a BOM
 * (zero-byte patterns plus a plausibility check), strict UTF-8,
 * then a scored round over the legacy encodings a manuscript can
 * realistically arrive in (Shift_JIS/CP932, EUC-JP, GB18030, Big5,
 * EUC-KR, windows-1252). When detection still guesses wrong, the
 * user can re-open the file with an explicitly chosen encoding.
 *
 * The detected encoding is remembered per file and autosave writes
 * in the same encoding, so an existing manuscript is never silently
 * rewritten as UTF-8. Mirrored by tests/encodings_test.py.
 */
object Encodings {

    data class Decoded(val text: String, val charsetName: String, val bom: Boolean)

    /** Encodings offered in the editor's encoding dialogs. */
    val CHOICES = listOf(
        "UTF-8", "UTF-16", "UTF-16BE", "UTF-32", "UTF-32BE",
        "Shift_JIS", "EUC-JP", "ISO-2022-JP",
        "GB18030", "Big5", "EUC-KR",
        "windows-1252", "ISO-8859-1", "ANSI"
    )

    private fun charset(name: String): Charset =
        try {
            when (name) {
                // On Japanese Windows an "ANSI" file is CP932
                // (Windows-31J), and real-world "Shift_JIS" files are
                // almost always CP932 as well. Use that codec for both
                // names so NEC / IBM extension characters survive a
                // read/write round trip instead of breaking under the
                // strict JIS mapping.
                "Shift_JIS", "ANSI" -> try {
                    Charset.forName("windows-31J")
                } catch (e: Exception) {
                    Charset.forName("Shift_JIS")
                }
                "UTF-32" -> Charset.forName("UTF-32LE")
                else -> Charset.forName(name)
            }
        } catch (e: Exception) { Charsets.UTF_8 }

    /** The charset that decodes a BOM-stripped body for [name]. */
    private fun bodyCharset(name: String): Charset = when (name) {
        "UTF-8" -> Charsets.UTF_8
        "UTF-16" -> Charsets.UTF_16LE
        "UTF-16BE" -> Charsets.UTF_16BE
        "UTF-32" -> charset("UTF-32")
        "UTF-32BE" -> charset("UTF-32BE")
        else -> charset(name)
    }

    private fun strictDecode(bytes: ByteArray, offset: Int, length: Int, cs: Charset): String? {
        return try {
            cs.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(bytes, offset, length)).toString()
        } catch (e: CharacterCodingException) {
            null
        }
    }

    private fun lenientDecode(bytes: ByteArray, cs: Charset): String =
        String(bytes, cs)

    private val COMMON_HAN =
        "的了是在和国人这中大来上个么國這來個麼们們为為时時过過".toSet()

    /** How well a decoded text fits the script of a candidate
     *  encoding family ("jp", "gb", "big5", "kr", "latin"); used to
     *  pick between legacy encodings that all decode without errors. */
    private fun scriptScore(text: String, kind: String): Int {
        var score = 0
        for (c in text) {
            val o = c.code
            when {
                c == '�' -> score -= 5
                o < 0x20 && c != '\t' && c != '\n' && c != '\r' -> score -= 5
                kind == "jp" -> when {
                    o in 0x3040..0x30FF -> score += 4   // kana
                    o in 0x4E00..0x9FFF -> score += 2   // kanji
                    o in 0x2460..0x24FF -> score += 2   // circled numbers etc.
                    o in 0x3000..0x303F -> score += 2   // CJK punctuation
                    o in 0xFF00..0xFF5F -> score += 2   // fullwidth forms
                    o in 0xAC00..0xD7A3 -> score -= 4   // hangul: not Japanese
                }
                kind == "gb" || kind == "big5" -> {
                    when {
                        o in 0x4E00..0x9FFF -> score += 2
                        o in 0x3040..0x30FF -> score -= 3   // kana: not Chinese
                        o in 0xAC00..0xD7A3 -> score -= 4
                    }
                    if (c in COMMON_HAN) score += 1
                }
                kind == "cyr" -> when {
                    o in 0x0400..0x04FF -> score += 2   // cyrillic
                    o in 0x3040..0x30FF -> score -= 3
                    o in 0xAC00..0xD7A3 -> score -= 4
                }
                kind == "kr" -> when {
                    o in 0xAC00..0xD7A3 -> score += 3   // hangul syllables
                    o in 0x1100..0x11FF -> score += 1   // hangul jamo
                    o in 0x3040..0x30FF -> score -= 3
                }
                kind == "latin" -> when {
                    o < 0x80 -> if (c in 'a'..'z' || c in 'A'..'Z') score += 1
                    c == 'Ã' || c == 'Â' -> score -= 3   // mojibake smell
                    o in 0xC0..0xFF && c != '×' && c != '÷' -> score += 1
                    o >= 0x100 -> score -= 3
                }
            }
        }
        return score
    }

    /** A decoded text is plausible when it carries almost no
     *  control characters. Guards the BOM-less UTF-16/32 guesses. */
    private fun plausible(text: String): Boolean {
        if (text.isEmpty()) return false
        var bad = 0
        for (c in text) {
            if (c.code < 0x20 && c != '\t' && c != '\n' && c != '\r') bad++
        }
        return bad <= maxOf(1, text.length / 100)
    }

    /** DOS-era files end with a Ctrl-Z EOF marker, sometimes
     *  padded with NULs. It is not text; strip it on the way in. */
    private fun stripDosEof(text: String): String =
        text.trimEnd('\u001A', '\u0000')

    fun decode(bytes: ByteArray): Decoded {
        val d = decodeAuto(bytes)
        return d.copy(text = stripDosEof(d.text))
    }

    private fun decodeAuto(bytes: ByteArray): Decoded {
        if (bytes.isEmpty()) return Decoded("", "UTF-8", false)
        fun b(i: Int): Int = bytes[i].toInt() and 0xFF

        // BOM sniffing first: it is unambiguous. UTF-32LE shares its
        // first two bytes with UTF-16LE, so it is checked first.
        if (bytes.size >= 3 && b(0) == 0xEF && b(1) == 0xBB && b(2) == 0xBF) {
            val body = bytes.copyOfRange(3, bytes.size)
            return Decoded(strictDecode(body, 0, body.size, Charsets.UTF_8)
                ?: lenientDecode(body, Charsets.UTF_8), "UTF-8", true)
        }
        if (bytes.size >= 4 && b(0) == 0xFF && b(1) == 0xFE && b(2) == 0x00 && b(3) == 0x00) {
            val body = bytes.copyOfRange(4, bytes.size)
            val cs = bodyCharset("UTF-32")
            return Decoded(strictDecode(body, 0, body.size, cs)
                ?: lenientDecode(body, cs), "UTF-32", true)
        }
        if (bytes.size >= 4 && b(0) == 0x00 && b(1) == 0x00 && b(2) == 0xFE && b(3) == 0xFF) {
            val body = bytes.copyOfRange(4, bytes.size)
            val cs = bodyCharset("UTF-32BE")
            return Decoded(strictDecode(body, 0, body.size, cs)
                ?: lenientDecode(body, cs), "UTF-32BE", true)
        }
        if (bytes.size >= 2 && b(0) == 0xFF && b(1) == 0xFE) {
            val body = bytes.copyOfRange(2, bytes.size)
            return Decoded(strictDecode(body, 0, body.size, Charsets.UTF_16LE)
                ?: lenientDecode(body, Charsets.UTF_16LE), "UTF-16", true)
        }
        if (bytes.size >= 2 && b(0) == 0xFE && b(1) == 0xFF) {
            val body = bytes.copyOfRange(2, bytes.size)
            return Decoded(strictDecode(body, 0, body.size, Charsets.UTF_16BE)
                ?: lenientDecode(body, Charsets.UTF_16BE), "UTF-16BE", true)
        }

        // ISO-2022-JP announces itself with ESC sequences.
        var hasEsc = false
        for (i in 0 until bytes.size - 1) {
            if (bytes[i] == 0x1B.toByte() &&
                (bytes[i + 1] == '$'.code.toByte() || bytes[i + 1] == '('.code.toByte())
            ) { hasEsc = true; break }
        }
        if (hasEsc) {
            strictDecode(bytes, 0, bytes.size, charset("ISO-2022-JP"))?.let {
                return Decoded(it, "ISO-2022-JP", false)
            }
        }

        // UTF-32 without a BOM: four-byte groups whose last three
        // (LE) or first three (BE) bytes are zero.
        if (bytes.size >= 8 && bytes.size % 4 == 0) {
            val groups = bytes.size / 4
            var le = 0
            var be = 0
            var i = 0
            while (i < bytes.size) {
                if (bytes[i] != 0.toByte() && bytes[i + 1] == 0.toByte() &&
                    bytes[i + 2] == 0.toByte() && bytes[i + 3] == 0.toByte()) le++
                if (bytes[i + 3] != 0.toByte() && bytes[i] == 0.toByte() &&
                    bytes[i + 1] == 0.toByte() && bytes[i + 2] == 0.toByte()) be++
                i += 4
            }
            if (le * 10 >= groups * 3) {
                strictDecode(bytes, 0, bytes.size, bodyCharset("UTF-32"))?.let {
                    if (plausible(it)) return Decoded(it, "UTF-32", false)
                }
            }
            if (be * 10 >= groups * 3) {
                strictDecode(bytes, 0, bytes.size, bodyCharset("UTF-32BE"))?.let {
                    if (plausible(it)) return Decoded(it, "UTF-32BE", false)
                }
            }
        }

        // UTF-16 without a BOM: one byte of each pair is zero
        // (holds for ASCII-heavy text; pure-Japanese UTF-16 without
        // a BOM is what the explicit re-open choice is for).
        val n0 = minOf(bytes.size, 4000)
        val n = n0 - (n0 % 2)
        if (n >= 4) {
            val pairs = n / 2
            var oddZero = 0
            var evenZero = 0
            for (i in 0 until n step 2) {
                if (bytes[i] == 0.toByte()) evenZero++
                if (bytes[i + 1] == 0.toByte()) oddZero++
            }
            if (oddZero * 10 >= pairs && oddZero >= evenZero * 2) {
                strictDecode(bytes, 0, bytes.size, Charsets.UTF_16LE)?.let {
                    if (plausible(it)) return Decoded(it, "UTF-16", false)
                }
            }
            if (evenZero * 10 >= pairs && evenZero >= oddZero * 2) {
                strictDecode(bytes, 0, bytes.size, Charsets.UTF_16BE)?.let {
                    if (plausible(it)) return Decoded(it, "UTF-16BE", false)
                }
            }
        }

        // Valid UTF-8 is UTF-8 (pure ASCII included).
        strictDecode(bytes, 0, bytes.size, Charsets.UTF_8)?.let {
            return Decoded(it, "UTF-8", false)
        }

        // Scored round over the legacy encodings. List order breaks
        // ties, Japanese first: this is a Japanese editor.
        val candidates = listOf(
            Triple("Shift_JIS", charset("Shift_JIS"), "jp"),
            Triple("EUC-JP", charset("EUC-JP"), "jp"),
            Triple("GB18030", charset("GB18030"), "gb"),
            Triple("Big5", charset("Big5"), "big5"),
            Triple("EUC-KR", charset("EUC-KR"), "kr"),
            Triple("windows-1252", charset("windows-1252"), "latin"),
            Triple("windows-1251", charset("windows-1251"), "cyr")
        )
        if (bytes.size > SAMPLE_LIMIT) {
            // A large manuscript (the design limit is a
            // million characters) used to be decoded in
            // full by EVERY candidate — seven to fourteen
            // full decodes before the first character
            // could be shown. Above the limit the winner
            // is chosen by scoring lenient decodes of
            // three slices (head, middle, tail, so a file
            // whose head is plain ASCII still shows its
            // real script later), and only the winner
            // decodes the whole buffer, strictly where it
            // can (audit 2026-11-28). A slice edge can
            // split a multi-byte character; the few
            // replacement characters that costs are scored
            // against every candidate alike.
            val winner = sampleWinner(bytes, candidates)
            if (winner != null) {
                val t = strictDecode(bytes, 0, bytes.size, winner.second)
                    ?: lenientDecode(bytes, winner.second)
                if (t.isNotEmpty()) return Decoded(t, winner.first, false)
            }
        }
        // Fit is the score per character, so a decoding that
        // merely produces MORE characters (a single-byte codec
        // reading a double-byte text) cannot win on volume.
        var best: Decoded? = null
        var bestFit = Double.NEGATIVE_INFINITY
        for ((name, cs, kind) in candidates) {
            val t = strictDecode(bytes, 0, bytes.size, cs) ?: continue
            if (t.isEmpty()) continue
            val fit = scriptScore(t, kind).toDouble() / t.length
            if (fit > bestFit) {
                bestFit = fit
                best = Decoded(t, name, false)
            }
        }
        if (best != null) return best
        for ((name, cs, kind) in candidates) {
            val t = lenientDecode(bytes, cs)
            if (t.isEmpty()) continue
            val fit = scriptScore(t, kind).toDouble() / t.length
            if (fit > bestFit) {
                bestFit = fit
                best = Decoded(t, name, false)
            }
        }
        return best ?: Decoded(lenientDecode(bytes, charset("Shift_JIS")), "Shift_JIS", false)
    }

    /** Above this size the scored round samples slices
     *  instead of decoding the whole buffer per candidate. */
    private const val SAMPLE_LIMIT = 16384

    /** The winning candidate by per-character fit over
     *  lenient decodes of head / middle / tail slices, or
     *  null when every slice decoded to nothing. */
    private fun sampleWinner(
        bytes: ByteArray,
        candidates: List<Triple<String, Charset, String>>
    ): Triple<String, Charset, String>? {
        val slices = ArrayList<ByteArray>()
        fun slice(from: Int, len: Int) {
            val f = from.coerceIn(0, bytes.size)
            val l = len.coerceAtMost(bytes.size - f)
            if (l > 0) slices.add(bytes.copyOfRange(f, f + l))
        }
        slice(0, 8192)
        slice(bytes.size / 2 - 2048, 4096)
        slice(bytes.size - 4096, 4096)
        var best: Triple<String, Charset, String>? = null
        var bestFit = Double.NEGATIVE_INFINITY
        for (cand in candidates) {
            var score = 0
            var chars = 0
            for (s in slices) {
                val t = lenientDecode(s, cand.second)
                score += scriptScore(t, cand.third)
                chars += t.length
            }
            if (chars == 0) continue
            val fit = score.toDouble() / chars
            if (fit > bestFit) {
                bestFit = fit
                best = cand
            }
        }
        return best
    }

    /** Decode with an explicitly chosen encoding (the re-open
     *  action). A BOM matching the chosen family is stripped. */
    fun decodeWith(bytes: ByteArray, name: String): Decoded {
        if (bytes.isEmpty()) return Decoded("", name, false)
        fun b(i: Int): Int = bytes[i].toInt() and 0xFF
        var offset = 0
        var bom = false
        when (name) {
            "UTF-8" -> if (bytes.size >= 3 && b(0) == 0xEF && b(1) == 0xBB && b(2) == 0xBF) {
                offset = 3; bom = true
            }
            "UTF-32" -> if (bytes.size >= 4 && b(0) == 0xFF && b(1) == 0xFE &&
                b(2) == 0x00 && b(3) == 0x00) { offset = 4; bom = true }
            "UTF-32BE" -> if (bytes.size >= 4 && b(0) == 0x00 && b(1) == 0x00 &&
                b(2) == 0xFE && b(3) == 0xFF) { offset = 4; bom = true }
            "UTF-16" -> if (bytes.size >= 2 && b(0) == 0xFF && b(1) == 0xFE) {
                offset = 2; bom = true
            }
            "UTF-16BE" -> if (bytes.size >= 2 && b(0) == 0xFE && b(1) == 0xFF) {
                offset = 2; bom = true
            }
        }
        val cs = bodyCharset(name)
        val text = strictDecode(bytes, offset, bytes.size - offset, cs)
            ?: lenientDecode(bytes.copyOfRange(offset, bytes.size), cs)
        return Decoded(stripDosEof(text), name, bom)
    }

    /** The dominant line-ending style of a text: "\n", "\r\n" or "\r". */
    fun detectNewline(text: String): String {
        var crlf = 0
        var lf = 0
        var cr = 0
        var i = 0
        while (i < text.length) {
            when (text[i]) {
                '\r' -> if (i + 1 < text.length && text[i + 1] == '\n') { crlf++; i++ } else cr++
                '\n' -> lf++
            }
            i++
        }
        return when {
            crlf == 0 && cr == 0 -> "\n"
            crlf >= lf && crlf >= cr -> "\r\n"
            cr > lf -> "\r"
            else -> "\n"
        }
    }

    /** Editing internally uses LF only; the file's own style is
     *  restored by [encode]. */
    fun normalizeNewlines(text: String): String =
        text.replace("\r\n", "\n").replace("\r", "\n")

    fun encode(text: String, charsetName: String, bom: Boolean, newline: String = "\n"): ByteArray {
        // Normalize first: text that still holds CRLF (a paste
        // or a programmatic insert can) would otherwise gain a
        // second CR and come out as \r\r\n (audit 2026-11-28).
        val flat = text.replace("\r\n", "\n")
        val t = if (newline == "\n") flat else flat.replace("\n", newline)
        return when (charsetName) {
            "UTF-16" -> {
                val body = t.toByteArray(Charsets.UTF_16LE)
                if (bom) byteArrayOf(0xFF.toByte(), 0xFE.toByte()) + body else body
            }
            "UTF-16BE" -> {
                val body = t.toByteArray(Charsets.UTF_16BE)
                if (bom) byteArrayOf(0xFE.toByte(), 0xFF.toByte()) + body else body
            }
            "UTF-32" -> {
                val body = t.toByteArray(bodyCharset("UTF-32"))
                if (bom) byteArrayOf(0xFF.toByte(), 0xFE.toByte(), 0x00, 0x00) + body else body
            }
            "UTF-32BE" -> {
                val body = t.toByteArray(bodyCharset("UTF-32BE"))
                if (bom) byteArrayOf(0x00, 0x00, 0xFE.toByte(), 0xFF.toByte()) + body else body
            }
            "UTF-8" -> {
                val body = t.toByteArray(Charsets.UTF_8)
                if (bom) byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()) + body else body
            }
            else -> t.toByteArray(charset(charsetName))
        }
    }
}
