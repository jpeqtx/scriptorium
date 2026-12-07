package jp.vwe.editor

/**
 * Scenario consistency checks (spec item B13). A direct port of
 * tests/scenario_check.py (battery passing). Read-only analysis
 * of a scenario manuscript: speaker-name variants (likely
 * typos), scene-number gaps/duplicates/regressions, dialogue
 * lines whose 「 」 do not balance, and the cast list.
 */
object ScenarioCheck {

    data class SpeakerInfo(val name: String, val count: Int, val firstLine: Int)

    data class Finding(val kind: String, val label: String, val line: Int)

    data class Report(
        val speakers: List<SpeakerInfo>,
        val variants: List<Pair<String, String>>,
        val findings: List<Finding>,
        val dialogueLines: Int,
        val totalLines: Int
    )

    private val speakerKagi = Regex("""^([^\s「」：:]{1,16})「""")
    private val speakerColon = Regex("""^([^\s「」：:]{1,16})[：:]\s*\S""")
    private val sceneNumPrefix = Regex("""^(\d+)\s*[-－ー]""")
    private val sceneDai = Regex("""^第(\d+)場""")

    fun levenshtein(a: String, b: String): Int {
        if (a == b) return 0
        var prev = (0..b.length).toMutableList()
        for (i in 1..a.length) {
            val cur = mutableListOf(i)
            for (j in 1..b.length) {
                val cost = if (a[i - 1] == b[j - 1]) 0 else 1
                cur.add(minOf(prev[j] + 1, cur[j - 1] + 1, prev[j - 1] + cost))
            }
            prev = cur
        }
        return prev[b.length]
    }

    fun analyze(text: String): Report {
        val lines = text.split("\n")
        // Speakers.
        val counts = LinkedHashMap<String, Int>()
        val firsts = HashMap<String, Int>()
        for ((i, line) in lines.withIndex()) {
            val m = speakerKagi.find(line) ?: speakerColon.find(line)
            if (m != null) {
                val name = m.groupValues[1]
                counts[name] = (counts[name] ?: 0) + 1
                if (!firsts.containsKey(name)) firsts[name] = i
            }
        }
        val speakers = counts.map { (name, count) ->
            SpeakerInfo(name, count, firsts[name] ?: 0)
        }
        // Name variants: edit distance exactly 1, both >= 2 chars.
        val names = counts.keys.sorted()
        val variants = ArrayList<Pair<String, String>>()
        for (i in names.indices) {
            for (j in i + 1 until names.size) {
                val a = names[i]
                val b = names[j]
                if (a.length >= 2 && b.length >= 2 && levenshtein(a, b) == 1) {
                    variants.add(a to b)
                }
            }
        }
        // Scenes.
        val scenes = ArrayList<Pair<Int, Int>>()
        for ((i, line) in lines.withIndex()) {
            val m = sceneNumPrefix.find(line) ?: sceneDai.find(line)
            if (m != null) scenes.add(m.groupValues[1].toInt() to i)
        }
        val findings = ArrayList<Finding>()
        val seen = HashSet<Int>()
        var prev: Int? = null
        for ((num, line) in scenes) {
            if (num in seen) {
                findings.add(Finding("duplicate", "場面 $num が重複しています", line))
            } else {
                val p = prev
                if (p != null && num > p + 1) {
                    findings.add(Finding("gap", "場面 ${p + 1}〜${num - 1} が抜けています", line))
                }
                if (p != null && num < p) {
                    findings.add(Finding("regression", "場面番号が $p のあと $num に戻っています", line))
                }
            }
            seen.add(num)
            prev = num
        }
        // Brackets.
        for ((i, line) in lines.withIndex()) {
            if (line.count { it == '「' } != line.count { it == '」' }) {
                findings.add(Finding("bracket", "「 」の対応が取れていません", i))
            }
        }
        findings.sortBy { it.line }
        return Report(
            speakers, variants, findings,
            speakers.sumOf { it.count }, lines.size
        )
    }
}
