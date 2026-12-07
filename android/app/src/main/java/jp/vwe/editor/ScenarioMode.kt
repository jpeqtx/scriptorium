package jp.vwe.editor

/**
 * Scenario mode logic (spec item 64): classification of a
 * line into a screenplay element, and the Tab-cycle rewrite
 * of its notation. Mirrors tests/scenario_mode.py (battery
 * passing). The plain text IS the format (Fountain
 * philosophy, with the Japanese conventions the scenario
 * checks already use). A short bare line reads as CHARACTER;
 * a name-only line and a short action line cannot be told
 * apart in plain text — that ambiguity is inherent.
 */
object ScenarioMode {

    const val SCENE = "SCENE"
    const val ACTION = "ACTION"
    const val CHARACTER = "CHARACTER"
    const val DIALOGUE = "DIALOGUE"
    const val PAREN = "PAREN"
    const val TRANSITION = "TRANSITION"

    val ORDER = listOf(ACTION, SCENE, CHARACTER, DIALOGUE, PAREN, TRANSITION)

    fun labelOf(element: String): String = when (element) {
        SCENE -> "シーン"
        CHARACTER -> "人物"
        DIALOGUE -> "セリフ"
        PAREN -> "括弧書き"
        TRANSITION -> "転換"
        else -> "トキ"
    }

    private val SCENE_NUM = Regex("^第[0-9０-９一二三四五六七八九十百]+場")
    private val DIALOGUE_RE = Regex("^([^\\s「」：:（(]{1,16})[「：:]")
    private val NAME_NOISE = Regex("[、。！？「」：:・…\\s]")
    private val TRANSITION_WORDS = setOf("カット", "フェードイン", "フェードアウト", "ディゾルブ")

    fun classify(line: String): String {
        val s = line.trim()
        if (s.isEmpty()) return ACTION
        if (line.trimStart().firstOrNull() in listOf('○', '■', '●') ||
            SCENE_NUM.containsMatchIn(s) && SCENE_NUM.find(s)?.range?.first == 0 ||
            s.startsWith("INT.") || s.startsWith("EXT.")
        ) return SCENE
        if (line.trimStart().startsWith("＞") || line.trimStart().startsWith(">") ||
            s in TRANSITION_WORDS
        ) return TRANSITION
        if (s.startsWith("（") || s.startsWith("(")) return PAREN
        if (DIALOGUE_RE.containsMatchIn(s) && DIALOGUE_RE.find(s)?.range?.first == 0) return DIALOGUE
        if (s.length <= 16 && !NAME_NOISE.containsMatchIn(s)) return CHARACTER
        return ACTION
    }

    /** (core text, speaker name or null) with notation stripped. */
    fun coreOf(line: String): Pair<String, String?> {
        val s = line.trim()
        return when (classify(line)) {
            SCENE -> {
                var core = line.replace(Regex("^\\s*[○■●]\\s*"), "")
                core = SCENE_NUM.replace(core, "")
                core.trim() to null
            }
            TRANSITION -> s.replace(Regex("^[＞>]\\s*"), "") to null
            PAREN -> {
                if ((s.startsWith("（") && s.endsWith("）")) ||
                    (s.startsWith("(") && s.endsWith(")"))
                ) s.substring(1, s.length - 1) to null
                else s.trimStart('（', '(') to null
            }
            DIALOGUE -> {
                val m = DIALOGUE_RE.find(s)!!
                val name = m.groupValues[1]
                val rest = s.substring(m.range.last + 1)
                val inner = if (s[m.range.last] == '「' && rest.endsWith("」")) {
                    rest.dropLast(1)
                } else rest
                inner to name
            }
            CHARACTER -> s to s
            else -> s to null
        }
    }

    private fun speakerNameOf(line: String): String? {
        if (classify(line) != DIALOGUE) return null
        return DIALOGUE_RE.find(line.trim())?.groupValues?.get(1)
    }

    fun nearestSpeaker(lines: List<String>, idx: Int): String? {
        for (j in idx - 1 downTo 0) {
            speakerNameOf(lines[j])?.let { return it }
        }
        for (j in idx + 1 until lines.size) {
            speakerNameOf(lines[j])?.let { return it }
        }
        return null
    }

    /** Rewrite [line] as [target]; null when impossible
     *  (dialogue with no speaker anywhere in the document). */
    fun convert(line: String, target: String, lines: List<String>, idx: Int): String? {
        val (core, speaker) = coreOf(line)
        if (target == DIALOGUE && classify(line) == CHARACTER) {
            return core + "「」"
        }
        return when (target) {
            ACTION -> core
            SCENE -> "○ $core"
            CHARACTER -> speaker ?: core
            DIALOGUE -> {
                val name = speaker ?: nearestSpeaker(lines, idx) ?: return null
                name + "「" + core + "」"
            }
            PAREN -> "（$core）"
            TRANSITION -> "＞ $core"
            else -> core
        }
    }

    fun cycle(line: String, lines: List<String>, idx: Int, backwards: Boolean): String? {
        val i = ORDER.indexOf(classify(line))
        val target = ORDER[(i + if (backwards) ORDER.size - 1 else 1) % ORDER.size]
        return convert(line, target, lines, idx)
    }
}
